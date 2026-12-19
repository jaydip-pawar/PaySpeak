package com.pp.payspeak.core.speech

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.pp.payspeak.utils.DebugLogger

/**
 * OS-level DSP voice booster & speaker-protection limiter for PaySpeak announcements.
 *
 * Attaches strictly to PaySpeak's dedicated `AudioTrack` (`audioSessionId > 0`) — never uses the
 * deprecated global output mix (`sessionId == 0`, blocked/warned on Android 14–16 and unsafe for
 * other apps). Combines `LoudnessEnhancer` (+3..+15 dB makeup gain) with an API 28+
 * `DynamicsProcessing` soft-knee limiter (-1.0 dB threshold, 12:1 ratio) so boosted shop-floor
 * alerts stay loud & crisp without speaker clipping.
 */
class VoiceBoostEffect private constructor(
    val mode: String,
    val sessionId: Int,
    private val loudnessEnhancer: LoudnessEnhancer?,
    private val dynamicsProcessing: DynamicsProcessing?,
    val loudnessOk: Boolean,
    val limiterOk: Boolean,
    val appliedGainMb: Int
) : AutoCloseable {

    override fun close() {
        runCatching {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        }
        runCatching {
            dynamicsProcessing?.enabled = false
            dynamicsProcessing?.release()
        }
    }

    companion object {
        fun attach(
            sessionId: Int,
            gainMb: Int,
            modeLabel: String,
            channelCount: Int = 1
        ): VoiceBoostEffect {
            // API 26-27 lacks DynamicsProcessing limiter; cap gain at +6 dB to protect phone speakers.
            val rawClampedMb = WavPcmParser.clampGainMb(gainMb)
            val clampedMb = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                minOf(rawClampedMb, 600)
            } else {
                rawClampedMb
            }
            if (clampedMb <= 0 || sessionId <= 0) {
                return VoiceBoostEffect("NONE", sessionId, null, null, false, false, 0)
            }

            var loudness: LoudnessEnhancer? = null
            var loudnessOk = false
            runCatching {
                val le = LoudnessEnhancer(sessionId)
                le.setTargetGain(clampedMb)
                le.enabled = true
                loudness = le
                loudnessOk = true
            }.onFailure { err ->
                DebugLogger.logError("VoiceBoostEffect", "LoudnessEnhancer unavailable (${err.javaClass.simpleName})", err)
            }

            var dynamics: DynamicsProcessing? = null
            var limiterOk = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        /* channelCount = */ channelCount.coerceIn(1, 2),
                        /* preEqInUse = */ false, /* preEqBandCount = */ 0,
                        /* mbcInUse = */ false, /* mbcBandCount = */ 0,
                        /* postEqInUse = */ false, /* postEqBandCount = */ 0,
                        /* limiterInUse = */ true
                    ).build()
                    val limiter = DynamicsProcessing.Limiter(
                        /* inUse = */ true,
                        /* enabled = */ true,
                        /* linkGroup = */ 0,
                        /* attackTime = */ 1.0f,
                        /* releaseTime = */ 55.0f,
                        /* ratio = */ 12.0f,
                        /* threshold = */ -1.0f,
                        /* postGain = */ 0.0f
                    )
                    config.setLimiterAllChannelsTo(limiter)
                    // Avoid double-stacking gain: only push DynamicsProcessing inputGain if LoudnessEnhancer failed
                    config.setInputGainAllChannelsTo(if (loudnessOk) 0.0f else WavPcmParser.gainMbToDb(clampedMb))

                    val dp = DynamicsProcessing(0, sessionId, config)
                    dp.enabled = true
                    dynamics = dp
                    limiterOk = true
                }.onFailure { err ->
                    DebugLogger.logError("VoiceBoostEffect", "DynamicsProcessing unavailable (${err.javaClass.simpleName})", err)
                }
            }

            val effectiveMode = if (loudnessOk || limiterOk) modeLabel else "${modeLabel}_UNAVAILABLE"
            DebugLogger.logVoiceEnhancer(
                mode = effectiveMode,
                sessionId = sessionId,
                loudnessOk = loudnessOk,
                limiterOk = limiterOk,
                gainMb = clampedMb
            )
            return VoiceBoostEffect(
                mode = effectiveMode,
                sessionId = sessionId,
                loudnessEnhancer = loudness,
                dynamicsProcessing = dynamics,
                loudnessOk = loudnessOk,
                limiterOk = limiterOk,
                appliedGainMb = if (loudnessOk || limiterOk) clampedMb else 0
            )
        }
    }
}
