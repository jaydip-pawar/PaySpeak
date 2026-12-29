package com.pp.payspeak.services

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.feedback.AutoTelemetryCollector
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.core.parser.PackageAppMapper
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.ui.components.AppIconCacheManager
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.ListenerHealthTracker
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val TAG = "NotificationListener"

class NotificationListenerServiceImpl : NotificationListenerService() {
    private lateinit var extractionEngine: PaymentExtractionEngine
    private lateinit var autoTelemetry: AutoTelemetryCollector
    private lateinit var eventManager: PaymentEventManager
    private lateinit var preferenceManager: PreferenceManager
    private lateinit var announcerController: PaymentAnnouncerController
    private val serviceJob = SupervisorJob()
    private val coroutineScope = CoroutineScope(Dispatchers.Default + serviceJob)

    override fun onCreate() {
        super.onCreate()
        DebugLogger.logServiceStart(TAG)
        extractionEngine = PaymentExtractionEngine(applicationContext)
        autoTelemetry = AutoTelemetryCollector(applicationContext)
        eventManager = PaymentEventManager(PaySpeakDatabase.getInstance(this))
        preferenceManager = PreferenceManager(this)
        announcerController = PaymentAnnouncerController.getInstance(this)
        announcerController.warmUp()
        coroutineScope.launch(Dispatchers.IO) {
            runCatching {
                com.pp.payspeak.core.ota.RemoteConfigManager.ensureLoaded(applicationContext)
                AppCatalogRegistry.ensureLoaded(applicationContext)
            }
            runCatching { eventManager.hydrateFromDatabaseIfNeeded() }
            runCatching { com.pp.payspeak.core.ml.OnnxPaymentNerEngine.getInstance(applicationContext).warmUp() }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        // Android just invoked the bound callback — mark connected immediately so slow OEM
        // ROMs (e.g. HyperOS) that return null from getActiveNotifications() at t=0ms never
        // trap the Home chip in a permanent "Reconnecting" state.
        _isConnectedFlow.value = true
        ListenerHealthTracker.recordNlsConnected(applicationContext)
        DebugLogger.logServiceStart("NotificationListener:CONNECTED")
        announcerController.warmUp()
        coroutineScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(400L)
            if (activeInstance === this@NotificationListenerServiceImpl && !probeBindingAlive()) {
                _isConnectedFlow.value = false
                ListenerHealthTracker.recordRebindEvent(applicationContext, "ON_CONNECTED", "CONN_PROBE_FAILED")
                DebugLogger.logServiceStop("NotificationListener:CONN_PROBE_FAILED")
            }
        }
        coroutineScope.launch(Dispatchers.IO) {
            runCatching {
                AppCatalogRegistry.ensureLoaded(applicationContext)
                eventManager.hydrateFromDatabaseIfNeeded()
                com.pp.payspeak.core.ml.OnnxPaymentNerEngine.getInstance(applicationContext).warmUp()
                ModelSyncWorker.schedulePeriodic(applicationContext)
                ModelSyncWorker.enqueueThrottled(applicationContext)
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (activeInstance === this || activeInstance == null) {
            _isConnectedFlow.value = false
            ListenerHealthTracker.recordNlsDisconnected(applicationContext)
            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                applicationContext,
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_NLS_DISCONNECTED
            )
        }
        DebugLogger.logServiceStop("NotificationListener:DISCONNECTED")
        NotificationListenerBinding.ensureBound(applicationContext, "DISCONNECT", forceRebind = true)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        try {
            val tPipelineStart = SystemClock.elapsedRealtime()
            ListenerHealthTracker.recordRawNotifPosted(applicationContext)
            val safeSbn = sbn ?: return
            val packageName = safeSbn.packageName ?: return
            val isDebugSelfTest = BuildConfig.DEBUG && (
                (packageName == applicationContext.packageName &&
                    safeSbn.notification?.channelId == "debug_test_payment_channel") ||
                    (packageName == "com.android.shell" &&
                        safeSbn.tag?.startsWith("debug_ps_") == true)
                )
            val mappedHint = if (isDebugSelfTest) {
                if (safeSbn.tag?.contains("supermoney", ignoreCase = true) == true) {
                    PaymentApp.SUPER_MONEY
                } else {
                    PaymentApp.PHONEPE
                }
            } else {
                PackageAppMapper.mapPackage(packageName)
            }
            val needsDynamicCheck = !isDebugSelfTest && mappedHint == PaymentApp.UNKNOWN
            if (needsDynamicCheck && AppCatalogRegistry.isBlockedNonPaymentPackage(packageName)) return
            val appHint = if (needsDynamicCheck) PaymentApp.BANK_SMS else mappedHint

            val notification = safeSbn.notification ?: return
            // Skip group summary wrappers ("2 new messages") and ongoing service banners
            val flags = notification.flags
            val safeChannel = safeChannelTag(notification.channelId)
            val extrasKeys = notification.extras?.keySet()?.sorted()?.joinToString(",") ?: ""
            if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_group_summary ch=$safeChannel flags=$flags")
                if (!needsDynamicCheck) {
                    ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                    ListenerHealthTracker.recordNotifOutcome(applicationContext, "skip_group_summary", isMappedApp = true)
                }
                return
            }
            if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_ongoing ch=$safeChannel flags=$flags")
                if (!needsDynamicCheck) {
                    ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                    ListenerHealthTracker.recordNotifOutcome(applicationContext, "skip_ongoing", isMappedApp = true)
                }
                return
            }

            val latestMessage = extractLatestMessage(notification)
            val latestLine = latestMessage.text
            val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val resolvedSenderTitle = latestMessage.senderName?.takeIf { it.isNotBlank() } ?: title
            val selfName = extractSelfDisplayName(notification.extras)
            val isGroup = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                notification.extras?.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ?: false
            } else {
                false
            }

            val text = if (appHint == PaymentApp.WHATSAPP) latestLine else extractNotificationText(notification)
            if (text.isEmpty()) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_empty ch=$safeChannel keys=$extrasKeys")
                if (!needsDynamicCheck) {
                    ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                    ListenerHealthTracker.recordNotifOutcome(applicationContext, "skip_empty", isMappedApp = true)
                }
                return
            }

            // Android 15+ OS OTP/sensitive notification redaction guard (localized + English fallback).
            // Return early BEFORE coroutineScope.launch / captureUnannounced so redacted OS banners never leak or stall.
            if (isOsRedactedNotificationText(text, latestLine)) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_os_redacted ch=$safeChannel")
                if (!needsDynamicCheck) {
                    ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                    ListenerHealthTracker.recordNotifOutcome(applicationContext, "skip_os_redacted", isMappedApp = true)
                }
                return
            }

            // False-negative-safe metadata promo gate (uses channel.name ONLY in-memory; NEVER logs channel.name!).
            val channelName = rankingMap?.let { rm ->
                val ranking = Ranking()
                if (rm.getRanking(safeSbn.key, ranking)) ranking.channel?.name?.toString() else null
            }
            val promoGate = evaluatePromoMetadataGate(
                category = notification.category,
                channelId = notification.channelId,
                channelName = channelName,
                text = text
            )
            if (promoGate != null) {
                val catTag = notification.category?.take(24) ?: "none"
                DebugLogger.logParserDecision(
                    "NOTIF:${appHint.name}",
                    false,
                    "skip_promo_metadata cat=$catTag ch=$safeChannel promoGate=$promoGate"
                )
                if (!needsDynamicCheck) {
                    ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                    ListenerHealthTracker.recordNotifOutcome(applicationContext, "skip_promo_$promoGate", isMappedApp = true)
                }
                return
            }

            val hasChatSender = !latestMessage.senderName.isNullOrBlank()
            val isWhatsAppAuthentic = if (appHint == PaymentApp.WHATSAPP) {
                isAuthenticWhatsAppPayment(resolvedSenderTitle, latestLine, selfName, isGroup, hasChatSender) ||
                    (resolvedSenderTitle != title && title.isNotBlank() &&
                        isAuthenticWhatsAppPayment(title, latestLine, selfName, isGroup, hasChatSender))
            } else {
                true
            }
            if (appHint == PaymentApp.WHATSAPP && !isWhatsAppAuthentic) {
                DebugLogger.logParserDecision(
                    "NOTIF:WHATSAPP",
                    false,
                    "skip_whatsapp_filter ch=$safeChannel flags=$flags cat=${notification.category} isGroup=$isGroup textLen=${latestLine.length}"
                )
                ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                ListenerHealthTracker.recordNotifOutcome(applicationContext, "skip_whatsapp_filter", isMappedApp = true)
                // Capture only money-looking WhatsApp notifications in case WhatsApp changes format
                if (looksMoneyRelated(latestLine)) {
                    captureUnannounced(latestLine, packageName, appHint, "skip_whatsapp_filter")
                }
                return
            }

            if (!needsDynamicCheck) {
                ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                DebugLogger.logParserDecision(
                    "NOTIF:${appHint.name}",
                    true,
                    "passed_prefilter ch=$safeChannel flags=$flags cat=${notification.category}"
                )
                DebugLogger.logNotificationDetected(text.length, appHint.name)
            }

            coroutineScope.launch {
                try {
                    if (needsDynamicCheck) {
                        if (!AppCatalogRegistry.isEligiblePaymentPackage(applicationContext, packageName)) {
                            return@launch
                        }
                        ListenerHealthTracker.recordNotifPosted(applicationContext, isMappedApp = true)
                        DebugLogger.logNotificationDetected(text.length, "DYNAMIC_UPI_OR_BANK")
                    }
                    val tExtractStart = SystemClock.elapsedRealtime()
                    val outcome = extractionEngine.extractPaymentWithReason(
                        rawText = text,
                        source = PaymentSource.NOTIFICATION,
                        packageApp = appHint,
                        sourceIdentifier = packageName
                    )
                    val extractMs = (SystemClock.elapsedRealtime() - tExtractStart).coerceAtLeast(0L)
                    val event = outcome.event
                    if (event != null) {
                        val adjusted = event.copy(
                            appName = appHint,
                            sourceIdentifier = packageName,
                            sourcePackage = packageName,
                            notificationKey = safeSbn.key.orEmpty(),
                            notificationWhen = notification.`when`
                        )
                        DebugLogger.logExtractionResult(
                            adjusted.amount,
                            adjusted.appName.name,
                            adjusted.success,
                            adjusted.confidenceScore
                        )
                        val lang = preferenceManager.getLanguage().code
                        val tDedupStart = SystemClock.elapsedRealtime()
                        val decision = eventManager.processPaymentEventWithDecision(adjusted, lang)
                        val dedupMs = (SystemClock.elapsedRealtime() - tDedupStart).coerceAtLeast(0L)
                        val processed = decision.event
                        if (processed != null) {
                            // Cache authentic app icon on-device asynchronously (zero impact on speech latency)
                            AppIconCacheManager.captureFromNotificationAsync(applicationContext, packageName, notification)
                            if (decision.shouldSpeak) {
                                ListenerHealthTracker.recordNotifOutcome(applicationContext, "accepted", isMappedApp = true)
                                // Speak directly & instantaneously (0ms DB wait) inside OS-bound NLS process
                                announcerController.announcePayment(
                                    event = processed,
                                    upgradedExistingSms = decision.upgradedExistingSms,
                                    extractMs = extractMs,
                                    dedupMs = dedupMs,
                                    pipelineStartElapsedMs = tPipelineStart
                                )
                                // Fire-and-forget zero-PII relay (skip if already relayed by SMS before upgrade)
                                if (!decision.upgradedExistingSms) {
                                    com.pp.payspeak.core.shop.ShopEventBridge.relayOwnerPaymentAsync(applicationContext, processed)
                                }
                            } else {
                                ListenerHealthTracker.recordNotifOutcome(applicationContext, "dup_${decision.reason}", isMappedApp = true)
                                DebugLogger.logDuplicateDetected(adjusted.amount, decision.reason)
                            }
                            val collectedMissing = autoTelemetry.maybeCollectUnrecognizedBankOrApp(processed)
                            if (!collectedMissing) {
                                autoTelemetry.maybeCollectLowConfidenceOnnx(
                                    rawText = text,
                                    source = PaymentSource.NOTIFICATION,
                                    sourceIdentifier = packageName,
                                    appHint = appHint,
                                    outcome = outcome
                                )
                            }
                        } else {
                            ListenerHealthTracker.recordNotifOutcome(applicationContext, "dup_${decision.reason}", isMappedApp = true)
                            DebugLogger.logDuplicateDetected(adjusted.amount, decision.reason)
                        }
                    } else {
                        ListenerHealthTracker.recordNotifOutcome(applicationContext, "parser_${outcome.reason}", isMappedApp = true)
                        captureUnannounced(text, packageName, appHint, outcome.reason)
                        val collectedFailure = autoTelemetry.maybeCollectFailedExtraction(
                            rawText = text,
                            source = PaymentSource.NOTIFICATION,
                            sourceIdentifier = packageName,
                            appHint = appHint,
                            reason = outcome.reason
                        )
                        if (!collectedFailure) {
                            autoTelemetry.maybeCollectLowConfidenceOnnx(
                                rawText = text,
                                source = PaymentSource.NOTIFICATION,
                                sourceIdentifier = packageName,
                                appHint = appHint,
                                outcome = outcome
                            )
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    if (t is Error && t !is LinkageError) throw t
                    ListenerHealthTracker.recordNotifOutcome(applicationContext, "err_${t.javaClass.simpleName}")
                    DebugLogger.logError(TAG, "Error processing notification", t)
                }
            }
        } catch (t: Throwable) {
            if (t is Error && t !is LinkageError) throw t
            ListenerHealthTracker.recordNotifOutcome(applicationContext, "err_${t.javaClass.simpleName}")
            DebugLogger.logError(TAG, "Error in onNotificationPosted", t)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {}

    private fun looksMoneyRelated(text: String): Boolean {
        val lower = text.lowercase(java.util.Locale.ROOT)
        return "₹" in text || "rs" in lower || "inr" in lower || "paid" in lower ||
            "received" in lower || "credited" in lower || "sent" in lower || "payment" in lower
    }

    private fun captureUnannounced(
        rawText: String,
        packageName: String,
        appHint: PaymentApp,
        reason: String
    ) {
        coroutineScope.launch(Dispatchers.IO) {
            runCatching {
                val dao = PaySpeakDatabase.getInstance(applicationContext).capturedMessageDao()
                dao.insertCaptured(
                    CapturedMessage(
                        rawText = rawText.take(600),
                        source = PaymentSource.NOTIFICATION.name,
                        sourceIdentifier = packageName,
                        appName = appHint.name,
                        rejectionReason = reason
                    )
                )
                dao.pruneToMaxRows(50)
            }
        }
    }

    internal data class LatestMessage(
        val text: String,
        val senderName: String? = null
    )

    internal fun extractLatestMessage(notification: Notification): LatestMessage {
        val extras = notification.extras ?: return LatestMessage("")
        val messagingLatest = extractLatestMessagingStyleMessage(extras)
        if (messagingLatest != null) return messagingLatest
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        if (!bigText.isNullOrBlank()) return LatestMessage(bigText)
        val mainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        if (!mainText.isNullOrBlank()) return LatestMessage(mainText)
        return LatestMessage("")
    }

    internal fun extractNotificationText(notification: Notification): String {
        val extras = notification.extras ?: return ""
        val parts = LinkedHashSet<String>()

        fun addIfNonBlank(cs: CharSequence?) {
            val s = cs?.toString()?.trim()
            if (!s.isNullOrBlank()) parts.add(s)
        }

        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_TITLE))
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
        val mainText = extras.getCharSequence(Notification.EXTRA_TEXT)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        val hasInboxLines = textLines != null && textLines.isNotEmpty()
        val mainIsSummaryCount = hasInboxLines && mainText != null &&
            STACKED_SUMMARY_LINE_RE.matches(mainText.toString().trim())

        addIfNonBlank(bigText ?: mainText.takeUnless { mainIsSummaryCount })
        if (bigText != null && mainText != null && !mainIsSummaryCount && !bigText.toString().contains(mainText.toString())) {
            addIfNonBlank(mainText)
        }
        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

        // InboxStyle lines (stacked notifications from GPay / PhonePe / Paytm)
        if (hasInboxLines) {
            // Take latest line first to catch newest payment in stacked inbox notifications
            addIfNonBlank(textLines!!.last())
        }

        // MessagingStyle messages (WhatsApp Pay notifications on Android 12-16)
        extractLatestMessagingStyleMessage(extras)?.text?.let { addIfNonBlank(it) }

        return parts.joinToString("\n")
    }

    @Suppress("DEPRECATION")
    private fun extractSelfDisplayName(extras: Bundle?): String {
        if (extras == null) return "You"
        val personName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person::class.java)?.name?.toString()?.trim()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            extras.getParcelable<Person>(Notification.EXTRA_MESSAGING_PERSON)?.name?.toString()?.trim()
        } else {
            null
        }
        if (!personName.isNullOrBlank()) return personName
        val legacy = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString()?.trim()
        return legacy?.takeIf { it.isNotEmpty() } ?: "You"
    }

    @Suppress("DEPRECATION")
    private fun extractLatestMessagingStyleMessage(extras: Bundle): LatestMessage? {
        val rawArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        } else {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        } ?: return null

        // Only inspect the most recent message in the MessagingStyle bundle so old chat lines don't re-trigger
        val latest = rawArray.lastOrNull() as? Bundle ?: return null
        val text = latest.getCharSequence("text")?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val personName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            latest.getParcelable("sender_person", Person::class.java)?.name?.toString()?.trim()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            latest.getParcelable<Person>("sender_person")?.name?.toString()?.trim()
        } else {
            null
        }
        val legacySender = latest.getCharSequence("sender")?.toString()?.trim()
        val sender = personName?.takeIf { it.isNotBlank() } ?: legacySender?.takeIf { it.isNotBlank() }
        return LatestMessage(text = text, senderName = sender)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) {
            activeInstance = null
            _isConnectedFlow.value = false
            ListenerHealthTracker.recordNlsDisconnected(applicationContext)
        }
        DebugLogger.logServiceStop(TAG)
        serviceJob.cancel()
    }

    companion object {
        @Volatile private var activeInstance: NotificationListenerServiceImpl? = null
        private val _isConnectedFlow = MutableStateFlow(false)
        val isConnectedFlow: StateFlow<Boolean> = _isConnectedFlow.asStateFlow()

        /**
         * Safely probes whether the Binder connection is still alive and authorized.
         * Never inspects or logs notification content/counts.
         * Returns `false` ONLY when disconnected or when `activeNotifications` throws
         * (`SecurityException`, `DeadObjectException`, `RemoteException`) — a momentary
         * `null` return on HyperOS/MIUI does NOT prove the listener is dead.
         */
        fun probeBindingAlive(): Boolean {
            val inst = activeInstance ?: return false
            return try {
                inst.activeNotifications
                true
            } catch (_: android.os.TransactionTooLargeException) {
                // Binder responded (just oversized notification shade) — connection is alive.
                true
            } catch (_: SecurityException) {
                false
            } catch (_: android.os.RemoteException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        }

        fun markDisconnectedIfUnhealthy() {
            _isConnectedFlow.value = false
        }

        private val INVISIBLE_FORMAT_RE = Regex("""[\u200B-\u200F\u202A-\u202E\uFEFF]""")
        private val AMOUNT_TOKEN_PATTERN = """(?:₹|Rs\.?|INR\.?)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?"""
        private val UNREAD_COUNT_SUFFIX_RE = Regex("""\s*\(\d+\s+messages?\)\s*$""", RegexOption.IGNORE_CASE)
        private val STACKED_SUMMARY_LINE_RE = Regex("""^\d+\s+(?:new\s+)?(?:messages?|payments?|transactions?|notifications?)$""", RegexOption.IGNORE_CASE)

        // Strict promo-only channel tokens (NEVER matches generic fcm_fallback / default / general / alerts / misc channels)
        private val STRICT_PROMO_CHANNEL_RE = Regex(
            """(?:^|[._\-\s/])(?:promo|promos|promotional|marketing|campaign|campaigns|deals|offers|upsell|referral|referrals|ads|advertisements?|engagement)(?:$|[._\-\s/])""",
            RegexOption.IGNORE_CASE
        )

        // Completed-payment rescue proof for metadata promo gate (prevents false negatives if an app mislabels its channel)
        private val STRICT_COMPLETED_TXN_PROOF_RE = Regex(
            """(?:\breceived\s+(?:₹|rs\.?|inr\.?)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?|(?:₹|\brs\.?|\binr\.?)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s+received\s+from\b|\bcredited\s+to\s+(?:your\s+)?(?:[a-z\s]{0,20})?(?:a/c|acct|account|bank)\b|\bdebited\s+from\s+(?:your\s+)?(?:[a-z\s]{0,20})?(?:a/c|acct|account|bank)\b|\bpaid\s+you\s+(?:₹|rs\.?|inr\.?)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?|\bsent\s+(?:₹|rs\.?|inr\.?)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?[^\n]{0,20}\s+to\s+(?:you|your\s+bank)\b)""",
            RegexOption.IGNORE_CASE
        )

        private val PROMO_CUE_RE = Regex(
            """\b(?:off|discount|cashback|loan|voucher|coupon|win|won|scratch|hurry|save|flat|upto|up\s+to|grab|nfo|sip|supercoins|cred\s+coins|neucoins|apply\s+now|refer|invite|borrow|offer|deal|deals|reward\s+points?|pre-?approved|smartemi)\b""",
            RegexOption.IGNORE_CASE
        )

        private val cachedOsRedactedMessage: String? by lazy {
            runCatching {
                val res = Resources.getSystem()
                val resId = res.getIdentifier("redacted_notification_message", "string", "android")
                if (resId != 0) res.getString(resId)?.trim()?.takeIf { it.isNotEmpty() } else null
            }.getOrNull()
        }

        /**
         * Detects Android 15+ OS OTP / sensitive notification redaction across both the device's
         * localized `android:string/redacted_notification_message` and the English fallback.
         */
        internal fun isOsRedactedNotificationText(
            fullText: String,
            latestLine: String = "",
            osRedactedString: String? = cachedOsRedactedMessage
        ): Boolean {
            val candidates = listOf(fullText.trim(), latestLine.trim()).filter { it.isNotEmpty() }
            if (candidates.isEmpty()) return false
            val localized = osRedactedString?.trim()?.lowercase(Locale.ROOT)
            for (cand in candidates) {
                val low = cand.lowercase(Locale.ROOT)
                if (low == "sensitive notification content hidden" ||
                    low.endsWith("\nsensitive notification content hidden")
                ) {
                    return true
                }
                if (!localized.isNullOrEmpty() && (low == localized || low.endsWith("\n$localized"))) {
                    return true
                }
            }
            return false
        }

        /**
         * False-negative-safe metadata promo gate:
         * Flags `CATEGORY_PROMO`, `CATEGORY_RECOMMENDATION`, or strict promo-only channel tokens
         * UNLESS the notification body explicitly proves a completed payment with zero promo cues.
         * Returns an opaque tag (`category_promo`, `category_rec`, `promo_channel`) or `null` to allow.
         * NOTE: `channelName` is inspected ONLY in-memory and MUST NEVER be logged (ConversationChannel PII).
         */
        internal fun evaluatePromoMetadataGate(
            category: String?,
            channelId: String?,
            channelName: String?,
            text: String
        ): String? {
            val gateTag = when {
                category.equals(Notification.CATEGORY_PROMO, ignoreCase = true) -> "category_promo"
                category.equals(Notification.CATEGORY_RECOMMENDATION, ignoreCase = true) -> "category_rec"
                (!channelId.isNullOrBlank() && STRICT_PROMO_CHANNEL_RE.containsMatchIn(channelId)) ||
                    (!channelName.isNullOrBlank() && STRICT_PROMO_CHANNEL_RE.containsMatchIn(channelName)) -> "promo_channel"
                else -> null
            } ?: return null

            val hasCompletedProof = STRICT_COMPLETED_TXN_PROOF_RE.containsMatchIn(text)
            val hasPromoCue = PROMO_CUE_RE.containsMatchIn(text)
            return if (hasCompletedProof && !hasPromoCue) null else gateTag
        }

        /**
         * Strict anti-spoof validator for WhatsApp Pay & WhatsApp Business notifications (Android 12–16):
         *
         * Handles:
         * - Individual chat payment alerts (`"<SavedContactTitle> sent ₹1.00 to You"` / `"You sent ₹1.00 to <Title>"`),
         *   including unsaved phone contacts (`\u200e+91 98765 43210\u200e`), case variations (`to you`),
         *   and optional trailing period.
         * - WhatsApp system payment notifications (`title == "WhatsApp" / "WhatsApp Business" / "WhatsApp Payments" / "Payment received"`).
         *
         * Rejects arbitrary spoofed chat messages, title-mismatch spoofs, and group chats.
         */
        /** Redacts JID / phone-embedded notification channel IDs (e.g. WhatsApp `[phone]@s.whatsapp.net`) for privacy-safe logs. */
        internal fun safeChannelTag(rawChannelId: String?): String {
            if (rawChannelId.isNullOrBlank()) return "none"
            val hasJidOrDigits = '@' in rawChannelId || rawChannelId.count(Char::isDigit) >= 6
            return if (hasJidOrDigits) {
                "redacted_${rawChannelId.length}"
            } else {
                rawChannelId.take(24)
            }
        }

        internal fun isAuthenticWhatsAppPayment(
            title: String,
            latestMessage: String,
            selfDisplayName: String = "You",
            isGroupConversation: Boolean = false,
            hasChatSenderName: Boolean = false
        ): Boolean {
            if (isGroupConversation) return false
            val msg = INVISIBLE_FORMAT_RE.replace(latestMessage, "").trim()
            if (msg.isEmpty()) return false
            val rawCleanTitle = UNREAD_COUNT_SUFFIX_RE.replace(
                INVISIBLE_FORMAT_RE.replace(title, "").trim(),
                ""
            ).trim()
            val isUnsavedPushName = rawCleanTitle.startsWith("~")
            val cleanTitle = rawCleanTitle.removePrefix("~").trim()
            val cleanSelf = INVISIBLE_FORMAT_RE.replace(selfDisplayName, "").trim().ifEmpty { "You" }
            val selfAlternation = if (cleanSelf.equals("You", ignoreCase = true)) {
                Regex.escape("You")
            } else {
                "(?:${Regex.escape(cleanSelf)}|You)"
            }

            // 1. WhatsApp system notification (STRICT: NEVER match unsaved `~` push names or MessagingStyle chat senders!)
            if (!isUnsavedPushName && !hasChatSenderName && (
                rawCleanTitle.equals("WhatsApp", ignoreCase = true) ||
                    rawCleanTitle.equals("WhatsApp Business", ignoreCase = true) ||
                    rawCleanTitle.equals("WhatsApp Payments", ignoreCase = true) ||
                    rawCleanTitle.equals("WhatsApp Business Payments", ignoreCase = true) ||
                    rawCleanTitle.equals("Payment received", ignoreCase = true) ||
                    rawCleanTitle.equals("Payment sent", ignoreCase = true)
                )
            ) {
                val firstLine = msg.substringBefore('\n').trim()
                val sysPattern = Regex(
                    """^(?:Payment\s+received|Received|You\s+received|Payment\s+sent|You\s+sent|You\s+paid|Sent|Payment\s+of)\s*:?\s*$AMOUNT_TOKEN_PATTERN(?:\s+(?:from\s+.+|to\s+.+|was\s+successful|is\s+complete))?\.?$""",
                    RegexOption.IGNORE_CASE
                )
                if (sysPattern.matches(firstLine)) return true
            }

            // Individual chat payment alerts are always single-line system strings
            if ('\n' in msg) return false

            // 2. Live Android WhatsApp Pay format: "<Title> sent ₹1.00 to You" (Credit) or "You sent/paid ₹1.00 to <Title>" (Debit)
            if (cleanTitle.isNotEmpty()) {
                val titleOptTilde = "~?\\s*${Regex.escape(cleanTitle)}"
                val exactCreditPattern = Regex(
                    """^$titleOptTilde\s+(?:sent|paid)\s+$AMOUNT_TOKEN_PATTERN\s+to\s+$selfAlternation\.?$""",
                    RegexOption.IGNORE_CASE
                )
                if (exactCreditPattern.matches(msg)) return true
                val exactDebitPattern = Regex(
                    """^$selfAlternation\s+(?:sent|paid)\s+$AMOUNT_TOKEN_PATTERN(?:\s+to\s+$titleOptTilde)?\.?$""",
                    RegexOption.IGNORE_CASE
                )
                if (exactDebitPattern.matches(msg)) return true
            }

            return false
        }
    }
}
