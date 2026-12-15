package com.pp.payspeak.core.feedback

import com.pp.payspeak.core.extraction.PaymentExtractionEngine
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

    @Test
    fun `auto-collects low-confidence ONNX fallback rescues, borderline accepts, and borderline rejects`() {
        val sampleSmsEvent = PaymentEvent(
            amount = 50000L,
            sender = "Unknown",
            appName = PaymentApp.BANK_SMS,
            success = true,
            source = PaymentSource.SMS,
            confidenceScore = 0.80f,
            rawText = "A/c XX1234 credited by Rs 500.00 via UPI Ref 434712345678 - HDFC Bank",
            sourceIdentifier = "VM-HDFCBK-S",
            transactionType = TransactionType.CREDIT
        )

        // Trigger A: ONNX uncertain -> rescued by deterministic fallback rules
        val fallbackRescue = AutoTelemetryCollector.evaluateLowConfidenceOnnx(
            rawText = sampleSmsEvent.rawText,
            source = PaymentSource.SMS,
            sourceIdentifier = "VM-HDFCBK-S",
            appHint = PaymentApp.BANK_SMS,
            outcome = PaymentExtractionEngine.ExtractionOutcome(
                event = sampleSmsEvent,
                reason = "rules_fallback_credit",
                onnxState = "UNCERTAIN",
                onnxConfidence = 0f
            )
        )
        assertTrue("Fallback rescue after ONNX UNCERTAIN should collect", fallbackRescue.shouldCollect)
        assertEquals("FALSE_NEGATIVE", fallbackRescue.reportType)
        assertEquals("AUTO_LOW_CONFIDENCE_ONNX:fallback_uncertain", fallbackRescue.subReason)

        // Trigger B: Borderline ONNX acceptance (0.78..0.86) on known UPI app notification
        val notifEvent = sampleSmsEvent.copy(
            appName = PaymentApp.PHONEPE,
            source = PaymentSource.NOTIFICATION,
            sourceIdentifier = "com.phonepe.app",
            rawText = "Received ₹500 on PhonePe from Rahul"
        )
        val borderlineAccept = AutoTelemetryCollector.evaluateLowConfidenceOnnx(
            rawText = notifEvent.rawText,
            source = PaymentSource.NOTIFICATION,
            sourceIdentifier = "com.phonepe.app",
            appHint = PaymentApp.PHONEPE,
            outcome = PaymentExtractionEngine.ExtractionOutcome(
                event = notifEvent,
                reason = "onnx_ner_credit",
                onnxState = "CREDIT",
                onnxConfidence = 0.81f
            )
        )
        assertTrue("Borderline ONNX acceptance (0.81) should collect", borderlineAccept.shouldCollect)
        assertEquals("FALSE_POSITIVE", borderlineAccept.reportType)
        assertEquals("AUTO_LOW_CONFIDENCE_ONNX:borderline_accept", borderlineAccept.subReason)

        // Trigger C: Borderline ONNX rejection (0.55..0.88) on payment-looking bank SMS
        val borderlineReject = AutoTelemetryCollector.evaluateLowConfidenceOnnx(
            rawText = "A/c XX1234 credited Rs 750.00 by IMPS transfer ref 998877665544",
            source = PaymentSource.SMS,
            sourceIdentifier = "VM-HDFCBK-S",
            appHint = PaymentApp.BANK_SMS,
            outcome = PaymentExtractionEngine.ExtractionOutcome(
                event = null,
                reason = "onnx_ner_rejected_otp_or_info",
                onnxState = "REJECTED_OTP_OR_INFO",
                onnxConfidence = 0.72f
            )
        )
        assertTrue("Borderline ONNX rejection (0.72) on payment SMS should collect", borderlineReject.shouldCollect)
        assertEquals("FALSE_NEGATIVE", borderlineReject.reportType)
        assertEquals("AUTO_LOW_CONFIDENCE_ONNX:borderline_reject", borderlineReject.subReason)
    }

    @Test
    fun `never collects low-confidence ONNX telemetry for WhatsApp, OTPs, unknown apps, confident predictions, or promos`() {
        val sampleEvent = PaymentEvent(
            amount = 50000L,
            sender = "Rahul",
            appName = PaymentApp.PHONEPE,
            success = true,
            source = PaymentSource.NOTIFICATION,
            confidenceScore = 0.81f,
            rawText = "Received ₹500 from Rahul",
            sourceIdentifier = "com.phonepe.app",
            transactionType = TransactionType.CREDIT
        )
        val borderlineOutcome = PaymentExtractionEngine.ExtractionOutcome(
            event = sampleEvent,
            reason = "onnx_ner_credit",
            onnxState = "CREDIT",
            onnxConfidence = 0.81f
        )

        // 1. WhatsApp strictly excluded
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "Received ₹500 from Rahul",
                source = PaymentSource.NOTIFICATION,
                sourceIdentifier = "com.whatsapp",
                appHint = PaymentApp.WHATSAPP,
                outcome = borderlineOutcome
            ).shouldCollect
        )

        // 2. OTP / MPIN / CVV strictly excluded even on borderline ONNX result
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "123456 is your OTP for Rs 500 credited txn on A/c XX1234",
                source = PaymentSource.SMS,
                sourceIdentifier = "VM-HDFCBK-S",
                appHint = PaymentApp.BANK_SMS,
                outcome = PaymentExtractionEngine.ExtractionOutcome(
                    event = null,
                    reason = "onnx_ner_rejected_otp_or_info",
                    onnxState = "REJECTED_OTP_OR_INFO",
                    onnxConfidence = 0.70f
                )
            ).shouldCollect
        )

        // 3. Unknown / uncatalogued notification app strictly excluded
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "Received ₹500 from friend",
                source = PaymentSource.NOTIFICATION,
                sourceIdentifier = "com.random.messenger",
                appHint = PaymentApp.UNKNOWN,
                outcome = borderlineOutcome,
                isCataloguedNotificationPackage = false
            ).shouldCollect
        )
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "Received ₹500 from friend",
                source = PaymentSource.NOTIFICATION,
                sourceIdentifier = "com.random.messenger",
                appHint = PaymentApp.BANK_SMS,
                outcome = borderlineOutcome,
                isCataloguedNotificationPackage = false
            ).shouldCollect
        )

        // 4. High-confidence acceptance (>= 0.87) or high-confidence rejection (>= 0.89 / 1.0 veto) excluded
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "Received ₹500 on PhonePe",
                source = PaymentSource.NOTIFICATION,
                sourceIdentifier = "com.phonepe.app",
                appHint = PaymentApp.PHONEPE,
                outcome = borderlineOutcome.copy(onnxConfidence = 0.94f)
            ).shouldCollect
        )
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "A/c XX1234 credited Rs 500",
                source = PaymentSource.SMS,
                sourceIdentifier = "VM-HDFCBK-S",
                appHint = PaymentApp.BANK_SMS,
                outcome = PaymentExtractionEngine.ExtractionOutcome(
                    event = null,
                    reason = "onnx_ner_rejected_spam_or_promo",
                    onnxState = "REJECTED_SPAM_OR_PROMO",
                    onnxConfidence = 0.96f
                )
            ).shouldCollect
        )
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "A/c XX1234 credited Rs 500",
                source = PaymentSource.SMS,
                sourceIdentifier = "VM-HDFCBK-S",
                appHint = PaymentApp.BANK_SMS,
                outcome = PaymentExtractionEngine.ExtractionOutcome(
                    event = null,
                    reason = "onnx_ner_rejected_spam_or_promo",
                    onnxState = "REJECTED_SPAM_OR_PROMO",
                    onnxConfidence = 1.0f
                )
            ).shouldCollect
        )

        // 5. ONNX disabled/unavailable must not fire fallback rescue trigger
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "A/c XX1234 credited Rs 500",
                source = PaymentSource.SMS,
                sourceIdentifier = "VM-HDFCBK-S",
                appHint = PaymentApp.BANK_SMS,
                outcome = PaymentExtractionEngine.ExtractionOutcome(
                    event = sampleEvent,
                    reason = "rules_fallback_credit",
                    onnxState = "UNAVAILABLE",
                    onnxConfidence = 0f
                )
            ).shouldCollect
        )

        // 6. Cashback/promo/failed wording excluded on borderline reject
        assertFalse(
            AutoTelemetryCollector.evaluateLowConfidenceOnnx(
                rawText = "Congratulations! You got Rs 50 cashback reward on PhonePe UPI payment!",
                source = PaymentSource.NOTIFICATION,
                sourceIdentifier = "com.phonepe.app",
                appHint = PaymentApp.PHONEPE,
                outcome = PaymentExtractionEngine.ExtractionOutcome(
                    event = null,
                    reason = "onnx_ner_rejected_spam_or_promo",
                    onnxState = "REJECTED_SPAM_OR_PROMO",
                    onnxConfidence = 0.74f
                )
            ).shouldCollect
        )
    }
}
