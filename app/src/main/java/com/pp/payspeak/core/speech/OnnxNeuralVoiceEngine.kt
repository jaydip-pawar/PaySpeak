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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.roundToInt

private const val TAG = "OnnxNeuralVoiceEngine"

/**
 * Pure MIT/Apache-2.0 on-device neural speech synthesizer backed by ONNX Runtime Android.
 *
 * Supports both:
 * - Kokoro / KittenTTS-style ONNX graphs (`tokens` + `style` + `speed`)
 * - VITS-style Indic ONNX graphs (`input` + `input_lengths` + `scales`)
 *
 * Zero GPL `espeak-ng` dependencies: uses [PhoneticG2p] with static lexicons and phonetic Indic scripts.
 */
class OnnxNeuralVoiceEngine(private val context: Context) {

    private data class LoadedVoice(
        val artifactId: String,
        val sampleRateHz: Int,
        val session: OrtSession,
        val tokens: Map<String, Long>,
        val lexicon: Map<String, String>,
        val styleVector: FloatArray?
    )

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
            val tokenIds = PhoneticG2p.textToTokenIds(
                text = text,
                languageCode = languageCode,
                tokenToId = voice.tokens,
                lexicon = voice.lexicon
            )
            if (tokenIds.size <= 2) return false

            val pcmFloats = runOnnxInference(voice, tokenIds, speed.coerceIn(0.5f, 2.0f))
                ?: return false
            if (pcmFloats.isEmpty()) return false

            playPcm16(pcmFloats, voice.sampleRateHz, volume.coerceIn(0.0f, 1.0f), audioAttributes)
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
                val modelFile = File(dir, "voice.int8.onnx")
                val tokens = PhoneticG2p.loadTokensFile(File(dir, "tokens.txt"))
                val lexicon = PhoneticG2p.loadLexiconFile(File(dir, "lexicon.json"))
                val styleVector = loadStyleVector(File(dir, "style.bin"))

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
                    styleVector = styleVector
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
            if ("tokens" in inputNames) {
                // Kokoro / KittenTTS ONNX interface
                inputs["tokens"] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(tokenIds),
                    longArrayOf(1L, tokenIds.size.toLong())
                )
                if ("style" in inputNames) {
                    val style = voice.styleVector ?: FloatArray(256)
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
                // Standard VITS ONNX interface (AI4Bharat IndicVoices / Vaani)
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

    private fun flattenAudioOutput(raw: Any?): FloatArray? {
        return when (raw) {
            is FloatArray -> raw
            is Array<*> -> {
                val first = raw.firstOrNull() ?: return null
                flattenAudioOutput(first)
            }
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

    private fun loadStyleVector(file: File): FloatArray? {
        if (!file.isFile || file.length() < 4L) return null
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val floats = FloatArray(buf.remaining())
        buf.get(floats)
        return floats
    }
}
