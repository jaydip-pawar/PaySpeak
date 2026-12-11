package com.pp.payspeak.core.parser

import com.pp.payspeak.core.ml.WordPieceTokenizer
import com.pp.payspeak.model.PaymentApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PackageAppMapperTest {

    @Test
    fun `maps consumer and merchant business UPI apps accurately`() {
        assertEquals(PaymentApp.GOOGLE_PAY, PackageAppMapper.mapPackage("com.google.android.apps.nbu.paisa.user"))
        assertEquals(PaymentApp.GOOGLE_PAY_BUSINESS, PackageAppMapper.mapPackage("com.google.android.apps.nbu.paisa.merchant"))
        assertEquals(PaymentApp.PHONEPE, PackageAppMapper.mapPackage("com.phonepe.app"))
        assertEquals(PaymentApp.PHONEPE_BUSINESS, PackageAppMapper.mapPackage("com.phonepe.app.business"))
        assertEquals(PaymentApp.PHONEPE_BUSINESS, PackageAppMapper.mapPackage("com.phonepe.business"))
        assertEquals(PaymentApp.PAYTM, PackageAppMapper.mapPackage("net.one97.paytm"))
        assertEquals(PaymentApp.PAYTM_BUSINESS, PackageAppMapper.mapPackage("com.paytm.business"))
        assertEquals(PaymentApp.BHARATPE, PackageAppMapper.mapPackage("com.bharatpe.app"))
        assertEquals(PaymentApp.UNKNOWN, PackageAppMapper.mapPackage("com.example.unknown"))
    }

    @Test
    fun `bundled ONNX NER assets exist and tokenize cleanly with Kotlin WordPieceTokenizer`() {
        val assetDir = File("src/main/assets/models/ner_payment_intent_v1")
        val onnxFile = File(assetDir, "payment_ner.int8.onnx")
        val vocabFile = File(assetDir, "vocab.txt")
        val labelsFile = File(assetDir, "labels.json")

        assertTrue("Bundled ONNX model missing: ${onnxFile.absolutePath}", onnxFile.isFile && onnxFile.length() > 10_000L)
        assertTrue("Bundled vocab.txt missing", vocabFile.isFile && vocabFile.length() > 500L)
        assertTrue("Bundled labels.json missing", labelsFile.isFile && labelsFile.length() > 50L)

        val tokenizer = WordPieceTokenizer.fromVocabFile(vocabFile)
        val text = "Google Pay: Received ₹1,250.50 from Zubin Karkaria"
        val tokenized = tokenizer.tokenize(text)

        assertEquals(tokenized.inputIds.size, tokenized.attentionMask.size)
        assertEquals(tokenized.inputIds.size, tokenized.charSpans.size)
        // [CLS] and [SEP] bookend the sequence; zero [UNK] tokens for standard ASCII + ₹ text
        assertEquals(2L, tokenized.inputIds.first())
        assertEquals(3L, tokenized.inputIds.last())
        assertTrue("Unexpected [UNK] token in standard UPI text", tokenized.inputIds.none { it == 1L })
    }
}
