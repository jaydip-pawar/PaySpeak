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
import org.json.JSONObject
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
 * - KittenTTS v2 Nano ONNX (`input_ids` / `tokens`, multi-speaker `voices.npz` style tables, `speed`)
 * - IISc Bengaluru SYSPIN Coqui VITS INT8 ONNX (`input`, `input_lengths`, `scales`, `voice_meta.json`
 *   with exact per-language `blank_id`, `add_blank`, `sample_rate`) for Marathi, Gujarati, Bengali,
 *   Kannada, and Telugu.
 *
 * Zero GPL `espeak-ng` dependencies and zero `CC-BY-NC` models.
 */
class OnnxNeuralVoiceEngine(private val context: Context) {

    private data class VoiceMeta(
        val architecture: String = "",
        val sampleRateHz: Int = 24000,
        val addBlank: Boolean = true,
        val blankId: Long = 0L,
        val useEosBos: Boolean = false,
        val bosId: Long = 0L,
        val eosId: Long = 0L,
        val defaultSpeaker: String? = null
    )

    private data class LoadedVoice(
        val artifactId: String,
        val sampleRateHz: Int,
        val session: OrtSession,
        val tokens: Map<String, Long>,
        val lexicon: Map<String, String>,
        val stylesByKey: Map<String, FloatArray>,
        val defaultSpeakerKey: String?,
        val meta: VoiceMeta
    ) {
        fun styleRowForLength(tokenCount: Int, requestedSpeaker: String?): FloatArray {
            val table = requestedSpeaker?.lowercase()?.let { stylesByKey[it] }
                ?: defaultSpeakerKey?.lowercase()?.let { stylesByKey[it] }
                ?: stylesByKey.values.firstOrNull()
                ?: return FloatArray(STYLE_DIM)
            if (table.size <= STYLE_DIM) return table
            val numRows = table.size / STYLE_DIM
            val rowIdx = tokenCount.coerceIn(0, (numRows - 1).coerceAtLeast(0))
            val start = rowIdx * STYLE_DIM
            return table.copyOfRange(start, min(start + STYLE_DIM, table.size))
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
     */
    fun synthesizeAndPlay(
        text: String,
        languageCode: String,
        speed: Float,
        volume: Float,
        audioAttributes: AudioAttributes,
        speakerKey: String? = null
    ): Boolean {
        val voice = getOrLoadVoice(languageCode) ?: return false
        return try {
            val isKittenStyle = "input_ids" in voice.session.inputNames || "tokens" in voice.session.inputNames
            val tokenIds = if (isKittenStyle) {
                PhoneticG2p.textToTokenIds(
                    text = text,
                    languageCode = languageCode,
                    tokenToId = voice.tokens,
                    lexicon = voice.lexicon,
                    padId = 0L,
                    endTokenId = 10L
                )
            } else {
                PhoneticG2p.textToVitsCharacterIds(
                    text = text,
                    languageCode = languageCode,
                    tokenToId = voice.tokens,
                    addBlank = voice.meta.addBlank,
                    blankId = voice.meta.blankId,
                    useEosBos = voice.meta.useEosBos,
                    bosId = voice.meta.bosId,
                    eosId = voice.meta.eosId
                )
            }
            if (tokenIds.size <= 3) return false

            val pcmFloats = runOnnxInference(voice, tokenIds, speed.coerceIn(0.5f, 2.0f), speakerKey)
                ?: return false
            if (pcmFloats.isEmpty()) return false

            val trimmed = trimAndFade(pcmFloats, voice.sampleRateHz)
            playPcm16(trimmed, voice.sampleRateHz, volume.coerceIn(0.0f, 1.0f), audioAttributes)
            true
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Neural voice synthesis failed for lang=$languageCode", e)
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

                val meta = loadVoiceMeta(File(dir, "voice_meta.json"), artifact.sampleRateHz, artifact.preferredVoiceKey)
                val lexicon = PhoneticG2p.loadLexiconFile(File(dir, "lexicon.json"))
                val stylesByKey = LinkedHashMap<String, FloatArray>()
                val npzFile = File(dir, "voices.npz")
                if (npzFile.isFile) {
                    stylesByKey.putAll(loadAllStylesFromNpz(npzFile))
                }
                if (stylesByKey.isEmpty()) {
                    loadStyleBin(File(dir, "style.bin"))?.let {
                        stylesByKey[artifact.preferredVoiceKey?.lowercase() ?: "default"] = it
                    }
                }

                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val session = env.createSession(modelFile.absolutePath, opts)
                LoadedVoice(
                    artifactId = artifact.id,
                    sampleRateHz = meta.sampleRateHz,
                    session = session,
                    tokens = tokens,
                    lexicon = lexicon,
                    stylesByKey = stylesByKey,
                    defaultSpeakerKey = meta.defaultSpeaker ?: artifact.preferredVoiceKey,
                    meta = meta
                ).also { loadedVoice = it }
            }.onFailure {
                DebugLogger.logError(TAG, "Failed to load ONNX voice pack ${artifact.id}", it)
            }.getOrNull()
        }
    }

    private fun loadVoiceMeta(file: File, fallbackRate: Int, fallbackSpeaker: String?): VoiceMeta {
        if (!file.isFile) {
            return VoiceMeta(sampleRateHz = fallbackRate, defaultSpeaker = fallbackSpeaker)
        }
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            VoiceMeta(
                architecture = obj.optString("architecture", ""),
                sampleRateHz = obj.optInt("sample_rate", fallbackRate),
                addBlank = obj.optBoolean("add_blank", true),
                blankId = obj.optLong("blank_id", 0L),
                useEosBos = obj.optBoolean("use_eos_bos", false),
                bosId = obj.optLong("bos_id", 0L),
                eosId = obj.optLong("eos_id", 0L),
                defaultSpeaker = obj.optString("default_speaker", "").ifBlank { fallbackSpeaker }
            )
        }.getOrElse {
            VoiceMeta(sampleRateHz = fallbackRate, defaultSpeaker = fallbackSpeaker)
        }
    }

    private fun runOnnxInference(
        voice: LoadedVoice,
        tokenIds: LongArray,
        speed: Float,
        speakerKey: String?
    ): FloatArray? {
        val inputNames = voice.session.inputNames
        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            val tokenKey = when {
                "input_ids" in inputNames -> "input_ids"
                "tokens" in inputNames -> "tokens"
                else -> null
            }

            if (tokenKey != null) {
                inputs[tokenKey] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(tokenIds),
                    longArrayOf(1L, tokenIds.size.toLong())
                )
                if ("style" in inputNames) {
                    val style = voice.styleRowForLength(tokenIds.size, speakerKey)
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
                val inputName = inputNames.firstOrNull { it == "input" || it == "x" }
                    ?: inputNames.firstOrNull()
                    ?: "input"
                inputs[inputName] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(tokenIds),
                    longArrayOf(1L, tokenIds.size.toLong())
                )
                val lenName = inputNames.firstOrNull { "len" in it }
                if (lenName != null) {
                    inputs[lenName] = OnnxTensor.createTensor(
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
        var end = samples.size
        while (end > sampleRateHz / 4 && kotlin.math.abs(samples[end - 1]) < 0.004f) {
            end--
        }
        val tailPad = min(samples.size, end + sampleRateHz / 20)
        val out = samples.copyOfRange(0, tailPad)
        val fadeSamples = min(out.size / 4, (sampleRateHz * 5) / 1000)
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

    private fun loadAllStylesFromNpz(npzFile: File): Map<String, FloatArray> {
        val out = LinkedHashMap<String, FloatArray>()
        if (!npzFile.isFile) return out
        runCatching {
            ZipInputStream(BufferedInputStream(FileInputStream(npzFile))).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith(".npy")) {
                        val key = entry.name.removeSuffix(".npy").substringAfterLast('/').lowercase()
                        val baos = ByteArrayOutputStream()
                        zis.copyTo(baos)
                        parseFloat32Npy(baos.toByteArray())?.let { out[key] = it }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        return out
    }

    private fun parseFloat32Npy(bytes: ByteArray): FloatArray? {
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
