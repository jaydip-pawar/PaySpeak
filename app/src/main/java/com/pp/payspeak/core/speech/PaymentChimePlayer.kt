package com.pp.payspeak.core.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.pp.payspeak.utils.DebugLogger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

private const val TAG = "PaymentChimePlayer"
private const val DEFAULT_SAMPLE_RATE = 24_000
private const val CHIME_CHUNK_SHORTS = 2048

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
 * Pure-Kotlin, 100% royalty-free studio foley & polyphonic notification chime synthesizer.
 *
 * Each chime has a completely distinct physical acoustic signature matching its name:
 * - [ChimeSound.BELL]: Resonant brass Indian shop/temple bell (true inharmonic bell partials + shimmer)
 * - [ChimeSound.COIN]: Metallic rupee coin dropping & bouncing 4 times on a counter with bright clink
 * - [ChimeSound.CASH_REGISTER]: Mechanical "KA-CHING!" drawer slide + ratchet clicks + bright till bell
 * - [ChimeSound.SOFT_DING]: Warm wooden marimba 3-note gentle major arpeggio
 */
class PaymentChimePlayer {

    private val trackLock = Any()
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeUtteranceId: Long = 0L
    private val stopCutoffId = AtomicLong(0L)
    private val cancelled = AtomicBoolean(false)

    fun play(
        chime: ChimeSound,
        volume: Float,
        audioAttributes: AudioAttributes,
        utteranceId: Long = 0L
    ) {
        if (chime == ChimeSound.NONE) return
        if (utteranceId > 0L && utteranceId <= stopCutoffId.get()) return
        if (utteranceId == 0L) cancelled.set(false)
        val isAborted = {
            if (utteranceId > 0L) utteranceId <= stopCutoffId.get() else cancelled.get()
        }
        val chimePcm = synthesizePcm16(chime, DEFAULT_SAMPLE_RATE, volume)
        if (chimePcm.isEmpty() || isAborted()) return

        // Add 8ms lead pad + 45ms tail drain so onset stays crisp without adding latency
        val lead = ShortArray((DEFAULT_SAMPLE_RATE * 8) / 1000)
        val tail = ShortArray((DEFAULT_SAMPLE_RATE * 45) / 1000)
        val full = ShortArray(lead.size + chimePcm.size + tail.size)
        System.arraycopy(chimePcm, 0, full, lead.size, chimePcm.size)

        val minBuf = AudioTrack.getMinBufferSize(
            DEFAULT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(DEFAULT_SAMPLE_RATE / 5 * 2)

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(DEFAULT_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val bufBytes = max(minBuf * 2, CHIME_CHUNK_SHORTS * 4)
        val track = createChimeTrackSafe(audioAttributes, audioFormat, bufBytes) ?: return

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return
        }

        synchronized(trackLock) {
            if (isAborted()) {
                runCatching { track.release() }
                return
            }
            activeTrack = track
            activeUtteranceId = utteranceId
        }

        val prevPrio = Process.getThreadPriority(Process.myTid())
        var writtenTotal = 0
        val t0 = System.currentTimeMillis()
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            track.play()
            var offset = 0
            while (offset < full.size && !isAborted()) {
                val n = min(CHIME_CHUNK_SHORTS, full.size - offset)
                val w = track.write(full, offset, n, AudioTrack.WRITE_BLOCKING)
                if (w <= 0) break
                offset += w
                writtenTotal += w
            }
            if (!isAborted() && writtenTotal > 0) {
                runCatching { track.stop() }
                val expectedMs = (writtenTotal.toLong() * 1000L) / DEFAULT_SAMPLE_RATE
                val deadline = t0 + expectedMs + 450L
                while (!isAborted() && System.currentTimeMillis() < deadline) {
                    val head = runCatching { track.playbackHeadPosition }.getOrDefault(writtenTotal)
                    if (head >= writtenTotal - (DEFAULT_SAMPLE_RATE / 40)) break
                    try { Thread.sleep(20L) } catch (_: InterruptedException) { break }
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error playing payment chime", e)
        } finally {
            runCatching { Process.setThreadPriority(prevPrio) }
            synchronized(trackLock) {
                if (activeTrack === track) {
                    activeTrack = null
                    activeUtteranceId = 0L
                }
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.stop()
                track.release()
            }
        }
    }

    /** Pre-computes and caches the normalized chime waveform so the first payment plays instantly. */
    fun preWarm(chime: ChimeSound) {
        if (chime == ChimeSound.NONE) return
        val cacheKey = "${chime.id}_$DEFAULT_SAMPLE_RATE"
        normalizedWaveCache.computeIfAbsent(cacheKey) {
            synthesizeNormalizedDoubleWave(chime, DEFAULT_SAMPLE_RATE)
        }
    }

    /** Marks chimes up to [upToUtteranceId] as cancelled in O(1) without blocking Binder IPC. */
    fun markStoppedUpTo(upToUtteranceId: Long) {
        stopCutoffId.updateAndGet { prev -> maxOf(prev, upToUtteranceId) }
        if (upToUtteranceId == Long.MAX_VALUE) {
            cancelled.set(true)
        }
    }

    /** Stops the currently active chime AudioTrack if its utteranceId is `<= upToUtteranceId`. */
    fun stop(upToUtteranceId: Long = Long.MAX_VALUE) {
        markStoppedUpTo(upToUtteranceId)
        val t = synchronized(trackLock) {
            val cur = activeTrack
            val curId = activeUtteranceId
            if (cur != null && (upToUtteranceId == Long.MAX_VALUE || curId in 1L..upToUtteranceId)) {
                cur
            } else {
                null
            }
        }
        if (t != null) {
            runCatching {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                t.flush()
                t.stop()
            }
        }
    }

    private fun createChimeTrackSafe(
        audioAttributes: AudioAttributes,
        audioFormat: AudioFormat,
        bufferSizeBytes: Int
    ): AudioTrack? {
        // Prefer low-latency; fall back to PERFORMANCE_MODE_NONE for budget Android 8-11 ROMs / Bluetooth.
        val fastTrack = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        }.getOrNull()
        if (fastTrack != null && fastTrack.state == AudioTrack.STATE_INITIALIZED) {
            return fastTrack
        }
        runCatching { fastTrack?.release() }
        return runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                .build()
        }.onFailure { DebugLogger.logError(TAG, "Error creating chime AudioTrack", it) }.getOrNull()
    }

    companion object {
        private val normalizedWaveCache = java.util.concurrent.ConcurrentHashMap<String, DoubleArray>()

        /**
         * Pure-Kotlin studio PCM-16 synthesizer (zero external audio files, JVM-testable).
         * Caches the immutable normalized waveform per `(chime, sampleRateHz)` so repeated
         * announcements scale to PCM-16 in <1ms with zero trig/exp recomputation.
         */
        fun synthesizePcm16(
            chime: ChimeSound,
            sampleRateHz: Int = DEFAULT_SAMPLE_RATE,
            volume: Float = 0.85f
        ): ShortArray {
            if (chime == ChimeSound.NONE) return ShortArray(0)
            val gain = volume.coerceIn(0.05f, 1.0f) * 0.88
            val cacheKey = "${chime.id}_$sampleRateHz"
            val shaped = normalizedWaveCache.computeIfAbsent(cacheKey) {
                synthesizeNormalizedDoubleWave(chime, sampleRateHz)
            }
            return ShortArray(shaped.size) { idx ->
                val scaled = (shaped[idx] * gain).coerceIn(-0.98, 0.98)
                (scaled * Short.MAX_VALUE).roundToInt().toShort()
            }
        }

        private fun synthesizeNormalizedDoubleWave(chime: ChimeSound, sampleRateHz: Int): DoubleArray {
            val durationMs = when (chime) {
                ChimeSound.BELL -> 520
                ChimeSound.COIN -> 540
                ChimeSound.CASH_REGISTER -> 560
                ChimeSound.SOFT_DING -> 460
                ChimeSound.NONE -> 0
            }
            val totalSamples = (sampleRateHz * durationMs) / 1000
            val out = DoubleArray(totalSamples)

            when (chime) {
                ChimeSound.BELL -> {
                    // Authentic resonant brass Indian shop/temple bell:
                    // Inharmonic brass overtone ratios (1.0, 2.0, 2.756, 3.92, 5.404) + gentle warm beating shimmer
                    val f0 = 740.0 // F#5 rich brass bell fundamental
                    mixBellStrike(out, sampleRateHz, startMs = 0, lenMs = 520, f0 = f0, amp = 0.72)
                    // Subtle warm harmonic shimmer detuned by +2.2 Hz for real metal resonance
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 500, freqHz = f0 + 2.2, amp = 0.24, decay = 5.5, attackMs = 2)
                    // Bright metallic clapper strike transient (first 12ms)
                    mixNoiseBurst(out, sampleRateHz, startMs = 0, lenMs = 14, amp = 0.22, seed = 101, hpCutoff = 0.72)
                }

                ChimeSound.COIN -> {
                    // Authentic metallic Indian coin dropping & bouncing 4 times on a counter!
                    // Accelerating physics bounce timings: 0ms, 95ms, 165ms, 215ms + final bright spin ring
                    val bounces = listOf(
                        Triple(0, 120, 0.75),
                        Triple(95, 110, 0.62),
                        Triple(165, 100, 0.50),
                        Triple(215, 325, 0.85) // final settle & bright metallic coin shimmer
                    )
                    for ((idx, b) in bounces.withIndex()) {
                        val (startMs, lenMs, amp) = b
                        val pitchShift = 1.0 + idx * 0.045
                        // Metallic coin modes (high inharmonic frequencies 2.8 kHz – 7.8 kHz)
                        mixTone(out, sampleRateHz, startMs, lenMs, freqHz = 2890.0 * pitchShift, amp = 0.42 * amp, decay = if (idx == 3) 9.5 else 28.0, attackMs = 1)
                        mixTone(out, sampleRateHz, startMs, lenMs, freqHz = 4340.0 * pitchShift, amp = 0.36 * amp, decay = if (idx == 3) 12.0 else 34.0, attackMs = 1)
                        mixTone(out, sampleRateHz, startMs, lenMs, freqHz = 5980.0 * pitchShift, amp = 0.28 * amp, decay = if (idx == 3) 15.0 else 42.0, attackMs = 1)
                        mixTone(out, sampleRateHz, startMs, min(lenMs, 75), freqHz = 7620.0 * pitchShift, amp = 0.18 * amp, decay = 48.0, attackMs = 1)
                        // Sharp coin-on-counter metallic click transient
                        mixNoiseBurst(out, sampleRateHz, startMs, lenMs = 9, amp = 0.35 * amp, seed = 200 + idx * 37, hpCutoff = 0.80)
                    }
                }

                ChimeSound.CASH_REGISTER -> {
                    // Authentic mechanical shop till "KA-CHING!"
                    // Part 1 ("KA-"): 0..135ms mechanical drawer ratchet + metallic slide noise sweep
                    mixNoiseBurst(out, sampleRateHz, startMs = 0, lenMs = 45, amp = 0.42, seed = 301, hpCutoff = 0.55)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 38, freqHz = 420.0, amp = 0.35, decay = 55.0, attackMs = 1)
                    mixNoiseBurst(out, sampleRateHz, startMs = 52, lenMs = 75, amp = 0.48, seed = 309, hpCutoff = 0.68)
                    mixTone(out, sampleRateHz, startMs = 58, lenMs = 45, freqHz = 680.0, amp = 0.32, decay = 45.0, attackMs = 1)
                    // Part 2 ("-CHING!"): 130..560ms bright sparkling brass cash-register bell strike
                    val bellStart = 130
                    val bellLen = 430
                    mixNoiseBurst(out, sampleRateHz, startMs = bellStart, lenMs = 14, amp = 0.34, seed = 377, hpCutoff = 0.82)
                    mixTone(out, sampleRateHz, bellStart, bellLen, freqHz = 2093.0, amp = 0.58, decay = 6.2, attackMs = 1) // C7
                    mixTone(out, sampleRateHz, bellStart, bellLen, freqHz = 2098.5, amp = 0.22, decay = 6.5, attackMs = 1) // metallic beat
                    mixTone(out, sampleRateHz, bellStart, bellLen, freqHz = 3136.0, amp = 0.34, decay = 8.5, attackMs = 1) // G7
                    mixTone(out, sampleRateHz, bellStart, bellLen, freqHz = 4186.0, amp = 0.24, decay = 11.5, attackMs = 1) // C8
                    mixTone(out, sampleRateHz, bellStart, 220, freqHz = 5840.0, amp = 0.16, decay = 18.0, attackMs = 1)
                }

                ChimeSound.SOFT_DING -> {
                    // Warm, calm wooden marimba / Rhodes 3-note gentle major chord bloom (C5 -> E5 -> G5)
                    // Pure warm lower fundamentals with soft 8ms attack and zero harsh metallic highs
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 300, freqHz = 523.25, amp = 0.55, decay = 8.5, attackMs = 8)
                    mixTone(out, sampleRateHz, startMs = 0, lenMs = 150, freqHz = 1046.5, amp = 0.10, decay = 18.0, attackMs = 8)
                    mixTone(out, sampleRateHz, startMs = 65, lenMs = 310, freqHz = 659.25, amp = 0.52, decay = 8.0, attackMs = 8)
                    mixTone(out, sampleRateHz, startMs = 130, lenMs = 330, freqHz = 783.99, amp = 0.56, decay = 7.2, attackMs = 8)
                    mixTone(out, sampleRateHz, startMs = 130, lenMs = 180, freqHz = 1567.98, amp = 0.08, decay = 16.0, attackMs = 8)
                }

                ChimeSound.NONE -> Unit
            }

            // Smooth 8ms raised-cosine end fade to guarantee zero audio click
            val fadeEnd = min(totalSamples / 5, (sampleRateHz * 8) / 1000)
            for (i in 0 until fadeEnd) {
                val factor = 0.5 * (1.0 - cos(PI * i / fadeEnd.coerceAtLeast(1)))
                out[totalSamples - 1 - i] *= factor
            }

            // Normalize peak smoothly via soft tanh limiter so every chime has crisp, balanced loudness
            var peak = 0.0
            for (s in out) {
                val a = kotlin.math.abs(s)
                if (a > peak) peak = a
            }
            val norm = if (peak > 1e-4) (0.92 / peak) else 1.0
            val denom = tanh(1.15)
            return DoubleArray(totalSamples) { idx ->
                tanh(out[idx] * norm * 1.15) / denom
            }
        }

        private fun mixBellStrike(
            buffer: DoubleArray,
            sampleRateHz: Int,
            startMs: Int,
            lenMs: Int,
            f0: Double,
            amp: Double
        ) {
            // Real brass bell inharmonic partial series
            mixTone(buffer, sampleRateHz, startMs, lenMs, f0 * 1.000, amp * 0.68, decay = 5.2, attackMs = 2)
            mixTone(buffer, sampleRateHz, startMs, lenMs, f0 * 2.000, amp * 0.44, decay = 7.8, attackMs = 2)
            mixTone(buffer, sampleRateHz, startMs, lenMs, f0 * 2.756, amp * 0.30, decay = 10.5, attackMs = 1)
            mixTone(buffer, sampleRateHz, startMs, min(lenMs, 340), f0 * 3.920, amp * 0.18, decay = 14.5, attackMs = 1)
            mixTone(buffer, sampleRateHz, startMs, min(lenMs, 220), f0 * 5.404, amp * 0.11, decay = 21.0, attackMs = 1)
        }

        private fun mixTone(
            buffer: DoubleArray,
            sampleRateHz: Int,
            startMs: Int,
            lenMs: Int,
            freqHz: Double,
            amp: Double,
            decay: Double,
            attackMs: Int = 3
        ) {
            val startIdx = (sampleRateHz * startMs) / 1000
            val lenSamples = (sampleRateHz * lenMs) / 1000
            val endIdx = min(buffer.size, startIdx + lenSamples)
            val attackSamples = max(1, (sampleRateHz * attackMs) / 1000)
            val twoPiF = 2.0 * PI * freqHz
            for (i in startIdx until endIdx) {
                val localIdx = i - startIdx
                val t = localIdx.toDouble() / sampleRateHz
                val attackEnv = if (localIdx < attackSamples) localIdx.toDouble() / attackSamples else 1.0
                val env = attackEnv * exp(-decay * t)
                buffer[i] += amp * env * sin(twoPiF * t)
            }
        }

        private fun mixNoiseBurst(
            buffer: DoubleArray,
            sampleRateHz: Int,
            startMs: Int,
            lenMs: Int,
            amp: Double,
            seed: Int,
            hpCutoff: Double
        ) {
            val startIdx = (sampleRateHz * startMs) / 1000
            val lenSamples = max(1, (sampleRateHz * lenMs) / 1000)
            val endIdx = min(buffer.size, startIdx + lenSamples)
            var state = seed.toLong() * 6364136223846793005L + 1442695040888963407L
            var prevIn = 0.0
            var prevOut = 0.0
            for (i in startIdx until endIdx) {
                state = state * 6364136223846793005L + 1442695040888963407L
                val white = ((state ushr 33).toInt() / 2147483648.0) - 1.0
                // 1st-order high-pass filter gives crisp metallic/mechanical texture
                val hp = hpCutoff * (prevOut + white - prevIn)
                prevIn = white
                prevOut = hp
                val frac = (i - startIdx).toDouble() / lenSamples
                val env = sin(PI * frac) * exp(-3.5 * frac)
                buffer[i] += amp * env * hp
            }
        }
    }
}
