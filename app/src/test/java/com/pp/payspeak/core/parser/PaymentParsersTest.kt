package com.pp.payspeak.core.parser

import com.pp.payspeak.model.PaymentSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentParsersTest {

    private val parser = CommonPaymentParser()

    @Test
    fun `parses valid received UPI notifications with commas and paise`() {
        val ev1 = parser.parse("PhonePe: Received ₹500 from Rahul Sharma", PaymentSource.NOTIFICATION)
        assertNotNull(ev1)
        assertEquals(50000L, ev1!!.amount)

        val ev2 = parser.parse("Google Pay: Amit paid you ₹1,250.50", PaymentSource.NOTIFICATION)
        assertNotNull(ev2)
        assertEquals(125050L, ev2!!.amount)

        val ev3 = parser.parse("Paytm: Rs. 99.99 received from Priya", PaymentSource.NOTIFICATION)
        assertNotNull(ev3)
        assertEquals(9999L, ev3!!.amount)

        val ev4 = parser.parse("BHIM: ₹100 .50 credited to your account", PaymentSource.NOTIFICATION)
        assertNotNull(ev4)
        assertEquals(10050L, ev4!!.amount)
    }

    @Test
    fun `accepts paid to you and sent to you phrasing`() {
        val ev1 = parser.parse("Vikram paid to you ₹250", PaymentSource.NOTIFICATION)
        assertNotNull(ev1)
        assertEquals(25000L, ev1!!.amount)

        val ev2 = parser.parse("Neha sent to you ₹75", PaymentSource.NOTIFICATION)
        assertNotNull(ev2)
        assertEquals(7500L, ev2!!.amount)
    }

    @Test
    fun `parses completed outgoing debit payments as DEBIT transaction type`() {
        val ev1 = parser.parse("You paid ₹500 to Rahul", PaymentSource.NOTIFICATION)
        assertNotNull(ev1)
        assertEquals(com.pp.payspeak.model.TransactionType.DEBIT, ev1!!.transactionType)
        assertEquals(50000L, ev1.amount)

        val ev2 = parser.parse("Paid ₹1,200 to Swiggy via UPI", PaymentSource.NOTIFICATION)
        assertNotNull(ev2)
        assertEquals(com.pp.payspeak.model.TransactionType.DEBIT, ev2!!.transactionType)
        assertEquals(120000L, ev2.amount)

        val ev3 = parser.parse("Sent ₹200 from your account to Amit", PaymentSource.NOTIFICATION)
        assertNotNull(ev3)
        assertEquals(com.pp.payspeak.model.TransactionType.DEBIT, ev3!!.transactionType)
        assertEquals(20000L, ev3.amount)

        val ev4 = parser.parse("Transferred Rs. 1,000 to Merchant Store", PaymentSource.NOTIFICATION)
        assertNotNull(ev4)
        assertEquals(com.pp.payspeak.model.TransactionType.DEBIT, ev4!!.transactionType)
        assertEquals(100000L, ev4.amount)

        val ev5 = parser.parse("Rs. 500 debited from A/c XX1234", PaymentSource.NOTIFICATION)
        assertNotNull(ev5)
        assertEquals(com.pp.payspeak.model.TransactionType.DEBIT, ev5!!.transactionType)
        assertEquals(50000L, ev5.amount)
    }

    @Test
    fun `rejects UPI collect requests, failed txns, autopay, OTP, and promos`() {
        assertNull(parser.parse("Rahul requested ₹500 from you. Approve to pay.", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("Collect request of ₹1,500 received from Unknown", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("Payment of ₹500 received failed — please retry", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("AutoPay mandate for ₹199 received", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("Your OTP is 482910 for Rs. 500 received", PaymentSource.NOTIFICATION))
        assertNull(parser.parse("Win up to ₹1000 cashback offer received!", PaymentSource.NOTIFICATION))
    }
}
