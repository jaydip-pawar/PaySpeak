package com.pp.payspeak.core.ml

import java.io.File

data class TokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    /** Character span `(startInclusive, endExclusive)` in original text, or `(-1, -1)` for special tokens. */
    val charSpans: List<Pair<Int, Int>>
)

/**
 * Pure-Kotlin WordPiece tokenizer compatible with Apache-2.0 / MIT HuggingFace `vocab.txt`
 * models (MobileBERT, IndicBERT, BERT-tiny, DistilBERT).
 * Tracks exact character offsets so NER span decoding slices straight from the raw message
 * without ever hallucinating digits.
 */
class WordPieceTokenizer(
    private val vocab: Map<String, Long>,
    private val doLowerCase: Boolean = true,
    private val maxSeqLen: Int = 128
) {
    private val clsId: Long = vocab["[CLS]"] ?: 101L
    private val sepId: Long = vocab["[SEP]"] ?: 102L
    private val unkId: Long = vocab["[UNK]"] ?: 100L
    private val padId: Long = vocab["[PAD]"] ?: 0L

    companion object {
        fun fromVocabFile(file: File, doLowerCase: Boolean = true, maxSeqLen: Int = 128): WordPieceTokenizer {
            val map = LinkedHashMap<String, Long>()
            file.readLines(Charsets.UTF_8).forEachIndexed { idx, token ->
                if (token.isNotEmpty()) map[token] = idx.toLong()
            }
            return WordPieceTokenizer(map, doLowerCase, maxSeqLen)
        }
    }

    fun tokenize(text: String): TokenizedInput {
        val ids = ArrayList<Long>(maxSeqLen)
        val mask = ArrayList<Long>(maxSeqLen)
        val spans = ArrayList<Pair<Int, Int>>(maxSeqLen)

        ids.add(clsId)
        mask.add(1L)
        spans.add(-1 to -1)

        val basicTokens = basicTokenizeWithSpans(text)
        outer@ for ((rawWord, wordSpan) in basicTokens) {
            val word = if (doLowerCase) rawWord.lowercase() else rawWord
            val subTokens = wordPieceSplit(word, wordSpan.first)
            for ((subId, subSpan) in subTokens) {
                if (ids.size >= maxSeqLen - 1) break@outer
                ids.add(subId)
                mask.add(1L)
                spans.add(subSpan)
            }
        }

        ids.add(sepId)
        mask.add(1L)
        spans.add(-1 to -1)

        return TokenizedInput(
            inputIds = ids.toLongArray(),
            attentionMask = mask.toLongArray(),
            charSpans = spans
        )
    }

    private fun basicTokenizeWithSpans(text: String): List<Pair<String, Pair<Int, Int>>> {
        val result = ArrayList<Pair<String, Pair<Int, Int>>>()
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            when {
                ch.isWhitespace() -> i++
                isPunctuation(ch) -> {
                    result.add(ch.toString() to (i to i + 1))
                    i++
                }
                else -> {
                    val start = i
                    while (i < n && !text[i].isWhitespace() && !isPunctuation(text[i])) {
                        i++
                    }
                    result.add(text.substring(start, i) to (start to i))
                }
            }
        }
        return result
    }

    private fun wordPieceSplit(word: String, baseOffset: Int): List<Pair<Long, Pair<Int, Int>>> {
        if (word.length > 64) {
            return listOf(unkId to (baseOffset to baseOffset + word.length))
        }
        val out = ArrayList<Pair<Long, Pair<Int, Int>>>()
        var start = 0
        var isBad = false
        while (start < word.length) {
            var end = word.length
            var matchedId: Long? = null
            while (start < end) {
                val sub = if (start > 0) "##${word.substring(start, end)}" else word.substring(start, end)
                val id = vocab[sub]
                if (id != null) {
                    matchedId = id
                    break
                }
                end--
            }
            if (matchedId == null) {
                isBad = true
                break
            }
            out.add(matchedId to (baseOffset + start to baseOffset + end))
            start = end
        }
        return if (isBad) {
            listOf(unkId to (baseOffset to baseOffset + word.length))
        } else {
            out
        }
    }

    private fun isPunctuation(ch: Char): Boolean {
        if (ch == '₹') return true
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt() ||
            type == Character.MATH_SYMBOL.toInt() ||
            type == Character.CURRENCY_SYMBOL.toInt() ||
            type == Character.MODIFIER_SYMBOL.toInt() ||
            type == Character.OTHER_SYMBOL.toInt()
    }
}
