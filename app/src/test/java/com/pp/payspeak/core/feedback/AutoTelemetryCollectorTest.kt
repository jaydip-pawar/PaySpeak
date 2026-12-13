package com.pp.payspeak.core.feedback

import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTelemetryCollectorTest {

    @Test
    fun `never auto-collects WhatsApp messages, OTPs, promos, bills, or intentional non-transaction vetoes`() {
        // WhatsApp MUST ALWAYS be excluded
        assertFalse(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "Received Rs 500 from Rahul",
                source = PaymentSource.NOTIFICATION,
                appHint = PaymentApp.WHATSAPP,
                reason = "notif_no_amount"
            )
        )
        // OTP excluded
        assertFalse(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "482910 is your OTP for Rs 5000 UPI txn on A/c XX1234",
                source = PaymentSource.SMS,
                appHint = PaymentApp.BANK_SMS,
                reason = "sms_no_amount"
            )
        )
        // Promo / ONNX rejection excluded
        assertFalse(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "Congratulations! You won Rs 1000 cashback on RummyCircle!",
                source = PaymentSource.SMS,
                appHint = PaymentApp.BANK_SMS,
                reason = "onnx_ner_rejected_spam_or_promo"
            )
        )
        // Failed/KYC/mandate notification without Rs/₹ must return veto reason and NOT be auto-collected
        val failedNoAmt = com.pp.payspeak.core.parser.CommonPaymentParser().parseWithReason(
            "PhonePe: Payment failed for your UPI transaction 981234",
            PaymentSource.NOTIFICATION
        )
        assertEquals("notif_non_transaction_veto", failedNoAmt.reason)
        assertFalse(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "PhonePe: Payment failed for your UPI transaction 981234",
                source = PaymentSource.NOTIFICATION,
                appHint = PaymentApp.PHONEPE,
                reason = failedNoAmt.reason
            )
        )
        assertFalse(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "Complete KYC for your bank account 1234 immediately",
                source = PaymentSource.NOTIFICATION,
                appHint = PaymentApp.BANK_SMS,
                reason = "notif_no_amount"
            )
        )
    }

    @Test
    fun `auto-collects payment-looking SMS or notification when amount or parser fails`() {
        assertTrue(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "Your A/c XX9988 credited via UPI by Ramesh. New format Rs five hundred ref 123456789012",
                source = PaymentSource.SMS,
                appHint = PaymentApp.BANK_SMS,
                reason = "sms_no_amount"
            )
        )
        assertTrue(
            AutoTelemetryCollector.shouldAutoCollectFailure(
                rawText = "PhonePe Business: Payment credited successfully Rs 450 ref 12345",
                source = PaymentSource.NOTIFICATION,
                appHint = PaymentApp.PHONEPE_BUSINESS,
                reason = "notif_no_txn_signal"
            )
        )
    }

    @Test
    fun `auto-collects missing bank or app name only for unmapped notifications and unseen rural or coop SMS`() {
        val knownNotif = PaymentEvent(
            amount = 50000L,
            sender = "Unknown",
            appName = PaymentApp.PHONEPE,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.99f,
            rawText = "Received ₹500 on PhonePe",
            sourceIdentifier = "com.phonepe.app",
            transactionType = TransactionType.CREDIT
        )
        assertFalse("Known named notification app should NOT trigger missing-app telemetry", AutoTelemetryCollector.shouldAutoCollectMissingBankOrApp(knownNotif))

        val unmappedTpapNotif = knownNotif.copy(
            appName = PaymentApp.BANK_SMS,
            sourceIdentifier = "com.nextbillion.groww"
        )
        assertTrue("Notification mapped to BANK_SMS (unspoken app name) SHOULD trigger missing-app telemetry", AutoTelemetryCollector.shouldAutoCollectMissingBankOrApp(unmappedTpapNotif))

        val knownBankSms = PaymentEvent(
            amount = 50000L,
            sender = "Unknown",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.99f,
            rawText = "A/c XX1234 credited by Rs. 500.00 via UPI - HDFC Bank",
            sourceIdentifier = "VM-HDFCBK-S",
            transactionType = TransactionType.CREDIT
        )
        assertFalse("Known bank SMS (HDFC) must NOT spam missing-bank telemetry", AutoTelemetryCollector.shouldAutoCollectMissingBankOrApp(knownBankSms))

        val unseenCoopBankSms = knownBankSms.copy(
            rawText = "Ac XX7788 credited by Rs 500.00 via UPI Ref 434712345678 -ZXYN",
            sourceIdentifier = "VM-ZXYNBK-S"
        )
        assertTrue("Unseen regional/coop bank SMS containing 'credited' MUST trigger missing-bank telemetry (no 'cred' false match)", AutoTelemetryCollector.shouldAutoCollectMissingBankOrApp(unseenCoopBankSms))

        val h1 = PrivacyScrubber.structuralHash("AUTO_MISSING_BANK_APP", "SMS", "VM-ZXYNBK-S", "ac xx0000 cr rs 100.00")
        val h2 = PrivacyScrubber.structuralHash("AUTO_MISSING_BANK_APP", "SMS", "VM-ABCDCO-S", "ac xx0000 cr rs 100.00")
        assertNotEquals("Distinct unseen bank headers must have distinct structural hashes", h1, h2)
    }
}
