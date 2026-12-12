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
    fun `NER model is OTA-only and WordPieceTokenizer tokenizes UPI text cleanly`() {
        val nerSpec = com.pp.payspeak.core.models.ModelCatalog.nerModel()
        assertEquals(null, nerSpec.bundledAssetDir)
        assertTrue(
            "Bundled NER asset directory must not be packaged in APK",
            !File("src/main/assets/models/ner_payment_intent_v1").exists()
        )

        val sampleVocab = listOf(
            "[PAD]", "[UNK]", "[CLS]", "[SEP]", "google", "pay", ":", "received", "₹",
            "1", ",", "2", "5", "0", ".", "from", "z", "##u", "##b", "##i", "##n", "k", "##a", "##r", "##k"
        )
        val tokenizer = WordPieceTokenizer(sampleVocab.withIndex().associate { (i, t) -> t to i.toLong() })
        val text = "Google Pay: Received ₹1,250.50 from Zubin Karkaria"
        val tokenized = tokenizer.tokenize(text)

        assertEquals(tokenized.inputIds.size, tokenized.attentionMask.size)
        assertEquals(tokenized.inputIds.size, tokenized.charSpans.size)
        assertEquals(2L, tokenized.inputIds.first())
        assertEquals(3L, tokenized.inputIds.last())
    }
}
