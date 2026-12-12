package com.pp.payspeak.services

import android.content.Context
import android.content.SharedPreferences
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.speech.SpeechEngine
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "PaymentAnnouncerCtrl"
private const val SMS_GRACE_WINDOW_MS = 900L
private const val RECENT_ANNOUNCEMENT_TTL_MS = 60_000L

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

        fun getInstance(context: Context): PaymentAnnouncerController {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PaymentAnnouncerController(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }

    private val preferenceManager = PreferenceManager(appContext)
    private val rawPrefs: SharedPreferences =
        appContext.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)
    private val speechEngine = SpeechEngine(appContext)
    private val languageManager = LanguageManager()
    private val controllerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val pendingSmsByAmount = HashMap<Long, Job>()
    private val pendingLock = Any()

    private val recentNotificationByAmount = HashMap<Long, Pair<Long, Set<String>>>()
    private val recentAnnouncements = object : LinkedHashMap<String, Long>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            val expiry = System.currentTimeMillis() - RECENT_ANNOUNCEMENT_TTL_MS
            return (eldest?.value ?: 0L) < expiry || size > 64
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        syncPreferencesToEngines()
    }

    init {
        controllerScope.launch(Dispatchers.IO) { syncPreferencesToEngines() }
        rawPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    fun warmUp() {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val activeLang = languageManager.getCurrentLanguage().code
            speechEngine.preloadVoice(activeLang)
        }
    }

    fun preloadVoice(languageCode: String) {
        controllerScope.launch(Dispatchers.IO) {
            speechEngine.preloadVoice(languageCode)
        }
    }

    fun hasVoicePackFor(languageCode: String): Boolean = speechEngine.hasVoicePackFor(languageCode)

    fun stopPreviews() {
        speechEngine.stopPreviews()
    }

    private fun syncPreferencesToEngines() {
        val preferred = preferenceManager.getLanguage()
        val effective = if (speechEngine.hasVoicePackFor(preferred.code)) {
            preferred
        } else {
            com.pp.payspeak.core.language.Language.ENGLISH
        }
        languageManager.setLanguage(effective)
        speechEngine.setSpeechRate(preferenceManager.getTTSSpeed())
        speechEngine.setVolume(preferenceManager.getVoiceVolume() / 100f)
        speechEngine.setChimeSound(preferenceManager.getChimeSound())
        speechEngine.setVoiceSpeaker(preferenceManager.getVoiceSpeaker(effective.code))
    }

    /**
     * Dispatches a payment event immediately for Notifications (0ms delay, cancelling any
     * pending SMS grace job for the same amount) or after a short 900ms grace window for SMS.
     */
    fun announcePayment(event: PaymentEvent) {
        if (event.amount <= 0L) return

        if (event.source == PaymentSource.NOTIFICATION) {
            synchronized(pendingLock) {
                pendingSmsByAmount.remove(event.amount)?.cancel()
            }
            speakNow(event)
            return
        }

        // SMS path: short grace window so a richer UPI Notification arriving within 900ms
        // supersedes SMS cleanly with app name + sender.
        val smsJob = controllerScope.launch {
            delay(SMS_GRACE_WINDOW_MS)
            val stillPending = synchronized(pendingLock) {
                pendingSmsByAmount.remove(event.amount) != null
            }
            if (stillPending) {
                speakNow(event)
            }
        }
        synchronized(pendingLock) {
            pendingSmsByAmount.put(event.amount, smsJob)?.cancel()
        }
    }

    /**
     * Suspends until the announcement finishes speaking (used by SMSBroadcastReceiver's
     * `goAsync()` and Expedited WorkManager so the OS keeps the process alive during playback).
     */
    suspend fun announceAndAwait(event: PaymentEvent) {
        if (event.amount <= 0L) return

        if (event.source == PaymentSource.SMS) {
            delay(SMS_GRACE_WINDOW_MS)
            val smsUtrs = PaymentEventManager.extractUtrsStatic(event.rawText)
            if (wasRecentlyAnnouncedByNotification(event.amount, smsUtrs)) {
                DebugLogger.logDuplicateDetected(event.amount, "sms_superseded_by_notification")
                return
            }
        }

        val done = CompletableDeferred<Unit>()
        val started = speakNow(event) { done.complete(Unit) }
        if (started) {
            done.await()
        }
    }

    fun speakPreview(
        text: String,
        languageCode: String,
        englishFallbackText: String? = null,
        playChime: Boolean = true,
        onComplete: (() -> Unit)? = null
    ) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val hasRequested = speechEngine.hasVoicePackFor(languageCode)
            val (effectiveText, effectiveLang) = if (hasRequested) {
                text to languageCode
            } else {
                val safeText = englishFallbackText
                    ?: if (com.pp.payspeak.core.speech.PhoneticG2p.containsIndicScript(text)) {
                        "Received 500 rupees on PhonePe"
                    } else {
                        text
                    }
                safeText to com.pp.payspeak.core.language.Language.ENGLISH.code
            }
            speechEngine.announcePayment(
                announcement = effectiveText,
                language = effectiveLang,
                speakerKey = preferenceManager.getVoiceSpeaker(effectiveLang),
                playChime = playChime,
                interruptPrevious = true,
                isPreview = true,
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
            val lang = languageManager.getCurrentLanguage()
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
                else ->
                    if (debitCount > 0) "Today you received $creditRs rupees from $creditCount payments, and sent $debitRs rupees."
                    else "Today you received a total of $creditRs rupees from $creditCount payments."
            }
            speechEngine.announcePayment(
                announcement = summaryText,
                language = lang.code,
                speakerKey = preferenceManager.getVoiceSpeaker(lang.code),
                playChime = true,
                interruptPrevious = true,
                isPreview = true,
                onComplete = onComplete
            )
        }
    }

    private fun wasRecentlyAnnouncedByNotification(amount: Long, smsUtrs: Set<String>): Boolean {
        val now = System.currentTimeMillis()
        synchronized(recentAnnouncements) {
            val (ts, notifUtrs) = recentNotificationByAmount[amount] ?: return false
            if ((now - ts) >= 10_000L) return false
            // If both carry UTRs and share NONE, they are distinct transactions for the same amount!
            if (smsUtrs.isNotEmpty() && notifUtrs.isNotEmpty() && smsUtrs.intersect(notifUtrs).isEmpty()) {
                return false
            }
            return true
        }
    }

    private fun speakNow(event: PaymentEvent, onComplete: (() -> Unit)? = null): Boolean {
        // Respect user's AnnouncementMode (default CREDIT_ONLY) and Shop Quiet Hours.
        // Note: transaction is ALREADY saved to Room by PaymentEventManager so both Credit & Debit
        // are always tracked in analytics regardless of speech preference.
        if (!preferenceManager.getAnnouncementMode().shouldAnnounce(event.transactionType)) {
            DebugLogger.logParserDecision(
                source = event.source.name,
                accepted = false,
                reason = "tracked_silent_mode_${event.transactionType.name.lowercase()}"
            )
            onComplete?.invoke()
            return false
        }
        if (com.pp.payspeak.utils.FeatureFlags.hasProAccess(preferenceManager)) {
            val minRupees = preferenceManager.getMinAnnouncementAmountRupees()
            if (minRupees > 0 && event.amount < minRupees * 100L) {
                DebugLogger.logParserDecision(
                    source = event.source.name,
                    accepted = false,
                    reason = "tracked_silent_below_min_amount"
                )
                onComplete?.invoke()
                return false
            }
        }
        if (preferenceManager.isCurrentlyInQuietHours()) {
            DebugLogger.logParserDecision(
                source = event.source.name,
                accepted = false,
                reason = "tracked_silent_quiet_hours"
            )
            onComplete?.invoke()
            return false
        }

        val senderNorm = event.sender.trim().lowercase()
        val utrs = PaymentEventManager.extractUtrsStatic(event.rawText)
        val utrKey = utrs.sorted().joinToString(",")
        val announcementKey = "${event.amount}|${event.transactionType.name}|$senderNorm|${event.appName.name}|$utrKey"

        synchronized(recentAnnouncements) {
            val now = System.currentTimeMillis()
            val prevTs = recentAnnouncements[announcementKey]
            // Only suppress identical replays when UTR matches (or neither has a UTR and within 5s)
            val guardWindowMs = if (utrKey.isNotEmpty()) RECENT_ANNOUNCEMENT_TTL_MS else 5_000L
            if (prevTs != null && (now - prevTs) < guardWindowMs) {
                DebugLogger.logDuplicateDetected(event.amount, "recent_announcement_cache")
                return false
            }
            recentAnnouncements[announcementKey] = now
            if (event.source == PaymentSource.NOTIFICATION) {
                recentNotificationByAmount[event.amount] = now to utrs
            }
        }

        syncPreferencesToEngines()
        val announceSender = preferenceManager.isAnnounceSenderEnabled()
        val displaySender = if (announceSender) event.sender else ""
        val displayApp = if (event.appName.name.equals("UNKNOWN", ignoreCase = true)) {
            ""
        } else {
            languageManager.getAppNameInCurrentLanguage(event.appName.name)
        }

        val baseAnnouncement = when {
            event.transactionType == com.pp.payspeak.model.TransactionType.DEBIT && event.source == PaymentSource.SMS ->
                languageManager.formatDebitSmsAnnouncement(event.amount, displaySender)
            event.transactionType == com.pp.payspeak.model.TransactionType.DEBIT ->
                languageManager.formatDebitAnnouncement(event.amount, displayApp, displaySender)
            event.source == PaymentSource.SMS ->
                languageManager.formatSmsAnnouncement(event.amount, displaySender)
            else ->
                languageManager.formatAnnouncement(event.amount, displayApp, displaySender)
        }
        val shopPrefix = if (
            com.pp.payspeak.utils.FeatureFlags.hasProAccess(preferenceManager) &&
            event.transactionType == com.pp.payspeak.model.TransactionType.CREDIT
        ) {
            preferenceManager.getCustomShopName()
        } else {
            ""
        }
        val announcement = if (shopPrefix.isNotBlank()) "$shopPrefix. $baseAnnouncement" else baseAnnouncement

        val langCode = languageManager.getCurrentLanguage().code
        DebugLogger.logLanguageSelection(langCode, announcement.length)
        DebugLogger.logSpeechStart(langCode, announcement.length)

        speechEngine.announcePayment(
            announcement = announcement,
            language = langCode,
            speakerKey = preferenceManager.getVoiceSpeaker(langCode),
            playChime = true
        ) {
            DebugLogger.logSpeechComplete()
            onComplete?.invoke()
        }
        return true
    }
}
