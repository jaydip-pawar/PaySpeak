package com.pp.payspeak

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.ota.LegalDocumentRepository
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.ui.PrivacyTermsActivity
import com.pp.payspeak.ui.SupportedAppsActivity
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Full-stack live Android E2E test verifying:
 * 1. Live OTA download & execution of ONNX v12 (Credit Card Debit/Credit + Multi-Currency + 0% Promo FPR)
 * 2. Room v4 database persistence with multi-currency `currency` column
 * 3. Live server-driven legal documents (`/api/v1/legal/{terms,privacy,refund,supported_apps}`)
 * 4. Crash-free rendering of `PrivacyTermsActivity` & `SupportedAppsActivity`
 */
@RunWith(AndroidJUnit4::class)
class OnnxV12FullSuiteE2ETest {

    @Test
    fun v12ModelCreditCardsMultiCurrencyRoomV4AndServerLegalDocsWorkEndToEnd(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        PreferenceManager(ctx).setUseOnnxNerEnabled(true)

        // 1. Download/verify live ONNX v12 from Cloudflare R2 OTA
        val dm = ModelDownloadManager.getInstance(ctx)
        dm.refreshRemoteManifest()
        dm.syncOtaModel(ModelCatalog.NER_PAYMENT_ID)
        val nerEngine = OnnxPaymentNerEngine.getInstance(ctx)
        nerEngine.reload()
        assertTrue("Expected ONNX v12 model to be installed on device", nerEngine.isModelAvailable())
        assertEquals(ModelCatalog.nerModel().version, nerEngine.installedModelVersion())

        val engine = PaymentExtractionEngine(ctx)

        // 2. Live ONNX v12 Credit Card Debit + Credit/Refund + Multi-Currency cases
        data class Case(
            val source: PaymentSource,
            val app: PaymentApp,
            val type: TransactionType,
            val amountMinor: Long,
            val currency: String,
            val text: String
        )

        val positives = listOf(
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 2_500L, "USD",
                "Alert: USD 25.00 spent on your HDFC Bank Credit Card ending 4821 at OPENAI CHATGPT on 16-Dec-26. Avl Lmt INR 1,45,000."
            ),
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 4_999L, "EUR",
                "Your ICICI Bank Credit Card XX9012 was used for EUR 49.99 at SPOTIFY EUROPE on 16-12-2026."
            ),
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 1_550L, "GBP",
                "GBP 15.50 charged on Axis Bank Credit Card ending 7711 at LONDON UNDERGROUND on 16/12/2026."
            ),
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.DEBIT, 15_000L, "AED",
                "Spent AED 150.00 on your SBI Credit Card XX3344 at DUBAI MALL on 16-Dec-26."
            ),
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 85_000L, "INR",
                "Refund of Rs. 850.00 has been credited to your HDFC Bank Credit Card XX4821 from ZOMATO on 16-12-2026. Ref 634900112233."
            ),
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 1_999L, "USD",
                "USD 19.99 refunded to your ICICI Bank Credit Card XX9012 from NETFLIX on 16-12-2026. Ref 772233445566."
            ),
            Case(
                PaymentSource.SMS, PaymentApp.BANK_SMS, TransactionType.CREDIT, 50_000L, "INR",
                "Cashback of Rs. 500.00 credited to your Amazon Pay ICICI Credit Card XX4421 on 16-Dec-26."
            )
        )

        val langMgr = LanguageManager().apply { setLanguage(Language.ENGLISH) }
        for ((idx, tc) in positives.withIndex()) {
            val outcome = engine.extractPaymentWithReason(tc.text, tc.source, tc.app)
            val ev = outcome.event
            assertNotNull("Positive v12 case #$idx rejected (${outcome.reason})", ev)
            assertEquals("Case #$idx wrong type", tc.type, ev!!.transactionType)
            assertEquals("Case #$idx wrong amount", tc.amountMinor, ev.amount)
            assertEquals("Case #$idx wrong currency", tc.currency, ev.currency)
            val spoken = if (ev.transactionType == TransactionType.DEBIT) {
                langMgr.formatDebitAnnouncement(ev.amount, "", ev.currency)
            } else {
                langMgr.formatAnnouncement(ev.amount, "", ev.currency)
            }
            assertTrue("Spoken phrase must not be blank for case #$idx", spoken.isNotBlank())
            assertTrue("Formatted money must match currency for case #$idx",
                CurrencyFormatter.formatMoney(ev.amount, ev.currency).isNotBlank())
        }

        // 3. Hard negative CC promos & self-bill repayments MUST stay rejected
        val negatives = listOf(
            "Payment of Rs 1,317.80 received for your BOBCARD ending 2844 on 16-Dec-26",
            "Repayment of Rs.5,000 received for the slice credit card ending 1122",
            "UPDATE : Convert your Credit Card xx1004 bill of Rs.27,169.60 into SmartEMI now!",
            "🧢 Rare Rabbit ➡️ min 50% off 🔥\nNeemans, Monte Carlo min 40% off. EOSS",
            "Save up to $50 on international flights with your HDFC Credit Card! Apply code FLY50"
        )
        for ((idx, txt) in negatives.withIndex()) {
            val outcome = engine.extractPaymentWithReason(txt, PaymentSource.SMS, PaymentApp.BANK_SMS)
            assertNull("Negative case #$idx falsely accepted (${outcome.reason})", outcome.event)
        }

        // 4. Room DB v4 write & read with currency column
        val db = PaySpeakDatabase.getInstance(ctx)
        val dao = db.announcedPaymentDao()
        val testTs = System.currentTimeMillis()
        dao.insertAnnouncedPayment(
            AnnouncedPayment(
                amount = 2_500L,
                sender = "OpenAI",
                appName = PaymentApp.HDFC_BANK.name,
                timestamp = testTs,
                source = PaymentSource.SMS.name,
                transactionType = TransactionType.DEBIT.name,
                currency = "USD"
            )
        )
        val latest = dao.getLastPaymentSnapshot()
        assertNotNull(latest)
        assertEquals("USD", latest!!.resolvedCurrency())
        assertEquals(2_500L, latest.amount)

        // 5. Server-driven Legal Documents & Supported Apps Directory from live Cloudflare API
        val terms = LegalDocumentRepository.loadLegalDocument(ctx, LegalDocumentRepository.DOC_TERMS)
        assertNotNull("Terms must load cleanly", terms)
        assertTrue("Terms must load from live Cloudflare server", terms!!.fromLiveServer)
        val termsBlob = terms.sections.joinToString("\n") { it.body }.lowercase()
        assertTrue(termsBlob.contains("current listed features only"))
        assertTrue(termsBlob.contains("sponsored") && termsBlob.contains("audio"))

        val privacy = LegalDocumentRepository.loadLegalDocument(ctx, LegalDocumentRepository.DOC_PRIVACY)
        assertNotNull(privacy)
        assertTrue(privacy!!.fromLiveServer)

        val refund = LegalDocumentRepository.loadLegalDocument(ctx, LegalDocumentRepository.DOC_REFUND)
        assertNotNull(refund)
        assertTrue(refund!!.fromLiveServer)

        val dir = LegalDocumentRepository.loadSupportedAppsDirectory(ctx)
        assertNotNull(dir)
        assertTrue(dir!!.fromLiveServer)
        assertEquals(9, dir.currencies.size)
        assertEquals(23, dir.upiApps.size)

        // 6. Crash-free Activity launch verification for Legal & Supported Apps screens
        ActivityScenario.launch<PrivacyTermsActivity>(
            Intent(ctx, PrivacyTermsActivity::class.java)
                .putExtra(PrivacyTermsActivity.EXTRA_INITIAL_DOC, LegalDocumentRepository.DOC_TERMS)
        ).use { scenario ->
            scenario.onActivity { act ->
                assertTrue(!act.isFinishing)
            }
        }
        ActivityScenario.launch<SupportedAppsActivity>(
            Intent(ctx, SupportedAppsActivity::class.java)
        ).use { scenario ->
            scenario.onActivity { act ->
                assertTrue(!act.isFinishing)
            }
        }
        Unit
    }
}
