package com.pp.payspeak.core.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.pp.payspeak.utils.DebugLogger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TAG = "PaymentChimePlayer"
private const val DEFAULT_SAMPLE_RATE = 24_000

enum class ChimeSound(val id: String) {
    BELL("bell"),
    COIN("coin"),
    CASH_REGISTER("cash_register"),
    SOFT_DING("soft_ding"),
    NONE("none");

    companion object {
        fun fromId(raw: String?): ChimeSound =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: BELL
    }
}

/**
 * Pure-Kotlin, 100% royalty-free polyphonic notification chime synthesizer & player.
 *
 * Plays a crisp 280–440 ms tone right before every payment voice announcement:
 * 1. Instantly grabs a merchant's attention in a noisy shop (classic soundbox cue)
 * 2. Wakes up idle Bluetooth speakers before the first spoken syllable so speech is never clipped
 */
class PaymentChimePlayer {

    @Volatile
    private var activeTrack: AudioTrack? = null

    fun play(chime: ChimeSound, volume: Float, audioAttributes: AudioAttributes) {
        if (chime == ChimeSound.NONE) return
        val pcm16 = synthesizePcm16(chime, DEFAULT_SAMPLE_RATE, volume)
        if (pcm16.isEmpty()) return

        try {
            val minBuf = AudioTrack.getMinBufferSize(
                DEFAULT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(pcm16.size * 2)

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(DEFAULT_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            activeTrack = track
            try {
                track.write(pcm16, 0, pcm16.size)
                track.play()
                val durationMs = ((pcm16.size.toLong() * 1000L) / DEFAULT_SAMPLE_RATE) + 45L
                Thread.sleep(durationMs)
            } finally {
                runCatching {
                    track.stop()
                    track.release()
                }
                if (activeTrack === track) {
                    activeTrack = null
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error playing payment chime", e)
        }
    }

    fun stop() {
        runCatching {
            activeTrack?.pause()
            activeTrack?.flush()
            activeTrack?.stop()
            activeTrack?.release()
        }
        activeTrack = null
    }

    companion object {
        /**
         * Pure-Kotlin PCM-16 synthesizer (zero external audio files, JVM-testable).
         */
        fun synthesizePcm16(
            chime: ChimeSound,
            sampleRateHz: Int = DEFAULT_SAMPLE_RATE,
            volume: Float = 0.85f
        ): ShortArray {
            if (chime == ChimeSound.NONE) return ShortArray(0)
            val gain = volume.coerceIn(0.05f, 1.0f) * 0.78
            val durationMs = when (chime) {
                ChimeSound.BELL -> 380
                ChimeSound.COIN -> 320
                ChimeSound.CASH_REGISTER -> 440
                ChimeSound.SOFT_DING -> 280
                ChimeSound.NONE -> 0
            }
            val totalSamples = (sampleRateHz * durationMs) / 1000
            val out = DoubleArray(totalSamples)

            when (chime) {
                ChimeSound.BELL -> {
                    // Ascending warm two-tone soundbox chime: C6 (1046.5 Hz) -> G6 (1568 Hz)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 190, freqHz = 1046.5, amp = 0.72, decay = 13.0)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 190, freqHz = 2093.0, amp = 0.22, decay = 20.0)
                    mixTone(out, sampleRateHz, startMs = 115, lenMs = 265, freqHz = 1568.0, amp = 0.80, decay = 9.5)
                    mixTone(out, sampleRateHz, startMs = 115, lenMs = 265, freqHz = 3136.0, amp = 0.20, decay = 16.0)
                }
                ChimeSound.COIN -> {
                    // Bright metallic coin ping: B5 (987.8 Hz) -> E6 (1318.5 Hz) + shimmer
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 110, freqHz = 987.77, amp = 0.70, decay = 24.0)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 110, freqHz = 2963.3, amp = 0.18, decay = 32.0)
                    mixTone(out, sampleRateHz, startMs = 75, lenMs = 245, freqHz = 1318.51, amp = 0.82, decay = 11.5)
                    mixTone(out, sampleRateHz, startMs = 75, lenMs = 245, freqHz = 2637.02, amp = 0.28, decay = 18.0)
                }
                ChimeSound.CASH_REGISTER -> {
                    // Crisp two-step register drawer tap + resonant high brass bell
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 75, freqHz = 784.0, amp = 0.55, decay = 38.0)
                    mixTone(out, sampleRateHz, startMs = 55, lenMs = 80, freqHz = 1174.7, amp = 0.60, decay = 34.0)
                    mixTone(out, sampleRateHz, startMs = 110, lenMs = 330, freqHz = 1760.0, amp = 0.82, decay = 8.5)
                    mixTone(out, sampleRateHz, startMs = 110, lenMs = 330, freqHz = 2637.0, amp = 0.32, decay = 12.0)
                    mixTone(out, sampleRateHz, startMs = 110, lenMs = 330, freqHz = 3520.0, amp = 0.14, decay = 17.0)
                }
                ChimeSound.SOFT_DING -> {
                    // Single warm gentle bell ping: A5 (880 Hz)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 280, freqHz = 880.0, amp = 0.78, decay = 10.5)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 280, freqHz = 1760.0, amp = 0.22, decay = 18.0)
                }
                ChimeSound.NONE -> Unit
            }

            // Smooth 4ms end fade to guarantee zero audio click
            val fadeEnd = min(totalSamples / 6, (sampleRateHz * 4) / 1000)
            for (i in 0 until fadeEnd) {
                val factor = i.toDouble() / fadeEnd.coerceAtLeast(1)
                out[totalSamples - 1 - i] *= factor
            }

            return ShortArray(totalSamples) { idx ->
                val scaled = (out[idx] * gain).coerceIn(-0.98, 0.98)
                (scaled * Short.MAX_VALUE).roundToInt().toShort()
            }
        }

        private fun mixTone(
            buffer: DoubleArray,
            sampleRateHz: Int,
            startMs: Int,
            lenMs: Int,
            freqHz: Double,
            amp: Double,
            decay: Double
        ) {
            val startIdx = (sampleRateHz * startMs) / 1000
            val lenSamples = (sampleRateHz * lenMs) / 1000
            val endIdx = min(buffer.size, startIdx + lenSamples)
            val attackSamples = (sampleRateHz * 3) / 1000 // 3 ms click-free attack
            val twoPiF = 2.0 * PI * freqHz
            for (i in startIdx until endIdx) {
                val localIdx = i - startIdx
                val t = localIdx.toDouble() / sampleRateHz
                val attackEnv = if (localIdx < attackSamples) localIdx.toDouble() / attackSamples.coerceAtLeast(1) else 1.0
                val env = attackEnv * exp(-decay * t)
                buffer[i] += amp * env * sin(twoPiF * t)
            }
        }
    }
}
