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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Offline pre-generated Opus voice-pack player (`PSVP` v1).
 *
 * Design guarantees:
 * - Zero ordered `clip_id` logging (clip IDs reconstruct exact payment amounts).
 * - Chime starts immediately at t≈0 before/while decoding speech.
 * - Equal-power cosine fade-out/in (6 ms) + natural clause silence pauses (55 ms / 110 ms).
 * - `libopus` decodes to native sink rate (`48k`, or `44.1k` via linear resampler).
 * - `Sonic` (Apache-2.0) software speed control (quality=1, zero OEM `PlaybackParams` bugs).
 * - Safe stateless software PCM makeup gain + C1-continuous soft `tanh` limiter (zero HAL
 *   `LoudnessEnhancer` / `DynamicsProcessing` envelope pumping on RMS-normalized clips).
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
    private val livePlaybackCount = AtomicInteger(0)
    @Volatile private var released = false
    @Volatile private var warmedPackKey: String? = null
    private val prepExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "PaySpeak-VpDecode").apply { isDaemon = true }
    }

    @Volatile private var loadedPackId: String? = null
    @Volatile private var loadedVersion: String? = null
    @Volatile private var loadedSha: String? = null
    @Volatile private var loadedPackKey: String? = null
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
            loadedPackKey = null
            warmedPackKey = null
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
        if (released || livePlaybackCount.get() > 0) return
        if (!ensureLoaded(languageCode)) return
        val (packKey, idx) = synchronized(loadLock) {
            if (released || index == null) return
            val key = currentPackKeyLocked() ?: return
            if (warmedPackKey == key) return
            key to index!!
        }
        // Keep hotIds strictly under MAX_CACHE_SHORTS (4,000,000 shorts @ 48 kHz ≈ 7.63 MiB).
        // Measured voice_mr_sarvam_v1: F1..F50 + T1..T10 + 10 top tails = 80 clips (3,824,448 shorts / 7.29 MiB).
        val hotIds = buildHotWarmupClipIds().filter { idx.contains(it) }
        var yieldedOrFailed = false
        for (id in hotIds) {
            if (released || livePlaybackCount.get() > 0) {
                yieldedOrFailed = true
                break
            }
            val stillSamePack = synchronized(loadLock) { !released && currentPackKeyLocked() == packKey }
            if (!stillSamePack) {
                yieldedOrFailed = true
                break
            }
            if (decodeOrGetCached(id, expectedPackKey = packKey) == null) {
                yieldedOrFailed = true
                break
            }
        }
        if (!yieldedOrFailed) {
            synchronized(loadLock) {
                if (!released && currentPackKeyLocked() == packKey) {
                    warmedPackKey = packKey
                }
            }
        }
    }

    private fun currentPackKeyLocked(): String? = loadedPackKey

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
        tracePipelineStartElapsedMs: Long,
        extraTailPsvp: File? = null
    ): Boolean {
        if (clipIds.isEmpty()) return false
        livePlaybackCount.incrementAndGet()
        try {
            return playClipSequenceInternal(
                languageCode = languageCode,
                clipIds = clipIds,
                speed = speed,
                volume = volume,
                audioAttributes = audioAttributes,
                chime = chime,
                utteranceId = utteranceId,
                enhancerGainMb = enhancerGainMb,
                traceSource = traceSource,
                traceExtractMs = traceExtractMs,
                traceDedupMs = traceDedupMs,
                traceDbAsync = traceDbAsync,
                traceGraceMs = traceGraceMs,
                traceQueueWaitMs = traceQueueWaitMs,
                traceFocusVolMs = traceFocusVolMs,
                tracePipelineStartElapsedMs = tracePipelineStartElapsedMs,
                extraTailPsvp = extraTailPsvp
            )
        } finally {
            livePlaybackCount.decrementAndGet()
        }
    }

    private fun playClipSequenceInternal(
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
        tracePipelineStartElapsedMs: Long,
        extraTailPsvp: File? = null
    ): Boolean {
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
            val sonicApplied: Boolean,
            val boostAppliedMb: Int,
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
                val cacheKey = "${currentPackKeyLocked().orEmpty()}:$id"
                val cached = synchronized(pcmCache) { pcmCache[cacheKey] }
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
                PrepResult(null, decMs, 0L, hits, false, 0, failedDecode, aborted)
            } else {
                val tJoinStart = SystemClock.elapsedRealtime()
                val effectiveIds = if (extraTailPsvp != null && extraTailPsvp.isFile) {
                    val tailPcm = decodeExternalSingleClip(extraTailPsvp, com.pp.payspeak.core.shopname.ShopGreetingEnding.CLIP_ID)
                    if (tailPcm != null && tailPcm.isNotEmpty()) {
                        parts.add(tailPcm)
                        clipIds + com.pp.payspeak.core.shopname.ShopGreetingEnding.CLIP_ID
                    } else {
                        DebugLogger.logSpeechEvent(utteranceId, "SHOP_TAIL_SKIP", "lang=$languageCode")
                        clipIds
                    }
                } else {
                    clipIds
                }
                val leadingPadMs = if (chime != ChimeSound.NONE) POST_CHIME_GAP_MS else 0
                var buf = joinWithNaturalPauses(parts, effectiveIds, rate, leadingPadMs = leadingPadMs, fadeMs = FADE_MS)
                var sonicApplied = false
                if (speed < 0.98f || speed > 1.02f) {
                    val stretched = OpusNativeDecoder.nativeTimeStretch(buf, rate, speed)
                    sonicApplied = stretched !== buf
                    buf = stretched
                }
                val safeBoostMb = if (volume >= 0.999f) enhancerGainMb.coerceIn(0, MAX_SOFTWARE_BOOST_MB) else 0
                if (safeBoostMb > 0) {
                    buf = applySoftwareBoostAndLimit(buf, safeBoostMb)
                }
                val jMs = (SystemClock.elapsedRealtime() - tJoinStart).coerceAtLeast(0L)
                PrepResult(buf, decMs, jMs, hits, sonicApplied, safeBoostMb, false, false)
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
            speed = speed,
            volume = volume,
            audioAttributes = audioAttributes,
            appliedBoostMb = prep.boostAppliedMb,
            sonicApplied = prep.sonicApplied,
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
        if (released || !OpusNativeDecoder.isAvailable) return false
        val pack = ModelCatalog.voicePackForLanguage(languageCode) ?: return false
        if (!pack.requiredFiles.contains("voice.psvp")) return false
        val mgr = ModelDownloadManager.getInstance(context)
        if (!mgr.isInstalled(pack.id)) return false
        val ver = mgr.getInstalledVersion(pack.id) ?: pack.version
        val sha = mgr.getInstalledSha256(pack.id).orEmpty()

        if (loadedPackId == pack.id && loadedVersion == ver && loadedSha == sha && index != null && opusHandle != 0L) {
            return !released
        }

        synchronized(loadLock) {
            if (released) return false
            if (loadedPackId == pack.id && loadedVersion == ver && loadedSha == sha && index != null && opusHandle != 0L) {
                return true
            }
            val dir = mgr.getInstalledDir(pack.id) ?: return false
            val psvpFile = File(dir, "voice.psvp")
            if (!psvpFile.isFile || psvpFile.length() < VoicePackIndex.HEADER_BYTES) return false

            return runCatching {
                destroyNativeLocked()
                synchronized(pcmCache) { pcmCache.clear() }
                warmedPackKey = null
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
                loadedPackKey = "${pack.id}:$ver:$sha"
                true
            }.onFailure { err ->
                DebugLogger.logError("VoicePackPlayer", "Failed loading voice pack (${err.javaClass.simpleName})", err)
                destroyNativeLocked()
                index = null
                mappedFile = null
                loadedPackId = null
                loadedPackKey = null
                warmedPackKey = null
            }.getOrDefault(false)
        }
    }

    private fun decodeOrGetCached(clipId: String, expectedPackKey: String? = null): ShortArray? {
        val fastKey = currentPackKeyLocked()?.let { "$it:$clipId" }
        if (fastKey != null) {
            synchronized(pcmCache) {
                pcmCache[fastKey]?.let { return it }
            }
        }
        return synchronized(loadLock) {
            if (released) return null
            val activeKey = currentPackKeyLocked() ?: return null
            if (expectedPackKey != null && activeKey != expectedPackKey) return null
            val cacheKey = "$activeKey:$clipId"
            synchronized(pcmCache) {
                pcmCache[cacheKey]?.let { return it }
            }
            val idx = index ?: return null
            val mapped = mappedFile ?: return null
            val handle = opusHandle
            if (handle == 0L) return null
            val entry = idx.lookup(clipId) ?: return null
            val dup = mapped.duplicate()
            if (entry.fileOffset < 0 || entry.dataLength < 0 ||
                entry.fileOffset.toLong() + entry.dataLength.toLong() > dup.capacity().toLong()
            ) {
                return null
            }
            val raw = ByteArray(entry.dataLength)
            dup.position(entry.fileOffset)
            dup.get(raw)
            val pcm = OpusNativeDecoder.nativeDecodeClip(handle, raw, 0, raw.size, entry.pcmSamples24k)
                ?: return null
            val resampled = if (decodeRateHz != outputRateHz) {
                OpusNativeDecoder.resampleLinear(pcm, decodeRateHz, outputRateHz)
            } else {
                pcm
            }
            // Insert inside loadLock keyed by pack+clipId so concurrent reloads never collide.
            synchronized(pcmCache) {
                pcmCache[cacheKey] = resampled
            }
            resampled
        }
    }

    /**
     * Decodes a standalone single-clip PSVP file (used for Custom Shop Name closings) using
     * the existing native `opusHandle` and matching output sample rate. Never crashes playback.
     */
    private fun decodeExternalSingleClip(psvpFile: File, clipId: String): ShortArray? {
        return synchronized(loadLock) {
            if (released || !psvpFile.isFile || psvpFile.length() < VoicePackIndex.HEADER_BYTES) return null
            val handle = opusHandle
            if (handle == 0L) return null
            runCatching {
                val bytes = psvpFile.readBytes()
                val buf = java.nio.ByteBuffer.wrap(bytes)
                val extIdx = VoicePackIndex.parse(buf)
                val entry = extIdx.lookup(clipId) ?: return null
                if (entry.fileOffset < 0 || entry.dataLength <= 2 ||
                    entry.fileOffset.toLong() + entry.dataLength.toLong() > bytes.size.toLong()
                ) {
                    return null
                }
                val pcm = OpusNativeDecoder.nativeDecodeClip(handle, bytes, entry.fileOffset, entry.dataLength, entry.pcmSamples24k)
                    ?: return null
                if (decodeRateHz != outputRateHz) {
                    OpusNativeDecoder.resampleLinear(pcm, decodeRateHz, outputRateHz)
                } else {
                    pcm
                }
            }.getOrNull()
        }
    }

    private fun playPcmBuffer(
        pcm: ShortArray,
        sampleRateHz: Int,
        speed: Float,
        volume: Float,
        audioAttributes: AudioAttributes,
        appliedBoostMb: Int,
        sonicApplied: Boolean,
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
                val audioFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val bufBytes = maxOf(minBufBytes, sampleRateHz / 2)
                val built = createAudioTrackSafe(audioAttributes, audioFormat, bufBytes)
                    ?: return false
                releaseTrackLocked()
                activeTrack = built
                built
            }
            builtTrack = track

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                return false
            }

            // Clips in voice.psvp are already RMS-normalized (-16 dBFS); software boost uses a
            // stateless C1-continuous limiter (zero HAL LoudnessEnhancer/DynamicsProcessing pumping).
            val volRes = runCatching { track.setVolume(volume.coerceIn(0.0f, 1.0f)) }
            val volOk = volRes.getOrNull() == AudioTrack.SUCCESS
            if (!volOk) {
                DebugLogger.logSpeechEvent(utteranceId, "VOICE_PACK_VOL_WARN", "vol=${"%.2f".format(volume)}")
            }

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
                "clips=$clipCount hits=$cacheHits decMs=$decodeMs joinMs=$joinMs firstMs=$firstSampleMs spd=${"%.2f".format(speed)} vol=${"%.2f".format(volume)} boostMb=$appliedBoostMb sr=$sampleRateHz gapMs=$CLAUSE_GAP_LOG_MS sonic=$sonicApplied"
            )
            val normalizedSrc = traceSource.uppercase(java.util.Locale.US)
            if (normalizedSrc == "SMS" || normalizedSrc == "NOTIF" || normalizedSrc == "NOTIFICATION" || normalizedSrc == "RELAY") {
                com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                    context,
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_ALERT_SPOKEN,
                    normalizedSrc.lowercase(java.util.Locale.US).take(20)
                )
                if (e2eVoiceMs >= 0L) {
                    com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                        context,
                        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_ALERT_LATENCY_MS,
                        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.latencyBucket(e2eVoiceMs)
                    )
                }
            }

            var offset = 0
            var zeroWrites = 0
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
                if (wrote == 0) {
                    zeroWrites++
                    if (shouldAbortAfterZeroWrites(zeroWrites)) {
                        DebugLogger.logSpeechEvent(utteranceId, "VOICE_PACK_WRITE_STALL", "zeroWrites=$zeroWrites")
                        return false
                    }
                    Thread.sleep(ZERO_WRITE_BACKOFF_MS)
                    continue
                }
                zeroWrites = 0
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
        } catch (err: Throwable) {
            if (err is VirtualMachineError && err !is OutOfMemoryError) throw err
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

    private fun createAudioTrackSafe(
        audioAttributes: AudioAttributes,
        audioFormat: AudioFormat,
        bufferSizeBytes: Int
    ): AudioTrack? {
        // Avoid PERFORMANCE_MODE_LOW_LATENCY on Bluetooth SCO routes (known MediaTek/Unisoc HAL stall
        // causing AudioTrack.write() to return 0), and fall back to NONE if fast track creation fails.
        if (!isBluetoothScoActive()) {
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
        }
        return runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                .build()
        }.getOrNull()
    }

    private fun isBluetoothScoActive(): Boolean {
        val am = audioManager ?: return false
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return false
        return outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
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
        synchronized(loadLock) {
            released = true
        }
        stopCurrentPlayback()
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
        synchronized(playbackLock) { releaseTrackLocked() }
        invalidate()
        runCatching { prepExecutor.shutdownNow() }
    }

    companion object {
        private const val FADE_MS = 6
        private const val POST_CHIME_GAP_MS = 55
        private const val CLAUSE_GAP_LOG_MS = 110
        const val MAX_SOFTWARE_BOOST_MB = 600
        internal const val MAX_CONSECUTIVE_ZERO_WRITES = 40
        private const val ZERO_WRITE_BACKOFF_MS = 10L
        private const val SOFT_KNEE_THRESHOLD = 0.78f
        private const val SOFT_KNEE_HEADROOM = 0.17f
        private const val MAX_CACHE_SHORTS = 4_000_000L // ~7.63 MiB PCM-16 @ 48 kHz
        internal const val WARMUP_FINAL_RUPEE_MAX = 50

        /**
         * Bounded hot clip set sized to fit strictly inside [MAX_CACHE_SHORTS] (~7.29 MiB @ 48 kHz
         * for `voice_mr_sarvam_v1`) so repeated warm-ups never self-evict earlier clips.
         */
        internal fun buildHotWarmupClipIds(): List<String> = buildList {
            for (n in 1..WARMUP_FINAL_RUPEE_MAX) add("F${n}c")
            for (n in 1..10) {
                add("T${n}c")
                add("T${n}p")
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
        }

        /** Pure stall guard: abort AudioTrack playback after repeated 0-byte HAL writes. */
        internal fun shouldAbortAfterZeroWrites(consecutiveZeroWrites: Int): Boolean =
            consecutiveZeroWrites >= MAX_CONSECUTIVE_ZERO_WRITES

        /**
         * Joins tightly trimmed clips with micro cosine fade-out/in edges and explicit natural
         * silence gaps (55 ms intra-amount, 110 ms clause boundary) plus optional post-chime pad.
         */
        internal fun joinWithNaturalPauses(
            parts: List<ShortArray>,
            clipIds: List<String>,
            sampleRateHz: Int,
            leadingPadMs: Int = 0,
            fadeMs: Int = FADE_MS
        ): ShortArray {
            if (parts.isEmpty()) return ShortArray(0)
            val safeRate = sampleRateHz.coerceAtLeast(8000)
            val fadeSamples = (safeRate * fadeMs.coerceAtLeast(0)) / 1000
            val leadSamples = (safeRate * leadingPadMs.coerceAtLeast(0)) / 1000
            val gaps = IntArray((parts.size - 1).coerceAtLeast(0)) { i ->
                val prevId = clipIds.getOrElse(i) { "" }
                val nextId = clipIds.getOrElse(i + 1) { "" }
                val gapMs = SarvamVoicePackFormatter.pauseAfterClipMs(prevId, nextId)
                (safeRate * gapMs) / 1000
            }
            var totalLen = leadSamples
            for (i in parts.indices) {
                totalLen += parts[i].size
                if (i < gaps.size) totalLen += gaps[i]
            }
            val out = ShortArray(totalLen)
            var pos = leadSamples
            for (i in parts.indices) {
                val part = parts[i]
                val nFadeIn = if (i > 0) minOf(fadeSamples, part.size / 2) else 0
                val nFadeOut = if (i < parts.lastIndex) minOf(fadeSamples, part.size / 2) else 0
                for (j in part.indices) {
                    val sample = part[j].toFloat()
                    var gain = 1.0f
                    if (nFadeIn > 0 && j < nFadeIn) {
                        val theta = (Math.PI / 2.0) * (j.toDouble() / nFadeIn.toDouble())
                        gain *= sin(theta).toFloat()
                    }
                    if (nFadeOut > 0 && j >= part.size - nFadeOut) {
                        val dist = (part.size - 1 - j).coerceAtLeast(0)
                        val theta = (Math.PI / 2.0) * (dist.toDouble() / nFadeOut.toDouble())
                        gain *= sin(theta).toFloat()
                    }
                    out[pos + j] = (sample * gain).toInt().coerceIn(-32768, 32767).toShort()
                }
                pos += part.size
                if (i < gaps.size) {
                    pos += gaps[i]
                }
            }
            return out
        }

        /**
         * Stateless software makeup gain + C1-continuous soft `tanh` limiter (`|v| > 0.78` knee,
         * continuous value & slope = 1.0 at threshold; zero clicks, zero HAL pumping).
         */
        internal fun applySoftwareBoostAndLimit(pcm: ShortArray, boostMb: Int): ShortArray {
            val cappedMb = boostMb.coerceIn(0, MAX_SOFTWARE_BOOST_MB)
            if (cappedMb <= 0 || pcm.isEmpty()) return pcm
            val linearGain = 10.0.pow(cappedMb / 2000.0).toFloat()
            val out = ShortArray(pcm.size)
            for (i in pcm.indices) {
                val v = (pcm[i].toFloat() / 32768f) * linearGain
                val limited = if (abs(v) > SOFT_KNEE_THRESHOLD) {
                    val sign = if (v >= 0f) 1f else -1f
                    sign * (SOFT_KNEE_THRESHOLD + SOFT_KNEE_HEADROOM * tanh((abs(v) - SOFT_KNEE_THRESHOLD) / SOFT_KNEE_HEADROOM))
                } else {
                    v
                }
                val scaled = (limited * 32767f).toInt().coerceIn(-32768, 32767)
                out[i] = scaled.toShort()
            }
            return out
        }
    }
}
