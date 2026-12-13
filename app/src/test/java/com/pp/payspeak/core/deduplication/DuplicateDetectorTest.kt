package com.pp.payspeak.core.deduplication

import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DuplicateDetectorTest {

    private var fakeNow = 1_700_000_000_000L
    private lateinit var manager: PaymentEventManager

    @Before
    fun setUp() {
        PaymentEventManager.clearInMemoryState()
        fakeNow = 1_700_000_000_000L
        manager = PaymentEventManager(database = null, clock = { fakeNow })
    }

    private fun event(
        amount: Long,
        sender: String,
        app: PaymentApp,
        source: PaymentSource,
        rawText: String
    ) = PaymentEvent(
        amount = amount,
        sender = sender,
        appName = app,
        success = true,
        source = source,
        confidenceScore = 0.8f,
        rawText = rawText
    )

    @Test
    fun `extractUtrs ignores ordinary English words without digits`() {
        val utrs = manager.extractUtrs("Transaction successful for payment received available")
        assertTrue(utrs.isEmpty())

        val validUtrs = manager.extractUtrs("Credited Rs 500 Refno 412345678901 via UPI")
        assertEquals(setOf("412345678901"), validUtrs)
    }

    @Test
    fun `extractUtrs excludes masked bank accounts and 10-digit Indian mobile numbers so distinct payments never collide`() = runBlocking {
        val maskedOnly = manager.extractUtrs("A/c XXXXXX1234 credited by Rs 50 from 9876543210 on card 1234XXXX5678")
        assertTrue("Expected no false UTRs from masked account or phone number, got $maskedOnly", maskedOnly.isEmpty())

        // Two different customers pay ₹50 into the SAME merchant bank account within 60 seconds
        val sms1 = event(5000L, "Customer1", PaymentApp.BANK_SMS, PaymentSource.SMS, "A/c XXXXXX4331 credited Rs 50.00 via UPI from 9876543210")
        val sms2 = event(5000L, "Customer2", PaymentApp.BANK_SMS, PaymentSource.SMS, "A/c XXXXXX4331 credited Rs 50.00 via UPI from 9811223344")
        assertNotNull(manager.procesPaymentEvent(sms1))
        fakeNow += 45_000L
        assertNotNull(manager.procesPaymentEvent(sms2))
    }

    @Test
    fun `suppresses identical same-source notification within 20s`() = runBlocking {
        val ev1 = event(50000L, "Rahul", PaymentApp.PHONEPE, PaymentSource.NOTIFICATION, "PhonePe: Received ₹500 from Rahul")
        assertNotNull(manager.procesPaymentEvent(ev1))

        fakeNow += 5_000L
        assertNull(manager.procesPaymentEvent(ev1))
    }

    @Test
    fun `allows two distinct fixed-price merchant payments of same amount within 2 minutes`() = runBlocking {
        val customer1 = event(2000L, "Amit", PaymentApp.GOOGLE_PAY, PaymentSource.NOTIFICATION, "Google Pay: Amit paid you ₹20")
        val customer2 = event(2000L, "Sneha", PaymentApp.GOOGLE_PAY, PaymentSource.NOTIFICATION, "Google Pay: Sneha paid you ₹20")

        assertNotNull(manager.procesPaymentEvent(customer1))
        fakeNow += 25_000L
        assertNotNull(manager.procesPaymentEvent(customer2))
    }

    @Test
    fun `disjoint valid UTRs are treated as distinct payments even across sources`() = runBlocking {
        val ev1 = event(10000L, "Customer", PaymentApp.PAYTM, PaymentSource.NOTIFICATION, "Paytm: Received ₹100 Ref 412345678901")
        val ev2 = event(10000L, "Customer", PaymentApp.UNKNOWN, PaymentSource.SMS, "A/c credited by Rs. 100 Ref 498765432109")

        assertNotNull(manager.procesPaymentEvent(ev1))
        fakeNow += 10_000L
        assertNotNull(manager.procesPaymentEvent(ev2))
    }

    @Test
    fun `suppresses trailing lower-priority SMS after Notification for same payment`() = runBlocking {
        val notif = event(50000L, "Rahul", PaymentApp.PHONEPE, PaymentSource.NOTIFICATION, "PhonePe: Received ₹500 from Rahul")
        val sms = event(50000L, "Unknown", PaymentApp.UNKNOWN, PaymentSource.SMS, "A/c XX1234 credited by Rs. 500.00 via UPI")

        assertNotNull(manager.procesPaymentEvent(notif))
        fakeNow += 4_000L
        assertNull(manager.procesPaymentEvent(sms))
    }

    @Test
    fun `allows higher-priority Notification within 3s after SMS to upgrade announcement`() = runBlocking {
        val sms = event(50000L, "Unknown", PaymentApp.UNKNOWN, PaymentSource.SMS, "A/c XX1234 credited by Rs. 500.00 via UPI")
        val notif = event(50000L, "Rahul", PaymentApp.GOOGLE_PAY, PaymentSource.NOTIFICATION, "Google Pay: Rahul paid you ₹500")

        assertNotNull(manager.procesPaymentEvent(sms))
        fakeNow += 1_500L
        assertNotNull(manager.procesPaymentEvent(notif))
    }
}
