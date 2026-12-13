package com.pp.payspeak.services

import android.content.Context
import android.content.SharedPreferences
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

    private val appContext = appContext.applicationContext
    private val preferenceManager = PreferenceManager(appContext)
    private val passManager = PassTimeManager.getInstance(appContext)
    private val rawPrefs: SharedPreferences =
        appContext.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)
    private val speechEngine = SpeechEngine(appContext)
    private val languageManager = LanguageManager()
    private val controllerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val pendingSmsByAmount = HashMap<Long, Job>()
    private val pendingLock = Any()

    private val recentNotificationByAmount = object : LinkedHashMap<Long, Pair<Long, Set<String>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<Long, Set<String>>>?): Boolean = size > 32
    }
    private val recentSmsByAmount = object : LinkedHashMap<Long, Pair<Long, Set<String>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<Long, Set<String>>>?): Boolean = size > 32
    }
    private val claimedEventIds = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 64
    }
    private val recentAnnouncements = object : LinkedHashMap<String, Long>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            val expiry = System.currentTimeMillis() - RECENT_ANNOUNCEMENT_TTL_MS
            return (eldest?.value ?: 0L) < expiry || size > 64
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        controllerScope.launch(Dispatchers.IO) { syncPreferencesToEngines() }
    }

    init {
        controllerScope.launch(Dispatchers.IO) { syncPreferencesToEngines() }
        rawPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    fun warmUp() {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val activeLang = languageManager.getCurrentLanguage().code
            val activePack = resolveAllowedPackId(activeLang)
            speechEngine.preloadVoice(activeLang, activePack)
        }
    }

    fun preloadVoice(languageCode: String, packId: String? = null) {
        controllerScope.launch(Dispatchers.IO) {
            val resolvedPack = packId ?: resolveAllowedPackId(languageCode)
            speechEngine.preloadVoice(languageCode, resolvedPack)
        }
    }

    fun hasVoicePackFor(languageCode: String, packId: String? = null): Boolean =
        speechEngine.hasVoicePackFor(languageCode, packId ?: resolveAllowedPackId(languageCode))

    fun invalidateVoiceCache() {
        speechEngine.invalidateVoiceCache()
    }

    fun stopPreviews() {
        speechEngine.stopPreviews()
    }

    private fun resolveAllowedPackId(languageCode: String): String? {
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

    private fun syncPreferencesToEngines() {
        val preferred = preferenceManager.getLanguage()
        val preferredPack = resolveAllowedPackId(preferred.code)
        val effective = if (speechEngine.hasVoicePackFor(preferred.code, preferredPack)) {
            preferred
        } else {
            Language.ENGLISH
        }
        val effectivePack = resolveAllowedPackId(effective.code)
        languageManager.setLanguage(effective)
        speechEngine.setSpeechRate(preferenceManager.getTTSSpeed())
        speechEngine.setVolume(preferenceManager.getVoiceVolume() / 100f)
        speechEngine.setChimeSound(preferenceManager.getChimeSound())
        speechEngine.setVoicePackId(effectivePack)
        speechEngine.setVoiceSpeaker(resolveAllowedSpeaker(effective.code, effectivePack))
        speechEngine.setVoiceSoundStyle(resolveAllowedSoundStyle())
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
     * Dispatches a payment event immediately for Notifications (0ms delay, cancelling any
     * pending SMS grace job for the same amount) or after a short 900ms grace window for SMS.
     */
    fun announcePayment(event: PaymentEvent) {
        if (event.amount <= 0L) return
        com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext)

        if (event.source == PaymentSource.NOTIFICATION) {
            synchronized(pendingLock) {
                pendingSmsByAmount.remove(event.amount)?.cancel()
            }
            controllerScope.launch(Dispatchers.IO) {
                speakNow(event)
            }
            return
        }

        // SMS path: short grace window so a richer UPI Notification arriving within 900ms
        // supersedes SMS cleanly with app name.
        val smsJob = controllerScope.launch(Dispatchers.IO) {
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

    fun hasClaimedAnnouncement(eventId: String): Boolean = synchronized(recentAnnouncements) {
        claimedEventIds.containsKey(eventId)
    }

    /**
     * Suspends until the announcement finishes speaking (used by SMSBroadcastReceiver's
     * `goAsync()` and Expedited WorkManager so the OS keeps the process alive during playback).
     */
    suspend fun announceAndAwait(
        event: PaymentEvent,
        eventId: String? = null,
        explicitUtrs: Set<String> = emptySet()
    ) {
        if (event.amount <= 0L) return
        com.pp.payspeak.ui.widget.PaySpeakWidgetProvider.requestUpdate(appContext)
        if (eventId != null && hasClaimedAnnouncement(eventId)) return

        if (event.source == PaymentSource.SMS) {
            delay(SMS_GRACE_WINDOW_MS)
            val smsUtrs = explicitUtrs.ifEmpty { PaymentEventManager.extractUtrsStatic(event.rawText) }
            if (wasRecentlyAnnouncedByNotification(event.amount, smsUtrs)) {
                DebugLogger.logDuplicateDetected(event.amount, "sms_superseded_by_notification")
                return
            }
        }

        val done = CompletableDeferred<Unit>()
        val started = speakNow(event, eventId = eventId, explicitUtrs = explicitUtrs) { done.complete(Unit) }
        if (started) {
            done.await()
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
            val lang = languageManager.getCurrentLanguage()
            val source = runCatching { PaymentSource.valueOf(payment.source) }.getOrDefault(PaymentSource.NOTIFICATION)
            val displayApp = if (source == PaymentSource.NOTIFICATION &&
                !payment.appName.equals("UNKNOWN", ignoreCase = true)
            ) {
                languageManager.getAppNameInCurrentLanguage(payment.appName)
            } else {
                ""
            }
            val text = when {
                payment.resolvedType() == com.pp.payspeak.model.TransactionType.DEBIT && source == PaymentSource.SMS ->
                    languageManager.formatDebitSmsAnnouncement(payment.amount)
                payment.resolvedType() == com.pp.payspeak.model.TransactionType.DEBIT ->
                    languageManager.formatDebitAnnouncement(payment.amount, displayApp)
                source == PaymentSource.SMS ->
                    languageManager.formatSmsAnnouncement(payment.amount)
                else ->
                    languageManager.formatAnnouncement(payment.amount, displayApp)
            }
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.announcePayment(
                announcement = text,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = true,
                isPreview = true,
                onComplete = onComplete
            )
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
            val requestedPack = resolveAllowedPackId(languageCode)
            val hasRequested = speechEngine.hasVoicePackFor(languageCode, requestedPack)
            val (effectiveText, effectiveLang, effectivePack) = if (hasRequested) {
                Triple(text, languageCode, requestedPack)
            } else {
                val safeText = englishFallbackText
                    ?: if (com.pp.payspeak.core.speech.PhoneticG2p.containsIndicScript(text)) {
                        "500 rupees credited on PhonePe"
                    } else {
                        text
                    }
                Triple(safeText, Language.ENGLISH.code, resolveAllowedPackId(Language.ENGLISH.code))
            }
            speechEngine.announcePayment(
                announcement = effectiveText,
                language = effectiveLang,
                speakerKey = resolveAllowedSpeaker(effectiveLang, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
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
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.announcePayment(
                announcement = summaryText,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = true,
                isPreview = true,
                onComplete = onComplete
            )
        }
    }

    /** Speaks encouraging congratulation after every single completed rewarded video dot (1/3, 2/3, 3/3). */
    fun speakAdDotProgress(dotsCompleted: Int, daysAdded: Int, isFirstBonus: Boolean) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = languageManager.getCurrentLanguage()
            val targetDays = if (isFirstBonus) 7 else 1
            val phrase = if (daysAdded > 0) {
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
                val left = (3 - dotsCompleted).coerceIn(1, 2)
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
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.announcePayment(
                announcement = phrase,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = daysAdded > 0,
                interruptPrevious = true,
                isPreview = true
            )
        }
    }

    /** Speaks a friendly low-time or activation prompt automatically when Home opens with low/zero time. */
    fun speakLowOrExpiredGreeting(snapshot: PassSnapshot) {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = languageManager.getCurrentLanguage()
            val hoursLeft = (snapshot.remainingMs / 3_600_000L).coerceAtLeast(0L)
            val minsLeft = ((snapshot.remainingMs % 3_600_000L) / 60_000L).coerceAtLeast(1L)
            val phrase = when (snapshot.status) {
                PassStatus.NEEDS_FIRST_ACTIVATION -> when (lang) {
                    Language.HINDI -> "नमस्ते! 7 दिन मुफ़्त शुरू करने के लिए बटन दबाएँ और 3 वीडियो विज्ञापन देखें।"
                    Language.MARATHI -> "नमस्कार! 7 दिवस मोफत सुरू करण्यासाठी बटण दाबा आणि 3 व्हिडिओ जाहिराती पहा."
                    Language.GUJARATI -> "નમસ્તે! 7 દિવસ મફત શરૂ કરવા માટે બટન દબાવો અને 3 વીડિયો જાહેરાતો જુઓ."
                    Language.BENGALI -> "নমস্কার! 7 দিন ফ্রি শুরু করতে বোতামে চাপ দিন আর 3টি ভিডিও বিজ্ঞাপন দেখুন।"
                    Language.KANNADA -> "ನಮಸ್ಕಾರ! 7 ದಿನ ಉಚಿತವಾಗಿ ಶುರು ಮಾಡಲು ಬಟನ್ ಒತ್ತಿ ಮತ್ತು 3 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ."
                    Language.TELUGU -> "నమస్కారం! 7 రోజులు ఉచితంగా మొదలుపెట్టడానికి బటన్ నొక్కి 3 వీడియో ప్రకటనలు చూడండి."
                    else -> "Welcome! Press the button and watch 3 video advertisements to get 7 full days free!"
                }
                PassStatus.EXPIRING_SOON -> {
                    val timePartEn = if (hoursLeft > 0L) "$hoursLeft hours" else "$minsLeft minutes"
                    when (lang) {
                        Language.HINDI -> "आपका मुफ़्त समय जल्द खत्म होने वाला है, केवल ${if (hoursLeft > 0) "$hoursLeft घंटे" else "$minsLeft मिनट"} बचे हैं। बटन दबाकर 3 वीडियो विज्ञापन देखें और 1 दिन जोड़ें।"
                        Language.MARATHI -> "तुमचा मोफत वेळ लवकरच संपणार आहे, फक्त ${if (hoursLeft > 0) "$hoursLeft तास" else "$minsLeft मिनिटे"} उरले आहेत. बटण दाबून 3 व्हिडिओ जाहिराती पहा आणि 1 दिवस वाढवा."
                        Language.GUJARATI -> "તમારો મફત સમય જલ્દી પૂરો થવાનો છે, માત્ર ${if (hoursLeft > 0) "$hoursLeft કલાક" else "$minsLeft મિનિટ"} બાકી છે. બટન દબાવી 3 વીડિયો જાહેરાતો જુઓ."
                        Language.BENGALI -> "আপনার ফ্রি সময় শীঘ্রই শেষ হচ্ছে, মাত্র ${if (hoursLeft > 0) "$hoursLeft ঘণ্টা" else "$minsLeft মিনিট"} বাকি আছে। বোতামে চাপ দিয়ে 3টি ভিডিও বিজ্ঞাপন দেখুন।"
                        Language.KANNADA -> "ನಿಮ್ಮ ಉಚಿತ ಸಮಯ ಶೀಘ್ರದಲ್ಲೇ ಮುಗಿಯಲಿದೆ, ಕೇವಲ ${if (hoursLeft > 0) "$hoursLeft ಗಂಟೆ" else "$minsLeft ನಿಮಿಷ"} ಬಾಕಿ ಇದೆ. ಬಟನ್ ಒತ್ತಿ 3 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ."
                        Language.TELUGU -> "మీ ఉచిత సమయం త్వరలో ముగుస్తుంది, కేవలం ${if (hoursLeft > 0) "$hoursLeft గంటలు" else "$minsLeft నిమిషాలు"} మాత్రమే ఉన్నాయి. బటన్ నొక్కి 3 వీడియో ప్రకటనలు చూడండి."
                        else -> "Your free time will expire soon, only $timePartEn left. Press the button and watch 3 video advertisements to top up!"
                    }
                }
                else -> when (lang) {
                    Language.HINDI -> "आपका मुफ़्त समय समाप्त हो गया है। बटन दबाएँ और 3 वीडियो विज्ञापन देखकर 1 पूरा दिन मुफ़्त पाएँ।"
                    Language.MARATHI -> "तुमचा मोफत वेळ संपला आहे. बटण दाबा आणि 3 व्हिडिओ जाहिराती पाहून 1 पूर्ण दिवस मोफत मिळवा."
                    Language.GUJARATI -> "તમારો મફત સમય પૂરો થઈ ગયો છે. બટન દબાવો અને 3 વીડિયો જાહેરાતો જોઈને 1 આખો દિવસ મફત મેળવો."
                    Language.BENGALI -> "আপনার ফ্রি সময় শেষ হয়ে গেছে। বোতামে চাপ দিন আর 3টি ভিডিও বিজ্ঞাপন দেখে 1 দিন ফ্রি পান।"
                    Language.KANNADA -> "ನಿಮ್ಮ ಉಚಿತ ಸಮಯ ಮುಗಿದಿದೆ. ಬಟನ್ ಒತ್ತಿ ಮತ್ತು 3 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ 1 ಪೂರ್ತಿ ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
                    Language.TELUGU -> "మీ ఉచిత సమయం ముగిసింది. బటన్ నొక్కి 3 వీడియో ప్రకటనలు చూసి 1 పూర్తి రోజు ఉచితంగా పొందండి."
                    else -> "Your free time has ended. Press the button and watch 3 video advertisements to get 1 full day free!"
                }
            }
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.announcePayment(
                announcement = phrase,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = false,
                interruptPrevious = true,
                isPreview = true
            )
        }
    }

    /** Speaks cheerful confirmation right after Pro subscription activates. */
    fun speakProActivated() {
        controllerScope.launch(Dispatchers.IO) {
            syncPreferencesToEngines()
            val lang = languageManager.getCurrentLanguage()
            val phrase = when (lang) {
                Language.HINDI -> "बधाई हो! पेस्पीक प्रो शुरू हो गया है। अब बिना किसी विज्ञापन के सभी सुविधाएँ चालू हैं।"
                Language.MARATHI -> "अभिनंदन! पेस्पीक प्रो सुरू झाले आहे. आता कोणत्याही जाहिरातीशिवाय सर्व सुविधा सुरू आहेत."
                Language.GUJARATI -> "અભિનંદન! પેસ્પીક પ્રો શરૂ થઈ ગયું છે. હવે કોઈ જાહેરાત વગર બધી સુવિધાઓ ચાલુ છે."
                Language.BENGALI -> "অভিনন্দন! পেস্পিক প্রো চালু হয়েছে। এখন কোনো বিজ্ঞাপন ছাড়াই সব সুবিধা চালু।"
                Language.KANNADA -> "ಅಭಿನಂದನೆಗಳು! ಪೇಸ್ಪೀಕ್ ಪ್ರೊ ಸಕ್ರಿಯವಾಗಿದೆ. ಈಗ ಯಾವುದೇ ಜಾಹೀರಾತು ಇಲ್ಲದೆ ಎಲ್ಲಾ ಸೌಲಭ್ಯಗಳು ಚಾಲನೆಯಲ್ಲಿವೆ."
                Language.TELUGU -> "అభినందనలు! పేస్పీక్ ప్రో యాక్టివ్ అయింది. ఇప్పుడు ప్రకటనలు లేకుండా అన్ని ఫీచర్లు పని చేస్తాయి."
                else -> "Congratulations! PaySpeak Pro is now active. Enjoy uninterrupted ad-free voice alerts!"
            }
            val effectivePack = resolveAllowedPackId(lang.code)
            speechEngine.announcePayment(
                announcement = phrase,
                language = lang.code,
                speakerKey = resolveAllowedSpeaker(lang.code, effectivePack),
                packId = effectivePack,
                soundStyle = resolveAllowedSoundStyle(),
                playChime = true,
                interruptPrevious = true,
                isPreview = true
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

    private fun speakNow(
        event: PaymentEvent,
        bypassDedup: Boolean = false,
        interruptPrevious: Boolean = false,
        isPreview: Boolean = false,
        eventId: String? = null,
        explicitUtrs: Set<String> = emptySet(),
        onComplete: (() -> Unit)? = null
    ): Boolean {
        // 1. Respect Master Voice Announcement switch (silences announcements WITHOUT touching pass expiry!)
        if (!preferenceManager.isMasterAnnouncementsEnabled()) {
            DebugLogger.logParserDecision(
                source = event.source.name,
                accepted = false,
                reason = "tracked_silent_master_voice_off"
            )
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
                reason = "tracked_silent_mode_${event.transactionType.name.lowercase()}"
            )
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
                onComplete?.invoke()
                return false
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
        }

        val senderNorm = event.sender.trim().lowercase()
        val utrs = explicitUtrs.ifEmpty { PaymentEventManager.extractUtrsStatic(event.rawText) }
        val utrKey = utrs.sorted().joinToString(",")
        val announcementKey = if (utrKey.isNotEmpty()) {
            "${event.amount}|${event.transactionType.name}|$utrKey"
        } else {
            "${event.amount}|${event.transactionType.name}|$senderNorm|${event.appName.name}"
        }

        if (!bypassDedup) {
            synchronized(recentAnnouncements) {
                val now = System.currentTimeMillis()
                if (eventId != null && claimedEventIds.containsKey(eventId)) {
                    DebugLogger.logDuplicateDetected(event.amount, "worker_event_already_claimed")
                    return false
                }
                // Cross-source upgrade guard: if SMS already spoke this exact amount within 10s
                // and UTRs aren't provably disjoint, suppress duplicate speech (ledger already upgraded!).
                if (event.source == PaymentSource.NOTIFICATION) {
                    val prevSms = recentSmsByAmount[event.amount]
                    if (prevSms != null && (now - prevSms.first) < 10_000L) {
                        val disjointUtrs = utrs.isNotEmpty() && prevSms.second.isNotEmpty() &&
                            utrs.intersect(prevSms.second).isEmpty()
                        if (!disjointUtrs) {
                            DebugLogger.logDuplicateDetected(event.amount, "notif_upgrade_already_spoken_by_sms")
                            return false
                        }
                    }
                }
                val prevTs = recentAnnouncements[announcementKey]
                // Only suppress identical replays when UTR matches (or neither has a UTR and within 5s)
                val guardWindowMs = if (utrKey.isNotEmpty()) RECENT_ANNOUNCEMENT_TTL_MS else 5_000L
                if (prevTs != null && (now - prevTs) < guardWindowMs) {
                    DebugLogger.logDuplicateDetected(event.amount, "recent_announcement_cache")
                    return false
                }
                recentAnnouncements[announcementKey] = now
                if (eventId != null) {
                    claimedEventIds[eventId] = now
                }
                if (event.source == PaymentSource.NOTIFICATION) {
                    recentNotificationByAmount[event.amount] = now to utrs
                } else if (event.source == PaymentSource.SMS) {
                    recentSmsByAmount[event.amount] = now to utrs
                }
            }
        }

        syncPreferencesToEngines()
        // Speak ONLY app name (when read via notification) + amount + credited/debited — NEVER sender name!
        val displayApp = if (event.source == PaymentSource.NOTIFICATION &&
            !event.appName.name.equals("UNKNOWN", ignoreCase = true)
        ) {
            languageManager.getAppNameInCurrentLanguage(event.appName.name)
        } else {
            ""
        }

        val baseAnnouncement = when {
            event.transactionType == com.pp.payspeak.model.TransactionType.DEBIT && event.source == PaymentSource.SMS ->
                languageManager.formatDebitSmsAnnouncement(event.amount)
            event.transactionType == com.pp.payspeak.model.TransactionType.DEBIT ->
                languageManager.formatDebitAnnouncement(event.amount, displayApp)
            event.source == PaymentSource.SMS ->
                languageManager.formatSmsAnnouncement(event.amount)
            else ->
                languageManager.formatAnnouncement(event.amount, displayApp)
        }
        val shopPrefix = if (
            FeatureFlags.hasProAccess(preferenceManager) &&
            event.transactionType == com.pp.payspeak.model.TransactionType.CREDIT
        ) {
            preferenceManager.getCustomShopName()
        } else {
            ""
        }
        val fullAnnouncement = if (shopPrefix.isNotBlank()) "$shopPrefix. $baseAnnouncement" else baseAnnouncement
        val lang = languageManager.getCurrentLanguage()
        val passSnapshot = passManager.getSnapshot()

        // Enforce Free Pass lifecycle:
        // - PRO / ACTIVE / EXPIRING_SOON: speak full payment normally
        // - GRACE_PERIOD: speak full payment + short voice expiry reminder (first 2 payments)
        // - NEEDS_FIRST_ACTIVATION / EXPIRED_PAUSED: chime + teaser voice (NO amount spoken!)
        val announcement = when (passSnapshot.status) {
            PassStatus.GRACE_PERIOD -> {
                if (!isPreview) {
                    passManager.consumeGracePayment()
                }
                PassExpiryNotificationHelper.refresh(appContext)
                "$fullAnnouncement ${localizedGraceTailPrompt(lang)}"
            }
            PassStatus.NEEDS_FIRST_ACTIVATION -> {
                PassExpiryNotificationHelper.refresh(appContext)
                localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = true)
            }
            PassStatus.EXPIRED_PAUSED -> {
                PassExpiryNotificationHelper.refresh(appContext)
                localizedTeaserNoAmountPrompt(lang, displayApp, isFirstBonus = false)
            }
            PassStatus.EXPIRING_SOON -> {
                PassExpiryNotificationHelper.refresh(appContext)
                fullAnnouncement
            }
            else -> fullAnnouncement
        }

        val langCode = lang.code
        val effectivePack = resolveAllowedPackId(langCode)
        DebugLogger.logLanguageSelection(langCode, announcement.length)
        DebugLogger.logSpeechStart(langCode, announcement.length)

        speechEngine.announcePayment(
            announcement = announcement,
            language = langCode,
            speakerKey = resolveAllowedSpeaker(langCode, effectivePack),
            packId = effectivePack,
            soundStyle = resolveAllowedSoundStyle(),
            playChime = true,
            interruptPrevious = interruptPrevious,
            isPreview = isPreview
        ) {
            DebugLogger.logSpeechComplete()
            onComplete?.invoke()
        }
        return true
    }

    private fun localizedGraceTailPrompt(lang: Language): String = when (lang) {
        Language.HINDI -> "आपका मुफ़्त समय समाप्त हो गया है। ऐप खोलें और 3 वीडियो विज्ञापन देखकर 1 दिन मुफ़्त पाएँ।"
        Language.MARATHI -> "तुमचा मोफत वेळ संपला आहे. अ‍ॅप उघडा आणि 3 व्हिडिओ जाहिराती पाहून 1 दिवस मोफत मिळवा."
        Language.GUJARATI -> "તમારો મફત સમય પૂરો થયો છે. એપ ખોલો અને 3 વીડિયો જાહેરાતો જોઈને 1 દિવસ મફત મેળવો."
        Language.BENGALI -> "আপনার ফ্রি সময় শেষ হয়েছে। অ্যাপ খুলুন আর 3টি ভিডিও বিজ্ঞাপন দেখে 1 দিন ফ্রি পান।"
        Language.KANNADA -> "ನಿಮ್ಮ ಉಚಿತ ಸಮಯ ಮುಗಿದಿದೆ. ಆ್ಯಪ್ ತೆರೆದು 3 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ 1 ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
        Language.TELUGU -> "మీ ఉచిత సమయం ముగిసింది. యాప్ ఓపెన్ చేసి 3 వీడియో ప్రకటనలు చూసి 1 రోజు ఉచితంగా పొందండి."
        else -> "Your free time has ended. Open PaySpeak and watch 3 video advertisements to get 1 free day."
    }

    private fun localizedTeaserNoAmountPrompt(lang: Language, appName: String, isFirstBonus: Boolean): String {
        val days = if (isFirstBonus) 7 else 1
        val appPart = appName.takeIf { it.isNotBlank() }
        return when (lang) {
            Language.HINDI ->
                "${if (appPart != null) "$appPart पर पेमेंट प्राप्त हुआ।" else "नया पेमेंट प्राप्त हुआ।"} राशि सुनने के लिए पेस्पीक खोलें और 3 वीडियो विज्ञापन देखकर $days दिन मुफ़्त पाएँ।"
            Language.MARATHI ->
                "${if (appPart != null) "$appPart वर पेमेंट प्राप्त झाले." else "नवीन पेमेंट प्राप्त झाले."} रक्कम ऐकण्यासाठी पेस्पीक उघडा आणि 3 व्हिडिओ जाहिराती पाहून $days दिवस मोफत मिळवा."
            Language.GUJARATI ->
                "${if (appPart != null) "$appPart પર પેમેન્ટ મળ્યું." else "નવું પેમેન્ટ મળ્યું."} રકમ સાંભળવા માટે પેસ્પીક ખોલો અને 3 વીડિયો જાહેરાતો જોઈને $days દિવસ મફત મેળવો."
            Language.BENGALI ->
                "${if (appPart != null) "$appPart-এ পেমেন্ট এসেছে।" else "নতুন পেমেন্ট এসেছে।"} পরিমাণ শুনতে পেস্পিক খুলুন আর 3টি ভিডিও বিজ্ঞাপন দেখে $days দিন ফ্রি পান।"
            Language.KANNADA ->
                "${if (appPart != null) "$appPart ನಲ್ಲಿ ಪಾವತಿ ಬಂದಿದೆ." else "ಹೊಸ ಪಾವತಿ ಬಂದಿದೆ."} ಮೊತ್ತ ಕೇಳಲು ಪೇಸ್ಪೀಕ್ ತೆರೆಯಿರಿ ಮತ್ತು 3 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ $days ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ."
            Language.TELUGU ->
                "${if (appPart != null) "$appPart లో చెల్లింపు వచ్చింది." else "కొత్త చెల్లింపు వచ్చింది."} మొత్తం వినడానికి పేస్పీక్ ఓపెన్ చేసి 3 వీడియో ప్రకటనలు చూసి $days రోజులు ఉచితంగా పొందండి."
            else ->
                "${if (appPart != null) "Payment received on $appPart." else "New payment received."} Open PaySpeak and watch 3 video advertisements to hear amounts free for $days ${if (days == 1) "day" else "days"}."
        }
    }
}
