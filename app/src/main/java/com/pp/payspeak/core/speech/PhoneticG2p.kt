package com.pp.payspeak.core.speech

import org.json.JSONObject
import java.io.File

/**
 * Pure-Kotlin, GPL-free Grapheme-to-Phoneme (G2P) & number normalizer for PaySpeak's
 * ONNX neural voice packs.
 *
 * Strictly avoids GPLv3 `espeak-ng`:
 * - Normalizes Indian currency amounts using the Indian numbering system (Thousand, Lakh, Crore).
 * - English uses an Apache-2.0 static word->phoneme lexicon (`lexicon.json`) plus deterministic
 *   English/Indian-name letter-to-phoneme fallback rules for unseen sender names.
 * - Indic languages (Hindi, Marathi, Gujarati, Tamil, Telugu) are phonetic abugidas, so characters
 *   map directly through the voice pack's `tokens.txt` without any GPL phonemizer.
 */
object PhoneticG2p {

    private val ONES = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )
    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )

    private val NUMBER_TOKEN_RE = Regex("""\b\d{1,9}\b""")

    /**
     * Converts integers into Indian-English spoken words (Thousand, Lakh, Crore).
     * Example: 125000 -> "one lakh twenty five thousand"
     */
    fun numberToIndianEnglishWords(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) return "minus ${numberToIndianEnglishWords(-n)}"

        val parts = mutableListOf<String>()
        var rem = n

        val crores = rem / 10_000_000L
        if (crores > 0) {
            parts += "${underThousandToWords(crores.toInt())} crore"
            rem %= 10_000_000L
        }

        val lakhs = rem / 100_000L
        if (lakhs > 0) {
            parts += "${underThousandToWords(lakhs.toInt())} lakh"
            rem %= 100_000L
        }

        val thousands = rem / 1_000L
        if (thousands > 0) {
            parts += "${underThousandToWords(thousands.toInt())} thousand"
            rem %= 1_000L
        }

        if (rem > 0) {
            parts += underThousandToWords(rem.toInt())
        }

        return parts.joinToString(" ").trim()
    }

    private fun underThousandToWords(n: Int): String {
        val parts = mutableListOf<String>()
        val hundreds = n / 100
        val rem = n % 100
        if (hundreds > 0) {
            parts += "${ONES[hundreds]} hundred"
        }
        if (rem in 1..19) {
            parts += ONES[rem]
        } else if (rem >= 20) {
            val t = rem / 10
            val o = rem % 10
            parts += if (o > 0) "${TENS[t]} ${ONES[o]}" else TENS[t]
        }
        return parts.joinToString(" ")
    }

    fun normalizeForEnglishVoice(text: String): String {
        val cleaned = text.replace(",", "")
        return NUMBER_TOKEN_RE.replace(cleaned) { match ->
            val value = match.value.toLongOrNull()
            if (value != null) numberToIndianEnglishWords(value) else match.value
        }
    }

    /**
     * Encodes announcement text into integer token IDs expected by the ONNX voice model.
     * Supports both lexicon-backed English (Kokoro/KittenTTS style) and direct character/phoneme
     * Indic VITS packs (`tokens.txt`).
     */
    fun textToTokenIds(
        text: String,
        languageCode: String,
        tokenToId: Map<String, Long>,
        lexicon: Map<String, String> = emptyMap(),
        padId: Long = 0L
    ): LongArray {
        val normalized = if (languageCode.equals("en", ignoreCase = true)) {
            normalizeForEnglishVoice(text).lowercase()
        } else {
            text.trim()
        }

        val phonemeString = if (languageCode.equals("en", ignoreCase = true) && lexicon.isNotEmpty()) {
            normalized.split(Regex("""\s+"""))
                .filter { it.isNotBlank() }
                .joinToString(" ") { word ->
                    val stripped = word.trim('.', ',', '!', '?', ':', ';')
                    lexicon[stripped] ?: fallbackEnglishPhonemes(stripped)
                }
        } else {
            normalized
        }

        val ids = ArrayList<Long>(phonemeString.length + 2)
        ids.add(padId)
        for (ch in phonemeString) {
            val key = ch.toString()
            val id = tokenToId[key] ?: tokenToId[key.lowercase()]
            if (id != null) {
                ids.add(id)
            }
        }
        ids.add(padId)
        return ids.toLongArray()
    }

    /**
     * Lightweight deterministic fallback for unseen Indian names / OOV words in English lexicon mode.
     */
    internal fun fallbackEnglishPhonemes(word: String): String {
        if (word.isEmpty()) return ""
        val sb = StringBuilder(word.length)
        var i = 0
        while (i < word.length) {
            val rem = word.substring(i)
            when {
                rem.startsWith("sh") -> { sb.append('ʃ'); i += 2 }
                rem.startsWith("ch") -> { sb.append("tʃ"); i += 2 }
                rem.startsWith("th") -> { sb.append('θ'); i += 2 }
                rem.startsWith("ph") -> { sb.append('f'); i += 2 }
                rem.startsWith("ee") -> { sb.append('i'); i += 2 }
                rem.startsWith("oo") -> { sb.append('u'); i += 2 }
                else -> {
                    val c = word[i]
                    when (c) {
                        'a' -> sb.append('ɑ')
                        'e' -> sb.append('ɛ')
                        'i' -> sb.append('ɪ')
                        'o' -> sb.append('o')
                        'u' -> sb.append('ʊ')
                        'y' -> sb.append('j')
                        'c' -> sb.append('k')
                        else -> sb.append(c)
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }

    fun loadTokensFile(file: File): Map<String, Long> {
        if (!file.isFile) return emptyMap()
        val map = LinkedHashMap<String, Long>()
        file.readLines(Charsets.UTF_8).forEachIndexed { idx, line ->
            if (line.isEmpty()) return@forEachIndexed
            val parts = line.split('\t')
            if (parts.size >= 2) {
                val id = parts[1].trim().toLongOrNull() ?: idx.toLong()
                map[parts[0]] = id
            } else {
                val spaceIdx = line.lastIndexOf(' ')
                if (spaceIdx > 0) {
                    val token = line.substring(0, spaceIdx)
                    val id = line.substring(spaceIdx + 1).trim().toLongOrNull()
                    if (id != null) {
                        map[token] = id
                    } else {
                        map[line] = idx.toLong()
                    }
                } else {
                    map[line] = idx.toLong()
                }
            }
        }
        return map
    }

    fun loadLexiconFile(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val map = HashMap<String, String>(json.length())
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k.lowercase()] = json.optString(k, "")
            }
            map
        }.getOrDefault(emptyMap())
    }
}
