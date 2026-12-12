package com.pp.payspeak.services

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.parser.PackageAppMapper
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val TAG = "NotificationListener"

class NotificationListenerServiceImpl : NotificationListenerService() {
    private lateinit var extractionEngine: PaymentExtractionEngine
    private lateinit var eventManager: PaymentEventManager
    private lateinit var preferenceManager: PreferenceManager
    private lateinit var announcerController: PaymentAnnouncerController
    private val serviceJob = SupervisorJob()
    private val coroutineScope = CoroutineScope(Dispatchers.Default + serviceJob)

    override fun onCreate() {
        super.onCreate()
        DebugLogger.logServiceStart(TAG)
        extractionEngine = PaymentExtractionEngine(applicationContext)
        eventManager = PaymentEventManager(PaySpeakDatabase.getInstance(this))
        preferenceManager = PreferenceManager(this)
        announcerController = PaymentAnnouncerController.getInstance(this)
        announcerController.warmUp()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        DebugLogger.logServiceStart("NotificationListener:CONNECTED")
        announcerController.warmUp()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        DebugLogger.logServiceStop("NotificationListener:DISCONNECTED")
        runCatching {
            requestRebind(ComponentName(this, NotificationListenerServiceImpl::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val packageName = sbn.packageName ?: return
            val appHint = PackageAppMapper.mapPackage(packageName)
            if (appHint == PaymentApp.UNKNOWN) return

            val notification = sbn.notification ?: return
            // Skip group summary wrappers ("2 new messages") and ongoing service banners
            val flags = notification.flags
            val channelId = notification.channelId ?: "none"
            val extrasKeys = notification.extras?.keySet()?.sorted()?.joinToString(",") ?: ""
            if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_group_summary ch=$channelId flags=$flags")
                return
            }
            if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_ongoing ch=$channelId flags=$flags")
                return
            }

            val latestMessage = extractLatestMessage(notification)
            val latestLine = latestMessage.text
            val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val resolvedSenderTitle = latestMessage.senderName?.takeIf { it.isNotBlank() } ?: title
            val selfName = extractSelfDisplayName(notification.extras)
            val isGroup = notification.extras?.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ?: false

            val text = if (appHint == PaymentApp.WHATSAPP) latestLine else extractNotificationText(notification)
            if (text.isEmpty()) {
                DebugLogger.logParserDecision("NOTIF:${appHint.name}", false, "skip_empty ch=$channelId keys=$extrasKeys")
                return
            }

            val isWhatsAppAuthentic = if (appHint == PaymentApp.WHATSAPP) {
                isAuthenticWhatsAppPayment(resolvedSenderTitle, latestLine, selfName, isGroup) ||
                    (resolvedSenderTitle != title && title.isNotBlank() &&
                        isAuthenticWhatsAppPayment(title, latestLine, selfName, isGroup))
            } else {
                true
            }
            if (appHint == PaymentApp.WHATSAPP && !isWhatsAppAuthentic) {
                DebugLogger.logParserDecision(
                    "NOTIF:WHATSAPP",
                    false,
                    "skip_whatsapp_filter ch=$channelId flags=$flags cat=${notification.category} isGroup=$isGroup textLen=${latestLine.length}"
                )
                // Capture only money-looking WhatsApp notifications in case WhatsApp changes format
                if (looksMoneyRelated(latestLine)) {
                    captureUnannounced(latestLine, packageName, appHint, "skip_whatsapp_filter")
                }
                return
            }

            DebugLogger.logParserDecision(
                "NOTIF:${appHint.name}",
                true,
                "passed_prefilter ch=$channelId flags=$flags cat=${notification.category}"
            )
            DebugLogger.logNotificationDetected(text.length, appHint.name)

            coroutineScope.launch {
                try {
                    val outcome = extractionEngine.extractPaymentWithReason(
                        rawText = text,
                        source = PaymentSource.NOTIFICATION,
                        packageApp = appHint,
                        sourceIdentifier = packageName
                    )
                    val event = outcome.event
                    if (event != null) {
                        val adjusted = event.copy(
                            appName = appHint,
                            sourceIdentifier = packageName,
                            sourcePackage = packageName
                        )
                        DebugLogger.logExtractionResult(
                            adjusted.amount,
                            adjusted.appName.name,
                            adjusted.success,
                            adjusted.confidenceScore
                        )
                        val lang = preferenceManager.getLanguage().code
                        val processed = eventManager.procesPaymentEvent(adjusted, lang)
                        if (processed != null) {
                            // Speak directly & instantaneously (0ms delay) inside OS-bound NLS process
                            announcerController.announcePayment(processed)
                        } else {
                            DebugLogger.logDuplicateDetected(adjusted.amount, "notification")
                        }
                    } else {
                        captureUnannounced(text, packageName, appHint, outcome.reason)
                    }
                } catch (e: Exception) {
                    DebugLogger.logError(TAG, "Error processing notification", e)
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error in onNotificationPosted", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {}

    private fun looksMoneyRelated(text: String): Boolean {
        val lower = text.lowercase()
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
        addIfNonBlank(bigText ?: mainText)
        if (bigText != null && mainText != null && !bigText.toString().contains(mainText.toString())) {
            addIfNonBlank(mainText)
        }
        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

        // InboxStyle lines (stacked notifications from GPay / PhonePe / Paytm)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (textLines != null && textLines.isNotEmpty()) {
            // Take latest line first to catch newest payment in stacked inbox notifications
            addIfNonBlank(textLines.last())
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
        DebugLogger.logServiceStop(TAG)
        serviceJob.cancel()
    }

    companion object {
        private val AMOUNT_TOKEN_PATTERN = """(?:₹|Rs\.?|INR)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?"""
        private val UNREAD_COUNT_SUFFIX_RE = Regex("""\s*\(\d+\s+messages?\)\s*$""", RegexOption.IGNORE_CASE)

        /**
         * Strict anti-spoof validator for WhatsApp Pay notifications verified on Android 16:
         *
         * WhatsApp delivers real incoming UPI payments on `individual_chat_defaults_4` (`MessagingStyle`)
         * with the exact anchored system-generated line:
         *   `"<SavedContactTitle> sent ₹1.00 to You"`
         * (matching `android.title` / `sender_person` at the start and `android.selfDisplayName` == `"You"` at the end).
         *
         * Rejects arbitrary spoofed chat messages such as:
         * - `"Received ₹500 from Rahul Sharma\nCredited to your bank account..."`
         * - `"Payment: Received ₹500 from Rahul Sharma"`
         * - Group chat messages (`isGroup == true`)
         * - Multi-line text or trailing chat commentary
         */
        internal fun isAuthenticWhatsAppPayment(
            title: String,
            latestMessage: String,
            selfDisplayName: String = "You",
            isGroupConversation: Boolean = false
        ): Boolean {
            if (isGroupConversation) return false
            val msg = latestMessage.trim()
            if (msg.isEmpty() || '\n' in msg) return false
            val cleanTitle = UNREAD_COUNT_SUFFIX_RE.replace(title.trim(), "").trim()
            val cleanSelf = selfDisplayName.trim().ifEmpty { "You" }
            val selfAlternation = if (cleanSelf == "You") {
                Regex.escape("You")
            } else {
                "(?:${Regex.escape(cleanSelf)}|You)"
            }

            // 1. Live Android WhatsApp Pay format: "<Title> sent ₹1.00 to You" (Credit) or "You sent ₹1.00 to <Title>" (Debit)
            if (cleanTitle.isNotEmpty()) {
                val exactCreditPattern = Regex(
                    """^${Regex.escape(cleanTitle)}\s+sent\s+$AMOUNT_TOKEN_PATTERN\s+to\s+$selfAlternation$"""
                )
                if (exactCreditPattern.matches(msg)) return true
                val exactDebitPattern = Regex(
                    """^$selfAlternation\s+sent\s+$AMOUNT_TOKEN_PATTERN\s+to\s+${Regex.escape(cleanTitle)}$"""
                )
                if (exactDebitPattern.matches(msg)) return true
            }

            // 2. WhatsApp system notification (not from a chat contact): title == "WhatsApp" / "WhatsApp Payments"
            if (cleanTitle.equals("WhatsApp", ignoreCase = true) ||
                cleanTitle.equals("WhatsApp Payments", ignoreCase = true) ||
                cleanTitle.equals("Payment received", ignoreCase = true)
            ) {
                val sysPattern = Regex(
                    """^(?:Payment\s+received|Received)\s*:?\s*$AMOUNT_TOKEN_PATTERN(?:\s+from\s+.+)?$""",
                    RegexOption.IGNORE_CASE
                )
                if (sysPattern.matches(msg)) return true
            }

            return false
        }
    }
}
