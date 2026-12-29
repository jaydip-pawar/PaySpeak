package com.pp.payspeak.services

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.pass.PassSnapshot
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.core.speech.SpeechEngine
import com.pp.payspeak.core.speech.VoiceSoundStyle
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "PaymentAnnouncerCtrl"
private const val SMS_GRACE_WINDOW_MS = PaymentEventManager.SMS_GRACE_WINDOW_MS
private const val RECENT_ANNOUNCEMENT_TTL_MS = 10 * 60_000L

/**
 * Process-wide instant announcement controller.
 *
 * Replaces the always-on `mediaPlayback` ForegroundService (which crashes on Android 14–16
 * background starts and violates Google Play FGS policy). Because `NotificationListenerService`
 * is OS-bound and `SMSBroadcastReceiver` holds a `goAsync()` window (with Expedited WorkManager
 * fallback), announcements fire directly with 0ms latency for notifications and a brief 900ms
 * upgrade grace window for SMS.
 */
class PaymentAnnouncerController private constructor(appContext: Context) {

    companion object {
        @Volatile private var INSTANCE: PaymentAnnouncerController? = null

        /** Ignore transient crash-recovery volume restore keys so every payment avoids 5-6 redundant engine syncs. */
        internal fun shouldSyncForPreferenceKey(key: String?): Boolean =
            key == null || !key.startsWith("vol_restore_")

        fun getInstance(context: Context): PaymentAnnouncerController {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PaymentAnnouncerController(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }

    private val appContext = appContext.applicationContext
    private val preferenceManager = PreferenceManager(appContext)
    private val passManager = PassTimeManager.getInstance(appContext)
    private val rawPrefs: SharedPreferences =
        appContext.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)
    private val speechEngine = SpeechEngine(appContext)
    private val languageManager = LanguageManager()
    private val langLock = Any()
    private val controllerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val pendingSmsByKey = HashMap<Pair<Long, TransactionType>, Job>()
    private val awaitingSmsGraceByKey = HashMap<Pair<Long, TransactionType>, MutableList<CompletableDeferred<Boolean>>>()
    private val pendingLock = Any()

    private val inFlightCompletions = HashMap<String, CompletableDeferred<Boolean>>()
    private val completedEventIds = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 96
    }
    // Strictly keyed by verified UTR (never blocks distinct same-user repeat payments lacking UTRs!)
    private val recentAnnouncements = object : LinkedHashMap<String, Long>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            val expiry = System.currentTimeMillis() - RECENT_ANNOUNCEMENT_TTL_MS
            return (eldest?.value ?: 0L) < expiry || size > 64
        }
    }

    private val prefsDirty = java.util.concurrent.atomic.AtomicBoolean(true)
    private val syncLock = Any()
    @Volatile private var fallbackToEnglishPending: Boolean = false

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!shouldSyncForPreferenceKey(key)) return@OnSharedPreferenceChangeListener
        prefsDirty.set(true)
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines(force = true)
            if (key == "language" || key?.startsWith("voice_pack_") == true) {
                // Always read authoritative saved language (never stale languageManager) before preloading.
                val targetLang = preferenceManager.getLanguage().code
                val targetPack = resolveAllowedPackId(targetLang)
                if (FeatureFlags.usesSarvamVoicePack(targetLang) ||
                    speechEngine.hasVoicePackFor(targetLang, targetPack)
                ) {
                    speechEngine.preloadVoice(targetLang, targetPack)
                }
            }
        }
    }

    init {
        controllerScope.launch(Dispatchers.IO) { syncPreferencesToEngines(force = true) }
        rawPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    fun warmUp() {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines(force = true)
            speechEngine.preWarmChime(preferenceManager.getChimeSound())
            val activeLang = synchronized(langLock) { languageManager.getCurrentLanguage().code }
            val activePack = resolveAllowedPackId(activeLang)
            speechEngine.preloadVoice(activeLang, activePack)
        }
    }

    /** True only when PaySpeak's NotificationListenerService is enabled in Android Notification Access. */
    fun isNotificationListenerEnabled(): Boolean {
        return runCatching {
            val enabled = Settings.Secure.getString(
                appContext.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            enabled.contains(appContext.packageName) &&
                enabled.contains("NotificationListenerServiceImpl")
        }.getOrDefault(false)
    }

    fun trimMemory() {
        speechEngine.trimMemory()
    }

    fun clearPendingVolumeRestore() {
        speechEngine.clearPendingVolumeRestore()
    }

    /** Quietly pre-synthesizes a preview phrase so tapping Play speaks in <60ms. */
    fun preWarmSamplePhrase(text: String, languageCode: String) {
        if (text.isBlank()) return
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines(force = false)
            val requestedPack = resolveAllowedPackId(languageCode)
            if (!speechEngine.hasVoicePackFor(languageCode, requestedPack)) return@launch
            speechEngine.preWarmPhrase(
                text = text,
                languageCode = languageCode,
                speakerKey = resolveAllowedSpeaker(languageCode, requestedPack),
                packId = requestedPack,
                soundStyle = resolveAllowedSoundStyle()
            )
        }
    }

    /** Quietly pre-synthesizes the Pro activation voice confirmation when ProPlanActivity opens. */
    fun preWarmProActivated() {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines(force = false)
            val lang = synchronized(langLock) { languageManager.getCurrentLanguage() }
            val phrase = buildProActivatedPhrase(lang)
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.preWarmPhrase(
                text = phrase,
                languageCode = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle()
            )
        }
    }

    fun preloadVoice(languageCode: String, packId: String? = null) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines(force = false)
            val resolvedPack = packId ?: resolveAllowedPackId(languageCode)
            speechEngine.preloadVoice(languageCode, resolvedPack)
        }
    }

    fun prebakeVoiceBankBlocking(languageCode: String, essentialOnly: Boolean = true): Pair<Int, Int> {
        syncPreferencesToEngines(force = false)
        val resolvedPack = resolveAllowedPackId(languageCode)
        return speechEngine.prebakeVoiceBankBlocking(
            languageCode = languageCode,
            preferredPackId = resolvedPack,
            speakerKey = resolveAllowedSpeaker(languageCode, resolvedPack),
            soundStyle = resolveAllowedSoundStyle(),
            speed = preferenceManager.getTTSSpeed(),
            essentialOnly = essentialOnly,
            respectLiveYield = false
        )
    }

    fun hasVoicePackFor(languageCode: String, packId: String? = null): Boolean =
        speechEngine.hasVoicePackFor(languageCode, packId ?: resolveAllowedPackId(languageCode))

    fun isInActiveCall(): Boolean = speechEngine.isInActiveCall()

    fun invalidateVoiceCache() {
        prefsDirty.set(true)
        speechEngine.invalidateVoiceCache()
    }

    fun stopPreviews() {
        speechEngine.stopPreviews()
    }

    private fun resolveAllowedPackId(languageCode: String): String? {
        if (FeatureFlags.usesSarvamVoicePack(languageCode)) {
            return ModelCatalog.voicePackForLanguage(languageCode)?.id
        }
        val isPro = FeatureFlags.hasProAccess(preferenceManager)
        val desired = ModelCatalog.resolveVoicePack(
            languageCode = languageCode,
            preferredPackId = preferenceManager.getVoicePackId(languageCode),
            isProUser = isPro
        )
        return if (desired != null && speechEngine.isPackInstalled(desired.id)) {
            desired.id
        } else {
            ModelCatalog.voicePackForLanguage(languageCode)?.id
        }
    }

    private fun resolveAllowedSpeaker(languageCode: String, packId: String?): String? {
        if (FeatureFlags.usesSarvamVoicePack(languageCode)) {
            return ModelCatalog.voicePackForLanguage(languageCode)?.preferredVoiceKey
        }
        val isPro = FeatureFlags.hasProAccess(preferenceManager)
        val pack = packId?.let { ModelCatalog.findById(it) } ?: ModelCatalog.voicePackForLanguage(languageCode)
        val saved = if (pack != null) {
            preferenceManager.getVoiceSpeakerForPack(pack.id, languageCode)
        } else {
            preferenceManager.getVoiceSpeaker(languageCode)
        }
        val matched = pack?.personas?.firstOrNull { it.key.equals(saved, ignoreCase = true) }
        return if (matched != null && (!matched.isPro || isPro)) {
            matched.key
        } else {
            pack?.personas?.firstOrNull { !it.isPro }?.key ?: pack?.preferredVoiceKey
        }
    }

    private fun resolveAllowedSoundStyle(): VoiceSoundStyle {
        val saved = preferenceManager.getVoiceSoundStyle()
        return if (saved.isPro && !FeatureFlags.hasProAccess(preferenceManager)) {
            VoiceSoundStyle.NATURAL
        } else {
            saved
        }
    }

    private fun syncPreferencesToEngines(force: Boolean = false) {
        synchronized(syncLock) {
            var needForce = force
            do {
                val wasDirty = prefsDirty.getAndSet(false)
                if (!needForce && !wasDirty) {
                    if (!fallbackToEnglishPending) return
                    val preferredNow = preferenceManager.getLanguage()
                    val preferredPackNow = resolveAllowedPackId(preferredNow.code)
                    if (!speechEngine.hasVoicePackFor(preferredNow.code, preferredPackNow)) {
                        return
                    }
                }
                needForce = false
                val preferred = preferenceManager.getLanguage()
                val preferredPack = resolveAllowedPackId(preferred.code)
                val effective = if (FeatureFlags.usesSarvamVoicePack(preferred.code) ||
                    speechEngine.hasVoicePackFor(preferred.code, preferredPack)
                ) {
                    preferred
                } else {
                    Language.ENGLISH
                }
                fallbackToEnglishPending = (effective != preferred)
                val effectivePack = resolveAllowedPackId(effective.code)
                synchronized(langLock) {
                    languageManager.setLanguage(effective)
                }
                speechEngine.setSpeechRate(preferenceManager.getTTSSpeed())
                speechEngine.setVolume(preferenceManager.getVoiceVolume() / 100f)
                speechEngine.setChimeSound(preferenceManager.getChimeSound())
                speechEngine.setVoicePackId(effectivePack)
                speechEngine.setVoiceSpeaker(resolveAllowedSpeaker(effective.code, effectivePack))
                speechEngine.setVoiceSoundStyle(resolveAllowedSoundStyle())
                speechEngine.setSpeakInDndEnabled(preferenceManager.isSpeakInDndEnabled())
                speechEngine.setSpeakDuringCallsEnabled(preferenceManager.isSpeakDuringCallsEnabled())
                speechEngine.setVolumeBoostEnabled(preferenceManager.isVolumeBoostEnabled())
                DebugLogger.logVoiceRoute(
                    surface = "SYNC",
                    requestedLang = preferred.code,
                    effectiveLang = effective.code,
                    packId = effectivePack ?: "none",
                    packReady = speechEngine.hasVoicePackFor(effective.code, effectivePack)
                )
            } while (prefsDirty.get())
        }
    }

    /**
     * Debug QA helper: runs payment announcement immediately on an IO coroutine, bypassing repeat-click
     * dedup and interrupting any prior preview, and reports the exact pass/voice state for instant UI feedback.
     */
    fun simulatePaymentTest(event: PaymentEvent, onStatus: (String) -> Unit) {
        controllerScope.launch(Dispatchers.IO) {
            if (!preferenceManager.isMasterAnnouncementsEnabled()) {
                onStatus("Voice is OFF on Home — switch Voice ON to test speech")
                return@launch
            }
            if (!preferenceManager.getAnnouncementMode().shouldAnnounce(event.transactionType)) {
                onStatus("Skipped: Voice mode is set to ${preferenceManager.getAnnouncementMode().name}")
                return@launch
            }
            if (FeatureFlags.hasProAccess(preferenceManager)) {
                val minRupees = preferenceManager.getMinAnnouncementAmountRupees()
                if (minRupees > 0 && event.amount < minRupees * 100L) {
                    onStatus("Skipped: Below Pro minimum amount (₹$minRupees)")
                    return@launch
                }
                if (preferenceManager.isCurrentlyInQuietHours()) {
                    onStatus("Skipped: Quiet Hours currently active")
                    return@launch
                }
            }
            val snap = passManager.getSnapshot()
            val label = when (snap.status) {
                PassStatus.PRO_ACTIVE -> "Speaking ₹250 (Pro Active)"
                PassStatus.ACTIVE, PassStatus.EXPIRING_SOON -> "Speaking ₹250 (Active Pass)"
                PassStatus.GRACE_PERIOD -> "Speaking ₹250 + expiry reminder (Grace ${snap.gracePaymentsUsed + 1}/${snap.maxGracePayments})"
                PassStatus.NEEDS_FIRST_ACTIVATION -> "Not activated yet: playing teaser (no amount)"
                PassStatus.EXPIRED_PAUSED -> "Pass expired: playing teaser (no amount)"
            }
            onStatus(label)
            speakNow(event, bypassDedup = true, interruptPrevious = true, isPreview = true)
        }
    }

    /**
     * Dispatches a payment event immediately for Notifications (0ms delay; if upgrading an SMS
     * waiting inside its 900ms grace window, cancels that SMS grace immediately) or after a short
     * 900ms grace window for fire-and-forget SMS calls.
     */
    fun announcePayment(
        event: PaymentEvent,
        upgradedExistingSms: Boolean = false,
        extractMs: Long = 0L,
        dedupMs: Long = 0L,
        pipelineStartElapsedMs: Long = -1L
    ) {
        if (event.amount <= 0L) return
        val amountKey = event.amount to event.transactionType

        if (event.source == PaymentSource.NOTIFICATION) {
            if (upgradedExistingSms) {
                cancelPendingSmsGrace(amountKey)
            }
            val dispatchSpeak = {
                speakNow(
                    event = event,
                    extractMs = extractMs,
                    dedupMs = dedupMs,
                    pipelineStartElapsedMs = pipelineStartElapsedMs
                )
                controllerScope.launch(Dispatchers.IO) {
                    runCatching { com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext) }
                }
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                controllerScope.launch(Dispatchers.IO) { dispatchSpeak() }
            } else {
                dispatchSpeak()
            }
            return
        }
        controllerScope.launch(Dispatchers.IO) {
            runCatching { com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext) }
        }

        // SMS path: short grace window ONLY when Notification Listener is enabled so a richer UPI
        // Notification arriving within 900ms supersedes SMS cleanly. Skip immediately (0ms) in SMS-only mode!
        val effectiveGraceMs = if (isNotificationListenerEnabled()) SMS_GRACE_WINDOW_MS else 0L
        val smsJob = controllerScope.launch(Dispatchers.IO) {
            var graceMs = 0L
            if (effectiveGraceMs > 0L) {
                val tGrace = SystemClock.elapsedRealtime()
                delay(effectiveGraceMs)
                graceMs = (SystemClock.elapsedRealtime() - tGrace).coerceAtLeast(0L)
            }
            val stillPending = synchronized(pendingLock) {
                pendingSmsByKey.remove(amountKey) != null
            }
            if (stillPending) {
                speakNow(
                    event = event,
                    extractMs = extractMs,
                    dedupMs = dedupMs,
                    graceMs = graceMs,
                    pipelineStartElapsedMs = pipelineStartElapsedMs
                )
            }
        }
        synchronized(pendingLock) {
            pendingSmsByKey.put(amountKey, smsJob)?.cancel()
        }
    }

    /**
     * Announces a zero-PII payment alert relayed in real time from the Shop Owner to a linked
     * Worker phone (respects Worker's Master Voice toggle, AnnouncementMode, Pro filters,
     * Free Pass / Watch-Ads lifecycle, language, and voice pack).
     */
    fun announceRelayedShopPayment(event: PaymentEvent) {
        if (!shouldAnnounceEvent(event)) return
        controllerScope.launch(Dispatchers.IO) {
            runCatching { com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext) }
            syncPreferencesToEngines()
            val (lang, baseAnnouncement, displayApp) = synchronized(langLock) {
                val activeLang = languageManager.getCurrentLanguage()
                val appLabel = if (event.source == PaymentSource.NOTIFICATION) {
                    com.pp.payspeak.core.parser.AppCatalogRegistry.resolveSpokenAppName(
                        context = appContext,
                        appEnum = event.appName,
                        sourcePackage = event.sourcePackage,
                        languageManager = languageManager
                    )
                } else {
                    ""
                }
                val formatted = if (event.transactionType == TransactionType.DEBIT) {
                    languageManager.formatDebitAnnouncement(event.amount, appLabel, event.currency)
                } else {
                    languageManager.formatAnnouncement(event.amount, appLabel, event.currency)
                }
                Triple(activeLang, formatted, appLabel)
            }
            val passSnapshot = passManager.getSnapshot()
            val isDebit = event.transactionType == TransactionType.DEBIT
            var shouldRefreshPassNotif = false
            val announcement = when (passSnapshot.status) {
                PassStatus.GRACE_PERIOD -> {
                    passManager.consumeGracePayment()
                    shouldRefreshPassNotif = true
                    "$baseAnnouncement ${localizedGraceTailPrompt(lang)}"
                }
                PassStatus.NEEDS_FIRST_ACTIVATION -> {
                    shouldRefreshPassNotif = true
                    localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = true, isDebit = isDebit)
                }
                PassStatus.EXPIRED_PAUSED -> {
                    shouldRefreshPassNotif = true
                    localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = false, isDebit = isDebit)
                }
                PassStatus.EXPIRING_SOON -> {
                    shouldRefreshPassNotif = true
                    baseAnnouncement
                }
                else -> baseAnnouncement
            }
            val effectivePack = resolveAllowedPackId(lang.code)
            val relayedClips = resolveSarvamPaymentClips(
                lang = lang,
                passStatus = passSnapshot.status,
                amountPaise = event.amount,
                currency = event.currency,
                isDebit = isDebit,
                appEnumName = event.appName.name,
                displayApp = displayApp
            )
            DebugLogger.logSpeechStart(lang.code, announcement.length)
            speechEngine.announcePayment(
                announcement = announcement,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = false,
                isPreview = false,
                voicePackClips = relayedClips
            ) {
                DebugLogger.logSpeechComplete()
            }
            if (shouldRefreshPassNotif) {
                runCatching { PassExpiryNotificationHelper.refresh(appContext) }
            }
        }
    }

    private fun cancelPendingSmsGrace(amountKey: Pair<Long, TransactionType>) {
        val waitingSignals = synchronized(pendingLock) {
            pendingSmsByKey.remove(amountKey)?.cancel()
            awaitingSmsGraceByKey.remove(amountKey)
        }
        waitingSignals?.forEach { it.complete(true) }
    }

    /** True only after speech (or an intentional silent skip) has actually completed for [eventId]. */
    fun hasCompletedAnnouncement(eventId: String): Boolean = synchronized(recentAnnouncements) {
        completedEventIds.containsKey(eventId)
    }

    /**
     * Fast pre-check used by `SMSBroadcastReceiver` to decide whether to speak inline inside
     * `goAsync()` (warm voice session, no active call) or hand off immediately to Expedited WorkManager.
     */
    fun isReadyForFastSmsSpeech(): Boolean {
        if (speechEngine.isInActiveCall()) return false
        val preferred = preferenceManager.getLanguage()
        val preferredPack = resolveAllowedPackId(preferred.code)
        val effective = if (speechEngine.hasVoicePackFor(preferred.code, preferredPack)) {
            preferred
        } else {
            Language.ENGLISH
        }
        val effectivePack = resolveAllowedPackId(effective.code)
        return speechEngine.isVoiceLoaded(effective.code, effectivePack)
    }

    /** Returns false when user settings (master switch, mode, min amount, quiet hours) intentionally silence [event]. */
    fun shouldAnnounceEvent(event: PaymentEvent): Boolean {
        if (event.amount <= 0L) return false
        if (!preferenceManager.isMasterAnnouncementsEnabled()) return false
        if (!preferenceManager.getAnnouncementMode().shouldAnnounce(event.transactionType)) return false
        if (FeatureFlags.hasProAccess(preferenceManager)) {
            val minRupees = preferenceManager.getMinAnnouncementAmountRupees()
            if (minRupees > 0 && event.amount < minRupees * 100L) return false
            if (preferenceManager.isCurrentlyInQuietHours()) return false
        }
        return true
    }

    /**
     * Suspends until the announcement finishes speaking (used by SMSBroadcastReceiver's
     * `goAsync()` and Expedited WorkManager so the OS keeps the process alive during playback).
     */
    suspend fun announceAndAwait(
        event: PaymentEvent,
        eventId: String? = null,
        explicitUtrs: Set<String> = emptySet(),
        skipGrace: Boolean = false,
        dedupRecordId: Long = 0L,
        extractMs: Long = 0L,
        dedupMs: Long = 0L,
        pipelineStartElapsedMs: Long = -1L
    ) {
        if (event.amount <= 0L) return
        com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext)
        if (eventId != null && hasCompletedAnnouncement(eventId)) return

        val amountKey = event.amount to event.transactionType
        var graceMs = 0L
        val shouldWaitSmsGrace = event.source == PaymentSource.SMS && !skipGrace && isNotificationListenerEnabled()
        if (shouldWaitSmsGrace) {
            if (PaymentEventManager.wasSmsSupersededByNotification(dedupRecordId)) {
                markEventCompleted(eventId)
                DebugLogger.logDuplicateDetected(event.amount, "sms_superseded_by_notification_pre_grace")
                return
            }
            // Overlap cold voice pack loading with the 900ms SMS grace window instead of stalling sequentially!
            if (!isReadyForFastSmsSpeech()) {
                warmUp()
            }
            val tGrace = SystemClock.elapsedRealtime()
            val graceSignal = CompletableDeferred<Boolean>()
            synchronized(pendingLock) {
                awaitingSmsGraceByKey.getOrPut(amountKey) { mutableListOf() }.add(graceSignal)
            }
            try {
                withTimeoutOrNull(SMS_GRACE_WINDOW_MS) { graceSignal.await() }
            } finally {
                graceMs = (SystemClock.elapsedRealtime() - tGrace).coerceAtLeast(0L)
                synchronized(pendingLock) {
                    awaitingSmsGraceByKey[amountKey]?.let { list ->
                        list.remove(graceSignal)
                        if (list.isEmpty()) awaitingSmsGraceByKey.remove(amountKey)
                    }
                }
            }
            if (PaymentEventManager.wasSmsSupersededByNotification(dedupRecordId)) {
                markEventCompleted(eventId)
                DebugLogger.logDuplicateDetected(event.amount, "sms_superseded_by_notification")
                return
            }
        }

        val done = CompletableDeferred<Boolean>()
        val started = speakNow(
            event = event,
            eventId = eventId,
            explicitUtrs = explicitUtrs,
            dedupRecordId = dedupRecordId,
            extractMs = extractMs,
            dedupMs = dedupMs,
            graceMs = graceMs,
            pipelineStartElapsedMs = pipelineStartElapsedMs,
            inFlightSignal = done
        ) {
            done.complete(true)
        }
        if (started) {
            done.await()
        }
    }

    /**
     * Worker continuation contract:
     * 1. If `eventId` already completed -> returns immediately (zero double-speech).
     * 2. If `eventId` is currently playing from `goAsync()` -> awaits the existing in-flight playback
     *    so Android 14-16 does not freeze the process mid-utterance (zero cut-off, zero double-speech).
     * 3. Otherwise (cold handoff or fresh process after OS kill) -> announces and awaits completion.
     */
    suspend fun awaitOrAnnounceFromWorker(
        event: PaymentEvent,
        eventId: String?,
        explicitUtrs: Set<String> = emptySet(),
        skipGrace: Boolean = false,
        dedupRecordId: Long = 0L,
        extractMs: Long = 0L,
        dedupMs: Long = 0L,
        pipelineStartElapsedMs: Long = -1L
    ): String {
        if (eventId != null) {
            val existingInFlight: CompletableDeferred<Boolean>? = synchronized(recentAnnouncements) {
                if (completedEventIds.containsKey(eventId)) return "ALREADY_COMPLETED"
                inFlightCompletions[eventId]
            }
            if (existingInFlight != null) {
                existingInFlight.await()
                return "AWAITED_IN_FLIGHT"
            }
        }
        announceAndAwait(
            event = event,
            eventId = eventId,
            explicitUtrs = explicitUtrs,
            skipGrace = skipGrace,
            dedupRecordId = dedupRecordId,
            extractMs = extractMs,
            dedupMs = dedupMs,
            pipelineStartElapsedMs = pipelineStartElapsedMs
        )
        return "SPOKEN_BY_WORKER"
    }

    private fun markEventCompleted(eventId: String?) {
        if (eventId == null) return
        val inFlight = synchronized(recentAnnouncements) {
            completedEventIds[eventId] = System.currentTimeMillis()
            inFlightCompletions.remove(eventId)
        }
        inFlight?.complete(true)
    }

    private fun resolveSarvamPaymentClips(
        lang: Language,
        passStatus: PassStatus,
        amountPaise: Long,
        currency: String,
        isDebit: Boolean,
        appEnumName: String?,
        displayApp: String
    ): List<String>? {
        if (!FeatureFlags.usesSarvamVoicePack(lang.code)) return null
        if (!speechEngine.isSarvamVoicePackReady(lang.code)) {
            ModelSyncWorker.enqueueImmediate(appContext)
            return null
        }

        // Pending-approval shop names stay inactive until the voice-overlay endpoint ships;
        // never fall back to ONNX or System TTS for Sarvam-migrated languages.
        val appKey = appEnumName?.takeIf {
            it.isNotBlank() && !it.equals("UNKNOWN", true) && !it.equals("BANK_SMS", true)
        } ?: displayApp.takeIf { it.isNotBlank() }
        val availableIds = speechEngine.getAvailableSarvamClipIds(lang.code)

        return when (passStatus) {
            PassStatus.NEEDS_FIRST_ACTIVATION ->
                listOf(if (isDebit) "SENT_TEASER_DEBIT_7D" else "SENT_TEASER_CREDIT_7D")
            PassStatus.EXPIRED_PAUSED ->
                listOf(if (isDebit) "SENT_TEASER_DEBIT_1D" else "SENT_TEASER_CREDIT_1D")
            PassStatus.GRACE_PERIOD -> {
                val r = com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.formatAmountPaise(
                    amountPaise = amountPaise,
                    currency = currency,
                    isDebit = isDebit,
                    tailAppOrLabel = appKey,
                    availableClipIds = availableIds,
                    appendClipIds = listOf("SENT_GRACE_TAIL"),
                    languageCode = lang.code
                )
                (r as? com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.FormatResult.Clips)?.clipIds
                    ?: com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.formatNoAmountTail(
                        tailAppOrLabel = appKey,
                        isDebit = isDebit,
                        appendClipIds = listOf("SENT_GRACE_TAIL")
                    )
            }
            else -> {
                val r = com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.formatAmountPaise(
                    amountPaise = amountPaise,
                    currency = currency,
                    isDebit = isDebit,
                    tailAppOrLabel = appKey,
                    availableClipIds = availableIds,
                    languageCode = lang.code
                )
                (r as? com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.FormatResult.Clips)?.clipIds
                    ?: com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.formatNoAmountTail(
                        tailAppOrLabel = appKey,
                        isDebit = isDebit
                    )
            }
        }
    }

    /**
     * Replays a previously recorded transaction aloud on merchant demand (Home 1-tap Repeat Last
     * button or Home Screen Soundbox Widget). Never consumes grace payments and never speaks sender PII.
     */
    fun replayRecordedPayment(
        payment: com.pp.payspeak.model.AnnouncedPayment,
        onComplete: (() -> Unit)? = null
    ) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val source = runCatching { PaymentSource.valueOf(payment.source) }.getOrDefault(PaymentSource.NOTIFICATION)
            val isDebit = payment.resolvedType() == com.pp.payspeak.model.TransactionType.DEBIT
            val (lang, baseText, displayApp) = synchronized(langLock) {
                val activeLang = languageManager.getCurrentLanguage()
                val app = if (source != PaymentSource.SMS) {
                    languageManager.getAppNameInCurrentLanguage(payment.appName)
                } else {
                    ""
                }
                val formatted = if (isDebit) {
                    languageManager.formatDebitAnnouncement(payment.amount, app, payment.resolvedCurrency())
                } else {
                    languageManager.formatAnnouncement(payment.amount, app, payment.resolvedCurrency())
                }
                Triple(activeLang, formatted, app)
            }
            val passSnapshot = passManager.getSnapshot()
            val text = when (passSnapshot.status) {
                PassStatus.NEEDS_FIRST_ACTIVATION ->
                    localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = true, isDebit = isDebit)
                PassStatus.EXPIRED_PAUSED ->
                    localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = false, isDebit = isDebit)
                else -> baseText
            }
            val effectivePack = resolveAllowedPackId(lang.code)
            val replayClips = resolveSarvamPaymentClips(
                lang = lang,
                passStatus = passSnapshot.status,
                amountPaise = payment.amount,
                currency = payment.resolvedCurrency(),
                isDebit = isDebit,
                appEnumName = payment.appName,
                displayApp = displayApp
            )
            speechEngine.announcePayment(
                announcement = text,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = true,
                isPreview = true,
                voicePackClips = replayClips,
                onComplete = onComplete
            )
        }
    }

    fun speakPreview(
        text: String,
        languageCode: String,
        englishFallbackText: String? = null,
        playChime: Boolean = true,
        voicePackClips: List<String>? = null,
        onDeferredInCall: (() -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val requestedPack = resolveAllowedPackId(languageCode)
            val isSarvamLang = FeatureFlags.usesSarvamVoicePack(languageCode)
            val sarvamReady = isSarvamLang && speechEngine.isSarvamVoicePackReady(languageCode)
            if (isSarvamLang && !sarvamReady) {
                ModelSyncWorker.enqueueImmediate(appContext)
            }
            val (effectiveText, effectiveLang, effectivePack) = if (isSarvamLang) {
                Triple(text, languageCode, requestedPack)
            } else if (speechEngine.hasVoicePackFor(languageCode, requestedPack)) {
                Triple(text, languageCode, requestedPack)
            } else {
                val safeText = englishFallbackText
                    ?: if (com.pp.payspeak.core.speech.PhoneticG2p.containsIndicScript(text)) {
                        LanguageManager().apply { setLanguage(Language.ENGLISH) }
                            .formatAnnouncement(50000L, "PhonePe")
                    } else {
                        text
                    }
                Triple(safeText, Language.ENGLISH.code, resolveAllowedPackId(Language.ENGLISH.code))
            }
            DebugLogger.logVoiceRoute(
                surface = "PREVIEW",
                requestedLang = languageCode,
                effectiveLang = effectiveLang,
                packId = effectivePack ?: "none",
                packReady = if (isSarvamLang) sarvamReady else speechEngine.hasVoicePackFor(languageCode, requestedPack)
            )
            speechEngine.announcePayment(
                announcement = effectiveText,
                language = effectiveLang,
                speakerKey = resolveAllowedSpeaker(effectiveLang, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = playChime,
                interruptPrevious = true,
                isPreview = true,
                traceSource = "PREVIEW",
                voicePackClips = if (effectiveLang == languageCode) voicePackClips else null,
                onDeferredInCall = onDeferredInCall,
                onComplete = onComplete
            )
        }
    }

    fun previewChime(chime: com.pp.payspeak.core.speech.ChimeSound) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            speechEngine.previewChime(chime)
        }
    }

    fun speakDailySummary(
        creditPaise: Long,
        creditCount: Int,
        debitPaise: Long,
        debitCount: Int,
        onComplete: (() -> Unit)? = null
    ) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = synchronized(langLock) { languageManager.getCurrentLanguage() }
            val creditRs = creditPaise / 100L
            val debitRs = debitPaise / 100L
            val summaryText = when (lang) {
                com.pp.payspeak.core.language.Language.HINDI ->
                    if (debitCount > 0) "आज $creditCount पेमेंट से $creditRs रुपये प्राप्त हुए, और $debitRs रुपये भेजे गए।"
                    else "आज $creditCount पेमेंट से कुल $creditRs रुपये प्राप्त हुए।"
                com.pp.payspeak.core.language.Language.MARATHI ->
                    if (debitCount > 0) "आज $creditCount व्यवहारांतून $creditRs रुपये प्राप्त झाले, आणि $debitRs रुपये पाठवले."
                    else "आज $creditCount व्यवहारांतून एकूण $creditRs रुपये प्राप्त झाले."
                com.pp.payspeak.core.language.Language.GUJARATI ->
                    if (debitCount > 0) "આજે $creditCount પેમેન્ટથી $creditRs રૂપિયા મળ્યા, અને $debitRs રૂપિયા મોકલ્યા."
                    else "આજે $creditCount પેમેન્ટથી કુલ $creditRs રૂપિયા મળ્યા."
                com.pp.payspeak.core.language.Language.BENGALI ->
                    if (debitCount > 0) "আজ $creditCount টি পেমেন্টে $creditRs টাকা প্রাপ্ত হয়েছে, এবং $debitRs টাকা পাঠানো হয়েছে।"
                    else "আজ $creditCount টি পেমেন্টে মোট $creditRs টাকা প্রাপ্ত হয়েছে।"
                com.pp.payspeak.core.language.Language.KANNADA ->
                    if (debitCount > 0) "ಇಂದು $creditCount ಪಾವತಿಗಳಿಂದ $creditRs ರೂಪಾಯಿ ಬಂದಿದೆ, ಮತ್ತು $debitRs ರೂಪಾಯಿ ಕಳುಹಿಸಲಾಗಿದೆ."
                    else "ಇಂದು $creditCount ಪಾವತಿಗಳಿಂದ ಒಟ್ಟು $creditRs ರೂಪಾಯಿ ಬಂದಿದೆ."
                com.pp.payspeak.core.language.Language.TELUGU ->
                    if (debitCount > 0) "ఈరోజు $creditCount చెల్లింపులలో $creditRs రూపాయలు వచ్చాయి, మరియు $debitRs రూపాయలు పంపబడ్డాయి."
                    else "ఈరోజు $creditCount చెల్లింపులలో మొత్తం $creditRs రూపాయలు వచ్చాయి."
                else -> {
                    val creditWord = if (creditRs == 1L) "rupee" else "rupees"
                    val debitWord = if (debitRs == 1L) "rupee" else "rupees"
                    val paymentWord = if (creditCount == 1) "payment" else "payments"
                    if (debitCount > 0) "Today you received $creditRs $creditWord from $creditCount $paymentWord, and sent $debitRs $debitWord."
                    else "Today you received a total of $creditRs $creditWord from $creditCount $paymentWord."
                }
            }
            val effectivePack = resolveAllowedPackId(lang.code)
            val summaryClips = if (FeatureFlags.usesSarvamVoicePack(lang.code) && speechEngine.isSarvamVoicePackReady(lang.code)) {
                com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.formatDailySummaryClips(
                    creditPaise = creditPaise,
                    debitPaise = debitPaise,
                    debitCount = debitCount
                )
            } else {
                null
            }
            speechEngine.announcePayment(
                announcement = summaryText,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = true,
                isPreview = true,
                voicePackClips = summaryClips,
                onComplete = onComplete
            )
        }
    }

    /** Speaks encouraging congratulation after a completed rewarded video ad. */
    fun speakAdDotProgress(dotsCompleted: Int, daysAdded: Int, isFirstBonus: Boolean) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = synchronized(langLock) { languageManager.getCurrentLanguage() }
            val phrase = buildAdDotPhrase(lang, dotsCompleted, daysAdded, isFirstBonus)
            val effectivePack = resolveAllowedPackId(lang.code)
            val adClips = if (FeatureFlags.usesSarvamVoicePack(lang.code) && daysAdded > 0 && speechEngine.isSarvamVoicePackReady(lang.code)) {
                listOf(if (daysAdded == 7) "SENT_AD_DOT_UNLOCKED_7D" else "SENT_AD_DOT_UNLOCKED_1D")
            } else {
                null
            }
            speechEngine.announcePayment(
                announcement = phrase,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = daysAdded > 0,
                interruptPrevious = true,
                isPreview = true,
                voicePackClips = adClips
            )
        }
    }

    /**
     * Quietly pre-synthesizes the next expected ad-reward voice phrase while the video ad plays,
     * so congratulations play instantaneously (0ms wait, 100% fluent) when the ad closes.
     */
    fun preWarmNextAdDotProgress(currentDotsCompleted: Int, isFirstBonus: Boolean) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = synchronized(langLock) { languageManager.getCurrentLanguage() }
            val adsRequired = com.pp.payspeak.core.pass.PassTimeManager.ADS_PER_TOPUP
            val nextDots = (currentDotsCompleted + 1).coerceIn(1, adsRequired)
            val daysAdded = if (nextDots >= adsRequired) (if (isFirstBonus) 7 else 1) else 0
            val phrase = buildAdDotPhrase(lang, nextDots, daysAdded, isFirstBonus)
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.preWarmPhrase(
                text = phrase,
                languageCode = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle()
            )
        }
    }

    private fun buildAdDotPhrase(
        lang: Language,
        dotsCompleted: Int,
        daysAdded: Int,
        isFirstBonus: Boolean
    ): String {
        val targetDays = if (isFirstBonus) 7 else 1
        return if (daysAdded > 0) {
            when (lang) {
                Language.HINDI ->
                    if (daysAdded == 7) "बधाई हो! आपको 7 दिन बिल्कुल मुफ़्त मिल गए हैं।"
                    else "बधाई हो! आपका 1 पूरा दिन मुफ़्त जुड़ गया है।"
                Language.MARATHI ->
                    if (daysAdded == 7) "अभिनंदन! तुम्हाला 7 दिवस पूर्णपणे मोफत मिळाले आहेत."
                    else "अभिनंदन! तुमचा 1 पूर्ण दिवस मोफत जोडला गेला आहे."
                Language.GUJARATI ->
                    if (daysAdded == 7) "અભિનંદન! તમને 7 દિવસ બિલકુલ મફત મળી ગયા છે."
                    else "અભિનંદન! તમારો 1 આખો દિવસ મફત ઉમેરાઈ ગયો છે."
                Language.BENGALI ->
                    if (daysAdded == 7) "অভিনন্দন! আপনি 7 দিন একদম ফ্রি পেয়ে গেছেন।"
                    else "অভিনন্দন! আপনার 1 পুরো দিন ফ্রি যোগ হয়েছে।"
                Language.KANNADA ->
                    if (daysAdded == 7) "ಅಭಿನಂದನೆಗಳು! ನಿಮಗೆ 7 ದಿನಗಳು ಸಂಪೂರ್ಣ ಉಚಿತವಾಗಿ ಸಿಕ್ಕಿವೆ."
                    else "ಅಭಿನಂದನೆಗಳು! ನಿಮ್ಮ 1 ಪೂರ್ತಿ ದಿನ ಉಚಿತವಾಗಿ ಸೇರಿಸಲಾಗಿದೆ."
                Language.TELUGU ->
                    if (daysAdded == 7) "అభినందనలు! మీకు 7 రోజులు పూర్తిగా ఉచితంగా వచ్చాయి."
                    else "అభినందనలు! మీ 1 పూర్తి రోజు ఉచితంగా జోడించబడింది."
                else ->
                    if (daysAdded == 7) "Congratulations! You have unlocked 7 full days free!"
                    else "Congratulations! 1 full free day has been added!"
            }
        } else {
            val left = (com.pp.payspeak.core.pass.PassTimeManager.ADS_PER_TOPUP - dotsCompleted).coerceAtLeast(1)
            when (lang) {
                Language.HINDI ->
                    if (left == 2) "बधाई हो! 2 और वीडियो विज्ञापन देखें और $targetDays दिन मुफ़्त पाएँ।"
                    else "बधाई हो! बस 1 और वीडियो विज्ञापन देखें और $targetDays दिन मुफ़्त पाएँ।"
                Language.MARATHI ->
                    if (left == 2) "अभिनंदन! अजून 2 व्हिडिओ जाहिराती पहा आणि $targetDays दिवस मोफत मिळवा."
                    else "अभिनंदन! फक्त 1 व्हिडिओ जाहिरात पहा आणि $targetDays दिवस मोफत मिळवा."
                Language.GUJARATI ->
                    if (left == 2) "અભિનંદન! વધુ 2 વીડિયો જાહેરાતો જુઓ અને $targetDays દિવસ મફત મેળવો."
                    else "અભિનંદન! ફક્ત 1 વીડિયો જાહેરાત જુઓ અને $targetDays દિવસ મફત મેળવો."
                Language.BENGALI ->
                    if (left == 2) "অভিনন্দন! আরও 2টি ভিডিও বিজ্ঞাপন দেখুন আর $targetDays দিন ফ্রি পান।"
                    else "অভিনন্দন! আর মাত্র 1টি ভিডিও বিজ্ঞাপন দেখুন আর $targetDays দিন ফ্রি পান।"
                Language.KANNADA ->
                    if (left == 2) "ಅಭಿನಂದನೆಗಳು! ಇನ್ನೂ 2 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ ಮತ್ತು $targetDays ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
                    else "ಅಭಿನಂದನೆಗಳು! ಇನ್ನೂ 1 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ ಮತ್ತು $targetDays ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
                Language.TELUGU ->
                    if (left == 2) "అభినందనలు! మరో 2 వీడియో ప్రకటనలు చూసి $targetDays రోజులు ఉచితంగా పొందండి."
                    else "అభినందనలు! ఇంకో 1 వీడియో ప్రకటన చూసి $targetDays రోజులు ఉచితంగా పొందండి."
                else ->
                    if (left == 2) "Congratulations! Watch 2 more video advertisements to get $targetDays ${if (targetDays == 1) "day" else "days"} free!"
                    else "Congratulations! Watch 1 more video advertisement to get $targetDays ${if (targetDays == 1) "day" else "days"} free!"
            }
        }
    }

    /** Speaks a friendly low-time or activation prompt automatically when Home opens with low/zero time. */
    fun speakLowOrExpiredGreeting(snapshot: PassSnapshot, isReinstalled: Boolean = false) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = synchronized(langLock) { languageManager.getCurrentLanguage() }
            val breakdown = com.pp.payspeak.core.pass.RemainingTimeFormatter.decompose(snapshot.remainingMs)
            val phrase = when (snapshot.status) {
                PassStatus.NEEDS_FIRST_ACTIVATION -> when (lang) {
                    // 3-ad phrasing kept for future restoration when PassTimeManager.ADS_PER_TOPUP = 3:
                    // Language.HINDI -> "नमस्ते! 7 दिन मुफ़्त शुरू करने के लिए बटन दबाएँ और 3 वीडियो विज्ञापन देखें।"
                    Language.HINDI -> "नमस्ते! 7 दिन मुफ़्त शुरू करने के लिए बटन दबाएँ और 1 छोटा वीडियो विज्ञापन देखें।"
                    Language.MARATHI -> "नमस्कार! 7 दिवस मोफत सुरू करण्यासाठी बटण दाबा आणि 1 व्हिडिओ जाहिरात पहा."
                    Language.GUJARATI -> "નમસ્તે! 7 દિવસ મફત શરૂ કરવા માટે બટન દબાવો અને 1 વીડિયો જાહેરાત જુઓ."
                    Language.BENGALI -> "নমস্কার! 7 দিন ফ্রি শুরু করতে বোতামে চাপ দিন আর 1টি ভিডিও বিজ্ঞাপন দেখুন।"
                    Language.KANNADA -> "ನಮಸ್ಕಾರ! 7 ದಿನ ಉಚಿತವಾಗಿ ಶುರು ಮಾಡಲು ಬಟನ್ ಒತ್ತಿ ಮತ್ತು 1 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ."
                    Language.TELUGU -> "నమస్కారం! 7 రోజులు ఉచితంగా మొదలుపెట్టడానికి బటన్ నొక్కి 1 వీడియో ప్రకటన చూడండి."
                    else -> "Welcome! Press the button and watch 1 short video advertisement to get 7 full days free!"
                }
                PassStatus.EXPIRING_SOON -> {
                    DebugLogger.logPassDurationFormat(
                        surface = "VOICE_GREETING",
                        status = snapshot.status.name,
                        remainingMs = snapshot.remainingMs,
                        days = breakdown.days,
                        hours = breakdown.hours,
                        mins = breakdown.minutes,
                        unitShape = breakdown.unitShape,
                        langCode = lang.code
                    )
                    com.pp.payspeak.core.pass.RemainingTimeFormatter.buildExpiringSoonPhrase(lang, snapshot.remainingMs)
                }
                else -> com.pp.payspeak.core.pass.RemainingTimeFormatter.buildExpiredPhrase(lang)
            }
            DebugLogger.logPassGreeting(
                action = "SPOKEN",
                status = snapshot.status.name,
                langCode = lang.code,
                remainingMs = snapshot.remainingMs,
                days = breakdown.days,
                hours = breakdown.hours,
                mins = breakdown.minutes,
                unitShape = breakdown.unitShape
            )
            val effectivePack = resolveAllowedPackId(lang.code)
            val greetingClips = if (FeatureFlags.usesSarvamVoicePack(lang.code) && speechEngine.isSarvamVoicePackReady(lang.code)) {
                when (snapshot.status) {
                    PassStatus.NEEDS_FIRST_ACTIVATION -> listOf(
                        if (isReinstalled) "SENT_GREETING_REINSTALL_1D" else "SENT_GREETING_FIRST_ACT"
                    )
                    PassStatus.EXPIRING_SOON ->
                        com.pp.payspeak.core.speech.voicepack.SarvamVoicePackFormatter.formatExpiringSoonClips()
                    else -> listOf(
                        if (isReinstalled) "SENT_GREETING_REINSTALL_1D" else "SENT_GREETING_EXPIRED"
                    )
                }
            } else {
                null
            }
            speechEngine.announcePayment(
                announcement = phrase,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = false,
                interruptPrevious = true,
                isPreview = true,
                traceSource = "GREETING",
                voicePackClips = greetingClips
            )
        }
    }

    private fun buildProActivatedPhrase(lang: Language): String = when (lang) {
        Language.HINDI -> "बधाई हो! पेस्पीक प्रो शुरू हो गया है। अब बिना किसी विज्ञापन के सभी सुविधाएँ चालू हैं।"
        Language.MARATHI -> "अभिनंदन! पेस्पीक प्रो सुरू झाले आहे. आता कोणत्याही जाहिरातीशिवाय सर्व सुविधा सुरू आहेत."
        Language.GUJARATI -> "અભિનંદન! પેસ્પીક પ્રો શરૂ થઈ ગયું છે. હવે કોઈ જાહેરાત વગર બધી સુવિધાઓ ચાલુ છે."
        Language.BENGALI -> "অভিনন্দন! পেস্পিক প্রো চালু হয়েছে। এখন কোনো বিজ্ঞাপন ছাড়াই সব সুবিধা চালু।"
        Language.KANNADA -> "ಅಭಿನಂದನೆಗಳು! ಪೇಸ್ಪೀಕ್ ಪ್ರೊ ಸಕ್ರಿಯವಾಗಿದೆ. ಈಗ ಯಾವುದೇ ಜಾಹೀರಾತು ಇಲ್ಲದೆ ಎಲ್ಲಾ ಸೌಲಭ್ಯಗಳು ಚಾಲನೆಯಲ್ಲಿವೆ."
        Language.TELUGU -> "అభినందనలు! పేస్పీక్ ప్రో యాక్టివ్ అయింది. ఇప్పుడు ప్రకటనలు లేకుండా అన్ని ఫీచర్లు పని చేస్తాయి."
        else -> "Congratulations! PaySpeak Pro is now active. Enjoy uninterrupted ad-free voice alerts!"
    }

    /** Speaks cheerful confirmation right after Pro subscription activates. */
    fun speakProActivated() {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines(force = false)
            val lang = synchronized(langLock) { languageManager.getCurrentLanguage() }
            val phrase = buildProActivatedPhrase(lang)
            val effectivePack = resolveAllowedPackId(lang.code)
            val proClips = if (FeatureFlags.usesSarvamVoicePack(lang.code) && speechEngine.isSarvamVoicePackReady(lang.code)) {
                listOf("SENT_PRO_ACTIVATED")
            } else {
                null
            }
            speechEngine.announcePayment(
                announcement = phrase,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = true,
                isPreview = true,
                traceSource = "PRO",
                voicePackClips = proClips
            )
        }
    }

    private fun speakNow(
        event: PaymentEvent,
        bypassDedup: Boolean = false,
        interruptPrevious: Boolean = false,
        isPreview: Boolean = false,
        eventId: String? = null,
        explicitUtrs: Set<String> = emptySet(),
        dedupRecordId: Long = 0L,
        extractMs: Long = 0L,
        dedupMs: Long = 0L,
        graceMs: Long = 0L,
        pipelineStartElapsedMs: Long = -1L,
        inFlightSignal: CompletableDeferred<Boolean>? = null,
        onComplete: (() -> Unit)? = null
    ): Boolean {
        // 1. Respect Master Voice Announcement switch (silences announcements WITHOUT touching pass expiry!)
        if (!preferenceManager.isMasterAnnouncementsEnabled()) {
            DebugLogger.logParserDecision(
                source = event.source.name,
                accepted = false,
                reason = "tracked_silent_master_voice_off"
            )
            PaymentEventManager.markSmsSpeechStarted(dedupRecordId)
            markEventCompleted(eventId)
            onComplete?.invoke()
            return false
        }
        // 2. Respect user's AnnouncementMode (default CREDIT_ONLY) and Pro filters/Quiet Hours.
        // Note: transaction is ALREADY saved to Room by PaymentEventManager so both Credit & Debit
        // are always tracked in analytics regardless of speech preference.
        if (!preferenceManager.getAnnouncementMode().shouldAnnounce(event.transactionType)) {
            DebugLogger.logParserDecision(
                source = event.source.name,
                accepted = false,
                reason = "tracked_silent_mode_${event.transactionType.name.lowercase(java.util.Locale.ROOT)}"
            )
            PaymentEventManager.markSmsSpeechStarted(dedupRecordId)
            markEventCompleted(eventId)
            onComplete?.invoke()
            return false
        }
        if (FeatureFlags.hasProAccess(preferenceManager)) {
            val minRupees = preferenceManager.getMinAnnouncementAmountRupees()
            if (minRupees > 0 && event.amount < minRupees * 100L) {
                DebugLogger.logParserDecision(
                    source = event.source.name,
                    accepted = false,
                    reason = "tracked_silent_below_min_amount"
                )
                PaymentEventManager.markSmsSpeechStarted(dedupRecordId)
                markEventCompleted(eventId)
                onComplete?.invoke()
                return false
            }
            if (preferenceManager.isCurrentlyInQuietHours()) {
                DebugLogger.logParserDecision(
                    source = event.source.name,
                    accepted = false,
                    reason = "tracked_silent_quiet_hours"
                )
                PaymentEventManager.markSmsSpeechStarted(dedupRecordId)
                markEventCompleted(eventId)
                onComplete?.invoke()
                return false
            }
        }

        val utrs = explicitUtrs.ifEmpty { PaymentEventManager.extractUtrsStatic(event.rawText) }
        val utrKey = utrs.sorted().joinToString(",")
        val utrCacheKey = if (utrKey.isNotEmpty()) "${event.amount}|${event.transactionType.name}|$utrKey" else ""

        if (!bypassDedup) {
            if (event.source == PaymentSource.SMS && PaymentEventManager.wasSmsSupersededByNotification(dedupRecordId)) {
                markEventCompleted(eventId)
                DebugLogger.logDuplicateDetected(event.amount, "sms_superseded_before_speak_lock")
                return false
            }
            synchronized(recentAnnouncements) {
                val now = System.currentTimeMillis()
                if (eventId != null && (completedEventIds.containsKey(eventId) || inFlightCompletions.containsKey(eventId))) {
                    DebugLogger.logDuplicateDetected(event.amount, "worker_event_already_active_or_done")
                    return false
                }
                // Only suppress here on exact UTR replay (all non-UTR cross-source 1-to-1 pairing &
                // same-source dedup is enforced authoritatively inside PaymentEventManager so distinct
                // repeat payments of the same amount from the same user are NEVER blocked!).
                if (utrCacheKey.isNotEmpty()) {
                    val prevTs = recentAnnouncements[utrCacheKey]
                    if (prevTs != null && (now - prevTs) < RECENT_ANNOUNCEMENT_TTL_MS) {
                        if (eventId != null) completedEventIds[eventId] = now
                        DebugLogger.logDuplicateDetected(event.amount, "recent_utr_announcement_cache")
                        return false
                    }
                    recentAnnouncements[utrCacheKey] = now
                }
                if (eventId != null) {
                    inFlightCompletions[eventId] = inFlightSignal ?: CompletableDeferred()
                }
            }
            if (event.source == PaymentSource.SMS) {
                PaymentEventManager.markSmsSpeechStarted(dedupRecordId)
            }
        }

        syncPreferencesToEngines()
        // Speak ONLY app name (when read via notification and recognized) + amount — NEVER blank app/bank or sender name!
        val (lang, baseAnnouncement, displayApp) = synchronized(langLock) {
            val activeLang = languageManager.getCurrentLanguage()
            val appLabel = if (event.source == PaymentSource.NOTIFICATION) {
                com.pp.payspeak.core.parser.AppCatalogRegistry.resolveSpokenAppName(
                    context = appContext,
                    appEnum = event.appName,
                    sourcePackage = event.sourcePackage,
                    languageManager = languageManager
                )
            } else {
                ""
            }
            val formatted = when {
                event.transactionType == com.pp.payspeak.model.TransactionType.DEBIT ->
                    languageManager.formatDebitAnnouncement(event.amount, appLabel, event.currency)
                else ->
                    languageManager.formatAnnouncement(event.amount, appLabel, event.currency)
            }
            Triple(activeLang, formatted, appLabel)
        }
        val shopPrefix = if (
            FeatureFlags.hasProAccess(preferenceManager) &&
            !preferenceManager.isCustomShopNamePending() &&
            event.transactionType == com.pp.payspeak.model.TransactionType.CREDIT
        ) {
            preferenceManager.getCustomShopName()
        } else {
            ""
        }
        val fullAnnouncement = if (shopPrefix.isNotBlank()) "$shopPrefix. $baseAnnouncement" else baseAnnouncement
        val passSnapshot = passManager.getSnapshot()

        // Enforce Free Pass lifecycle:
        // - PRO / ACTIVE / EXPIRING_SOON: speak full payment normally
        // - GRACE_PERIOD: speak full payment + short voice expiry reminder (first 2 payments)
        // - NEEDS_FIRST_ACTIVATION / EXPIRED_PAUSED: chime + teaser voice (NO amount spoken!)
        val isDebitEvent = event.transactionType == TransactionType.DEBIT
        var shouldRefreshPassNotif = false
        val announcement = when (passSnapshot.status) {
            PassStatus.GRACE_PERIOD -> {
                if (!isPreview) {
                    passManager.consumeGracePayment()
                }
                shouldRefreshPassNotif = true
                "$fullAnnouncement ${localizedGraceTailPrompt(lang)}"
            }
            PassStatus.NEEDS_FIRST_ACTIVATION -> {
                shouldRefreshPassNotif = true
                localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = true, isDebit = isDebitEvent)
            }
            PassStatus.EXPIRED_PAUSED -> {
                shouldRefreshPassNotif = true
                localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = false, isDebit = isDebitEvent)
            }
            PassStatus.EXPIRING_SOON -> {
                shouldRefreshPassNotif = true
                fullAnnouncement
            }
            else -> fullAnnouncement
        }

        val langCode = lang.code
        val effectivePack = resolveAllowedPackId(langCode)
        DebugLogger.logLanguageSelection(langCode, announcement.length)
        DebugLogger.logSpeechStart(langCode, announcement.length)

        val traceSrc = when {
            isPreview -> "PREVIEW"
            event.source == PaymentSource.SMS -> "SMS"
            else -> "NOTIF"
        }
        val paymentClips = resolveSarvamPaymentClips(
            lang = lang,
            passStatus = passSnapshot.status,
            amountPaise = event.amount,
            currency = event.currency,
            isDebit = isDebitEvent,
            appEnumName = event.appName.name,
            displayApp = displayApp
        )
        speechEngine.announcePayment(
            announcement = announcement,
            language = langCode,
            speakerKey = resolveAllowedSpeaker(langCode, effectivePack),
            packId = effectivePack,
            soundStyle = resolveAllowedSoundStyle(),
            playChime = true,
            interruptPrevious = interruptPrevious,
            isPreview = isPreview,
            traceSource = traceSrc,
            voicePackClips = paymentClips,
            traceExtractMs = extractMs,
            traceDedupMs = dedupMs,
            traceDbAsync = true,
            traceGraceMs = graceMs,
            tracePipelineStartElapsedMs = pipelineStartElapsedMs,
            onResult = { success ->
                if (!success && !bypassDedup && event.source == PaymentSource.NOTIFICATION) {
                    // Notification voice synthesis failed — clear BOTH controller UTR cache AND
                    // DuplicateDetector history so a trailing Bank SMS can rescue the announcement!
                    if (utrCacheKey.isNotEmpty()) {
                        synchronized(recentAnnouncements) {
                            recentAnnouncements.remove(utrCacheKey)
                        }
                    }
                    PaymentEventManager.forgetNotificationForSmsRescue(
                        amount = event.amount,
                        transactionType = event.transactionType,
                        utrs = utrs
                    )
                    DebugLogger.logParserDecision("NOTIFICATION", accepted = false, reason = "notif_speech_failed_sms_rescue_armed")
                }
                if (eventId != null) {
                    val sig = synchronized(recentAnnouncements) {
                        completedEventIds[eventId] = System.currentTimeMillis()
                        inFlightCompletions.remove(eventId)
                    }
                    sig?.complete(success)
                }
            }
        ) {
            DebugLogger.logSpeechComplete()
            onComplete?.invoke()
        }
        if (shouldRefreshPassNotif) {
            controllerScope.launch(Dispatchers.IO) {
                runCatching { PassExpiryNotificationHelper.refresh(appContext) }
            }
        }
        return true
    }

    private fun localizedGraceTailPrompt(lang: Language): String = when (lang) {
        Language.HINDI -> "आपका मुफ़्त समय समाप्त हो गया है। ऐप खोलें और 1 वीडियो विज्ञापन देखकर 1 दिन मुफ़्त पाएँ।"
        Language.MARATHI -> "तुमचा मोफत वेळ संपला आहे. ॲप उघडा आणि 1 व्हिडिओ जाहिरात पाहून 1 दिवस मोफत मिळवा."
        Language.GUJARATI -> "તમારો મફત સમય પૂરો થયો છે. એપ ખોલો અને 1 વીડિયો જાહેરાત જોઈને 1 દિવસ મફત મેળવો."
        Language.BENGALI -> "আপনার ফ্রি সময় শেষ হয়েছে। অ্যাপ খুলুন আর 1টি ভিডিও বিজ্ঞাপন দেখে 1 দিন ফ্রি পান।"
        Language.KANNADA -> "ನಿಮ್ಮ ಉಚಿತ ಸಮಯ ಮುಗಿದಿದೆ. ಆ್ಯಪ್ ತೆರೆದು 1 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ 1 ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
        Language.TELUGU -> "మీ ఉచిత సమయం ముగిసింది. యాప్ ఓపెన్ చేసి 1 వీడియో ప్రకటన చూసి 1 రోజు ఉచితంగా పొందండి."
        else -> "Your free time has ended. Open PaySpeak and watch 1 video advertisement to get 1 free day."
    }

    private fun localizedTeaserNoAmountPrompt(
        lang: Language,
        appName: String,
        isFirstBonus: Boolean,
        isDebit: Boolean = false
    ): String {
        val days = if (isFirstBonus) 7 else 1
        val appPart = appName.takeIf { it.isNotBlank() }
        return when (lang) {
            Language.HINDI -> {
                val lead = if (isDebit) {
                    if (appPart != null) "$appPart से पेमेंट भेजा गया।" else "नया पेमेंट भेजा गया।"
                } else {
                    if (appPart != null) "$appPart पर पेमेंट प्राप्त हुआ।" else "नया पेमेंट प्राप्त हुआ।"
                }
                "$lead राशि सुनने के लिए पेस्पीक खोलें और 1 वीडियो विज्ञापन देखकर $days दिन मुफ़्त पाएँ।"
            }
            Language.MARATHI -> {
                val lead = if (isDebit) {
                    if (appPart != null) "$appPart वरून पेमेंट पाठवले." else "नवीन पेमेंट पाठवले."
                } else {
                    if (appPart != null) "$appPart वर पेमेंट प्राप्त झाले." else "नवीन पेमेंट प्राप्त झाले."
                }
                "$lead रक्कम ऐकण्यासाठी पेस्पीक उघडा आणि 1 व्हिडिओ जाहिरात पाहून $days दिवस मोफत मिळवा."
            }
            Language.GUJARATI -> {
                val lead = if (isDebit) {
                    if (appPart != null) "$appPart થી પેમેન્ટ મોકલ્યું." else "નવું પેમેન્ટ મોકલ્યું."
                } else {
                    if (appPart != null) "$appPart પર પેમેન્ટ મળ્યું." else "નવું પેમેન્ટ મળ્યું."
                }
                "$lead રકમ સાંભળવા માટે પેસ્પીક ખોલો અને 1 વીડિયો જાહેરાત જોઈને $days દિવસ મફત મેળવો."
            }
            Language.BENGALI -> {
                val lead = if (isDebit) {
                    if (appPart != null) "$appPart থেকে পেমেন্ট পাঠানো হয়েছে।" else "নতুন পেমেন্ট পাঠানো হয়েছে।"
                } else {
                    if (appPart != null) "$appPart-এ পেমেন্ট এসেছে।" else "নতুন পেমেন্ট এসেছে।"
                }
                "$lead পরিমাণ শুনতে পেস্পিক খুলুন আর 1টি ভিডিও বিজ্ঞাপন দেখে $days দিন ফ্রি পান।"
            }
            Language.KANNADA -> {
                val lead = if (isDebit) {
                    if (appPart != null) "$appPart ನಿಂದ ಪಾವತಿ ಕಳುಹಿಸಲಾಗಿದೆ." else "ಹೊಸ ಪಾವತಿ ಕಳುಹಿಸಲಾಗಿದೆ."
                } else {
                    if (appPart != null) "$appPart ನಲ್ಲಿ ಪಾವತಿ ಬಂದಿದೆ." else "ಹೊಸ ಪಾವತಿ ಬಂದಿದೆ."
                }
                "$lead ಮೊತ್ತ ಕೇಳಲು ಪೇಸ್ಪೀಕ್ ತೆರೆಯಿರಿ ಮತ್ತು 1 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ $days ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
            }
            Language.TELUGU -> {
                val lead = if (isDebit) {
                    if (appPart != null) "$appPart నుండి చెల్లింపు పంపబడింది." else "కొత్త చెల్లింపు పంపబడింది."
                } else {
                    if (appPart != null) "$appPart లో చెల్లింపు వచ్చింది." else "కొత్త చెల్లింపు వచ్చింది."
                }
                "$lead మొత్తం వినడానికి పేస్పీక్ ఓపెన్ చేసి 1 వీడియో ప్రకటన చూసి $days రోజులు ఉచితంగా పొందండి."
            }
            else -> {
                val lead = if (isDebit) {
                    if (appPart != null) "Payment sent on $appPart." else "New payment sent."
                } else {
                    if (appPart != null) "Payment received on $appPart." else "New payment received."
                }
                "$lead Open PaySpeak and watch 1 video advertisement to hear amounts free for $days ${if (days == 1) "day" else "days"}."
            }
        }
    }
}
