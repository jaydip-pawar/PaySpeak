package com.pp.payspeak.core.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordPieceTokenizerTest {

    @Test
    fun `tokenizes text into subwords and preserves exact character offsets`() {
        val vocab = mapOf(
            "[PAD]" to 0L,
            "[UNK]" to 100L,
            "[CLS]" to 101L,
            "[SEP]" to 102L,
            "received" to 200L,
            "₹" to 201L,
            "500" to 202L,
            "from" to 203L,
            "ra" to 204L,
            "##hul" to 205L
        )
        val tokenizer = WordPieceTokenizer(vocab)
        val raw = "Received ₹500 from Rahul"
        val out = tokenizer.tokenize(raw)

        // [CLS], received, ₹, 500, from, ra, ##hul, [SEP]
        assertEquals(8, out.inputIds.size)
        assertEquals(101L, out.inputIds[0])
        assertEquals(202L, out.inputIds[3])
        assertEquals(204L, out.inputIds[5])
        assertEquals(205L, out.inputIds[6])
        assertEquals(102L, out.inputIds[7])

        // Verify character span reconstruction on original case string
        val (amtS, amtE) = out.charSpans[3]
        assertEquals("500", raw.substring(amtS, amtE))

        val (raS, _) = out.charSpans[5]
        val (_, hulE) = out.charSpans[6]
        assertEquals("Rahul", raw.substring(raS, hulE))
        assertTrue(out.attentionMask.all { it == 1L })
    }
}
