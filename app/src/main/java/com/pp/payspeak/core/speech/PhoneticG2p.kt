package com.pp.payspeak.core.speech

import java.io.File

/**
 * Pure-Kotlin, 100% GPL-free Grapheme-to-Phoneme (G2P) & Indian number normalizer for
 * PaySpeak's Apache-2.0 KittenTTS v2 Nano ONNX offline voice packs.
 *
 * Strictly avoids GPLv3 `espeak-ng`:
 * - English: Indian numbering system (Thousand, Lakh, Crore) + Apache-2.0 Misaki lexicon (`lexicon.json`)
 *   + deterministic English/Indian-name IPA fallback for unseen sender names.
 * - Hindi (Devanagari): Indian Hindi number verbalizer (0–99,99,999 in Devanagari words) +
 *   deterministic phonetic Devanagari -> IPA phonemizer covering all KittenTTS v2 Hindi IPA tokens.
 */
object PhoneticG2p {

    private val ONES_EN = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )
    private val TENS_EN = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )

    // Standard Hindi words for 0..99 (Devanagari)
    private val HINDI_0_TO_99 = arrayOf(
        "शून्य", "एक", "दो", "तीन", "चार", "पाँच", "छह", "सात", "आठ", "नौ",
        "दस", "ग्यारह", "बारह", "तेरह", "चौदह", "पंद्रह", "सोलह", "सत्रह", "अठारह", "उन्नीस",
        "बीस", "इक्कीस", "बाईस", "तेईस", "चौबीस", "पच्चीस", "छब्बीस", "सत्ताईस", "अट्ठाईस", "उनतीस",
        "तीस", "इकतीस", "बत्तीस", "तैंतीस", "चौंतीस", "पैंतीस", "छत्तीस", "सैंतीस", "अड़तीस", "उनतालीस",
        "चालीस", "इकतालीस", "बयालीस", "तैंतालीस", "चौवालीस", "पैंतालीस", "छियालीस", "सैंतालीस", "अड़तालीस", "उनचास",
        "पचास", "इक्यावन", "बावन", "तिरेपन", "चौवन", "पचपन", "छप्पन", "सत्तावन", "अट्ठावन", "उनसठ",
        "साठ", "इकसठ", "बासठ", "तिरेसठ", "चौंसठ", "पैंसठ", "छियासठ", "सड़सठ", "अड़सठ", "उनहत्तर",
        "सत्तर", "इकहत्तर", "बहत्तर", "तिहत्तर", "चौहत्तर", "पचहत्तर", "छिहत्तर", "सतहत्तर", "अठहत्तर", "उनासी",
        "अस्सी", "इक्यासी", "बयासी", "तिरासी", "चौरासी", "पचासी", "छियासी", "सत्तासी", "अट्ठासी", "नवासी",
        "नब्बे", "इक्यानवे", "बानवे", "तिरानवे", "चौरानवे", "पचानवे", "छियानवे", "सत्तानवे", "अट्ठानवे", "निन्यानवे"
    )

    private val NUMBER_TOKEN_RE = Regex("""\b\d{1,9}\b""")

    private val DEVANAGARI_VOWELS = mapOf(
        'अ' to "ə", 'आ' to "aː", 'इ' to "ɪ", 'ई' to "iː", 'उ' to "ʊ", 'ऊ' to "uː",
        'ऋ' to "ɾɪ", 'ए' to "eː", 'ऐ' to "ɛː", 'ओ' to "oː", 'औ' to "ɔː", 'ऑ' to "ɔː", 'ॲ' to "æ"
    )

    private val DEVANAGARI_MATRAS = mapOf(
        'ा' to "aː", 'ि' to "ɪ", 'ी' to "iː", 'ु' to "ʊ", 'ू' to "uː",
        'ृ' to "ɾɪ", 'े' to "eː", 'ै' to "ɛː", 'ो' to "oː", 'ौ' to "ɔː", 'ॉ' to "ɔː", 'ॅ' to "æ"
    )

    private val DEVANAGARI_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kʰ", 'ग' to "ɡ", 'घ' to "ɡʰ", 'ङ' to "ŋ",
        'च' to "tʃ", 'छ' to "tʃʰ", 'ज' to "dʒ", 'झ' to "dʒʰ", 'ञ' to "ɲ",
        'ट' to "ʈ", 'ठ' to "ʈʰ", 'ड' to "ɖ", 'ढ' to "ɖʰ", 'ण' to "ɳ",
        'त' to "t", 'थ' to "tʰ", 'द' to "d", 'ध' to "dʰ", 'न' to "n",
        'प' to "p", 'फ' to "pʰ", 'ब' to "b", 'भ' to "bʰ", 'म' to "m",
        'य' to "j", 'र' to "ɾ", 'ल' to "l", 'ळ' to "l", 'व' to "ʋ",
        'श' to "ʃ", 'ष' to "ʂ", 'स' to "s", 'ह' to "h",
        // Precomposed nukta consonants (combining \u093C also handled dynamically below)
        '\u0958' to "q", '\u0959' to "x", '\u095A' to "ɣ", '\u095B' to "z",
        '\u095C' to "ɽ", '\u095D' to "ɽʰ", '\u095E' to "f"
    )

    fun numberToIndianEnglishWords(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) return "minus ${numberToIndianEnglishWords(-n)}"
        val parts = mutableListOf<String>()
        var rem = n
        val crores = rem / 10_000_000L
        if (crores > 0) {
            parts += "${underThousandEn(crores.toInt())} crore"
            rem %= 10_000_000L
        }
        val lakhs = rem / 100_000L
        if (lakhs > 0) {
            parts += "${underThousandEn(lakhs.toInt())} lakh"
            rem %= 100_000L
        }
        val thousands = rem / 1_000L
        if (thousands > 0) {
            parts += "${underThousandEn(thousands.toInt())} thousand"
            rem %= 1_000L
        }
        if (rem > 0) {
            parts += underThousandEn(rem.toInt())
        }
        return parts.joinToString(" ").trim()
    }

    private fun underThousandEn(n: Int): String {
        val parts = mutableListOf<String>()
        val hundreds = n / 100
        val rem = n % 100
        if (hundreds > 0) parts += "${ONES_EN[hundreds]} hundred"
        if (rem in 1..19) {
            parts += ONES_EN[rem]
        } else if (rem >= 20) {
            val t = rem / 10
            val o = rem % 10
            parts += if (o > 0) "${TENS_EN[t]} ${ONES_EN[o]}" else TENS_EN[t]
        }
        return parts.joinToString(" ")
    }

    fun numberToHindiWords(n: Long): String {
        if (n == 0L) return HINDI_0_TO_99[0]
        if (n < 0L) return "माइनस ${numberToHindiWords(-n)}"
        val parts = mutableListOf<String>()
        var rem = n
        val crores = rem / 10_000_000L
        if (crores > 0) {
            parts += "${underThousandHi(crores.toInt())} करोड़"
            rem %= 10_000_000L
        }
        val lakhs = rem / 100_000L
        if (lakhs > 0) {
            parts += "${underThousandHi(lakhs.toInt())} लाख"
            rem %= 100_000L
        }
        val thousands = rem / 1_000L
        if (thousands > 0) {
            parts += "${underThousandHi(thousands.toInt())} हज़ार"
            rem %= 1_000L
        }
        if (rem > 0) {
            parts += underThousandHi(rem.toInt())
        }
        return parts.joinToString(" ").trim()
    }

    private fun underThousandHi(n: Int): String {
        val parts = mutableListOf<String>()
        val hundreds = n / 100
        val rem = n % 100
        if (hundreds > 0) parts += "${HINDI_0_TO_99[hundreds]} सौ"
        if (rem > 0) parts += HINDI_0_TO_99[rem]
        return parts.joinToString(" ")
    }

    fun normalizeForEnglishVoice(text: String): String {
        val cleaned = text.replace(",", "")
        return NUMBER_TOKEN_RE.replace(cleaned) { match ->
            val value = match.value.toLongOrNull()
            if (value != null) numberToIndianEnglishWords(value) else match.value
        }
    }

    fun normalizeForHindiVoice(text: String): String {
        val cleaned = text.replace(",", "").replace("।", ".").replace("॥", ".")
        return NUMBER_TOKEN_RE.replace(cleaned) { match ->
            val value = match.value.toLongOrNull()
            if (value != null) numberToHindiWords(value) else match.value
        }
    }

    /**
     * Converts Devanagari + mixed Latin payment announcements into standard IPA matching
     * KittenTTS 2 Nano's `vocab.json` (zero GPL `espeak-ng`).
     */
    internal fun devanagariToIpa(text: String): String {
        val words = normalizeForHindiVoice(text).trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        return words.joinToString(" ") { word ->
            if (word.any { it in '\u0900'..'\u097F' }) {
                devanagariWordToIpa(word)
            } else {
                fallbackEnglishPhonemes(word.lowercase().trim('.', ',', '!', '?', ':', ';'))
            }
        }
    }

    private fun devanagariWordToIpa(word: String): String {
        val sb = StringBuilder(word.length * 2)
        val n = word.length
        var i = 0
        while (i < n) {
            val ch = word[i]
            val next = if (i + 1 < n) word[i + 1] else '\u0000'
            when {
                ch in DEVANAGARI_VOWELS -> {
                    sb.append(DEVANAGARI_VOWELS[ch])
                    i++
                }
                ch in DEVANAGARI_CONSONANTS -> {
                    // Handle nukta combining mark (\u093C)
                    var cons = DEVANAGARI_CONSONANTS[ch]!!
                    var step = 1
                    if (next == '\u093C') {
                        cons = when (ch) {
                            'क' -> "q"
                            'ख' -> "x"
                            'ग' -> "ɣ"
                            'ज' -> "z"
                            'ड' -> "ɽ"
                            'ढ' -> "ɽʰ"
                            'फ' -> "f"
                            else -> cons
                        }
                        step = 2
                    }
                    sb.append(cons)
                    val afterIdx = i + step
                    val after = if (afterIdx < n) word[afterIdx] else '\u0000'
                    when {
                        after == '\u094D' -> {
                            // Virama / halant suppresses inherent schwa
                            i = afterIdx + 1
                        }
                        after in DEVANAGARI_MATRAS -> {
                            sb.append(DEVANAGARI_MATRAS[after])
                            i = afterIdx + 1
                        }
                        else -> {
                            // Standard Hindi schwa-deletion rule: keep inherent 'ə' internally, drop word-final schwa
                            // unless single-consonant syllable or preceded by virama cluster.
                            val isWordEnd = afterIdx >= n || word[afterIdx] in ".,!?"
                            val prevWasHalant = i > 0 && word[i - 1] == '\u094D'
                            if (!isWordEnd || prevWasHalant || sb.length <= 2) {
                                sb.append('ə')
                            }
                            i = afterIdx
                        }
                    }
                }
                ch == 'ं' || ch == 'ँ' -> {
                    sb.append('n')
                    i++
                }
                ch == 'ः' -> {
                    sb.append('h')
                    i++
                }
                ch in ".,!?" -> {
                    sb.append(ch)
                    i++
                }
                else -> i++
            }
        }
        return sb.toString()
    }

    /**
     * Encodes announcement text into integer token IDs expected by KittenTTS v2 / Kokoro ONNX.
     * Training recipe for KittenTTS 2 Nano: `[0] + phonemeIds + [10, 0]`.
     */
    fun textToTokenIds(
        text: String,
        languageCode: String,
        tokenToId: Map<String, Long>,
        lexicon: Map<String, String> = emptyMap(),
        padId: Long = 0L,
        endTokenId: Long? = 10L
    ): LongArray {
        val hasDevanagariVocab = tokenToId.keys.any { k -> k.any { it in '\u0900'..'\u097F' } }
        val phonemeString = when {
            languageCode.equals("en", ignoreCase = true) -> {
                val normalized = normalizeForEnglishVoice(text).lowercase()
                if (lexicon.isNotEmpty()) {
                    normalized.split(Regex("""\s+"""))
                        .filter { it.isNotBlank() }
                        .joinToString(" ") { word ->
                            val stripped = word.trim('.', ',', '!', '?', ':', ';')
                            lexicon[stripped] ?: fallbackEnglishPhonemes(stripped)
                        }
                } else {
                    normalized.split(Regex("""\s+"""))
                        .filter { it.isNotBlank() }
                        .joinToString(" ") { fallbackEnglishPhonemes(it.trim('.', ',', '!', '?', ':', ';')) }
                }
            }
            languageCode.equals("hi", ignoreCase = true) || languageCode.equals("mr", ignoreCase = true) -> {
                if (hasDevanagariVocab) normalizeForHindiVoice(text) else devanagariToIpa(text)
            }
            else -> text.trim()
        }

        val ids = ArrayList<Long>(phonemeString.length + 4)
        ids.add(padId)
        for (ch in phonemeString) {
            val key = ch.toString()
            // Preserve Misaki uppercase IPA tokens (A, I, O, W, Y, Q, T) before lowercasing;
            // also map IPA ɹ/ɡ back to ASCII r/g if a simplified vocab doesn't carry IPA glyphs.
            val id = tokenToId[key]
                ?: tokenToId[key.lowercase()]
                ?: when (ch) {
                    'ɹ' -> tokenToId["r"]
                    'ɡ' -> tokenToId["g"]
                    else -> null
                }
            if (id != null) {
                ids.add(id)
            }
        }
        // KittenTTS v2 uses end-of-utterance ellipsis token "…" (id 10) before final pad 0
        if (endTokenId != null && tokenToId["…"] == endTokenId) {
            ids.add(endTokenId)
        }
        ids.add(padId)
        return ids.toLongArray()
    }

    /**
     * Encodes announcement text directly into character token IDs for MIT IISc SYSPIN Coqui VITS
     * models (`frontend = "characters"`, `add_blank = true`, per-model `blank_id`).
     *
     * Handles Marathi, Gujarati, Bengali, Kannada, and Telugu cleanly with ZERO GPL `espeak-ng`.
     */
    fun textToVitsCharacterIds(
        text: String,
        languageCode: String,
        tokenToId: Map<String, Long>,
        addBlank: Boolean = true,
        blankId: Long = 0L,
        useEosBos: Boolean = false,
        bosId: Long = 0L,
        eosId: Long = 0L
    ): LongArray {
        val normalized = normalizeForIndicCharacters(text, languageCode)
        val raw = ArrayList<Long>(normalized.length)
        for (ch in normalized) {
            val key = ch.toString()
            val id = tokenToId[key] ?: tokenToId[key.lowercase()]
            if (id != null) {
                raw.add(id)
            }
        }
        if (raw.isEmpty()) return LongArray(0)

        val out = ArrayList<Long>(raw.size * 2 + 4)
        if (useEosBos) out.add(bosId)
        if (addBlank) {
            out.add(blankId)
            for (id in raw) {
                out.add(id)
                out.add(blankId)
            }
        } else {
            out.addAll(raw)
        }
        if (useEosBos) out.add(eosId)
        return out.toLongArray()
    }

    internal fun normalizeForIndicCharacters(text: String, languageCode: String): String {
        val cleaned = text.replace(",", "").trim()
        return when (languageCode.lowercase()) {
            "hi" -> normalizeForHindiVoice(cleaned)
            "mr" -> NUMBER_TOKEN_RE.replace(cleaned) { m ->
                m.value.toLongOrNull()?.let(::numberToMarathiWords) ?: m.value
            }
            "gu" -> NUMBER_TOKEN_RE.replace(cleaned) { m ->
                m.value.toLongOrNull()?.let(::numberToGujaratiWords) ?: m.value
            }
            "bn" -> NUMBER_TOKEN_RE.replace(cleaned) { m ->
                m.value.toLongOrNull()?.let(::numberToBengaliWords) ?: m.value
            }
            "kn" -> NUMBER_TOKEN_RE.replace(cleaned) { m ->
                m.value.toLongOrNull()?.let(::numberToKannadaWords) ?: m.value
            }
            "te" -> NUMBER_TOKEN_RE.replace(cleaned) { m ->
                m.value.toLongOrNull()?.let(::numberToTeluguWords) ?: m.value
            }
            else -> cleaned
        }
    }

    private fun numberToMarathiWords(n: Long): String {
        val ones = arrayOf("शून्य", "एक", "दोन", "तीन", "चार", "पाच", "सहा", "सात", "आठ", "नऊ",
            "दहा", "अकरा", "बारा", "तेरा", "चौदा", "पंधरा", "सोळा", "सतरा", "अठरा", "एकोणीस")
        val tens = arrayOf("", "", "वीस", "तीस", "चाळीस", "पन्नास", "साठ", "सत्तर", "ऐंशी", "नव्वद")
        return formatIndianGeneric(n, ones, tens, "शे", "हजार", "लाख", "कोटी")
    }

    private fun numberToGujaratiWords(n: Long): String {
        val ones = arrayOf("શૂન્ય", "એક", "બે", "ત્રણ", "ચાર", "પાંચ", "છ", "સાત", "આઠ", "નવ",
            "દસ", "અગિયાર", "બાર", "તેર", "ચૌદ", "પંદર", "સોળ", "સત્તર", "અઢાર", "ઓગણીસ")
        val tens = arrayOf("", "", "વીસ", "ત્રીસ", "ચાલીસ", "પચાસ", "સાઠ", "સિત્તેર", "એંસી", "નેવું")
        return formatIndianGeneric(n, ones, tens, "સો", "હજાર", "લાખ", "કરોડ")
    }

    private fun numberToBengaliWords(n: Long): String {
        val ones = arrayOf("শূন্য", "এক", "দুই", "তিন", "চার", "পাঁচ", "ছয়", "সাত", "আট", "নয়",
            "দশ", "এগারো", "বারো", "তেরো", "চোদ্দ", "পনেরো", "ষোলো", "সতেরো", "আঠারো", "উনিশ")
        val tens = arrayOf("", "", "কুড়ি", "ত্রিশ", "চল্লিশ", "পঞ্চাশ", "ষাট", "সত্তর", "আশি", "নব্বই")
        return formatIndianGeneric(n, ones, tens, "শো", "হাজার", "লাখ", "কোটি")
    }

    private fun numberToKannadaWords(n: Long): String {
        val ones = arrayOf("ಸೊನ್ನೆ", "ಒಂದು", "ಎರಡು", "ಮೂರು", "ನಾಲ್ಕು", "ಐದು", "ಆರು", "ಏಳು", "ಎಂಟು", "ಒಂಬತ್ತು",
            "ಹತ್ತು", "ಹನ್ನೊಂದು", "ಹನ್ನೆರಡು", "ಹದಿಮೂರು", "ಹದಿನಾಲ್ಕು", "ಹದಿನೈದು", "ಹದಿನಾರು", "ಹದಿನೇಳು", "ಹದಿನೆಂಟು", "ಹತ್ತೊಂಬತ್ತು")
        val tens = arrayOf("", "", "ಇಪ್ಪತ್ತು", "ಮೂವತ್ತು", "ನಲವತ್ತು", "ಐವತ್ತು", "ಅರವತ್ತು", "ಎಪ್ಪತ್ತು", "ಎಂಬತ್ತು", "ತೊಂಬತ್ತು")
        return formatIndianGeneric(n, ones, tens, "ನೂರು", "ಸಾವಿರ", "ಲಕ್ಷ", "ಕೋಟಿ")
    }

    private fun numberToTeluguWords(n: Long): String {
        val ones = arrayOf("సున్నా", "ఒకటి", "రెండు", "మూడు", "నాలుగు", "ఐదు", "ఆరు", "ఏడు", "ఎనిమిది", "తొమ్మిది",
            "పది", "పదకొండు", "పన్నెండు", "పదమూడు", "పద్నాలుగు", "పదిహేను", "పదహారు", "పదిహేడు", "పద్దెనిమిది", "పందొమ్మిది")
        val tens = arrayOf("", "", "ఇరవై", "ముప్పై", "నలభై", "యాభై", "అరవై", "డెబ్బై", "ఎనభై", "తొంభై")
        return formatIndianGeneric(n, ones, tens, "వందల", "వేల", "లక్ష", "కోటి")
    }

    private fun formatIndianGeneric(
        n: Long,
        ones: Array<String>,
        tens: Array<String>,
        hundredWord: String,
        thousandWord: String,
        lakhWord: String,
        croreWord: String
    ): String {
        if (n == 0L) return ones[0]
        if (n < 0L) return formatIndianGeneric(-n, ones, tens, hundredWord, thousandWord, lakhWord, croreWord)
        fun under1000(v: Int): String {
            val p = mutableListOf<String>()
            val h = v / 100
            val r = v % 100
            if (h > 0) p += "${ones[h]} $hundredWord"
            if (r in 1..19) {
                p += ones[r]
            } else if (r >= 20) {
                val t = r / 10
                val o = r % 10
                p += if (o > 0) "${tens[t]} ${ones[o]}" else tens[t]
            }
            return p.joinToString(" ")
        }
        val parts = mutableListOf<String>()
        var rem = n
        val crores = rem / 10_000_000L
        if (crores > 0) { parts += "${under1000(crores.toInt())} $croreWord"; rem %= 10_000_000L }
        val lakhs = rem / 100_000L
        if (lakhs > 0) { parts += "${under1000(lakhs.toInt())} $lakhWord"; rem %= 100_000L }
        val thousands = rem / 1_000L
        if (thousands > 0) { parts += "${under1000(thousands.toInt())} $thousandWord"; rem %= 1_000L }
        if (rem > 0) parts += under1000(rem.toInt())
        return parts.joinToString(" ").trim()
    }

    /**
     * Lightweight deterministic fallback for unseen Indian names / OOV words in English/mixed mode.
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
                rem.startsWith("th") -> { sb.append('t'); i += 2 }
                rem.startsWith("dh") -> { sb.append("dʰ"); i += 2 }
                rem.startsWith("bh") -> { sb.append("bʰ"); i += 2 }
                rem.startsWith("kh") -> { sb.append("kʰ"); i += 2 }
                rem.startsWith("gh") -> { sb.append("ɡʰ"); i += 2 }
                rem.startsWith("ph") -> { sb.append('f'); i += 2 }
                rem.startsWith("ee") -> { sb.append("iː"); i += 2 }
                rem.startsWith("oo") -> { sb.append("uː"); i += 2 }
                rem.startsWith("ai") || rem.startsWith("ay") -> { sb.append("aɪ"); i += 2 }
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
                        'g' -> sb.append('ɡ')
                        'r' -> sb.append('ɹ')
                        else -> sb.append(c)
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }

    fun loadVocabJsonFile(file: File): Map<String, Long> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val text = file.readText(Charsets.UTF_8)
            val map = LinkedHashMap<String, Long>()
            var i = 0
            val n = text.length
            while (i < n) {
                val keyStart = text.indexOf('"', i)
                if (keyStart < 0) break
                val (key, afterKey) = readJsonString(text, keyStart)
                val colon = text.indexOf(':', afterKey)
                if (colon < 0) break
                var p = colon + 1
                while (p < n && text[p].isWhitespace()) p++
                val numStart = p
                while (p < n && (text[p].isDigit() || text[p] == '-')) p++
                val num = text.substring(numStart, p).toLongOrNull()
                if (num != null) map[key] = num
                i = p
            }
            map
        }.getOrDefault(emptyMap())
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
                    if (id != null) map[token] = id else map[line] = idx.toLong()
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
            val text = file.readText(Charsets.UTF_8)
            val map = HashMap<String, String>(65536)
            var i = 0
            val n = text.length
            while (i < n) {
                val keyStart = text.indexOf('"', i)
                if (keyStart < 0) break
                val (key, afterKey) = readJsonString(text, keyStart)
                val colon = text.indexOf(':', afterKey)
                if (colon < 0) break
                val valStart = text.indexOf('"', colon + 1)
                if (valStart < 0) break
                val (value, afterVal) = readJsonString(text, valStart)
                map[key.lowercase()] = value
                i = afterVal
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun readJsonString(src: String, quoteIdx: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = quoteIdx + 1
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch == '"') return sb.toString() to (i + 1)
            if (ch == '\\' && i + 1 < n) {
                i++
                when (val esc = src[i]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 < n) {
                            val code = src.substring(i + 1, i + 5).toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            i += 4
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(ch)
            }
            i++
        }
        return sb.toString() to n
    }
}
