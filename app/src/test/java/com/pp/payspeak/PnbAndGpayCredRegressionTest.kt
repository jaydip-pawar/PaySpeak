package com.pp.payspeak

import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.parser.CommonPaymentParser
import com.pp.payspeak.core.parser.SmsSenderTrustGate
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.NotificationListenerServiceImpl
import com.pp.payspeak.services.SMSBroadcastReceiver
import com.pp.payspeak.utils.ListenerHealthTracker
import com.pp.payspeak.utils.OemAutoStartHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for PNB TRAI DLT `-S` SMS with zero-space `UPI.AvlBal INR ... (UPI:...).-PNB`,
 * Google Pay `paid you ₹1.20` with `Paid via CRED`, non-lookbehind Hindi `भेजे`,
 * HyperOS/MIUI autostart grant behavior, and zero-PII listener health helpers.
 */
class PnbAndGpayCredRegressionTest {

    @Test
    fun pnbDltSuffixS_andZeroSpaceAvlBal_extractAllThreeAmounts() = runBlocking {
        val engine = PaymentExtractionEngine(appContext = null)
        val cases = listOf(
            Triple(
                "JD-PNBSMS-S",
                "A/c X1234 credited for INR 1.00 on 23-12-26 00:04:46 by Alice Kumar thru UPI.AvlBal INR 5942.36(UPI:672310000001).-PNB",
                100L
            ),
            Triple(
                "JD-PNBSMS-S",
                "A/c X1234 credited for INR 2.00 on 23-12-26 00:05:43 by Alice Kumar thru UPI.AvlBal INR 5944.36(UPI:672310000002).-PNB",
                200L
            ),
            Triple(
                "JK-PNBSMS-S",
                "A/c X1234 credited for INR 1.20 on 23-12-26 00:08:09 by Alice Kumar thru UPI.AvlBal INR 5945.56(UPI:672310000003).-PNB",
                120L
            )
        )

        for ((sender, body, expectedPaise) in cases) {
            assertTrue("Trust gate should allow $sender", SmsSenderTrustGate.isTrusted(sender))
            assertTrue("isBankSMS should allow $sender", SMSBroadcastReceiver.isBankSMS(sender, body))
            val outcome = engine.extractPaymentWithReason(body, PaymentSource.SMS, sourceIdentifier = sender)
            assertNotNull("Expected extracted event for $sender ($expectedPaise): ${outcome.reason}", outcome.event)
            assertEquals(expectedPaise, outcome.event!!.amount)
            assertEquals(TransactionType.CREDIT, outcome.event!!.transactionType)
            assertEquals(PaymentApp.BANK_SMS, outcome.event!!.appName)
        }
    }

    @Test
    fun gpayPaidYou_withPaidViaCred_extractsCreditForGooglePay() = runBlocking {
        val text = "Alice Kumar paid you ₹1.20\nPaid via CRED"
        assertNull(
            NotificationListenerServiceImpl.evaluatePromoMetadataGate(
                category = null,
                channelId = "payments",
                channelName = "Payments",
                text = text
            )
        )
        val engine = PaymentExtractionEngine(appContext = null)
        val outcome = engine.extractPaymentWithReason(
            rawText = text,
            source = PaymentSource.NOTIFICATION,
            packageApp = PaymentApp.GOOGLE_PAY,
            sourceIdentifier = "com.google.android.apps.nbu.paisa.user"
        )
        assertNotNull("GPay Paid via CRED must extract cleanly: ${outcome.reason}", outcome.event)
        assertEquals(120L, outcome.event!!.amount)
        assertEquals(TransactionType.CREDIT, outcome.event!!.transactionType)
        assertEquals(PaymentApp.GOOGLE_PAY, outcome.event!!.appName)
    }

    @Test
    fun hindiBheje_withoutLookbehind_distinguishesCreditAndDebit() {
        val parser = CommonPaymentParser()

        val credit = parser.parse("राहुल ने आपको ₹500 भेजे", PaymentSource.NOTIFICATION)
        assertNotNull(credit)
        assertEquals(TransactionType.CREDIT, credit!!.transactionType)
        assertEquals(50_000L, credit.amount)

        val creditDoubleSpace = parser.parse("A ने  आपको ₹250 भेजे", PaymentSource.NOTIFICATION)
        assertNotNull(creditDoubleSpace)
        assertEquals(TransactionType.CREDIT, creditDoubleSpace!!.transactionType)
        assertEquals(25_000L, creditDoubleSpace.amount)

        val debitSelf = parser.parse("आपने ₹500 भेजे", PaymentSource.NOTIFICATION)
        assertNotNull(debitSelf)
        assertEquals(TransactionType.DEBIT, debitSelf!!.transactionType)
        assertEquals(50_000L, debitSelf.amount)

        val debitBare = parser.parse("₹500 भेजे", PaymentSource.NOTIFICATION)
        assertNotNull(debitBare)
        assertEquals(TransactionType.DEBIT, debitBare!!.transactionType)
        assertEquals(50_000L, debitBare.amount)
    }

    @Test
    fun xiaomiAutoStartGrantState_preservesNonLockoutBehavior() {
        assertTrue(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = true, acknowledged = false))
        assertTrue(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = false, acknowledged = true))
        assertFalse(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = false, acknowledged = false))
        assertTrue(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = null, acknowledged = true))
        assertFalse(OemAutoStartHelper.resolveXiaomiGrantState(miuiOpAllowed = null, acknowledged = false))
    }

    @Test
    fun listenerHealthTracker_sanitizesTokensAndEvaluatesStates() {
        assertEquals("parser_ok_1", ListenerHealthTracker.sanitizeToken("parser:ok/1"))
        assertEquals("a".repeat(48), ListenerHealthTracker.sanitizeToken("a".repeat(80)))
        assertEquals("", ListenerHealthTracker.sanitizeToken("   "))
        assertEquals(
            ListenerHealthTracker.AlertHealthState.OFF,
            ListenerHealthTracker.evaluateAlertHealth(listenerGranted = false, liveConnected = true)
        )
        assertEquals(
            ListenerHealthTracker.AlertHealthState.RECONNECTING,
            ListenerHealthTracker.evaluateAlertHealth(listenerGranted = true, liveConnected = false)
        )
        assertEquals(
            ListenerHealthTracker.AlertHealthState.CONNECTED,
            ListenerHealthTracker.evaluateAlertHealth(listenerGranted = true, liveConnected = true)
        )
    }
}
