package com.pp.payspeak.core.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.utils.DebugLogger
import java.io.File
import java.nio.LongBuffer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

private const val TAG = "OnnxPaymentNerEngine"

/**
 * On-device quantized INT8 ONNX joint Intent + BIO NER engine for payment messages.
 * Runs completely offline via MIT-licensed ONNX Runtime Android.
 */
class OnnxPaymentNerEngine private constructor(private val appContext: Context) {

    companion object {
        @Volatile private var INSTANCE: OnnxPaymentNerEngine? = null

        fun getInstance(context: Context): OnnxPaymentNerEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: OnnxPaymentNerEngine(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }

    private data class LoadedNerModel(
        val session: OrtSession,
        val tokenizer: WordPieceTokenizer
    )

    private val downloadManager = ModelDownloadManager.getInstance(appContext)
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessionRwLock = ReentrantReadWriteLock()
    @Volatile private var loadedModel: LoadedNerModel? = null

    fun isModelAvailable(): Boolean = downloadManager.isInstalled(ModelCatalog.NER_PAYMENT_ID)

    fun installedModelVersion(): String =
        downloadManager.getInstalledVersion(ModelCatalog.NER_PAYMENT_ID) ?: "rules_fallback"

    /** Hot-reloads the ONNX session after an OTA model update finishes downloading. */
    fun reload() {
        release()
        getOrLoadModel()
    }

    fun predict(rawText: String): NerPredictionResult {
        if (loadedModel == null) {
            getOrLoadModel() ?: return NerPredictionResult.Uncertain
        }
        return sessionRwLock.read {
            val model = loadedModel ?: return@read NerPredictionResult.Uncertain
            try {
                val tokenized = model.tokenizer.tokenize(rawText)
                val seqLen = tokenized.inputIds.size.toLong()
                val shape = longArrayOf(1L, seqLen)

                val inputs = LinkedHashMap<String, OnnxTensor>()
                try {
                    inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(tokenized.inputIds), shape)
                    if ("attention_mask" in model.session.inputNames) {
                        inputs["attention_mask"] =
                            OnnxTensor.createTensor(env, LongBuffer.wrap(tokenized.attentionMask), shape)
                    }
                    if ("token_type_ids" in model.session.inputNames) {
                        inputs["token_type_ids"] =
                            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(tokenized.inputIds.size)), shape)
                    }

                    model.session.run(inputs).use { result ->
                        @Suppress("UNCHECKED_CAST")
                        val intentBatch = result[0].value as? Array<FloatArray> ?: return@read NerPredictionResult.Uncertain
                        @Suppress("UNCHECKED_CAST")
                        val nerBatch = result[1].value as? Array<Array<FloatArray>> ?: return@read NerPredictionResult.Uncertain

                        val intentLogits = intentBatch.firstOrNull() ?: return@read NerPredictionResult.Uncertain
                        val nerLogits = nerBatch.firstOrNull() ?: return@read NerPredictionResult.Uncertain

                        PaymentNerPostProcessor.decode(
                            rawText = rawText,
                            charSpans = tokenized.charSpans,
                            intentLogits = intentLogits,
                            nerLogitsPerToken = nerLogits
                        )
                    }
                } finally {
                    inputs.values.forEach { runCatching { it.close() } }
                }
            } catch (e: Exception) {
                DebugLogger.logError(TAG, "ONNX NER inference failed — falling back to rules", e)
                NerPredictionResult.Uncertain
            }
        }
    }

    private fun getOrLoadModel(): LoadedNerModel? {
        loadedModel?.let { return it }
        val dir = downloadManager.getInstalledDir(ModelCatalog.NER_PAYMENT_ID) ?: return null
        return sessionRwLock.write {
            loadedModel?.let { return@write it }
            runCatching {
                val onnxFile = File(dir, "payment_ner.int8.onnx")
                val vocabFile = File(dir, "vocab.txt")
                val session = OrtSession.SessionOptions().use { opts ->
                    opts.setIntraOpNumThreads(2)
                    opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    env.createSession(onnxFile.absolutePath, opts)
                }
                val tokenizer = WordPieceTokenizer.fromVocabFile(vocabFile)
                LoadedNerModel(session, tokenizer).also { loadedModel = it }
            }.onFailure {
                DebugLogger.logError(TAG, "Failed to load ONNX NER model", it)
            }.getOrNull()
        }
    }

    fun release() {
        sessionRwLock.write {
            runCatching { loadedModel?.session?.close() }
            loadedModel = null
        }
    }
}
