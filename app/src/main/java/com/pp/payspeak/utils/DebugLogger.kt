package com.pp.payspeak.utils

import android.util.Log
import com.pp.payspeak.BuildConfig

/**
 * Privacy-safe diagnostics logger.
 * Gated on BuildConfig.DEBUG and strictly avoids logging raw SMS bodies,
 * notification text, payer names, UPI VPAs, phone numbers, or account numbers.
 */
object DebugLogger {
    private const val TAG = "PaySpeak"
    @Volatile private var debugEnabled: Boolean = BuildConfig.DEBUG

    fun setDebugEnabled(enabled: Boolean) {
        debugEnabled = enabled && BuildConfig.DEBUG
    }

    fun logServiceStart(serviceName: String) {
        if (debugEnabled) {
            Log.d(TAG, "[$serviceName] Service started")
        }
    }

    fun logServiceStop(serviceName: String) {
        if (debugEnabled) {
            Log.d(TAG, "[$serviceName] Service stopped")
        }
    }

    fun logNotificationDetected(textLength: Int, appName: String) {
        if (debugEnabled) {
            Log.d(TAG, "[Notification] Detected app=$appName len=$textLength")
        }
    }

    fun logSmsDetected(senderLength: Int, bodyLength: Int) {
        if (debugEnabled) {
            Log.d(TAG, "[SMS] Detected senderLen=$senderLength bodyLen=$bodyLength")
        }
    }

    fun logParserDecision(source: String, accepted: Boolean, reason: String) {
        if (debugEnabled) {
            Log.d(TAG, "[Parser] source=$source accepted=$accepted reason=$reason")
        }
    }

    fun logExtractionResult(amountPaise: Long, appName: String, success: Boolean, confidence: Float) {
        if (debugEnabled) {
            Log.d(TAG, "[Extraction] amountPaise=$amountPaise app=$appName success=$success confidence=$confidence")
        }
    }

    fun logDuplicateDetected(amountPaise: Long, reason: String) {
        if (debugEnabled) {
            Log.d(TAG, "[Duplicate] Skipped amountPaise=$amountPaise reason=$reason")
        }
    }

    fun logLanguageSelection(languageCode: String, textLength: Int) {
        if (debugEnabled) {
            Log.d(TAG, "[Language] Selected=$languageCode textLen=$textLength")
        }
    }

    fun logSpeechStart(languageCode: String, textLength: Int) {
        if (debugEnabled) {
            Log.d(TAG, "[Speech] Starting TTS lang=$languageCode textLen=$textLength")
        }
    }

    fun logSpeechComplete() {
        if (debugEnabled) {
            Log.d(TAG, "[Speech] TTS playback complete")
        }
    }

    fun logSpeechError(message: String, error: Throwable?) {
        if (debugEnabled) {
            Log.e(TAG, "[Speech] Error: $message", error)
        }
    }

    fun logSmsDrop(reason: String, senderShape: String, bodyLength: Int) {
        if (debugEnabled) {
            Log.d(TAG, "[SmsDrop] reason=$reason senderShape=$senderShape bodyLen=$bodyLength")
        }
    }

    fun logSmsHandoff(eventId: String, outcome: String, elapsedMs: Long) {
        if (debugEnabled) {
            Log.d(TAG, "[SmsHandoff] eventId=$eventId outcome=$outcome elapsedMs=$elapsedMs")
        }
    }

    fun logWorkerState(eventId: String, state: String, ageMs: Long) {
        if (debugEnabled) {
            Log.d(TAG, "[AnnounceWorker] eventId=$eventId state=$state ageMs=$ageMs")
        }
    }

    fun logSpeechEvent(utteranceId: Long, event: String, detail: String = "") {
        if (debugEnabled) {
            val suffix = if (detail.isNotEmpty()) " $detail" else ""
            Log.d(TAG, "[SpeechEvent] uttId=$utteranceId event=$event$suffix")
        }
    }

    fun logPassDurationFormat(
        surface: String,
        status: String,
        remainingMs: Long,
        days: Int,
        hours: Int,
        mins: Int,
        unitShape: String,
        langCode: String = "ui"
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[PassFormat] surface=$surface status=$status remainingMs=$remainingMs days=$days hours=$hours mins=$mins unitShape=$unitShape lang=$langCode"
            )
        }
    }

    fun logPassNotification(
        action: String,
        status: String,
        remainingMs: Long,
        force: Boolean,
        bucket: String
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[PassNotif] action=$action status=$status remainingMs=$remainingMs force=$force bucket=$bucket"
            )
        }
    }

    fun logPassGreeting(
        action: String,
        status: String,
        langCode: String,
        remainingMs: Long,
        days: Int,
        hours: Int,
        mins: Int,
        unitShape: String
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[PassGreeting] action=$action status=$status lang=$langCode remainingMs=$remainingMs days=$days hours=$hours mins=$mins unitShape=$unitShape"
            )
        }
    }

    fun logPassDebugOverride(targetRemainingMs: Long, graceUsed: Int, status: String) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[PassDebugSet] targetRemainingMs=$targetRemainingMs graceUsed=$graceUsed status=$status"
            )
        }
    }

    fun logHomeCtaRender(passStatus: String, ctaStyle: String, darkMode: Boolean) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[HomeCtaRender] state=$passStatus ctaStyle=$ctaStyle contrastMode=${if (darkMode) "DARK" else "LIGHT"}"
            )
        }
    }

    fun logVoiceVolume(
        event: String,
        stream: String,
        before: Int,
        target: Int,
        after: Int,
        enhancerMb: Int,
        focus: String
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[VoiceVolume] event=$event stream=$stream before=$before target=$target after=$after enhancerMb=$enhancerMb focus=$focus"
            )
        }
    }

    fun logBillingSync(
        trigger: String,
        state: String,
        isPro: Boolean,
        autoRenew: Boolean,
        revoked: Boolean,
        plan: String = "none",
        expiryMs: Long = 0L,
        remMs: Long = 0L,
        expirySrc: String = "NONE"
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[BillingSync] trigger=$trigger state=$state isPro=$isPro autoRenew=$autoRenew revoked=$revoked plan=${plan.ifBlank { "none" }} expiryMs=$expiryMs remMs=$remMs expirySrc=$expirySrc"
            )
        }
    }

    fun logProLeaseSync(
        action: String,
        httpCode: Int,
        status: String,
        expiryMs: Long,
        playState: String,
        playVerify: String,
        serverSkewMs: Long,
        latencyMs: Long
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[ProLeaseSync] action=$action httpCode=$httpCode status=$status expiryMs=$expiryMs playState=${playState.ifBlank { "NONE" }} playVerify=${playVerify.ifBlank { "NONE" }} serverSkewMs=$serverSkewMs latencyMs=$latencyMs"
            )
        }
    }

    fun logProExpiryRender(
        surface: String,
        state: String,
        expiryMs: Long,
        remMs: Long,
        nextTickMs: Long
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[ProExpiryRender] surface=$surface state=$state expiryMs=$expiryMs remMs=$remMs nextTickMs=$nextTickMs"
            )
        }
    }

    fun logProExpiryRecheck(
        surface: String,
        reason: String,
        attempt: Int,
        backoffMs: Long
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[ProExpiryRecheck] surface=$surface reason=$reason attempt=$attempt backoffMs=$backoffMs"
            )
        }
    }

    fun logVoiceBankEvent(
        action: String,
        lang: String,
        packId: String,
        clipsMissing: Int = 0,
        clipsHit: Int = 0,
        stitchMs: Long = 0L,
        detail: String = ""
    ) {
        if (debugEnabled) {
            val extra = if (detail.isNotEmpty()) " $detail" else ""
            Log.d(
                TAG,
                "[VoiceBank] action=$action lang=$lang pack=$packId hit=$clipsHit miss=$clipsMissing stitchMs=$stitchMs$extra"
            )
        }
    }

    fun logLatencyTrace(
        src: String,
        extractMs: Long,
        dedupMs: Long,
        dbAsync: Boolean,
        chimeStartMs: Long,
        firstChunkMs: Long,
        warm: Boolean,
        graceMs: Long = 0L,
        queueWaitMs: Long = 0L,
        focusVolMs: Long = 0L,
        voiceLoadMs: Long = 0L,
        synthWaitMs: Long = 0L,
        chimeToVoiceGapMs: Long = 0L,
        inferMs: Long = 0L,
        playMs: Long = 0L,
        e2eChimeMs: Long = -1L,
        e2eVoiceMs: Long = -1L,
        cacheMode: String = "LIVE_ONNX"
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[LatencyTrace] src=$src cacheMode=$cacheMode extractMs=$extractMs dedupMs=$dedupMs graceMs=$graceMs queueWaitMs=$queueWaitMs " +
                    "focusVolMs=$focusVolMs voiceLoadMs=$voiceLoadMs synthWaitMs=$synthWaitMs chimeStartMs=$chimeStartMs " +
                    "firstChunkMs=$firstChunkMs chimeToVoiceGapMs=$chimeToVoiceGapMs inferMs=$inferMs playMs=$playMs " +
                    "e2eChimeMs=$e2eChimeMs e2eVoiceMs=$e2eVoiceMs dbAsync=$dbAsync warm=$warm"
            )
        }
    }

    fun logDedupDecision(
        clusterId: Long,
        slot: String,
        paise: Long,
        dir: String,
        npciUtrCount: Int,
        pspRefCount: Int,
        sameSbnKey: Boolean,
        action: String,
        reason: String
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[DedupDecision] clusterId=$clusterId slot=$slot paise=$paise dir=$dir npciUtrCount=$npciUtrCount pspRefCount=$pspRefCount sameSbnKey=$sameSbnKey action=$action reason=$reason"
            )
        }
    }

    fun logOtaUpdate(
        minRemote: Int,
        curVer: Int,
        playAvail: Int,
        mandatory: Boolean,
        type: String,
        result: String,
        recRemote: Int = minRemote,
        availVer: Int = 0,
        mode: String = if (mandatory) "FORCED" else "OPTIONAL",
        autoPrompt: Boolean = true,
        cooldownHrs: Int = 24,
        snoozed: Boolean = false,
        userInit: Boolean = false
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[OtaUpdate] minRemote=$minRemote recRemote=$recRemote curVer=$curVer availVer=$availVer playAvail=$playAvail mode=$mode mandatory=$mandatory autoPrompt=$autoPrompt cooldownHrs=$cooldownHrs snoozed=$snoozed userInit=$userInit type=$type result=$result"
            )
        }
    }

    fun logSystemTts(
        event: String,
        enginePkg: String,
        lang: String,
        avail: String = "",
        detail: String = ""
    ) {
        if (debugEnabled) {
            val availPart = if (avail.isNotEmpty()) " avail=$avail" else ""
            val detailPart = if (detail.isNotEmpty()) " $detail" else ""
            Log.d(TAG, "[SystemTTS] event=$event engine=$enginePkg lang=$lang$availPart$detailPart")
        }
    }

    fun logVoiceEnhancer(
        mode: String,
        sessionId: Int,
        loudnessOk: Boolean,
        limiterOk: Boolean,
        gainMb: Int
    ) {
        if (debugEnabled) {
            Log.d(
                TAG,
                "[VoiceEnhancer] mode=$mode session=$sessionId loudnessOk=$loudnessOk limiterOk=$limiterOk gainMb=$gainMb"
            )
        }
    }

    fun logOemSettingsNav(
        target: String,
        manufacturer: String,
        resolvedPkg: String,
        outcome: String
    ) {
        if (debugEnabled) {
            Log.d(TAG, "[OemSettings] target=$target mfr=$manufacturer pkg=$resolvedPkg outcome=$outcome")
        }
    }

    fun logError(component: String, message: String, error: Throwable?) {
        if (debugEnabled) {
            Log.e(TAG, "[$component] Error: $message", error)
        }
    }
}
