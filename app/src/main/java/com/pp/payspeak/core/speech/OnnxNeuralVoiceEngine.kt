package com.pp.payspeak.core.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.utils.DebugLogger
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.zip.ZipInputStream
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "OnnxNeuralVoiceEngine"
private const val STYLE_DIM = 256

/**
 * Pure Apache-2.0 / MIT on-device neural speech synthesizer backed by ONNX Runtime Android.
 *
 * Supports:
 * - KittenTTS v2 Nano / Kokoro ONNX (`input_ids` or `tokens`, length-indexed `style [1, 256]`, `speed [1]`)
 * - VITS-style Indic ONNX (`input`, `input_lengths`, `scales`)
 * - Loads speaker styles directly from raw `style.bin` OR standard NumPy `.npz` (`voices.npz`)
 *
 * Zero GPL `espeak-ng` dependencies: uses [PhoneticG2p] (Misaki Apache-2.0 lexicon + pure-Kotlin Devanagari IPA).
 */
class OnnxNeuralVoiceEngine(private val context: Context) {

    private data class LoadedVoice(
        val artifactId: String,
        val sampleRateHz: Int,
        val session: OrtSession,
        val tokens: Map<String, Long>,
        val lexicon: Map<String, String>,
        /** Flattened `[numRows * STYLE_DIM]` little-endian float32 table (510 x 256 for KittenTTS v2). */
        val styleTableFlat: FloatArray?
    ) {
        fun styleRowForLength(tokenCount: Int): FloatArray {
            val flat = styleTableFlat ?: return FloatArray(STYLE_DIM)
            if (flat.size <= STYLE_DIM) return flat
            val numRows = flat.size / STYLE_DIM
            val rowIdx = tokenCount.coerceIn(0, (numRows - 1).coerceAtLeast(0))
            val start = rowIdx * STYLE_DIM
            return flat.copyOfRange(start, min(start + STYLE_DIM, flat.size))
        }
    }

    private val downloadManager = ModelDownloadManager.getInstance(context)
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val loadLock = Any()
    @Volatile private var loadedVoice: LoadedVoice? = null
    @Volatile private var activeAudioTrack: AudioTrack? = null

    fun hasVoicePackFor(languageCode: String): Boolean {
        val artifact = ModelCatalog.voicePackForLanguage(languageCode) ?: return false
        return downloadManager.isInstalled(artifact.id)
    }

    /**
     * Synthesizes and plays [text] synchronously on the calling background thread.
     * Returns `true` if neural synthesis + playback succeeded, or `false` so [SpeechEngine]
     * can seamlessly fall back to Android system TTS.
     */
    fun synthesizeAndPlay(
        text: String,
        languageCode: String,
        speed: Float,
        volume: Float,
        audioAttributes: AudioAttributes
    ): Boolean {
        val voice = getOrLoadVoice(languageCode) ?: return false
        return try {
            val isKittenStyle = "input_ids" in voice.session.inputNames || "tokens" in voice.session.inputNames
            val tokenIds = PhoneticG2p.textToTokenIds(
                text = text,
                languageCode = languageCode,
                tokenToId = voice.tokens,
                lexicon = voice.lexicon,
                padId = 0L,
                endTokenId = if (isKittenStyle) 10L else null
            )
            if (tokenIds.size <= 3) return false

            val pcmFloats = runOnnxInference(voice, tokenIds, speed.coerceIn(0.5f, 2.0f))
                ?: return false
            if (pcmFloats.isEmpty()) return false

            val trimmed = trimAndFade(pcmFloats, voice.sampleRateHz)
            playPcm16(trimmed, voice.sampleRateHz, volume.coerceIn(0.0f, 1.0f), audioAttributes)
            true
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Neural voice synthesis failed — falling back to system TTS", e)
            false
        }
    }

    fun stopPlayback() {
        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
            activeAudioTrack?.stop()
            activeAudioTrack?.release()
        }
        activeAudioTrack = null
    }

    fun release() {
        stopPlayback()
        synchronized(loadLock) {
            runCatching { loadedVoice?.session?.close() }
            loadedVoice = null
        }
    }

    private fun getOrLoadVoice(languageCode: String): LoadedVoice? {
        val artifact = ModelCatalog.voicePackForLanguage(languageCode) ?: return null
        loadedVoice?.let { if (it.artifactId == artifact.id) return it }

        val dir = downloadManager.getInstalledDir(artifact.id) ?: return null
        return synchronized(loadLock) {
            loadedVoice?.let { if (it.artifactId == artifact.id) return@synchronized it }
            runCatching {
                loadedVoice?.session?.close()
                val modelFile = listOf("voice.int4.onnx", "voice.int8.onnx")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile && it.length() > 0L }
                    ?: return@runCatching null

                val vocabJson = File(dir, "vocab.json")
                val tokensTxt = File(dir, "tokens.txt")
                val tokens = when {
                    vocabJson.isFile -> PhoneticG2p.loadVocabJsonFile(vocabJson)
                    tokensTxt.isFile -> PhoneticG2p.loadTokensFile(tokensTxt)
                    else -> emptyMap()
                }
                if (tokens.isEmpty()) return@runCatching null

                val lexicon = PhoneticG2p.loadLexiconFile(File(dir, "lexicon.json"))
                val styleTable = loadStyleBin(File(dir, "style.bin"))
                    ?: loadStyleFromNpz(File(dir, "voices.npz"), artifact.preferredVoiceKey)

                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val session = env.createSession(modelFile.absolutePath, opts)
                LoadedVoice(
                    artifactId = artifact.id,
                    sampleRateHz = artifact.sampleRateHz,
                    session = session,
                    tokens = tokens,
                    lexicon = lexicon,
                    styleTableFlat = styleTable
                ).also { loadedVoice = it }
            }.onFailure {
                DebugLogger.logError(TAG, "Failed to load ONNX voice pack ${artifact.id}", it)
            }.getOrNull()
        }
    }

    private fun runOnnxInference(voice: LoadedVoice, tokenIds: LongArray, speed: Float): FloatArray? {
        val inputNames = voice.session.inputNames
        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            val tokenKey = when {
                "input_ids" in inputNames -> "input_ids"
                "tokens" in inputNames -> "tokens"
                else -> null
            }

            if (tokenKey != null) {
                // KittenTTS v2 Nano / Kokoro ONNX interface
                inputs[tokenKey] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(tokenIds),
                    longArrayOf(1L, tokenIds.size.toLong())
                )
                if ("style" in inputNames) {
                    val style = voice.styleRowForLength(tokenIds.size)
                    inputs["style"] = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(style),
                        longArrayOf(1L, style.size.toLong())
                    )
                }
                if ("speed" in inputNames) {
                    inputs["speed"] = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(floatArrayOf(speed)),
                        longArrayOf(1L)
                    )
                }
            } else {
                // Standard VITS ONNX interface
                val inputName = inputNames.firstOrNull() ?: "input"
                inputs[inputName] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(tokenIds),
                    longArrayOf(1L, tokenIds.size.toLong())
                )
                if ("input_lengths" in inputNames) {
                    inputs["input_lengths"] = OnnxTensor.createTensor(
                        env,
                        LongBuffer.wrap(longArrayOf(tokenIds.size.toLong())),
                        longArrayOf(1L)
                    )
                }
                if ("scales" in inputNames) {
                    val lengthScale = (1.0f / speed).coerceIn(0.5f, 2.0f)
                    inputs["scales"] = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(floatArrayOf(0.667f, lengthScale, 0.8f)),
                        longArrayOf(3L)
                    )
                }
            }

            voice.session.run(inputs).use { result ->
                val raw = result[0].value
                return flattenAudioOutput(raw)
            }
        } finally {
            inputs.values.forEach { runCatching { it.close() } }
        }
    }

    private fun trimAndFade(samples: FloatArray, sampleRateHz: Int): FloatArray {
        // Trim trailing silence from end-token pause and apply smooth 5 ms fade-in / fade-out
        var end = samples.size
        while (end > sampleRateHz / 4 && kotlin.math.abs(samples[end - 1]) < 0.004f) {
            end--
        }
        val tailPad = min(samples.size, end + sampleRateHz / 20) // keep 50 ms natural tail
        val out = samples.copyOfRange(0, tailPad)
        val fadeSamples = min(out.size / 4, (sampleRateHz * 5) / 1000) // 5 ms fade
        for (i in 0 until fadeSamples) {
            val gain = i.toFloat() / fadeSamples.coerceAtLeast(1)
            out[i] *= gain
            out[out.size - 1 - i] *= gain
        }
        return out
    }

    private fun flattenAudioOutput(raw: Any?): FloatArray? {
        return when (raw) {
            is FloatArray -> raw
            is Array<*> -> flattenAudioOutput(raw.firstOrNull())
            else -> null
        }
    }

    private fun playPcm16(
        samples: FloatArray,
        sampleRateHz: Int,
        volume: Float,
        audioAttributes: AudioAttributes
    ) {
        val pcm16 = ShortArray(samples.size)
        for (i in samples.indices) {
            val scaled = (samples[i] * volume).coerceIn(-1.0f, 1.0f)
            pcm16[i] = (scaled * Short.MAX_VALUE).roundToInt().toShort()
        }

        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(pcm16.size * 2)

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRateHz)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(audioAttributes)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        activeAudioTrack = track
        try {
            track.write(pcm16, 0, pcm16.size)
            track.play()
            val durationMs = ((pcm16.size.toLong() * 1000L) / sampleRateHz) + 120L
            Thread.sleep(durationMs)
        } finally {
            runCatching {
                track.stop()
                track.release()
            }
            if (activeAudioTrack === track) {
                activeAudioTrack = null
            }
        }
    }

    private fun loadStyleBin(file: File): FloatArray? {
        if (!file.isFile || file.length() < 4L) return null
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val floats = FloatArray(buf.remaining())
        buf.get(floats)
        return floats
    }

    /**
     * Reads a single speaker's `[510, 256]` float32 style table directly from a NumPy `.npz` archive
     * (`voices_hi.npz` / `voices_en.npz`) in pure Kotlin without external dependencies.
     */
    private fun loadStyleFromNpz(npzFile: File, preferredKey: String?): FloatArray? {
        if (!npzFile.isFile) return null
        return runCatching {
            val entries = LinkedHashMap<String, ByteArray>()
            ZipInputStream(BufferedInputStream(FileInputStream(npzFile))).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith(".npy")) {
                        val key = entry.name.removeSuffix(".npy").substringAfterLast('/')
                        val baos = ByteArrayOutputStream()
                        zis.copyTo(baos)
                        entries[key.lowercase()] = baos.toByteArray()
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            val targetBytes = preferredKey?.lowercase()?.let { entries[it] }
                ?: entries.values.firstOrNull()
                ?: return@runCatching null
            parseFloat32Npy(targetBytes)
        }.getOrNull()
    }

    private fun parseFloat32Npy(bytes: ByteArray): FloatArray? {
        // NumPy .npy magic: \x93NUMPY (6 bytes) + major (1) + minor (1) + headerLen (2 or 4)
        if (bytes.size < 16 || bytes[0] != 0x93.toByte() || bytes[1] != 'N'.code.toByte()) return null
        val major = bytes[6].toInt() and 0xFF
        val (headerLen, dataOffset) = if (major == 1) {
            val len = ((bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8))
            len to (10 + len)
        } else {
            val len = ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
            len to (12 + len)
        }
        if (headerLen <= 0 || dataOffset >= bytes.size) return null
        val floatCount = (bytes.size - dataOffset) / 4
        if (floatCount <= 0) return null
        val buf = ByteBuffer.wrap(bytes, dataOffset, floatCount * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asFloatBuffer()
        val floats = FloatArray(floatCount)
        buf.get(floats)
        return floats
    }
}
