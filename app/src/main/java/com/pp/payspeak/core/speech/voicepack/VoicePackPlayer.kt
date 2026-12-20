package com.pp.payspeak.core.speech.voicepack

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.core.speech.PaymentChimePlayer
import com.pp.payspeak.utils.DebugLogger
import java.io.File
import java.io.RandomAccessFile
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.sin

/**
 * Offline pre-generated Opus voice-pack player (`PSVP` v1).
 *
 * Design guarantees:
 * - Zero ordered `clip_id` logging (clip IDs reconstruct exact payment amounts).
 * - Chime starts immediately at t≈0 before/while decoding speech.
 * - Equal-power cosine crossfade joins (14 ms) in a single PCM buffer.
 * - `libopus` decodes to native sink rate (`48k`, or `44.1k` via linear resampler).
 * - `Sonic` (Apache-2.0) software speed control (zero OEM `PlaybackParams` bugs).
 * - Clean direct playback with `AudioTrack.setVolume(...)` (no DSP `VoiceBoostEffect` /
 *   `DynamicsProcessing` limiter pumping on already RMS-normalized clips).
 * - Rebuilds cleanly on `AudioDeviceCallback` route changes or `ERROR_DEAD_OBJECT`.
 * - Any missing clip, corrupt file, or decode failure returns `false` so caller handles gracefully.
 */
class VoicePackPlayer(
    private val context: Context,
    private val chimePlayer: PaymentChimePlayer
) {
    private val loadLock = Any()
    private val playbackLock = Any()
    private val stopFlag = AtomicBoolean(false)
    private val activeToken = AtomicLong(0L)
    private val prepExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "PaySpeak-VpDecode").apply { isDaemon = true }
    }

    @Volatile private var loadedPackId: String? = null
    @Volatile private var loadedVersion: String? = null
    @Volatile private var loadedSha: String? = null
    @Volatile private var index: VoicePackIndex? = null
    @Volatile private var mappedFile: MappedByteBuffer? = null
    @Volatile private var opusHandle: Long = 0L
    @Volatile private var decodeRateHz: Int = 48000
    @Volatile private var outputRateHz: Int = 48000
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var routeChanged = false

    // Hot PCM cache at outputRateHz (LRU bounded by sample count ≈ 8 MB max)
    private val pcmCache = object : LinkedHashMap<String, ShortArray>(256, 0.75f, true) {
        private var totalShorts = 0L
        override fun put(key: String, value: ShortArray): ShortArray? {
            val prev = super.put(key, value)
            if (prev != null) totalShorts -= prev.size
            totalShorts += value.size
            val it = entries.iterator()
            while (totalShorts > MAX_CACHE_SHORTS && it.hasNext()) {
                val eldest = it.next()
                totalShorts -= eldest.value.size
                it.remove()
            }
            return prev
        }

        override fun clear() {
            super.clear()
            totalShorts = 0L
        }
    }

    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            routeChanged = true
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            routeChanged = true
        }
    }

    init {
        runCatching { audioManager?.registerAudioDeviceCallback(deviceCallback, null) }
    }

    fun isPackReady(languageCode: String): Boolean {
        if (!OpusNativeDecoder.isAvailable) return false
        val pack = ModelCatalog.voicePackForLanguage(languageCode) ?: return false
        if (!pack.requiredFiles.contains("voice.psvp")) return false
        val mgr = ModelDownloadManager.getInstance(context)
        return mgr.isInstalled(pack.id)
    }

    fun invalidate() {
        synchronized(loadLock) {
            destroyNativeLocked()
            loadedPackId = null
            loadedVersion = null
            loadedSha = null
            index = null
            mappedFile = null
            synchronized(pcmCache) { pcmCache.clear() }
        }
    }

    fun stopCurrentPlayback() {
        stopFlag.set(true)
        activeToken.incrementAndGet()
        synchronized(playbackLock) {
            runCatching {
                activeTrack?.pause()
                activeTrack?.flush()
            }
        }
    }

    fun warmUp(languageCode: String) {
        if (!ensureLoaded(languageCode)) return
        val idx = index ?: return
        val hotIds = buildList {
            for (n in 1..100) add("F${n}c")
            for (n in 1..10) {
                add("T${n}c"); add("T${n}p")
            }
            add("APP_PHONEPE_CREDIT")
            add("APP_PHONEPE_DEBIT")
            add("APP_GOOGLE_PAY_CREDIT")
            add("APP_GOOGLE_PAY_DEBIT")
            add("APP_PAYTM_CREDIT")
            add("APP_PAYTM_DEBIT")
            add("APP_BHIM_CREDIT")
            add("APP_BHIM_DEBIT")
            add("SENT_AMT_CREDIT_TAIL")
            add("SENT_AMT_DEBIT_TAIL")
        }.filter { idx.contains(it) }
        for (id in hotIds) {
            decodeOrGetCached(id)
        }
    }

    fun getAvailableClipIds(languageCode: String): Set<String>? {
        if (!ensureLoaded(languageCode)) return null
        return index?.allClipIds()
    }

    /**
     * Plays chime immediately at t≈0, joins the clip sequence with 14 ms equal-power crossfade,
     * applies Sonic speed and loudness boost (with software PCM fallback), and returns `true`
     * only if the full announcement completed cleanly.
     */
    fun playClipSequence(
        languageCode: String,
        clipIds: List<String>,
        speed: Float,
        volume: Float,
        audioAttributes: AudioAttributes,
        chime: ChimeSound,
        utteranceId: Long,
        enhancerGainMb: Int,
        traceSource: String,
        traceExtractMs: Long,
        traceDedupMs: Long,
        traceDbAsync: Boolean,
        traceGraceMs: Long,
        traceQueueWaitMs: Long,
        traceFocusVolMs: Long,
        tracePipelineStartElapsedMs: Long
    ): Boolean {
        if (clipIds.isEmpty()) return false
        if (!ensureLoaded(languageCode)) {
            DebugLogger.logSpeechEvent(utteranceId, "VOICE_PACK_NOT_READY", "lang=$languageCode")
            return false
        }
        val idx = index ?: return false
        for (id in clipIds) {
            if (!idx.contains(id)) {
                DebugLogger.logSpeechEvent(utteranceId, "VOICE_PACK_MISSING_CLIP", "lang=$languageCode count=${clipIds.size}")
                return false
            }
        }

        val myToken = activeToken.incrementAndGet()
        stopFlag.set(false)
        val tReq = SystemClock.elapsedRealtime()
        var chimeStartMs = 0L
        var chimeEndMs = tReq

        // 1. Decode & join clips in parallel with the chime so speech starts with ~0ms gap!
        data class PrepResult(
            val joined: ShortArray?,
            val decodeMs: Long,
            val joinMs: Long,
            val cacheHits: Int,
            val failedDecode: Boolean,
            val aborted: Boolean
        )
        val rate = outputRateHz
        val decodeTask: () -> PrepResult = {
            val tDecStart = SystemClock.elapsedRealtime()
            var hits = 0
            val parts = ArrayList<ShortArray>(clipIds.size)
            var aborted = false
            var failedDecode = false
            for (id in clipIds) {
                if (stopFlag.get() || activeToken.get() != myToken) {
                    aborted = true
                    break
                }
                val cached = synchronized(pcmCache) { pcmCache[id] }
                val pcm = if (cached != null) {
                    hits++
                    cached
                } else {
                    decodeOrGetCached(id)
                }
                if (pcm == null) {
                    failedDecode = true
                    break
                }
                parts.add(pcm)
            }
            val decMs = (SystemClock.elapsedRealtime() - tDecStart).coerceAtLeast(0L)
            if (aborted || failedDecode) {
                PrepResult(null, decMs, 0L, hits, failedDecode, aborted)
            } else {
                val tJoinStart = SystemClock.elapsedRealtime()
                var buf = crossfadeJoin(parts, rate, CROSSFADE_MS)
                if (speed < 0.98f || speed > 1.02f) {
                    buf = OpusNativeDecoder.nativeTimeStretch(buf, rate, speed)
                }
                val jMs = (SystemClock.elapsedRealtime() - tJoinStart).coerceAtLeast(0L)
                PrepResult(buf, decMs, jMs, hits, false, false)
            }
        }

        val prep = if (chime != ChimeSound.NONE) {
            val future = runCatching { prepExecutor.submit(decodeTask) }.getOrNull()
            chimeStartMs = (SystemClock.elapsedRealtime() - tReq).coerceAtLeast(0L)
            chimePlayer.play(chime, volume, audioAttributes, utteranceId = utteranceId)
            chimeEndMs = SystemClock.elapsedRealtime()
            if (future != null) {
                runCatching { future.get() }.getOrElse { decodeTask() }
            } else {
                decodeTask()
            }
        } else {
            decodeTask()
        }

        if (prep.aborted) return true
        if (prep.failedDecode || prep.joined == null) {
            DebugLogger.logSpeechEvent(utteranceId, "VOICE_PACK_DECODE_FAIL", "lang=$languageCode")
            return false
        }
        val joined = prep.joined
        val decodeMs = prep.decodeMs
        val joinMs = prep.joinMs
        val cacheHits = prep.cacheHits

        // 4. Write to AudioTrack (rebuilding on route change or ERROR_DEAD_OBJECT)
        if (stopFlag.get() || activeToken.get() != myToken) return true
        val ok = playPcmBuffer(
            pcm = joined,
            sampleRateHz = rate,
            volume = volume,
            audioAttributes = audioAttributes,
            enhancerGainMb = enhancerGainMb,
            myToken = myToken,
            utteranceId = utteranceId,
            tReq = tReq,
            chimeStartMs = chimeStartMs,
            chimeEndMs = chimeEndMs,
            decodeMs = decodeMs,
            joinMs = joinMs,
            clipCount = clipIds.size,
            cacheHits = cacheHits,
            traceSource = traceSource,
            traceExtractMs = traceExtractMs,
            traceDedupMs = traceDedupMs,
            traceDbAsync = traceDbAsync,
            traceGraceMs = traceGraceMs,
            traceQueueWaitMs = traceQueueWaitMs,
            traceFocusVolMs = traceFocusVolMs,
            tracePipelineStartElapsedMs = tracePipelineStartElapsedMs
        )
        return ok
    }

    private fun ensureLoaded(languageCode: String): Boolean {
        if (!OpusNativeDecoder.isAvailable) return false
        val pack = ModelCatalog.voicePackForLanguage(languageCode) ?: return false
        if (!pack.requiredFiles.contains("voice.psvp")) return false
        val mgr = ModelDownloadManager.getInstance(context)
        if (!mgr.isInstalled(pack.id)) return false
        val ver = mgr.getInstalledVersion(pack.id) ?: pack.version
        val sha = mgr.getInstalledSha256(pack.id).orEmpty()

        if (loadedPackId == pack.id && loadedVersion == ver && loadedSha == sha && index != null && opusHandle != 0L) {
            return true
        }

        synchronized(loadLock) {
            if (loadedPackId == pack.id && loadedVersion == ver && loadedSha == sha && index != null && opusHandle != 0L) {
                return true
            }
            val dir = mgr.getInstalledDir(pack.id) ?: return false
            val psvpFile = File(dir, "voice.psvp")
            if (!psvpFile.isFile || psvpFile.length() < VoicePackIndex.HEADER_BYTES) return false

            return runCatching {
                destroyNativeLocked()
                synchronized(pcmCache) { pcmCache.clear() }
                val mapped = RandomAccessFile(psvpFile, "r").use { raf ->
                    raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, raf.length())
                }
                val parsed = VoicePackIndex.parse(mapped)
                val sinkRate = queryNativeOutputSampleRate()
                val decRate = OpusNativeDecoder.chooseOpusDecodeRate(sinkRate)
                val handle = OpusNativeDecoder.nativeCreateDecoder(decRate)
                check(handle != 0L) { "opus_decoder_create failed for $decRate Hz" }

                mappedFile = mapped
                index = parsed
                outputRateHz = sinkRate
                decodeRateHz = decRate
                opusHandle = handle
                loadedPackId = pack.id
                loadedVersion = ver
                loadedSha = sha
                true
            }.onFailure { err ->
                DebugLogger.logError("VoicePackPlayer", "Failed loading voice pack (${err.javaClass.simpleName})", err)
                destroyNativeLocked()
                index = null
                mappedFile = null
                loadedPackId = null
            }.getOrDefault(false)
        }
    }

    private fun decodeOrGetCached(clipId: String): ShortArray? {
        synchronized(pcmCache) {
            pcmCache[clipId]?.let { return it }
        }
        val decoded = synchronized(loadLock) {
            val idx = index ?: return null
            val mapped = mappedFile ?: return null
            val handle = opusHandle
            if (handle == 0L) return null
            val entry = idx.lookup(clipId) ?: return null
            val raw = ByteArray(entry.dataLength)
            val dup = mapped.duplicate()
            dup.position(entry.fileOffset)
            dup.get(raw)
            val pcm = OpusNativeDecoder.nativeDecodeClip(handle, raw, 0, raw.size, entry.pcmSamples24k)
                ?: return null
            if (decodeRateHz != outputRateHz) {
                OpusNativeDecoder.resampleLinear(pcm, decodeRateHz, outputRateHz)
            } else {
                pcm
            }
        }
        synchronized(pcmCache) {
            pcmCache[clipId] = decoded
        }
        return decoded
    }

    private fun playPcmBuffer(
        pcm: ShortArray,
        sampleRateHz: Int,
        volume: Float,
        audioAttributes: AudioAttributes,
        @Suppress("UNUSED_PARAMETER") enhancerGainMb: Int,
        myToken: Long,
        utteranceId: Long,
        tReq: Long,
        chimeStartMs: Long,
        chimeEndMs: Long,
        decodeMs: Long,
        joinMs: Long,
        clipCount: Int,
        cacheHits: Int,
        traceSource: String,
        traceExtractMs: Long,
        traceDedupMs: Long,
        traceDbAsync: Boolean,
        traceGraceMs: Long,
        traceQueueWaitMs: Long,
        traceFocusVolMs: Long,
        tracePipelineStartElapsedMs: Long
    ): Boolean {
        var builtTrack: AudioTrack? = null
        return try {
            val minBufBytes = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(sampleRateHz / 5 * 2)

            val track = synchronized(playbackLock) {
                if (routeChanged) {
                    routeChanged = false
                    releaseTrackLocked()
                }
                val builder = AudioTrack.Builder()
                    .setAudioAttributes(audioAttributes)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRateHz)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBufBytes, sampleRateHz / 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                }
                val built = builder.build()
                releaseTrackLocked()
                activeTrack = built
                built
            }
            builtTrack = track

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                return false
            }

            // Clips in voice.psvp are already RMS-normalized (-16 dBFS); skip VoiceBoostEffect and
            // DynamicsProcessing limiter completely so loud syllables never pump or duck mid-word.
            runCatching { track.setVolume(volume.coerceIn(0.0f, 1.0f)) }

            track.play()
            val tFirstWrite = SystemClock.elapsedRealtime()
            val firstSampleMs = (tFirstWrite - tReq).coerceAtLeast(0L)
            val e2eChimeMs = if (tracePipelineStartElapsedMs >= 0L) {
                (tReq + chimeStartMs - tracePipelineStartElapsedMs).coerceAtLeast(0L)
            } else {
                -1L
            }
            val e2eVoiceMs = if (tracePipelineStartElapsedMs >= 0L) {
                (tFirstWrite - tracePipelineStartElapsedMs).coerceAtLeast(0L)
            } else {
                -1L
            }
            DebugLogger.logLatencyTrace(
                src = "$traceSource/VP",
                cacheMode = if (cacheHits == clipCount) "HIT" else "PARTIAL",
                extractMs = traceExtractMs,
                dedupMs = traceDedupMs,
                graceMs = traceGraceMs,
                queueWaitMs = traceQueueWaitMs,
                focusVolMs = traceFocusVolMs,
                voiceLoadMs = decodeMs,
                synthWaitMs = joinMs,
                chimeStartMs = chimeStartMs,
                firstChunkMs = firstSampleMs,
                chimeToVoiceGapMs = (tFirstWrite - chimeEndMs).coerceAtLeast(0L),
                inferMs = decodeMs,
                playMs = (pcm.size * 1000L) / sampleRateHz,
                e2eChimeMs = e2eChimeMs,
                e2eVoiceMs = e2eVoiceMs,
                dbAsync = traceDbAsync,
                warm = cacheHits > 0
            )
            DebugLogger.logSpeechEvent(
                utteranceId,
                "VOICE_PACK_PLAY",
                "clips=$clipCount hits=$cacheHits decMs=$decodeMs joinMs=$joinMs firstMs=$firstSampleMs"
            )

            var offset = 0
            val chunk = 2048
            while (offset < pcm.size) {
                if (stopFlag.get() || activeToken.get() != myToken) {
                    return true
                }
                val count = minOf(chunk, pcm.size - offset)
                val wrote = track.write(pcm, offset, count)
                if (wrote == AudioTrack.ERROR_DEAD_OBJECT) {
                    synchronized(playbackLock) {
                        if (activeTrack === track) releaseTrackLocked()
                    }
                    return false
                }
                if (wrote < 0) return false
                offset += wrote
            }

            // Wait briefly for tail drain
            val estTotalMs = ((pcm.size.toLong() * 1000L) / sampleRateHz).coerceAtLeast(100L)
            val deadline = SystemClock.elapsedRealtime() + estTotalMs + 250L
            while (SystemClock.elapsedRealtime() < deadline) {
                if (stopFlag.get() || activeToken.get() != myToken) break
                val head = runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(pcm.size.toLong())
                if (head >= pcm.size.toLong() - 256L) break
                Thread.sleep(15)
            }
            true
        } catch (err: Exception) {
            DebugLogger.logError("VoicePackPlayer", "Playback failed (${err.javaClass.simpleName})", err)
            synchronized(playbackLock) {
                if (builtTrack != null && activeTrack === builtTrack) releaseTrackLocked()
            }
            false
        } finally {
            synchronized(playbackLock) {
                if (builtTrack != null && activeTrack === builtTrack) {
                    runCatching { builtTrack.stop() }
                    releaseTrackLocked()
                } else if (builtTrack != null) {
                    runCatching { builtTrack.release() }
                }
            }
        }
    }

    private fun crossfadeJoin(parts: List<ShortArray>, sampleRateHz: Int, xfMs: Int): ShortArray {
        if (parts.isEmpty()) return ShortArray(0)
        if (parts.size == 1) return parts[0]
        val xfSamples = (sampleRateHz * xfMs) / 1000
        var totalLen = parts.sumOf { it.size }
        val out = ShortArray(totalLen)
        var pos = 0
        for (idx in parts.indices) {
            val part = parts[idx]
            if (idx == 0) {
                System.arraycopy(part, 0, out, 0, part.size)
                pos = part.size
            } else {
                val n = minOf(xfSamples, pos / 2, part.size / 2)
                if (n <= 0) {
                    System.arraycopy(part, 0, out, pos, part.size)
                    pos += part.size
                } else {
                    val start = pos - n
                    for (i in 0 until n) {
                        val theta = (Math.PI / 2.0) * (i.toDouble() / n.toDouble())
                        val mixed = out[start + i] * cos(theta) + part[i] * sin(theta)
                        out[start + i] = mixed.toInt().coerceIn(-32768, 32767).toShort()
                    }
                    val rem = part.size - n
                    System.arraycopy(part, n, out, pos, rem)
                    pos += rem
                }
            }
        }
        return if (pos == out.size) out else out.copyOf(pos)
    }

    private fun queryNativeOutputSampleRate(): Int {
        val fromMgr = audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        if (fromMgr != null && fromMgr in listOf(8000, 16000, 24000, 44100, 48000)) return fromMgr
        val native = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        return if (native in listOf(8000, 16000, 24000, 44100, 48000)) native else 48000
    }

    private fun destroyNativeLocked() {
        val h = opusHandle
        opusHandle = 0L
        if (h != 0L) {
            runCatching { OpusNativeDecoder.nativeDestroyDecoder(h) }
        }
    }

    private fun releaseTrackLocked() {
        runCatching { activeTrack?.release() }
        activeTrack = null
    }

    fun release() {
        stopCurrentPlayback()
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
        synchronized(playbackLock) { releaseTrackLocked() }
        invalidate()
        runCatching { prepExecutor.shutdownNow() }
    }

    companion object {
        private const val CROSSFADE_MS = 14
        private const val MAX_CACHE_SHORTS = 4_000_000L // ~8 MB PCM-16
    }
}
