package com.pp.payspeak.core.parser

import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.NotificationListenerServiceImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exhaustive Indian banking SMS & UPI notification regression matrix sourced from
 * real Indian bank templates, RBI .bank.in domains, all major UPI apps, and 7 Indic languages.
 */
class IndianBankAndUpiMatrixTest {

    private val parser = CommonPaymentParser()

    @Test
    fun `real Indian bank credit SMS across 20+ banks with RBI bank-in URLs and AvlBal are accurately extracted`() {
        val cases = listOf(
            // SBI
            "Dear UPI user A/C X5412 credited by 500.00 on date 12Dec26 trf to RAHUL SHARMA Refno 434712345678. If not u? call 1800111109 -SBI" to 500.00,
            "Your a/c no. XXXXXXXX1234 is credited by Rs.1,250.50 on 12-12-26 by a/c linked to mobile 98XXXXXX10-SBI. Avl Bal is Rs.14,500.00" to 1250.50,
            // HDFC with RBI .bank.in domain + hdfcbk.io
            "Rs.750.00 credited to HDFC Bank A/c XX4321 on 12-12-26 from VPA amit@okicici (UPI Ref No 434798765432). Avl Bal Rs.25,400.00. Visit hdfc.bank.in" to 750.00,
            "Credit Alert! Rs.2,499.00 deposited to HDFC Bank A/c XX9901 via IMPS Ref 434711223344. Check hdfcbk.io/bal" to 2499.00,
            // ICICI with icici.bank.in & Avbl Bal
            "ICICI Bank Acct XX6789 credited with Rs 3,500.00 on 12-Dec-26. Info: UPI/434755667788/PRIYA. Avbl Bal: Rs 41,200.50. icici.bank.in" to 3500.00,
            // Axis Bank with INR. dot format & axis.bank.in
            "INR. 890.00 credited to A/c no. XX3456 on 12-12-26 at 14:22:10 via UPI/P2M/434722334455/STORE. Avl Bal INR. 18,900.00 -Axis Bank axis.bank.in" to 890.00,
            // PNB with AvlBal glued & INR
            "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB" to 1.00,
            // Kotak with /- suffix & kotak.bank.in
            "Received Rs. 1,500/- in your Kotak Bank A/C X8901 from neha@ybl on 12-12-26. UPI Ref:434700112233. Avl Bal Rs 22,100.00. kotak.bank.in" to 1500.00,
            // Bank of Baroda
            "Rs.625.00 Credited to A/c ...7788 thru UPI/434733445566 by VIKRAM. Total Bal:Rs.19,320.40Cr. -BOB" to 625.00,
            // Canara Bank
            "An amount of INR 420.00 has been CREDITED to your account XXX1122 on 12/12/2026 towards UPI/CR/434744556677. Avl Bal INR 9,100.00 -Canara Bank" to 420.00,
            // Union Bank of India
            "A/c *4455 Credited for Rs:1,100.00 on 12-12-2026 10:15:00 by UPI Ref No 434766778899. Avl Bal Rs:34,200.00 -Union Bank" to 1100.00,
            // Federal Bank (contains fednet.co.in — must NOT trip t.co spam rule!)
            "Rs 950.00 credited to A/c XX2211 on 12-12-26 via UPI Ref 434777889900. Avl Bal Rs 12,000.00. Log in to fednet.co.in -Federal Bank" to 950.00,
            // IndusInd Bank
            "Your IndusInd Bank A/c XX9012 is credited with INR 2,150.00 on 12-12-26 via UPI Ref 434788990011. Avl Bal INR 65,000.00" to 2150.00,
            // IDFC FIRST Bank
            "Your A/C XXXXX5544 is credited by INR 320.00 on 12/12/26 via UPI Ref 434712312312. Updated Balance is INR 8,450.00 -IDFC FIRST Bank" to 320.00,
            // YES Bank
            "INR 1,750.00 credited to YES BANK A/c XX3322 via UPI Ref 434799001122. Bal: INR 27,890.00" to 1750.00,
            // Airtel Payments Bank / IPPB / Jio Payments Bank
            "Rs. 180.00 credited to your Airtel Payments Bank A/c X1234 via UPI Ref 434745645645. Avl Bal Rs. 2,340.00" to 180.00,
            "Your IPPB A/c XX8877 is credited with Rs. 550.00 on 12-12-26 by UPI Ref 434778978978. Avl Bal Rs. 4,500.00" to 550.00,
            // Suffix currency & Cr. shorthand
            "A/c XX9988 Cr. with 250.00 INR on 12-12-26 via IMPS Ref 434732132132. Avl Bal 15000.00 INR" to 250.00,
            // Word "completed" (must NOT trip "mpl" gambling spam!)
            "UPI transaction completed! Rs. 600.00 credited to A/c XX4321 Ref 434765465465. Avl Bal Rs. 9,500.00" to 600.00,
            // RBI security footer ("Never share OTP/PIN") on genuine bank credit SMS
            "A/c XX1234 credited by Rs. 450.00 on 12-12-26 via UPI Ref 434798798798. Avl Bal Rs. 11,200.00. Never share OTP, PIN or CVV with anyone." to 450.00
        )

        for ((sms, expectedAmount) in cases) {
            val res = SmsAmountEngine.extract(sms)
            assertEquals("Expected GENUINE_TRANSACTION for: $sms (got ${res.spamResult})", SmsCategory.GENUINE_TRANSACTION, res.spamResult.category)
            assertEquals("Expected CREDIT for: $sms", TxnType.CREDIT, res.txnType.type)
            assertNotNull("Expected winner for: $sms", res.winner)
            assertEquals("Wrong amount for: $sms", expectedAmount, res.winner!!.value, 0.001)
        }
    }

    @Test
    fun `PhonePe, Google Pay, Paytm, BharatPe, BHIM, Amazon Pay, and WhatsApp notifications classify CREDIT vs DEBIT accurately`() {
        val creditNotifications = listOf(
            // Previously misclassified as DEBIT because of "sent" / "paid" / "transferred"!
            "PhonePe: Rahul Sharma has sent ₹500 to your bank account" to 50000L,
            "Google Pay: Amit Kumar paid ₹1,250.50 to you" to 125050L,
            "PhonePe: Priya transferred ₹350 to your bank account" to 35000L,
            "Paytm for Business: Received ₹240 from Customer. Instant settlement to your bank." to 24000L,
            "PhonePe Business: Received ₹85 from Vikram. Total today ₹4,250" to 8500L,
            "Paytm: You got ₹150 from Neha via UPI" to 15000L,
            "Amazon Pay: ₹499 added to your Amazon Pay balance from UPI" to 49900L,
            "BHIM: ₹75.50 from Ramesh Verma" to 7550L,
            "BharatPe: Payment of ₹1,000/- received from Shopper" to 100000L,
            "Super.money: Received 320 Rs from Kiran" to 32000L,
            "WhatsApp: Jaydip Pawar sent ₹1.00 to You." to 100L,
            // Multilingual Indic credit notifications
            "PhonePe: राहुल ने आपको ₹250 भेजे" to 25000L,
            "PhonePe: ₹५०० प्राप्त हुए राहुल से" to 50000L,
            "Paytm: अमित कडून ₹300 मिळाले" to 30000L,
            "Google Pay: રાજ તરફથી ₹180 મળ્યા" to 18000L,
            "PhonePe: রোহিত থেকে ₹450 পেয়েছেন" to 45000L,
            "Google Pay: ಕಿರಣ್ ಅವರಿಂದ ₹220 ಬಂದಿದೆ" to 22000L,
            "PhonePe: రవి నుండి ₹310 అందింది" to 31000L
        )

        for ((text, expectedPaise) in creditNotifications) {
            val ev = parser.parse(text, PaymentSource.NOTIFICATION)
            assertNotNull("Expected CREDIT parse for: $text", ev)
            assertEquals("Must be CREDIT (not DEBIT!) for: $text", TransactionType.CREDIT, ev!!.transactionType)
            assertEquals("Wrong amount for: $text", expectedPaise, ev.amount)
        }

        val debitNotifications = listOf(
            "Google Pay: You paid ₹450 to Swiggy" to 45000L,
            "PhonePe: Paid ₹1,200 to Zomato" to 120000L,
            "Paytm: Sent ₹800 to Rahul Sharma" to 80000L,
            "BHIM: Transferred ₹2,500 to Electricity Board" to 250000L,
            "A/c XX1234 debited for INR 99.00 on 12-12-26 to NETFLIX AutoPay" to 9900L
        )
        for ((text, expectedPaise) in debitNotifications) {
            val ev = parser.parse(text, PaymentSource.NOTIFICATION)
            assertNotNull("Expected DEBIT parse for: $text", ev)
            assertEquals("Must be DEBIT for: $text", TransactionType.DEBIT, ev!!.transactionType)
            assertEquals("Wrong debit amount for: $text", expectedPaise, ev.amount)
        }
    }

    @Test
    fun `adversarial OTP, collect, future-tense, failed, card bill repayment, and spam SMS are strictly rejected`() {
        val rejectedSms = listOf(
            "482910 is your OTP for UPI transaction of Rs. 5,000.00 on HDFC Bank A/c XX1234. Do not share.",
            "Rs. 649.00 will be debited from your HDFC Bank A/c XX1234 on 15-12-26 towards NETFLIX AutoPay e-mandate.",
            "Your payment of Rs. 1,500.00 to Swiggy failed due to insufficient balance. Any amount deducted will be refunded.",
            "Rahul@okicici has requested Rs. 500.00 from you on UPI. Approve to pay.",
            "Thank you for your payment of Rs. 12,450.00 towards HDFC Bank Credit Card XX9012. Available Credit Limit is Rs. 85,000.",
            "Congratulations! You have won Rs. 10,000 cashback! Click bit.ly/win-now to claim!",
            "Pre-approved Personal Loan of Rs. 5,00,000 credited in 2 mins! Apply now at fastloan.xyz",
            "Play Rummy and win Rs. 25,000 daily bonus! Withdraw to UPI instantly!"
        )
        for (sms in rejectedSms) {
            val res = SmsAmountEngine.extract(sms)
            assertTrue(
                "Must NOT be GENUINE_TRANSACTION credit/debit for: $sms (got cat=${res.spamResult.category}, type=${res.txnType.type})",
                res.spamResult.category != SmsCategory.GENUINE_TRANSACTION
            )
        }
    }

    @Test
    fun `WhatsApp anti-spoof allows WhatsApp Business, invisible LTR marks, tilde names, and trailing dot while blocking spoofs`() {
        // Real WhatsApp notification with invisible U+200E LTR mark and lowercase 'to you.'
        assertTrue(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "\u200eJaydip Pawar",
                latestMessage = "\u200eJaydip Pawar sent ₹250.00 to you.",
                selfDisplayName = "You",
                isGroupConversation = false
            )
        )
        // Unsaved contact with tilde (~) prefix
        assertTrue(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "~Rahul Sharma",
                latestMessage = "Rahul Sharma sent ₹100 to You",
                selfDisplayName = "You",
                isGroupConversation = false
            )
        )
        // Multi-line WhatsApp Business payment alert
        assertTrue(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "WhatsApp Business",
                latestMessage = "Received ₹500.00 from Priya\nCredited to your bank account",
                selfDisplayName = "You",
                isGroupConversation = false
            )
        )
        // Spoofed chat message from a friend impersonating a payment
        assertFalse(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "Random Friend",
                latestMessage = "Received ₹500.00 from Random Friend\nCredited to your bank account",
                selfDisplayName = "You",
                isGroupConversation = false
            )
        )
    }

    @Test
    fun `PackageAppMapper maps newly added Indian banking and UPI apps`() {
        assertEquals(PaymentApp.WHATSAPP, PackageAppMapper.mapPackage("com.whatsapp.w4b"))
        assertEquals(PaymentApp.KOTAK_BANK, PackageAppMapper.mapPackage("com.kotak811mobilebankingapp.instantsavings"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.freecharge.android"))
        assertEquals(PaymentApp.HDFC_BANK, PackageAppMapper.mapPackage("com.hdfcbank.smarthubvyapar"))
        assertEquals(PaymentApp.ICICI_IMOBILE, PackageAppMapper.mapPackage("com.icicibank.eazypay"))
        assertEquals(PaymentApp.SBI_PAY, PackageAppMapper.mapPackage("com.sbi.SBIFreedomPlus"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.Version1"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.bankofbaroda.mconnect"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.jio.myjio"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("org.altruist.BajajExperia"))
        // Newly expanded 2025/2026 TPAPs, SFBs, Private, Foreign & UCB apps
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.nextbillion.groww"))
        assertEquals(PaymentApp.AIRTEL_THANKS, PackageAppMapper.mapPackage("com.airtel.merchant"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.vaibhavkalpe.android.khatabook"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.razorpay.payments.app"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.bandhan.mbandhan"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.ujjivan.mobilebanking"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.saraswatbank.retailbanking"))
        assertEquals(PaymentApp.BANK_SMS, PackageAppMapper.mapPackage("com.dbs.in.digitalbank"))
        assertEquals(PaymentApp.KOTAK_BANK, PackageAppMapper.mapPackage("com.olive.kotak.upi"))
        // Segment-safe prefix check: spoofed/unrelated package sharing prefix must NOT match
        assertEquals(PaymentApp.UNKNOWN, PackageAppMapper.mapPackage("com.whatsappclone"))
        // "Niyo Global: ₹500 received" must NOT be stripped by balance regex ("Global:" != "bal:")
        val niyoEv = parser.parse("Niyo Global: ₹500 received from Rahul", PaymentSource.NOTIFICATION)
        assertNotNull("Niyo Global notification must parse cleanly", niyoEv)
        assertEquals(50000L, niyoEv!!.amount)
        assertEquals(TransactionType.CREDIT, niyoEv.transactionType)
        // BANK_SMS and UNKNOWN must never resolve to a third-party app icon like Freecharge!
        assertNull(PackageAppMapper.primaryPackageFor(PaymentApp.BANK_SMS))
        assertNull(PackageAppMapper.primaryPackageFor(PaymentApp.UNKNOWN))
    }

    @Test
    fun `2025 consolidated RRBs, SFBs, UCBs, internet gateways extract cleanly while payment-link and NACH pre-debit traps are vetoed`() {
        val rrbAndGatewayCredits = listOf(
            "Your Maharashtra Gramin Bank A/c XX4411 credited by Rs. 750.00 on 12-12-26 via UPI Ref 434712345678. Avl Bal Rs. 8,200.00" to 750.00,
            "Andhra Pradesh Grameena Bank: Ac XX8821 Cr INR 1,200.00 via IMPS Ref 434799887766 on 12-12-26. Bal INR 19,500.00" to 1200.00,
            "Capital Small Finance Bank A/c XX3310 credited with Rs. 640.00 via UPI Ref 434755443322. Avl Bal Rs. 11,000.00" to 640.00,
            "TJSB Sahakari Bank: A/c XX5520 credited for Rs. 2,100.00 via NEFT Ref 434711223344. Clear Bal Rs. 45,000.00" to 2100.00,
            "Rs. 1,500.00 credited to A/c XX7712 via Cashfree Payouts Ref 434766778899. Avl Bal Rs. 21,000.00" to 1500.00,
            "Rs. 999.00 credited to A/c XX6600 via BharatQR from Customer. RRN 434722110099. Avl Bal Rs. 14,200.00" to 999.00
        )
        for ((sms, expected) in rrbAndGatewayCredits) {
            val res = SmsAmountEngine.extract(sms)
            assertEquals("Expected GENUINE_TRANSACTION for: $sms", SmsCategory.GENUINE_TRANSACTION, res.spamResult.category)
            assertEquals("Expected CREDIT for: $sms", TxnType.CREDIT, res.txnType.type)
            assertNotNull("Expected amount for: $sms", res.winner)
            assertEquals("Wrong amount for: $sms", expected, res.winner!!.value, 0.001)
        }

        val traps = listOf(
            "Dear Customer, please pay Rs. 1,499.00 for Order #9912 using link: https://rzp.io/i/abc123",
            "Complete your payment of INR 850.00 using secure link cfpe.me/pay99",
            "A/c XX1234 is set for NACH auto-debit of Rs. 5,000.00 on 15-12-26 for Mutual Fund SIP. Keep sufficient balance."
        )
        for (trap in traps) {
            val res = SmsAmountEngine.extract(trap)
            assertTrue(
                "Payment-link / NACH pre-debit trap must NOT be GENUINE_TRANSACTION: $trap (got ${res.spamResult.category})",
                res.spamResult.category != SmsCategory.GENUINE_TRANSACTION
            )
        }
    }

    @Test
    fun `Checker regression guards - Marathi non-credit zhale, refund for failed UPI, Bal CR on debit, and WhatsApp tilde spoof`() {
        // 1. Marathi bare "झाले" on failed/spent/bill notifications must NEVER trigger false CREDIT
        assertNull(parser.parse("PhonePe: ₹500 पेमेंट अयशस्वी झाले", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("Paytm: ₹500 खर्च झाले", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("₹500 चे बिल तयार झाले", PaymentSource.NOTIFICATION))
        // Genuine Marathi "प्राप्त झाले" / "जमा झाले" MUST still parse as CREDIT
        val mrCredit = parser.parse("PhonePe: ₹500 जमा झाले राहुल कडून", PaymentSource.NOTIFICATION)
        assertNotNull(mrCredit)
        assertEquals(TransactionType.CREDIT, mrCredit!!.transactionType)
        assertEquals(50000L, mrCredit.amount)

        // 2. Credit SMS with "Available balance in A/c ... is" and refund for failed UPI txn must NOT be dropped as INFORMATIONAL
        val creditWithAvailBal = "Your A/c XX4331 has been credited with Rs. 500.00 on 13-12-26 via UPI Ref 434712345678. Available balance in A/c XX4331 is Rs. 15,000.00."
        val resAvail = SmsAmountEngine.extract(creditWithAvailBal)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, resAvail.spamResult.category)
        assertEquals(TxnType.CREDIT, resAvail.txnType.type)
        assertEquals(500.0, resAvail.winner!!.value, 0.001)

        val refundFailedTxn = "Rs 799.00 credited to HDFC A/c XX3301 as refund for failed UPI txn Ref 631277665544"
        val resRefund = SmsAmountEngine.extract(refundFailedTxn)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, resRefund.spamResult.category)
        assertEquals(TxnType.CREDIT, resRefund.txnType.type)
        assertEquals(799.0, resRefund.winner!!.value, 0.001)

        // 3. Bank of Maharashtra debit SMS with trailing "Bal Rs. 15,000.00 CR" must stay DEBIT (not UNKNOWN!)
        val debitWithBalCr = "Ac XX1234 debited with Rs. 500.00 on 12-12-26. Bal Rs. 15,000.00 CR - MAHABK"
        val resDebitCr = SmsAmountEngine.extract(debitWithBalCr)
        assertEquals(SmsCategory.GENUINE_TRANSACTION, resDebitCr.spamResult.category)
        assertEquals(TxnType.DEBIT, resDebitCr.txnType.type)
        assertEquals(500.0, resDebitCr.winner!!.value, 0.001)

        // 4. WhatsApp unsaved stranger setting push name to "~Payment received" must be BLOCKED!
        assertFalse(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "~Payment received",
                latestMessage = "Received ₹5000 from Customer",
                selfDisplayName = "You",
                isGroupConversation = false,
                hasChatSenderName = false
            )
        )
        // MessagingStyle chat sender named "WhatsApp" spoofing a payment must also be BLOCKED!
        assertFalse(
            NotificationListenerServiceImpl.isAuthenticWhatsAppPayment(
                title = "WhatsApp",
                latestMessage = "Received ₹5000 from Customer",
                selfDisplayName = "You",
                isGroupConversation = false,
                hasChatSenderName = true
            )
        )
        // Privacy-safe channel tag must redact JID / phone-embedded channel IDs
        val redacted = NotificationListenerServiceImpl.safeChannelTag("919876543210@s.whatsapp.net")
        assertFalse("JID phone number must never appear in channel tag: $redacted", redacted.contains("9876543210"))
        assertTrue(redacted.startsWith("redacted_"))
    }
}
