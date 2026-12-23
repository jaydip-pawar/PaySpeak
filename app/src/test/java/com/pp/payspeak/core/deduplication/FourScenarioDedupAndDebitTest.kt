package com.pp.payspeak.core.deduplication

import com.pp.payspeak.core.parser.CommonPaymentParser
import com.pp.payspeak.core.parser.SmsAmountEngine
import com.pp.payspeak.core.parser.SmsCategory
import com.pp.payspeak.core.parser.TxnType
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.NotificationListenerServiceImpl
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Exhaustive verification of ALL 4 real-world PaySpeak deduplication scenarios + Indian bank debit detection:
 * - Scenario A: Notification + SMS for the same payment -> speaks ONCE (zero double-speak, zero 2nd row)
 * - Scenario B: Bidirectional first-arriver wins (SMS-first -> Notif-second at 400ms, 15s, 45s AND Notif-first -> SMS-second at 5s, 45s, 90s)
 * - Scenario C: Same customer paying the exact same amount TWICE -> detected & spoken as 2 SEPARATE payments
 * - Scenario D: Carrier re-delivering the exact same Bank SMS twice (even 3 minutes later) -> suppressed as DUPLICATE
 * - Debit matrix: GS Mahanagar Bank, SBI, HDFC, ICICI, Axis, PNB, Kotak, BOB, Canara, Union, BOI, IDFC, IndusInd, UPI apps, WhatsApp debit
 */
class FourScenarioDedupAndDebitTest {

    private var fakeNow = 1_700_000_000_000L
    private lateinit var manager: PaymentEventManager

    @Before
    fun setUp() {
        PaymentEventManager.clearInMemoryState()
        fakeNow = 1_700_000_000_000L
        manager = PaymentEventManager(database = null, clock = { fakeNow })
    }

    private fun ev(
        amount: Long,
        sender: String,
        app: PaymentApp,
        source: PaymentSource,
        rawText: String,
        type: TransactionType = TransactionType.CREDIT,
        notifKey: String = "",
        notifWhen: Long = 0L
    ) = PaymentEvent(
        amount = amount,
        sender = sender,
        appName = app,
        success = true,
        source = source,
        confidenceScore = 0.95f,
        rawText = rawText,
        timestamp = fakeNow,
        transactionType = type,
        notificationKey = notifKey,
        notificationWhen = notifWhen
    )

    @Test
    fun `Scenario A - Notification first then delayed Bank SMS (45s later with VPA sender) speaks only ONCE`() = runBlocking {
        val notif = ev(
            amount = 50000L,
            sender = "Jaydip Pawar",
            app = PaymentApp.PHONEPE,
            source = PaymentSource.NOTIFICATION,
            rawText = "PhonePe\nReceived ₹500 from Jaydip Pawar",
            notifKey = "0|com.phonepe.app|101|null|1000",
            notifWhen = fakeNow
        )
        val d1 = manager.processPaymentEventWithDecision(notif)
        assertNotNull(d1.event)
        assertTrue(d1.shouldSpeak)

        // Bank SMS arrives 45s later with a numeric VPA instead of contact display name
        fakeNow += 45_000L
        val sms = ev(
            amount = 50000L,
            sender = "9876543210@ybl",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for INR 500.00 on 13-12-26 by 9876543210@ybl Ref 634712345678. Avl Bal INR 15000.00 -PNB"
        )
        val d2 = manager.processPaymentEventWithDecision(sms)
        assertNull("Delayed Bank SMS for same payment must NOT create 2nd DB row", d2.event)
        assertFalse("Delayed Bank SMS must NOT speak a second time", d2.shouldSpeak)
    }

    @Test
    fun `Scenario B1 - SMS first then Notification inside 900ms grace lets Notification take over speech`() = runBlocking {
        val sms = ev(
            amount = 25000L,
            sender = "jaydip@okicici",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for INR 250.00 on 13-12-26 Ref 634711112222. Avl Bal INR 5000.00 -PNB"
        )
        val d1 = manager.processPaymentEventWithDecision(sms)
        assertNotNull(d1.event)
        assertTrue(d1.shouldSpeak)

        fakeNow += 400L // inside 900ms SMS grace window
        val notif = ev(
            amount = 25000L,
            sender = "Jaydip Pawar",
            app = PaymentApp.GOOGLE_PAY,
            source = PaymentSource.NOTIFICATION,
            rawText = "Google Pay\nJaydip Pawar paid you ₹250"
        )
        val d2 = manager.processPaymentEventWithDecision(notif)
        assertNotNull(d2.event)
        assertTrue("Notification inside grace window should take over speech", d2.shouldSpeak)
        assertTrue(d2.upgradedExistingSms)
        assertTrue("Pending SMS must be marked superseded so it skips speech", PaymentEventManager.wasSmsSupersededByNotification(d1.dedupRecordId))
    }

    @Test
    fun `Scenario B2 - SMS first already spoke, then Notification arrives 20s later upgrades DB silently WITHOUT double-speaking`() = runBlocking {
        val sms = ev(
            amount = 25000L,
            sender = "jaydip@okicici",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for INR 250.00 on 13-12-26 Ref 634711113333. Avl Bal INR 5000.00 -PNB"
        )
        val d1 = manager.processPaymentEventWithDecision(sms)
        assertTrue(d1.shouldSpeak)

        fakeNow += 1_000L
        PaymentEventManager.markSmsSpeechStarted(d1.dedupRecordId)

        fakeNow += 20_000L // 21s after SMS already spoke!
        val notif = ev(
            amount = 25000L,
            sender = "Jaydip Pawar",
            app = PaymentApp.PHONEPE,
            source = PaymentSource.NOTIFICATION,
            rawText = "PhonePe\nReceived ₹250 from Jaydip Pawar"
        )
        val d2 = manager.processPaymentEventWithDecision(notif)
        assertNotNull("Should return upgraded event for Room in-place icon upgrade", d2.event)
        assertTrue(d2.upgradedExistingSms)
        assertFalse("Notification arriving AFTER SMS spoke MUST NOT speak a second time!", d2.shouldSpeak)
    }

    @Test
    fun `Scenario C1 - Same customer pays exact same amount TWICE (Notif+SMS each) announces BOTH payments`() = runBlocking {
        // Payment #1: PhonePe Notif + Bank SMS
        val notif1 = ev(
            amount = 5000L,
            sender = "Rahul Sharma",
            app = PaymentApp.PHONEPE,
            source = PaymentSource.NOTIFICATION,
            rawText = "PhonePe\nReceived ₹50 from Rahul Sharma",
            notifKey = "0|com.phonepe.app|201|null|1000",
            notifWhen = fakeNow
        )
        val p1n = manager.processPaymentEventWithDecision(notif1)
        assertTrue("Payment #1 notification must speak", p1n.shouldSpeak)

        fakeNow += 3_000L
        val sms1 = ev(
            amount = 5000L,
            sender = "rahul@ybl",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for INR 50.00 on 13-12-26 10:00:03 by rahul@ybl Ref 634700000001. Avl Bal INR 5050.00 -PNB"
        )
        val p1s = manager.processPaymentEventWithDecision(sms1)
        assertFalse("Payment #1 SMS must pair with Notif #1 and stay silent", p1s.shouldSpeak)

        // Payment #2: SAME customer pays ₹50 again 8 seconds later!
        fakeNow += 8_000L
        val notif2 = ev(
            amount = 5000L,
            sender = "Rahul Sharma",
            app = PaymentApp.PHONEPE,
            source = PaymentSource.NOTIFICATION,
            rawText = "PhonePe\nReceived ₹50 from Rahul Sharma",
            notifKey = "0|com.phonepe.app|202|null|1000",
            notifWhen = fakeNow
        )
        val p2n = manager.processPaymentEventWithDecision(notif2)
        assertNotNull("Payment #2 from SAME customer MUST NOT be swallowed by Payment #1", p2n.event)
        assertTrue("Payment #2 notification MUST speak!", p2n.shouldSpeak)

        fakeNow += 3_000L
        val sms2 = ev(
            amount = 5000L,
            sender = "rahul@ybl",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for INR 50.00 on 13-12-26 10:00:14 by rahul@ybl Ref 634700000002. Avl Bal INR 5100.00 -PNB"
        )
        val p2s = manager.processPaymentEventWithDecision(sms2)
        assertFalse("Payment #2 SMS must pair 1-to-1 with Notif #2 and stay silent", p2s.shouldSpeak)
    }

    @Test
    fun `Scenario C2 - Same bank GS Mahanagar debit SMS sent TWICE with same landline helpline announces BOTH`() = runBlocking {
        // Real bug reproduced: bank helpline/block numbers must NEVER be extracted as UTRs!
        val sms1Text = "Sent Rs.1.00 from A/c XX4331 to jaydip@okicici on 13-12-2026 22:10:00 Avl Bal Rs.3704.94 Ref 634712345678 Not You? Call 02226535353/SMS BLOCKUPI to 9223008333 Never share PIN/OTP -GS Mahanagar Bank"
        val sms2Text = "Sent Rs.1.00 from A/c XX4331 to jaydip@okicici on 13-12-2026 22:10:15 Avl Bal Rs.3703.94 Ref 634712345679 Not You? Call 02226535353/SMS BLOCKUPI to 9223008333 Never share PIN/OTP -GS Mahanagar Bank"

        val utrs1 = PaymentEventManager.extractUtrsStatic(sms1Text)
        val utrs2 = PaymentEventManager.extractUtrsStatic(sms2Text)
        assertEquals("Helpline 02226535353 and block number 9223008333 must NOT leak into UTRs!", setOf("634712345678"), utrs1)
        assertEquals(setOf("634712345679"), utrs2)

        val d1 = manager.processPaymentEventWithDecision(
            ev(100L, "jaydip@okicici", PaymentApp.BANK_SMS, PaymentSource.SMS, sms1Text, TransactionType.DEBIT)
        )
        assertTrue(d1.shouldSpeak)

        fakeNow += 15_000L
        val d2 = manager.processPaymentEventWithDecision(
            ev(100L, "jaydip@okicici", PaymentApp.BANK_SMS, PaymentSource.SMS, sms2Text, TransactionType.DEBIT)
        )
        assertNotNull("Second ₹1 debit 15s later MUST be detected as a separate payment!", d2.event)
        assertTrue("Second ₹1 debit MUST speak!", d2.shouldSpeak)
    }

    @Test
    fun `Scenario D - Carrier duplicate SMS retry (even 3 minutes later or after Notif pairing) is strictly suppressed`() = runBlocking {
        // Case D1: SMS solo, then telecom carrier re-delivers exact same SMS 3 minutes later
        val smsBody = "A/c XX4331 credited for INR 100.00 on 13-12-26 11:00:00 by RAHUL thru UPI. AvlBal INR 5100.00 -PNB"
        val d1 = manager.processPaymentEventWithDecision(
            ev(10000L, "RAHUL", PaymentApp.BANK_SMS, PaymentSource.SMS, smsBody)
        )
        assertTrue(d1.shouldSpeak)

        fakeNow += 180_000L // 3 minutes later!
        val d2 = manager.processPaymentEventWithDecision(
            ev(10000L, "RAHUL", PaymentApp.BANK_SMS, PaymentSource.SMS, smsBody)
        )
        assertNull("Carrier SMS duplicate 3 minutes later MUST be suppressed", d2.event)
        assertFalse(d2.shouldSpeak)

        // Case D2: Notif arrived first -> SMS #1 paired & suppressed -> Carrier duplicates SMS #1 90s later
        fakeNow += 400_000L
        val n1 = manager.processPaymentEventWithDecision(
            ev(20000L, "Priya", PaymentApp.PAYTM, PaymentSource.NOTIFICATION, "Paytm\nReceived ₹200 from Priya")
        )
        assertTrue(n1.shouldSpeak)

        fakeNow += 4_000L
        val trailingSms = "A/c XX4331 credited for INR 200.00 on 13-12-26 by PRIYA Ref 634799887766. Bal INR 5300.00 -PNB"
        assertFalse(
            manager.processPaymentEventWithDecision(
                ev(20000L, "PRIYA", PaymentApp.BANK_SMS, PaymentSource.SMS, trailingSms)
            ).shouldSpeak
        )

        fakeNow += 90_000L
        val carrierDup = manager.processPaymentEventWithDecision(
            ev(20000L, "PRIYA", PaymentApp.BANK_SMS, PaymentSource.SMS, trailingSms)
        )
        assertNull("Carrier re-delivery of an already-suppressed SMS MUST still be suppressed", carrierDup.event)
        assertFalse(carrierDup.shouldSpeak)
    }

    @Test
    fun `Credit and Debit for exact same amount on same phone (self-transfer test) NEVER collide`() = runBlocking {
        val debit = ev(
            amount = 100L,
            sender = "jaydip@okicici",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "Sent Rs.1.00 from A/c XX4331 to jaydip@okicici Ref 634755551111 -GS Mahanagar Bank",
            type = TransactionType.DEBIT
        )
        val credit = ev(
            amount = 100L,
            sender = "Jaydip",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX9988 credited for INR 1.00 by Jaydip Ref 634755551111 -PNB",
            type = TransactionType.CREDIT
        )
        assertTrue(manager.processPaymentEventWithDecision(debit).shouldSpeak)
        fakeNow += 1_000L
        assertTrue("Credit for self-transfer ₹1 must NOT collide with Debit ₹1", manager.processPaymentEventWithDecision(credit).shouldSpeak)
    }

    @Test
    fun `All major Indian bank debit SMS formats parse cleanly as GENUINE DEBIT in SmsAmountEngine`() {
        val bankDebits = listOf(
            "Sent Rs.100.00 from A/c XX4331 to jaydip@okicici on 13-12-2026 22:10:00 Avl Bal Rs.3704.94 Ref 634712345678 Not You? Call 1800220400/SMS BLOCKUPI to 9223008333 Never share PIN/OTP -GS Mahanagar Bank" to 100.0,
            "Dear SBI User, your A/c X4331-debited by Rs1.0 on 13Dec26 transfer to JAYDIP Ref No 634712345678 If not done by u, fwd this SMS to 9223008333/Call 1800111109 -SBI" to 1.0,
            "Dear UPI user A/C X4331 debited by 420.0 on date 13Dec26 trf to SWIGGY Refno 634712345678. If not u? call 1800111109. -SBI" to 420.0,
            "Rs.50.00 has been debited from account **4331 to VPA jaydip@okaxis on 13-12-26. Your UPI transaction reference number is 634712345678. -HDFC Bank" to 50.0,
            "Sent Rs.500.00\nFrom HDFC Bank A/C *4331\nTo SWIGGY\nOn 13/12/26\nRef 634712345678" to 500.0,
            "ICICI Bank Acct XX4331 debited for Rs 99.00 on 13-Dec-26; VENDCO credited. UPI:634712345678. Call 18002662 for dispute." to 99.0,
            "Dear Customer, Acct XX1234 is debited with Rs 500.00 on 13-Dec-26 and VPA rahul@okaxis is credited. UPI:634712345678." to 500.0,
            "INR 250.00 debited from A/c no. XX4331 on 13-12-26 22:10:09 IST. UPI/P2P/634712345678/JAYDIP PAWAR. Avl Bal- INR 3704.94 -Axis Bank" to 250.0,
            "A/c X4331 debited for INR 50.00 on 13-12-26 15:37:09 to SWIGGY thru UPI.AvlBal INR 3655.94(UPI:12342323).-PNB" to 50.0,
            "Your a/c no. XXXXXXXX4331 is debited for Rs.50.00 on 13-12-26 and a/c linked to virtual address jaydip@okaxis credited (UPI Ref no 634712345678).-PNB" to 50.0,
            "Sent Rs.150.00 from Kotak Bank AC X4331 to jaydip@okaxis on 13-12-26.UPI Ref 634712345678." to 150.0,
            "Rs.75.00 Dr. from A/C XXXXXX4331 and Cr. to jaydip@ybl. Ref:634712345678. AvlBal:Rs3704.94(13-12-26 22:10:09)-BOB" to 75.0,
            "An amount of INR 300.00 has been DEBITED to your account XXX4331 on 13/12/2026. Total Avail.bal INR 3704.94.- Canara Bank" to 300.0,
            "A/c *4331 Debited for Rs:120.00 on 13-12-2026 22:10:09 by Mob Bk ref no 634712345678 Avl Bal Rs:3704.94 -Union Bank of India" to 120.0,
            "Rs.80.00 debited A/cXX4331 and credited to VPA jaydip@okaxis via UPI Ref No 634712345678 on 13Dec26. -BOI" to 80.0,
            "Your A/c XX4331 is debited by INR 45.00 on 13/12/26 22:10. New Bal :INR 3704.94. -IDFC FIRST Bank" to 45.0,
            "A/c XX4331 debited by Rs 60.00 towards UPI/634712345678/JAYDIP on 13-12-26. Avl Bal Rs 3704.94 -IndusInd Bank" to 60.0
        )

        for ((sms, expectedAmt) in bankDebits) {
            val res = SmsAmountEngine.extract(sms)
            assertEquals("Expected GENUINE_TRANSACTION for: $sms", SmsCategory.GENUINE_TRANSACTION, res.spamResult.category)
            assertEquals("Expected DEBIT for: $sms (reasons=${res.txnType.reasons})", TxnType.DEBIT, res.txnType.type)
            assertNotNull("Expected winning amount for: $sms", res.winner)
            assertEquals("Amount mismatch for: $sms", expectedAmt, res.winner!!.value, 0.01)
        }
    }

    @Test
    fun `UPI and WhatsApp debit notifications pass parser and anti-spoof validator cleanly`() {
        val parser = CommonPaymentParser()
        val debitNotifs = listOf(
            "PhonePe\nPayment Successful\nSuccessfully paid ₹1.00 to Jaydip Pawar" to 100L,
            "Google Pay\nPayment of ₹1.00 to Jaydip Pawar was successful" to 100L,
            "Paytm\n₹150 sent to Jaydip Pawar via Paytm UPI" to 15000L,
            "Money Sent\n₹500.00 sent to Swiggy" to 50000L,
            "Paid ₹100 using State Bank of India **1234 to FamPay" to 10000L,
            "Transaction Successful\n₹50.00 paid to Sharma Tea Stall" to 5000L,
            "Paid ₹25" to 2500L
        )
        for ((txt, expectedPaise) in debitNotifs) {
            val parsed = parser.parse(txt, PaymentSource.NOTIFICATION)
            assertNotNull("Must parse debit notification: $txt", parsed)
            assertEquals("Must classify as DEBIT: $txt", TransactionType.DEBIT, parsed!!.transactionType)
            assertEquals("Amount mismatch for: $txt", expectedPaise, parsed.amount)
        }

        // WhatsApp system & chat debit notifications
        assertTrue(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "WhatsApp",
                latestMessage = "You sent ₹500.00 to Jaydip Pawar"
            )
        )
        assertTrue(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "Payment sent",
                latestMessage = "Sent ₹1.00 to Jaydip Pawar"
            )
        )
        assertTrue(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "Jaydip Pawar",
                latestMessage = "You paid ₹250.00 to Jaydip Pawar"
            )
        )
        // Spoofed chat still blocked
        assertFalse(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "Jaydip Pawar",
                latestMessage = "Send ₹500 to my account please"
            )
        )
    }

    @Test
    fun `Zero-Miss - Informative VPA stem SMS vs distinct named Notification at 8s speaks BOTH`() = runBlocking {
        val sms = ev(
            amount = 5000L,
            sender = "rahul@ybl",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for INR 50.00 by rahul@ybl. Avl Bal INR 1050.00 -PNB"
        )
        val d1 = manager.processPaymentEventWithDecision(sms)
        assertTrue(d1.shouldSpeak)
        PaymentEventManager.markSmsSpeechStarted(d1.dedupRecordId)

        fakeNow += 8_000L
        val notif = ev(
            amount = 5000L,
            sender = "Suresh Patel",
            app = PaymentApp.SUPER_MONEY,
            source = PaymentSource.NOTIFICATION,
            rawText = "₹50.00 received from Suresh Patel"
        )
        val d2 = manager.processPaymentEventWithDecision(notif)
        assertNotNull("Distinct payer Suresh Patel must NOT be swallowed by rahul@ybl SMS!", d2.event)
        assertTrue("Second distinct ₹50 customer payment MUST speak!", d2.shouldSpeak)
    }

    @Test
    fun `Zero-Miss - Uncorroborated anonymous Bank SMS followed by named Notification after 25s speaks BOTH`() = runBlocking {
        val sms = ev(
            amount = 5000L,
            sender = "UPI",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited for Rs. 50.00 via UPI"
        )
        val d1 = manager.processPaymentEventWithDecision(sms)
        assertTrue(d1.shouldSpeak)
        PaymentEventManager.markSmsSpeechStarted(d1.dedupRecordId)

        fakeNow += 25_000L
        val notif = ev(
            amount = 5000L,
            sender = "Rohan Kumar",
            app = PaymentApp.PHONEPE,
            source = PaymentSource.NOTIFICATION,
            rawText = "Received ₹50 from Rohan Kumar"
        )
        val d2 = manager.processPaymentEventWithDecision(notif)
        assertNotNull("Named notification >15s after anonymous Bank SMS must NOT be swallowed!", d2.event)
        assertTrue(d2.shouldSpeak)
    }

    @Test
    fun `Zero-Miss - Disjoint Avl Bal, disjoint same-namespace PSP refs, and 24h causal clock speak BOTH`() = runBlocking {
        // 1. Disjoint ending balances 5s apart
        val bal1 = ev(
            amount = 5000L,
            sender = "UPI",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c XX4331 credited Rs 50.00. Avl Bal INR 5050.00"
        )
        val bal2 = ev(
            amount = 5000L,
            sender = "UPI",
            app = PaymentApp.HDFC_BANK,
            source = PaymentSource.NOTIFICATION,
            rawText = "HDFC Bank: ₹50.00 credited. Avl Bal INR 5100.00"
        )
        assertTrue(manager.processPaymentEventWithDecision(bal1).shouldSpeak)
        fakeNow += 5_000L
        assertTrue("Disjoint closing balances must never merge!", manager.processPaymentEventWithDecision(bal2).shouldSpeak)

        // 2. Disjoint same-namespace PSP refs (SM...)
        fakeNow += 600_000L
        val sm1 = ev(
            amount = 5000L,
            sender = "UPI",
            app = PaymentApp.SUPER_MONEY,
            source = PaymentSource.NOTIFICATION,
            rawText = "Received ₹50 Ref SM261217000001"
        )
        val sm2 = ev(
            amount = 5000L,
            sender = "UPI",
            app = PaymentApp.SUPER_MONEY,
            source = PaymentSource.NOTIFICATION,
            rawText = "Received ₹50 Ref SM261217000002"
        )
        assertTrue(manager.processPaymentEventWithDecision(sm1).shouldSpeak)
        fakeNow += 10_000L
        assertTrue("Disjoint same-namespace SM... refs must speak both!", manager.processPaymentEventWithDecision(sm2).shouldSpeak)

        // 3. 24-hour clock without seconds ("at 19:48") causal veto after 19:46 SMS
        val smsCal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 19)
            set(java.util.Calendar.MINUTE, 46)
            set(java.util.Calendar.SECOND, 0)
        }
        assertTrue(
            PaymentEventManager.isCausallyNewerThanSms(
                "₹1.00 received. Deposited in bank on 17 December at 19:48.",
                smsCal.timeInMillis
            )
        )
    }

    @Test
    fun `Live HyperOS repro - Same payer Paytm SMS then GPay notif 59s later without UTR speaks BOTH, trailing SMS stays silent`() = runBlocking {
        // Payment #2 (Paytm UPI, no notification): Bank SMS speaks and opens Cluster #2 (BANK_SMS slot only)
        val sms2 = ev(
            amount = 100L,
            sender = "Alice Kumar",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c X1234 credited for INR 1.00 on 23-12-26 13:16:27 by Alice Kumar thru UPI.AvlBal INR 5949.56(UPI:672310000102).-PNB"
        )
        val dSms2 = manager.processPaymentEventWithDecision(sms2)
        assertTrue(dSms2.shouldSpeak)
        PaymentEventManager.markSmsSpeechStarted(dSms2.dedupRecordId)

        // Payment #3 (GPay QR, no UTR, no balance, no clock) arrives 59.1s later -> MUST speak immediately!
        fakeNow += 59_095L
        val gpay3 = ev(
            amount = 100L,
            sender = "Alice Kumar Pawar",
            app = PaymentApp.GOOGLE_PAY,
            source = PaymentSource.NOTIFICATION,
            rawText = "Alice Kumar Pawar paid you ₹1.00",
            notifKey = "0|com.google.android.apps.nbu.paisa.user|0|payment_3|10346",
            notifWhen = fakeNow
        )
        val dGpay3 = manager.processPaymentEventWithDecision(gpay3)
        assertNotNull(dGpay3.event)
        assertTrue("GPay repeat ₹1.00 59s after Paytm SMS MUST speak immediately!", dGpay3.shouldSpeak)
        assertFalse("Must NOT silently upgrade earlier Paytm SMS cluster!", dGpay3.upgradedExistingSms)

        // Trailing Bank SMS #3 arrives 14.6s later with disjoint 12-digit UTR & balance -> pairs 1-to-1 with GPay #3
        fakeNow += 14_632L
        val sms3 = ev(
            amount = 100L,
            sender = "Alice Kumar",
            app = PaymentApp.BANK_SMS,
            source = PaymentSource.SMS,
            rawText = "A/c X1234 credited for INR 1.00 on 23-12-26 13:17:40 by Alice Kumar thru UPI.AvlBal INR 5950.56(UPI:672310000103).-PNB"
        )
        val dSms3 = manager.processPaymentEventWithDecision(sms3)
        assertFalse("Trailing SMS #3 for GPay #3 must pair cleanly and stay silent!", dSms3.shouldSpeak)
        assertEquals(dGpay3.clusterId, dSms3.clusterId)
    }

    @Test
    fun `hasSameMinuteEmbeddedClock allows minute rollover backward but rejects +1 minute ahead`() {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 13)
            set(java.util.Calendar.MINUTE, 16)
            set(java.util.Calendar.SECOND, 2)
        }
        assertTrue(
            "Same minute must match",
            PaymentEventManager.hasSameMinuteEmbeddedClock("₹2 at 01:16 PM", cal.timeInMillis)
        )
        assertTrue(
            "Txn at 13:15:59 with SMS at 13:16:02 must match minute rollover",
            PaymentEventManager.hasSameMinuteEmbeddedClock("₹2 at 01:15 PM", cal.timeInMillis)
        )
        assertFalse(
            "Next-minute txn (13:17) must NOT match earlier 13:16 SMS",
            PaymentEventManager.hasSameMinuteEmbeddedClock("₹2 at 01:17 PM", cal.timeInMillis)
        )
    }
}
