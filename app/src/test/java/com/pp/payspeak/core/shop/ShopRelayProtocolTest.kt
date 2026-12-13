package com.pp.payspeak.core.shop

import com.pp.payspeak.core.utils.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShopRelayProtocolTest {

    @Test
    fun `buildZeroPiiPublishJson emits strictly whitelisted zero-PII fields`() {
        val raw = ShopRelayProtocol.buildZeroPiiPublishJson(
            shopId = "shop_abc123",
            payload = ShopPaymentRelayPayload(
                eventId = "ev_1",
                amountPaise = 25000L,
                txnType = "CREDIT",
                appName = "PHONEPE",
                sourcePackage = "com.phonepe.app",
                bankLabel = "PhonePe"
            )
        )
        val json = MiniJson.parseObject(raw)
        assertNotNull(json)
        assertEquals("shop_abc123", json!!["shop_id"])
        assertEquals(25000L, (json["amount_paise"] as Number).toLong())
        assertEquals("CREDIT", json["txn_type"])
        assertEquals("PHONEPE", json["app_name"])
        assertEquals("com.phonepe.app", json["source_package"])
        assertEquals("PhonePe", json["bank_label"])

        // Guarantee ZERO PII keys exist in relayed payload
        for (forbidden in listOf("sender", "raw_text", "rawText", "balance", "otp", "phone", "account", "vpa")) {
            assertFalse("Forbidden PII key $forbidden must not be serialized", json.containsKey(forbidden))
        }
    }

    @Test
    fun `computeExpectedWebSocketAccept matches official RFC 6455 section 1_3 vector`() {
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            ShopRelayProtocol.computeExpectedWebSocketAccept("dGhlIHNhbXBsZSBub25jZQ==")
        )
    }

    @Test
    fun `buildMaskedClientFrame encodes short and 16-bit extended frames per RFC 6455`() {
        val mask = byteArrayOf(0x37, 0xFA.toByte(), 0x21, 0x3D)
        val pingPayload = "ping".toByteArray(Charsets.UTF_8)
        val shortFrame = ShopRelayProtocol.buildMaskedClientFrame(0x1, pingPayload, mask)
        assertEquals(0x81.toByte(), shortFrame[0]) // FIN + Text
        assertEquals((0x80 or 4).toByte(), shortFrame[1]) // MASK + len=4
        // Unmask bytes 6..9 and verify roundtrip == "ping"
        val unmasked = ByteArray(4) { i -> (shortFrame[6 + i].toInt() xor mask[i and 3].toInt()).toByte() }
        assertEquals("ping", String(unmasked, Charsets.UTF_8))

        val longPayload = "X".repeat(200).toByteArray(Charsets.UTF_8)
        val extFrame = ShopRelayProtocol.buildMaskedClientFrame(0x1, longPayload, mask)
        assertEquals((0x80 or 126).toByte(), extFrame[1])
        val encodedLen = ((extFrame[2].toInt() and 0xFF) shl 8) or (extFrame[3].toInt() and 0xFF)
        assertEquals(200, encodedLen)
        assertEquals(2 + 2 + 4 + 200, extFrame.size)
    }

    @Test
    fun `parseRelayedPayment validates positive seq and amount`() {
        val valid = ShopRelayProtocol.parseRelayedPayment(
            """{"seq":5,"event_id":"e5","amount_paise":15000,"txn_type":"CREDIT","app_name":"GOOGLE_PAY","source_package":"com.google.android.apps.nbu.paisa.user","bank_label":"Google Pay","created_at":1700000000000}"""
        )
        assertNotNull(valid)
        assertEquals(5L, valid!!.seq)
        assertEquals(15000L, valid.amountPaise)
        assertTrue(valid.appName == "GOOGLE_PAY")

        assertNull(ShopRelayProtocol.parseRelayedPayment("""{"seq":0,"amount_paise":100}"""))
        assertNull(ShopRelayProtocol.parseRelayedPayment("""{"seq":2,"amount_paise":0}"""))
    }
}
