package com.pp.payspeak.core.ml

import java.io.File
import java.util.Locale

data class TokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    /** Character span `(startInclusive, endExclusive)` in original text, or `(-1, -1)` for special tokens. */
    val charSpans: List<Pair<Int, Int>>
)

/**
 * Pure-Kotlin WordPiece tokenizer with exact parity to `ml/payment_ner/train_compact_onnx.py` (v7).
 *
 * Handles:
 * - Invisible Unicode Format characters (`Cf`: LRM `\u200E`, RLM `\u200F`, ZWSP, ZWNJ, ZWJ, BOM)
 *   skipped cleanly while preserving exact character offsets in `rawText`.
 * - Full Unicode codepoint iteration so non-BMP emojis (`🎉`, `💰`) split as symbols instead of
 *   gluing onto adjacent words/amounts via UTF-16 surrogates.
 * - Locale-independent `Locale.ROOT` lowercasing + length-changing lowercase guard (e.g. `İ`).
 * - `maxSeqLen = 192` so long 2-part Indian bank SMS messages never truncate.
 */
class WordPieceTokenizer(
    private val vocab: Map<String, Long>,
    private val doLowerCase: Boolean = true,
    private val maxSeqLen: Int = DEFAULT_MAX_SEQ_LEN
) {
    private val clsId: Long = vocab["[CLS]"] ?: 101L
    private val sepId: Long = vocab["[SEP]"] ?: 102L
    private val unkId: Long = vocab["[UNK]"] ?: 100L

    companion object {
        const val DEFAULT_MAX_SEQ_LEN = 192

        fun fromVocabFile(
            file: File,
            doLowerCase: Boolean = true,
            maxSeqLen: Int = DEFAULT_MAX_SEQ_LEN
        ): WordPieceTokenizer {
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
            val word = if (doLowerCase) rawWord.lowercase(Locale.ROOT) else rawWord
            val lenChanged = word.length != rawWord.length
            val subTokens = wordPieceSplit(word, wordSpan.first, wordSpan.second, lenChanged)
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
            val cp = text.codePointAt(i)
            val charLen = Character.charCount(cp)
            when {
                isWhitespaceCodePoint(cp) || isIgnoredFormatCodePoint(cp) -> i += charLen
                isPunctuationOrSymbol(cp) -> {
                    result.add(text.substring(i, i + charLen) to (i to i + charLen))
                    i += charLen
                }
                else -> {
                    val start = i
                    while (i < n) {
                        val nextCp = text.codePointAt(i)
                        if (isWhitespaceCodePoint(nextCp) ||
                            isIgnoredFormatCodePoint(nextCp) ||
                            isPunctuationOrSymbol(nextCp)
                        ) {
                            break
                        }
                        i += Character.charCount(nextCp)
                    }
                    result.add(text.substring(start, i) to (start to i))
                }
            }
        }
        return result
    }

    private fun wordPieceSplit(
        word: String,
        baseOffset: Int,
        rawEndOffset: Int,
        lenChanged: Boolean
    ): List<Pair<Long, Pair<Int, Int>>> {
        if (word.length > 64) {
            return listOf(unkId to (baseOffset to rawEndOffset))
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
            val span = if (lenChanged) {
                baseOffset to rawEndOffset
            } else {
                (baseOffset + start) to (baseOffset + end)
            }
            out.add(matchedId to span)
            start = end
        }
        return if (isBad) {
            listOf(unkId to (baseOffset to rawEndOffset))
        } else {
            out
        }
    }

    private fun isIgnoredFormatCodePoint(cp: Int): Boolean =
        Character.getType(cp) == Character.FORMAT.toInt()

    private fun isWhitespaceCodePoint(cp: Int): Boolean =
        Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x0085

    private fun isPunctuationOrSymbol(cp: Int): Boolean {
        if (cp == '₹'.code) return true
        val type = Character.getType(cp)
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
