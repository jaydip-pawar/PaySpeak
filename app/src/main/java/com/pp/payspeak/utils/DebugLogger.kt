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

    fun logError(component: String, message: String, error: Throwable?) {
        if (debugEnabled) {
            Log.e(TAG, "[$component] Error: $message", error)
        }
    }
}
