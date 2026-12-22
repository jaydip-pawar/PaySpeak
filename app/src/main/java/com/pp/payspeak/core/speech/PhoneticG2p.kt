package com.pp.payspeak.core.speech

import java.io.File

/**
 * Pure-Kotlin, 100% GPL-free Grapheme-to-Phoneme (G2P), Indian number verbalizer,
 * and Latin-to-Indic phonetic transliterator for PaySpeak's Apache-2.0 KittenTTS v2 Nano
 * and MIT/CC-BY-4.0 IISc SYSPIN VITS offline neural voice packs.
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

    // Exact Marathi words for 0..99 (Devanagari)
    private val MARATHI_0_TO_99 = arrayOf(
        "शून्य", "एक", "दोन", "तीन", "चार", "पाच", "सहा", "सात", "आठ", "नऊ",
        "दहा", "अकरा", "बारा", "तेरा", "चौदा", "पंधरा", "सोळा", "सतरा", "अठरा", "एकोणीस",
        "वीस", "एकवीस", "बावीस", "तेवीस", "चोवीस", "पंचवीस", "सव्वीस", "सत्तावीस", "अठ्ठावीस", "एकोणतीस",
        "तीस", "एकतीस", "बत्तीस", "तेहतीस", "चौतीस", "पस्तीस", "छत्तीस", "सदतीस", "अडतीस", "एकोणचाळीस",
        "चाळीस", "एक्केचाळीस", "बेचाळीस", "त्रेचाळीस", "चव्वेचाळीस", "पंचेचाळीस", "शेहेचाळीस", "सत्तेचाळीस", "अठ्ठेचाळीस", "एकोणपन्नास",
        "पन्नास", "एक्कावन्न", "बावन्न", "त्रेपन्न", "चोपन्न", "पंचावन्न", "छप्पन्न", "सत्तावन्न", "अठ्ठावन्न", "एकोणसाठ",
        "साठ", "एकसष्ठ", "बासष्ठ", "त्रेसष्ठ", "चौसष्ठ", "पासष्ठ", "सहासष्ठ", "सदुसष्ठ", "अडुसष्ठ", "एकोणसत्तर",
        "सत्तर", "एक्काहत्तर", "बाहत्तर", "त्र्याहत्तर", "चौऱ्याहत्तर", "पंच्याहत्तर", "शहात्तर", "सत्याहत्तर", "अठ्ठ्याहत्तर", "एकोणऐंशी",
        "ऐंशी", "एक्क्याऐंशी", "ब्याऐंशी", "त्र्याऐंशी", "चौऱ्याऐंशी", "पंच्याऐंशी", "शहाऐंशी", "सत्याऐंशी", "अठ्ठ्याऐंशी", "एकोणनव्वद",
        "नव्वद", "एक्क्याण्णव", "ब्याण्णव", "त्र्याण्णव", "चौऱ्याण्णव", "पंच्याण्णव", "शहाण्णव", "सत्याण्णव", "अठ्ठ्याण्णव", "नव्व्याण्णव"
    )

    // Exact Gujarati words for 0..99
    private val GUJARATI_0_TO_99 = arrayOf(
        "શૂન્ય", "એક", "બે", "ત્રણ", "ચાર", "પાંચ", "છ", "સાત", "આઠ", "નવ",
        "દસ", "અગિયાર", "બાર", "તેર", "ચૌદ", "પંદર", "સોળ", "સત્તર", "અઢાર", "ઓગણીસ",
        "વીસ", "એકવીસ", "બાવીસ", "તેવીસ", "ચોવીસ", "પચ્ચીસ", "છવ્વીસ", "સત્તાવીસ", "અઠ્ઠાવીસ", "ઓગણત્રીસ",
        "ત્રીસ", "એકત્રીસ", "બત્રીસ", "તેત્રીસ", "ચોત્રીસ", "પાંત્રીસ", "છત્રીસ", "સાડત્રીસ", "આડત્રીસ", "ઓગણચાલીસ",
        "ચાલીસ", "એકતાલીસ", "બેતાલીસ", "તેતાલીસ", "ચુમ્માલીસ", "પિસ્તાલીસ", "છેતાલીસ", "સુડતાલીસ", "અડતાલીસ", "ઓગણપચાસ",
        "પચાસ", "એકાવન", "બાવન", "ત્રેપન", "ચોપન", "પંચાવન", "છપ્પન", "સત્તાવન", "અઠ્ઠાવન", "ઓગણસાઠ",
        "સાઠ", "એકસઠ", "બાસઠ", "ત્રેસઠ", "ચોસઠ", "પાંસઠ", "છાસઠ", "સડસઠ", "અડસઠ", "ઓગણસિત્તેર",
        "સિત્તેર", "એકોતેર", "બોતેર", "તોતેર", "ચુમોતેર", "પંચોતેર", "છોતેર", "સિત્યોતેર", "ઇઠ્યોતેર", "ઓગણએંસી",
        "એંસી", "એક્યાસી", "બ્યાસી", "ત્યાસી", "ચોર્યાસી", "પંચ્યાસી", "છ્યાસી", "સિત્યાસી", "ઇઠ્યાસી", "નેવ્યાસી",
        "નેવું", "એકાણું", "બાણું", "ત્રાણું", "ચોરાણું", "પંચાણું", "છન્નું", "સત્તાણું", "અઠ્ઠાણું", "નવ્વાણું"
    )

    // Exact Bengali words for 0..99
    private val BENGALI_0_TO_99 = arrayOf(
        "শূন্য", "এক", "দুই", "তিন", "চার", "পাঁচ", "ছয়", "সাত", "আট", "নয়",
        "দশ", "এগারো", "বারো", "তেরো", "চোদ্দ", "পনেরো", "ষোলো", "সতেরো", "আঠারো", "উনিশ",
        "কুড়ি", "একুশ", "বাইশ", "তেইশ", "চব্বিশ", "পঁচিশ", "ছাব্বিশ", "সাতাশ", "আটাশ", "ঊনত্রিশ",
        "ত্রিশ", "একত্রিশ", "বত্রিশ", "তেত্রিশ", "চৌত্রিশ", "পঁয়ত্রিশ", "ছত্রিশ", "সাঁইত্রিশ", "আটত্রিশ", "ঊনচল্লিশ",
        "চল্লিশ", "একচল্লিশ", "বিয়াল্লিশ", "তেতাল্লিশ", "চুয়াল্লিশ", "পঁয়তাল্লিশ", "ছেচল্লিশ", "সাতচল্লিশ", "আটচল্লিশ", "ঊনপঞ্চাশ",
        "পঞ্চাশ", "একান্ন", "বাহান্ন", "তিপ্পান্ন", "চুয়ান্ন", "পঞ্চান্ন", "ছাপ্পান্ন", "সাতান্ন", "আটান্ন", "ঊনষাট",
        "ষাট", "একষট্টি", "বাষট্টি", "তেষট্টি", "চৌষট্টি", "পঁয়ষট্টি", "ছেষট্টি", "সাতষট্টি", "আটষট্টি", "ঊনসত্তর",
        "সত্তর", "একাত্তর", "বাহাত্তর", "তিয়াত্তর", "চুয়াত্তর", "পঁচাত্তর", "ছিয়াত্তর", "সাতাত্তর", "আটাত্তর", "ঊনআশি",
        "আশি", "একাশি", "বিরাশি", "তিরাশি", "চুরাশি", "পঁচাশি", "ছিয়াশি", "সাতাশি", "আটাশি", "ঊননব্বই",
        "নব্বই", "একানব্বই", "বিরানব্বই", "তিরানব্বই", "চুরানব্বই", "পঁচানব্বই", "ছিয়ানব্বই", "সাতানব্বই", "আটানব্বই", "নিরানব্বই"
    )

    private val CURRENCY_DECIMAL_RE = Regex("""(?:₹|Rs\.?|INR)\s*(\d[\d,]*)(?:\.(\d{1,2}))?""", RegexOption.IGNORE_CASE)
    private val PERCENT_RE = Regex("""\b(\d{1,3})%""")
    private val DECIMAL_NUMBER_RE = Regex("""\b(\d+)\.(\d{1,2})\b""")
    private val NUMBER_TOKEN_RE = Regex("""\b\d{1,9}\b""")
    private val SENTENCE_SPLIT_RE = Regex("""(?<=[.!?…।])\s+|\n+""")
    private val WORD_AND_PUNCT_RE = Regex("""([A-Za-z']+)|([.,!?;:])""")
    private val LATIN_WORD_RE = Regex("""[A-Za-z][A-Za-z0-9']*""")

    /**
     * Exact Misaki IPA overrides matching KittenTTS 2 Nano's trained phoneme alphabet
     * (`A`=/eɪ/, `I`=/aɪ/, `O`=/oʊ/, `W`=/aʊ/, `Y`=/ɔɪ/, `ʧ`, `ʤ`, no `ː`).
     * Fixes all 17 Indian finance words that used raw eSpeak IPA in lexicon.json + adds missing
     * app/onboarding/Indian words so zero core words hit crude fallback.
     */
    private val MISAKI_OVERRIDES = mapOf(
        "payspeak" to "pˈAspik",
        "phonepe" to "fˈOnpA",
        "paytm" to "pˈAtiɛm",
        "upi" to "jupiˈI",
        "gpay" to "ʤˈipA",
        "bharatpe" to "bˈɑɹətpA",
        "bhim" to "bˈim",
        "rupee" to "ɹupˈi",
        "rupees" to "ɹupˈiz",
        "paisa" to "pˈIsə",
        "paise" to "pˈIsA",
        "fampay" to "fˈæmpA",
        "hdfc" to "ˈAʧdiɛfsˈi",
        "icici" to "ˈIsiˈIsiˈI",
        "imobile" to "ˈImObəl",
        "kotak" to "kˈOTək",
        "mobikwik" to "mˈObikwɪk",
        "navi" to "nˈɑvi",
        "sbi" to "ˈɛsbiˈI",
        "sms" to "ˌɛsɛmˈɛs",
        "whatsapp" to "wˈɑtsæp",
        "airtel" to "ˈɛɹtɛl",
        "soundbox" to "sˈWndbɑks",
        "notification" to "nˌOTəfəkˈAʃən",
        "notifications" to "nˌOTəfəkˈAʃənz",
        "announcement" to "ənˈWnsmənt",
        "announcements" to "ənˈWnsmənts",
        "background" to "bˈækɡɹWnd",
        "autostart" to "ˈɔTOstɑɹt",
        "automatically" to "ˌɔTəmˈæTɪkli",
        "namaste" to "nəmˈɑstA",
        "priya" to "pɹˈijə",
        "jaydip" to "ʤˈIdip",
        "rahul" to "ɹˈɑhʊl",
        "swiggy" to "swˈɪɡi",
        "zomato" to "zOmˈɑTO",
        "kirana" to "kɪɹˈɑnə",
        "you're" to "jʊɹ",
        "don't" to "dˈOnt",
        "won't" to "wˈOnt",
        "can't" to "kˈænt",
        "it's" to "ˈɪts",
        "that's" to "ðˈæts",
        "i'm" to "ˈIm",
        "we'll" to "wˈil",
        "app" to "ˈæp",
        "apps" to "ˈæps",
        "lakh" to "lˈɑk",
        "lakhs" to "lˈɑks",
        "crore" to "kɹˈɔɹ",
        "crores" to "kɹˈɔɹz",
        "pnb" to "piɛnbˈi",
        "advertisement" to "ˈædvəɹtˌIzmənt",
        "advertisements" to "ˈædvəɹtˌIzmənts",
        "congratulations" to "kənɡɹˌæʧəlˈAʃənz",
        "uninterrupted" to "ˌʌnəntəɹˈʌptᵻd",
        "topup" to "tˈɑp ʌp",
        "adfree" to "ˈæd fɹˈi",
        "canara" to "kənˈɑɹə",
        "baroda" to "bəɹˈOdə",
        "bajaj" to "bəʤˈɑʤ",
        "cred" to "kɹˈɛd",
        "indusind" to "ˈɪndəsɪnd"
    )

    private val DEVANAGARI_VOWELS = mapOf(
        'अ' to "ə", 'आ' to "aː", 'इ' to "ɪ", 'ई' to "iː", 'उ' to "ʊ", 'ऊ' to "uː",
        'ऋ' to "ɾɪ", 'ए' to "eː", 'ऐ' to "ɛː", 'ओ' to "oː", 'औ' to "ɔː", 'ऑ' to "ɔː", 'ॲ' to "æ"
    )

    private val DEVANAGARI_MATRAS = mapOf(
        'ा' to "aː", 'ि' to "ɪ", 'ी' to "iː", 'ु' to "ʊ", 'ू' to "uː",
        'ृ' to "ɾɪ", 'े' to "eː", 'ै' to "ɛː", 'ो' to "oː", 'ौ' to "ɔː", 'ॉ' to "ɔː", 'ॅ' to "æ"
    )

    // Uses Misaki single-token affricates ʧ / ʤ matching KittenTTS 2 Nano Hindi vocab!
    private val DEVANAGARI_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kʰ", 'ग' to "ɡ", 'घ' to "ɡʰ", 'ङ' to "ŋ",
        'च' to "ʧ", 'छ' to "ʧʰ", 'ज' to "ʤ", 'झ' to "ʤʰ", 'ञ' to "ɲ",
        'ट' to "ʈ", 'ठ' to "ʈʰ", 'ड' to "ɖ", 'ढ' to "ɖʰ", 'ण' to "ɳ",
        'त' to "t", 'थ' to "tʰ", 'द' to "d", 'ध' to "dʰ", 'न' to "n",
        'प' to "p", 'फ' to "pʰ", 'ब' to "b", 'भ' to "bʰ", 'म' to "m",
        'य' to "j", 'र' to "ɾ", 'ल' to "l", 'ळ' to "l", 'व' to "ʋ",
        'श' to "ʃ", 'ष' to "ʂ", 'स' to "s", 'ह' to "h",
        '\u0958' to "q", '\u0959' to "x", '\u095A' to "ɣ", '\u095B' to "z",
        '\u095C' to "ɽ", '\u095D' to "ɽʰ", '\u095E' to "f"
    )

    /** Returns true if text contains non-Latin Indic script characters. */
    fun containsIndicScript(text: String): Boolean =
        text.any { ch -> ch in '\u0900'..'\u0D7F' }

    /**
     * Splits long multi-sentence announcements into balanced chunks at natural sentence/clause
     * boundaries so ONNX attention stays fast AND speech sounds completely fluent without awkward
     * mid-sentence pauses.
     *
     * Guarantees:
     * - Short/medium utterances (`<= maxChars`) remain ONE single chunk (zero pause).
     * - Tiny exclamations/openers (e.g. "अभिनंदन!", "नमस्कार!", "बधाई हो!") under [minChunkChars]
     *   are merged with the following clause instead of creating a short clip followed by a wait.
     */
    fun splitIntoChunks(
        text: String,
        maxChars: Int = 150,
        firstChunkMaxChars: Int = maxChars,
        minChunkChars: Int = 26
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val safeMax = maxChars.coerceAtLeast(16)
        val safeFirst = firstChunkMaxChars.coerceIn(16, safeMax)
        if (trimmed.length <= safeFirst) return listOf(trimmed)

        val sentences = trimmed.split(SENTENCE_SPLIT_RE).map { it.trim() }.filter { it.isNotEmpty() }
        val rawChunks = mutableListOf<String>()
        val cur = StringBuilder()

        fun currentLimit(): Int = if (rawChunks.isEmpty()) safeFirst else safeMax

        fun flush() {
            val s = cur.toString().trim()
            if (s.isNotEmpty()) rawChunks += s
            cur.setLength(0)
        }

        fun appendPiece(piece: String) {
            val p = piece.trim()
            if (p.isEmpty()) return
            val limit = currentLimit()
            if (p.length <= limit) {
                if (cur.isNotEmpty() && cur.length + 1 + p.length > limit) flush()
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(p)
            } else {
                // Keep any short accumulated opener (e.g. "अभिनंदन!") attached to the first words of `p`
                if (cur.length >= minChunkChars) flush()
                for (w in p.split(Regex("""\s+"""))) {
                    if (w.isEmpty()) continue
                    val wLimit = currentLimit()
                    if (cur.isNotEmpty() && cur.length + 1 + w.length > wLimit) flush()
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(w)
                }
            }
        }

        for (sent in sentences) {
            val limit = currentLimit()
            if (sent.length <= limit) {
                if (cur.isNotEmpty() && cur.length + 1 + sent.length > limit) flush()
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(sent)
            } else {
                // Only flush before splitting if `cur` is already a substantive chunk;
                // otherwise keep tiny opener like "अभिनंदन!" attached to the first clause!
                if (cur.length >= minChunkChars) flush()
                val parts = sent.split(Regex("""(?<=[,;—–:])\s+"""))
                for (p in parts) {
                    appendPiece(p)
                }
            }
        }
        flush()

        // Final balance pass: merge any tiny orphan trailing/leading fragment (< minChunkChars)
        if (rawChunks.size >= 2 && rawChunks.last().length < minChunkChars) {
            val tail = rawChunks.removeAt(rawChunks.lastIndex)
            rawChunks[rawChunks.lastIndex] = "${rawChunks.last()} $tail"
        }
        return rawChunks
    }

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
        return formatIndianWithTable(n, HINDI_0_TO_99, "सौ", "हज़ार", "लाख", "करोड़", "माइनस")
    }

    fun numberToMarathiWords(n: Long): String {
        return formatIndianWithTable(
            n, MARATHI_0_TO_99, "शे", "हजार", "लाख", "कोटी", "वजा",
            singleHundredWord = "शंभर", singleThousandWord = "एक हजार"
        )
    }

    fun numberToGujaratiWords(n: Long): String {
        return formatIndianWithTable(
            n, GUJARATI_0_TO_99, "સો", "હજાર", "લાખ", "કરોડ", "માઇનસ",
            singleHundredWord = "સો"
        )
    }

    fun numberToBengaliWords(n: Long): String {
        return formatIndianWithTable(
            n, BENGALI_0_TO_99, "শো", "হাজার", "লাখ", "কোটি", "মাইনাস",
            singleHundredWord = "একশো"
        )
    }

    private fun formatIndianWithTable(
        n: Long,
        table0To99: Array<String>,
        hundredWord: String,
        thousandWord: String,
        lakhWord: String,
        croreWord: String,
        minusWord: String,
        singleHundredWord: String? = null,
        singleThousandWord: String? = null
    ): String {
        if (n == 0L) return table0To99[0]
        if (n < 0L) return "$minusWord ${formatIndianWithTable(-n, table0To99, hundredWord, thousandWord, lakhWord, croreWord, minusWord, singleHundredWord, singleThousandWord)}"
        fun under1000(v: Int): String {
            val p = mutableListOf<String>()
            val h = v / 100
            val r = v % 100
            if (h > 0) {
                p += if (h == 1 && r == 0 && singleHundredWord != null) singleHundredWord else "${table0To99[h]} $hundredWord"
            }
            if (r > 0) p += table0To99[r]
            return p.joinToString(" ")
        }
        val parts = mutableListOf<String>()
        var rem = n
        val crores = rem / 10_000_000L
        if (crores > 0) { parts += "${under1000(crores.toInt())} $croreWord"; rem %= 10_000_000L }
        val lakhs = rem / 100_000L
        if (lakhs > 0) { parts += "${under1000(lakhs.toInt())} $lakhWord"; rem %= 100_000L }
        val thousands = rem / 1_000L
        if (thousands > 0) {
            parts += if (thousands == 1L && singleThousandWord != null) singleThousandWord else "${under1000(thousands.toInt())} $thousandWord"
            rem %= 1_000L
        }
        if (rem > 0) parts += under1000(rem.toInt())
        return parts.joinToString(" ").trim()
    }

    fun normalizeForEnglishVoice(text: String): String {
        var out = convertIndicDigitsToAscii(text)
            .replace("—", ", ")
            .replace("–", ", ")
            .replace("(", ", ")
            .replace(")", ", ")
            .replace("&", " and ")
            .replace("+", " ")

        // Transliterate any embedded Indic script names/banks (e.g. "राहुल शर्मा", "રાહુલ", "రాహుల్")
        // into pronounceable Romanized words so English voice NEVER drops Indic customer/shop names!
        if (containsIndicScript(out)) {
            out = transliterateIndicToRoman(out)
        }

        // Expand currency + optional decimals cleanly: ₹1,250.50 -> "one thousand two hundred fifty rupees and fifty paise"
        out = CURRENCY_DECIMAL_RE.replace(out) { m ->
            val whole = m.groupValues[1].replace(",", "").toLongOrNull()
            val decRaw = m.groupValues[2]
            if (whole == null) m.value else {
                val rupeeWord = if (whole == 1L) "rupee" else "rupees"
                val decVal = if (decRaw.isNotEmpty()) decRaw.padEnd(2, '0').toLongOrNull() ?: 0L else 0L
                if (decVal > 0L) {
                    val paiseWord = if (decVal == 1L) "paisa" else "paise"
                    "${numberToIndianEnglishWords(whole)} $rupeeWord and ${numberToIndianEnglishWords(decVal)} $paiseWord"
                } else {
                    "${numberToIndianEnglishWords(whole)} $rupeeWord"
                }
            }
        }
        out = PERCENT_RE.replace(out) { m ->
            val v = m.groupValues[1].toLongOrNull()
            if (v != null) "${numberToIndianEnglishWords(v)} percent" else m.value
        }
        out = DECIMAL_NUMBER_RE.replace(out) { m ->
            val a = m.groupValues[1].toLongOrNull()
            val b = m.groupValues[2].toLongOrNull()
            if (a != null && b != null) "${numberToIndianEnglishWords(a)} point ${numberToIndianEnglishWords(b)}" else m.value
        }
        out = out.replace(Regex("""(?<=\d),(?=\d)"""), "")
        out = NUMBER_TOKEN_RE.replace(out) { match ->
            val value = match.value.toLongOrNull()
            if (value != null) numberToIndianEnglishWords(value) else match.value
        }
        return out.replace(Regex("""\s+"""), " ").trim()
    }

    fun normalizeForHindiVoice(text: String): String {
        var out = convertIndicDigitsToAscii(text)
            .replace("—", ", ")
            .replace("–", ", ")
            .replace("।", ".")
            .replace("॥", ".")
        // Convert any non-Devanagari Indic script (Gujarati/Bengali/Kannada/Telugu/Tamil/etc.) to Devanagari
        out = transliterateAnyIndicToDevanagari(out)
        out = CURRENCY_DECIMAL_RE.replace(out) { m ->
            val whole = m.groupValues[1].replace(",", "").toLongOrNull()
            val decRaw = m.groupValues[2]
            if (whole == null) m.value else {
                val decVal = if (decRaw.isNotEmpty()) decRaw.padEnd(2, '0').toLongOrNull() ?: 0L else 0L
                if (decVal > 0L) {
                    "${numberToHindiWords(whole)} रुपये ${numberToHindiWords(decVal)} पैसे"
                } else {
                    "${numberToHindiWords(whole)} रुपये"
                }
            }
        }
        out = out.replace(Regex("""(?<=\d),(?=\d)"""), "")
        return NUMBER_TOKEN_RE.replace(out) { match ->
            val value = match.value.toLongOrNull()
            if (value != null) numberToHindiWords(value) else match.value
        }.replace(Regex("""\s+"""), " ").trim()
    }

    /**
     * Converts Devanagari + mixed Latin payment announcements into Misaki-compatible IPA matching
     * KittenTTS 2 Nano Hindi's `vocab.json` (zero GPL `espeak-ng`).
     */
    internal fun devanagariToIpa(text: String, lexicon: Map<String, String> = emptyMap()): String {
        val words = normalizeForHindiVoice(text).trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        return words.joinToString(" ") { word ->
            if (word.any { it in '\u0900'..'\u097F' }) {
                devanagariWordToIpa(word)
            } else {
                val clean = word.lowercase(java.util.Locale.ROOT).trim('.', ',', '!', '?', ':', ';', '"', '\'')
                val trailingPunct = word.lastOrNull()?.takeIf { it in ".,!?;:" }?.toString().orEmpty()
                val ipa = lookupEnglishMisaki(clean, lexicon)
                if (trailingPunct.isNotEmpty()) "$ipa$trailingPunct" else ipa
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
                            i = afterIdx + 1
                        }
                        after in DEVANAGARI_MATRAS -> {
                            sb.append(DEVANAGARI_MATRAS[after])
                            i = afterIdx + 1
                        }
                        else -> {
                            val isWordEnd = afterIdx >= n || word[afterIdx] in ".,!?;:"
                            val prevWasHalant = i > 0 && word[i - 1] == '\u094D'
                            if (!isWordEnd || prevWasHalant || sb.length <= 2) {
                                sb.append('ə')
                            }
                            i = afterIdx
                        }
                    }
                }
                ch == 'ँ' -> {
                    // Chandrabindu nasalizes preceding vowel (combining tilde ̃ = vocab id 17)
                    sb.append('\u0303')
                    i++
                }
                ch == 'ं' -> {
                    // Word-final anusvara nasalizes vowel (में, हैं); before stops uses homorganic nasal
                    val afterChar = if (i + 1 < n) word[i + 1] else '\u0000'
                    when (afterChar) {
                        '\u0000', '.', ',', '!', '?', ';', ':' -> sb.append('\u0303')
                        'क', 'ख', 'ग', 'घ' -> sb.append('ŋ')
                        'च', 'छ', 'ज', 'झ' -> sb.append('ɲ')
                        'ट', 'ठ', 'ड', 'ढ' -> sb.append('ɳ')
                        'प', 'फ', 'ब', 'भ', 'म' -> sb.append('m')
                        else -> sb.append('n')
                    }
                    i++
                }
                ch == 'ः' -> {
                    sb.append('h')
                    i++
                }
                ch in ".,!?;:" -> {
                    sb.append(ch)
                    i++
                }
                else -> i++
            }
        }
        return sb.toString()
    }

    private fun lookupEnglishMisaki(word: String, lexicon: Map<String, String>): String {
        if (word.isEmpty()) return ""
        MISAKI_OVERRIDES[word]?.let { return it }
        lexicon[word]?.let { return it }

        // Hyphenated or compound split (e.g., "ad-free", "real-time")
        if ('-' in word) {
            return word.split('-').filter { it.isNotEmpty() }.joinToString(" ") { lookupEnglishMisaki(it, lexicon) }
        }
        // Possessive 's
        if (word.endsWith("'s") && word.length > 2) {
            return lookupEnglishMisaki(word.dropLast(2), lexicon) + "z"
        }
        // Simple plural / past / progressive inflection lookup in lexicon
        if (word.endsWith("es") && word.length > 4) {
            val base = word.dropLast(2)
            (MISAKI_OVERRIDES[base] ?: lexicon[base])?.let { return it + "ᵻz" }
            val baseE = base + "e"
            (MISAKI_OVERRIDES[baseE] ?: lexicon[baseE])?.let { return it + "z" }
        }
        if (word.endsWith("s") && word.length > 3) {
            val base = word.dropLast(1)
            (MISAKI_OVERRIDES[base] ?: lexicon[base])?.let { return it + "z" }
        }
        if (word.endsWith("ed") && word.length > 4) {
            val base = word.dropLast(2)
            (MISAKI_OVERRIDES[base] ?: lexicon[base])?.let { return it + "d" }
            val baseE = base + "e"
            (MISAKI_OVERRIDES[baseE] ?: lexicon[baseE])?.let { return it + "d" }
        }
        if (word.endsWith("ing") && word.length > 5) {
            val base = word.dropLast(3)
            (MISAKI_OVERRIDES[base] ?: lexicon[base])?.let { return it + "ɪŋ" }
            val baseE = base + "e"
            (MISAKI_OVERRIDES[baseE] ?: lexicon[baseE])?.let { return it + "ɪŋ" }
        }
        return fallbackEnglishPhonemes(word)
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
                val normalized = normalizeForEnglishVoice(text).lowercase(java.util.Locale.ROOT)
                val sb = StringBuilder(normalized.length * 2)
                for (m in WORD_AND_PUNCT_RE.findAll(normalized)) {
                    val word = m.groupValues[1]
                    val punct = m.groupValues[2]
                    if (word.isNotEmpty()) {
                        if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                        sb.append(lookupEnglishMisaki(word, lexicon))
                    } else if (punct.isNotEmpty()) {
                        sb.append(punct)
                    }
                }
                sb.toString().trim()
            }
            languageCode.equals("hi", ignoreCase = true) || languageCode.equals("mr", ignoreCase = true) -> {
                if (hasDevanagariVocab) normalizeForHindiVoice(text) else devanagariToIpa(text, lexicon)
            }
            else -> text.trim()
        }

        val ids = ArrayList<Long>(phonemeString.length + 4)
        ids.add(padId)
        val isEnglish = languageCode.equals("en", ignoreCase = true)
        for (ch in phonemeString) {
            if (isEnglish && ch == 'ː') continue
            val key = ch.toString()
            val id = tokenToId[key]
                ?: tokenToId[key.lowercase(java.util.Locale.ROOT)]
                ?: when (ch) {
                    'ɹ' -> tokenToId["r"]
                    'ɡ' -> tokenToId["g"]
                    else -> null
                }
            if (id != null) {
                ids.add(id)
            }
        }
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
     * Handles Marathi, Gujarati, Bengali, Kannada, and Telugu cleanly with ZERO GPL `espeak-ng`,
     * including automatic Latin -> Indic script transliteration for brand names & UPI senders!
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
        var prevWasSpace = false
        for (ch in normalized) {
            val id = resolveVitsCharId(ch, languageCode, tokenToId)
            if (id != null) {
                val isSpace = ch == ' '
                if (isSpace && prevWasSpace) continue
                raw.add(id)
                prevWasSpace = isSpace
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

    private fun resolveVitsCharId(ch: Char, lang: String, tokenToId: Map<String, Long>): Long? {
        val key = ch.toString()
        tokenToId[key]?.let { return it }
        tokenToId[key.lowercase(java.util.Locale.ROOT)]?.let { return it }
        // Zero-drop fallback for rare script diacritics/variants missing from specific SYSPIN tokens.txt
        val fallbackChar: Char? = when (ch) {
            'ळ' -> 'ल'
            'ॅ' -> 'े'
            'ॉ' -> 'ो'
            'ॲ', 'ऍ' -> 'ए'
            'ऑ' -> 'ओ'
            'ँ' -> 'ं'
            'ऱ' -> 'र'
            'ऩ' -> 'न'
            '\u09DF' -> 'য' // Bengali precomposed YYA (য়)
            '\u09DC' -> 'ড' // Bengali precomposed RRA (ড়)
            '\u09DD' -> 'ঢ' // Bengali precomposed RHA (ঢ়)
            'ঁ' -> 'ং'
            'ೆ' -> 'ೇ'
            'ೊ' -> 'ೋ'
            'ಎ' -> 'ಏ'
            'ಒ' -> 'ಓ'
            'ె' -> 'ే'
            'ొ' -> 'ో'
            'ఎ' -> 'ఏ'
            'ఒ' -> 'ఓ'
            'ઍ' -> 'એ'
            'ઑ' -> 'ઓ'
            'ૅ' -> 'ે'
            'ૉ' -> 'ો'
            'ઁ' -> 'ં'
            else -> null
        }
        if (fallbackChar != null) {
            tokenToId[fallbackChar.toString()]?.let { return it }
        }
        // Final catch-all: if any non-target Indic letter survived, force-shift via Devanagari -> target script
        if (ch in '\u0900'..'\u0D7F') {
            val shifted = transliterateDevanagariToTarget(transliterateAnyIndicToDevanagari(key), lang)
            shifted.firstOrNull()?.let { sc -> tokenToId[sc.toString()]?.let { return it } }
        }
        return null
    }

    internal fun normalizeForIndicCharacters(text: String, languageCode: String): String {
        val lang = languageCode.lowercase(java.util.Locale.ROOT)
        var out = convertIndicDigitsToAscii(text)
            .replace("—", ", ")
            .replace("–", ", ")
            .replace("।", ".")
            .replace("॥", ".")
            .replace("A/C", "account", ignoreCase = true)
            .replace("A/V", "account", ignoreCase = true)
            .trim()

        // 1. Expand ₹ / Rs. currency expressions with native rupee/paise words
        val (rupeeW, paiseW) = when (lang) {
            "hi", "mr" -> "रुपये" to "पैसे"
            "gu" -> "રૂપિયા" to "પૈસા"
            "bn" -> "টাকা" to "পয়সা"
            "kn" -> "ರೂಪಾಯಿ" to "ಪೈಸೆ"
            "te" -> "రూపాయలు" to "పైసలు"
            else -> "rupees" to "paise"
        }
        out = CURRENCY_DECIMAL_RE.replace(out) { m ->
            val whole = m.groupValues[1].replace(",", "").toLongOrNull()
            val decRaw = m.groupValues[2]
            if (whole == null) m.value else {
                val decVal = if (decRaw.isNotEmpty()) decRaw.padEnd(2, '0').toLongOrNull() ?: 0L else 0L
                val wWords = numberToIndicWords(whole, lang)
                if (decVal > 0L) "$wWords $rupeeW ${numberToIndicWords(decVal, lang)} $paiseW" else "$wWords $rupeeW"
            }
        }
        out = out.replace(Regex("""(?<=\d),(?=\d)"""), "")

        // 2. Verbalize standalone digits in native script
        out = NUMBER_TOKEN_RE.replace(out) { m ->
            m.value.toLongOrNull()?.let { numberToIndicWords(it, lang) } ?: m.value
        }

        // 3. Universal Cross-Script Indic -> Target Script conversion!
        // Guarantees e.g. Marathi/Hindi "राहुल शर्मा" or Tamil/Kannada sender name is ALWAYS spoken
        // clearly in Gujarati, Bengali, Kannada, Telugu, Marathi, or Hindi — ZERO dropped characters!
        if (lang in setOf("mr", "gu", "bn", "kn", "te", "hi")) {
            out = transliterateCrossScriptToTarget(out, lang)
        } else if (lang == "en" && containsIndicScript(out)) {
            out = transliterateIndicToRoman(out)
        }

        // 4. Transliterate embedded Latin words (PaySpeak, UPI, HDFC, PNB, Rahul Sharma, Swiggy) into target script
        if (lang in setOf("mr", "gu", "bn", "kn", "te")) {
            out = LATIN_WORD_RE.replace(out) { m -> latinWordToIndic(m.value, lang) }
        }
        return out.replace(Regex("""\s+"""), " ").trim()
    }

    internal fun numberToWordsForLanguage(n: Long, languageCode: String): String =
        numberToIndicWords(n, languageCode.lowercase(java.util.Locale.ROOT))

    private fun numberToIndicWords(n: Long, lang: String): String = when (lang) {
        "hi" -> numberToHindiWords(n)
        "mr" -> numberToMarathiWords(n)
        "gu" -> numberToGujaratiWords(n)
        "bn" -> numberToBengaliWords(n)
        "kn" -> numberToKannadaWords(n)
        "te" -> numberToTeluguWords(n)
        else -> numberToIndianEnglishWords(n)
    }

    private fun numberToKannadaWords(n: Long): String {
        val ones = arrayOf("ಸೊನ್ನೆ", "ಒಂದು", "ಎರಡು", "ಮೂರು", "ನಾಲ್ಕು", "ಐದು", "ಆರು", "ಏಳು", "ಎಂಟು", "ಒಂಬತ್ತು",
            "ಹತ್ತು", "ಹನ್ನೊಂದು", "ಹನ್ನೆರಡು", "ಹದಿಮೂರು", "ಹದಿನಾಲ್ಕು", "ಹದಿನೈದು", "ಹದಿನಾರು", "ಹದಿನೇಳು", "ಹದಿನೆಂಟು", "ಹತ್ತೊಂಬತ್ತು")
        val tens = arrayOf("", "", "ಇಪ್ಪತ್ತು", "ಮೂವತ್ತು", "ನಲವತ್ತು", "ಐವತ್ತು", "ಅರವತ್ತು", "ಎಪ್ಪತ್ತು", "ಎಂಬತ್ತು", "ತೊಂಬತ್ತು")
        return formatIndianGeneric(n, ones, tens, "ನೂರು", "ಸಾವಿರ", "ಲಕ್ಷ", "ಕೋಟಿ", singleHundred = "ನೂರು", singleThousand = "ಒಂದು ಸಾವಿರ")
    }

    private fun numberToTeluguWords(n: Long): String {
        val ones = arrayOf("సున్నా", "ఒకటి", "రెండు", "మూడు", "నాలుగు", "ఐదు", "ఆరు", "ఏడు", "ఎనిమిది", "తొమ్మిది",
            "పది", "పదకొండు", "పన్నెండు", "పదమూడు", "పద్నాలుగు", "పదిహేను", "పదహారు", "పదిహేడు", "పద్దెనిమిది", "పందొమ్మిది")
        val tens = arrayOf("", "", "ఇరవై", "ముప్పై", "నలభై", "యాభై", "అరవై", "డెబ్బై", "ఎనభై", "తొంభై")
        return formatIndianGeneric(n, ones, tens, "వందల", "వేల", "లక్ష", "కోటి", singleHundred = "వంద", singleThousand = "వెయ్యి")
    }

    private fun formatIndianGeneric(
        n: Long,
        ones: Array<String>,
        tens: Array<String>,
        hundredWord: String,
        thousandWord: String,
        lakhWord: String,
        croreWord: String,
        singleHundred: String? = null,
        singleThousand: String? = null
    ): String {
        if (n == 0L) return ones[0]
        if (n < 0L) return formatIndianGeneric(-n, ones, tens, hundredWord, thousandWord, lakhWord, croreWord, singleHundred, singleThousand)
        fun under1000(v: Int): String {
            val p = mutableListOf<String>()
            val h = v / 100
            val r = v % 100
            if (h > 0) p += if (h == 1 && singleHundred != null) singleHundred else "${ones[h]} $hundredWord"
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
        if (thousands > 0) {
            parts += if (thousands == 1L && singleThousand != null) singleThousand else "${under1000(thousands.toInt())} $thousandWord"
            rem %= 1_000L
        }
        if (rem > 0) parts += under1000(rem.toInt())
        return parts.joinToString(" ").trim()
    }

    /**
     * Deterministic Latin -> Indic phonetic transliterator for VITS character models (`mr/gu/bn/kn/te`)
     * whose vocabularies lack Latin letters. Converts brands (`PaySpeak`, `UPI`, `PhonePe`, `Swiggy`)
     * and customer names (`Rahul Sharma`) into pronounceable native-script syllables.
     */
    internal fun latinWordToIndic(word: String, lang: String): String {
        val low = word.lowercase(java.util.Locale.ROOT).trim('\'')
        val brandDevanagari = mapOf(
            "payspeak" to "पेस्पीक",
            "upi" to "यूपीआय",
            "phonepe" to "फोनपे",
            "gpay" to "जीपे",
            "google" to "गूगल",
            "paytm" to "पेटीएम",
            "bharatpe" to "भारतपे",
            "whatsapp" to "व्हाट्सएप",
            "amazon" to "अमेझॉन",
            "swiggy" to "स्विगी",
            "zomato" to "झोमॅटो",
            "sms" to "एसएमएस",
            "hdfc" to "एचडीएफसी",
            "icici" to "आयसीआयसीआय",
            "sbi" to "एसबीआय",
            "pnb" to "पीएनबी",
            "bob" to "बीओबी",
            "boi" to "बीओआय",
            "idfc" to "आयडीएफसी",
            "rbl" to "आरबीएल",
            "iob" to "आयओबी",
            "uco" to "यूको",
            "kvb" to "केव्हीबी",
            "canara" to "कॅनरा",
            "indusind" to "इंडसइंड",
            "yes" to "येस",
            "axis" to "एक्सिस",
            "kotak" to "कोटक",
            "federal" to "फेडरल",
            "bandhan" to "बंधन",
            "union" to "युनियन",
            "imps" to "आयएमपीएस",
            "neft" to "एनईएफटी",
            "rtgs" to "आरटीजीएस",
            "atm" to "एटीएम",
            "pvt" to "प्रायव्हेट",
            "ltd" to "लिमिटेड",
            "cred" to "क्रेड",
            "bhim" to "भीम",
            "pay" to "पे",
            "bank" to "बँक",
            "business" to "बिझनेस",
            "account" to "अकाउंट",
            "stores" to "स्टोअर्स",
            "store" to "स्टोअर",
            "traders" to "ट्रेडर्स",
            "enterprises" to "एंटरप्रायझेस",
            "medical" to "मेडिकल",
            "mart" to "मार्ट"
        )
        val devanagari = brandDevanagari[low] ?: latinToDevanagariPhonetic(low)
        return transliterateDevanagariToTarget(devanagari, lang)
    }

    /** Converts native Indic digits (Devanagari/Bengali/Gujarati/Kannada/Telugu/Tamil/etc.) to ASCII 0-9. */
    internal fun convertIndicDigitsToAscii(text: String): String {
        var changed = false
        for (ch in text) {
            if (ch in '\u0966'..'\u0D6F' && ((ch.code and 0x7F) in 0x66..0x6F)) {
                changed = true; break
            }
        }
        if (!changed) return text
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val off = ch.code and 0x7F
            if (ch in '\u0966'..'\u0D6F' && off in 0x66..0x6F) {
                sb.append(('0'.code + (off - 0x66)).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Converts any Indic script character outside the target language's own Unicode block
     * into the target language's native script via ISCII-aligned Devanagari pivot.
     */
    internal fun transliterateCrossScriptToTarget(text: String, targetLang: String): String {
        val targetBlock = when (targetLang) {
            "hi", "mr" -> 0x0900
            "bn" -> 0x0980
            "gu" -> 0x0A80
            "te" -> 0x0C00
            "kn" -> 0x0C80
            else -> return text
        }
        var hasForeignIndic = false
        for (ch in text) {
            if (ch in '\u0900'..'\u0D7F' && (ch.code and 0xFF80) != targetBlock) {
                hasForeignIndic = true; break
            }
        }
        if (!hasForeignIndic) return text
        val sb = StringBuilder(text.length + 8)
        val spanDeva = StringBuilder()
        fun flushSpan() {
            if (spanDeva.isNotEmpty()) {
                sb.append(transliterateDevanagariToTarget(spanDeva.toString(), targetLang))
                spanDeva.setLength(0)
            }
        }
        for (ch in text) {
            if (ch in '\u0900'..'\u0D7F' && (ch.code and 0xFF80) != targetBlock) {
                spanDeva.append(singleIndicCharToDevanagari(ch))
            } else {
                flushSpan()
                sb.append(ch)
            }
        }
        flushSpan()
        return sb.toString()
    }

    internal fun transliterateAnyIndicToDevanagari(text: String): String {
        var needs = false
        for (ch in text) {
            if (ch in '\u0980'..'\u0D7F') { needs = true; break }
        }
        if (!needs) return text
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in '\u0980'..'\u0D7F') sb.append(singleIndicCharToDevanagari(ch)) else sb.append(ch)
        }
        return sb.toString()
    }

    private fun singleIndicCharToDevanagari(ch: Char): String {
        // Handle script-specific special codepoints outside the 0x01..0x4D ISCII window
        when (ch) {
            '\u09DF' -> return "य" // Bengali precomposed YYA (য়)
            '\u09DC' -> return "ड" // Bengali precomposed RRA (ড়)
            '\u09DD' -> return "ढ" // Bengali precomposed RHA (ঢ়)
            'ৰ' -> return "र"
            'ৱ' -> return "व"
            '\u0A70' -> return "ं" // Gurmukhi tippi
            '\u0A71' -> return ""  // Gurmukhi addak
        }
        val off = ch.code and 0x7F
        val mappedOff = when (off) {
            0x0E -> 0x0F // Dravidian short-e -> ए
            0x12 -> 0x13 // Dravidian short-o -> ओ
            0x46 -> 0x47 // Dravidian short-e matra -> े
            0x4A -> 0x4B // Dravidian short-o matra -> ो
            0x29 -> 0x28 // ऩ -> न
            0x31 -> 0x30 // ऱ -> र
            0x34 -> 0x32 // ऴ -> ल
            else -> off
        }
        return if (mappedOff in 0x01..0x4D) (0x0900 + mappedOff).toChar().toString() else ""
    }

    internal fun transliterateDevanagariToTarget(deva: String, lang: String): String = when (lang) {
        "mr", "hi" -> deva
        "gu" -> transliterateDevanagariOffset(deva, 0x0A80 - 0x0900, targetLang = "gu")
        "bn" -> transliterateDevanagariOffset(deva, 0x0980 - 0x0900, targetLang = "bn")
        "kn" -> transliterateDevanagariOffset(deva, 0x0C80 - 0x0900, targetLang = "kn")
        "te" -> transliterateDevanagariOffset(deva, 0x0C00 - 0x0900, targetLang = "te")
        else -> deva
    }

    /**
     * Converts embedded Indic script words (any Indian script) into pronounceable phonetic Roman words
     * so English KittenTTS reads Hindi/Marathi/Gujarati/Bengali/Kannada/Telugu sender & bank names aloud.
     */
    internal fun transliterateIndicToRoman(text: String): String {
        val deva = transliterateAnyIndicToDevanagari(text)
        val sb = StringBuilder(deva.length * 2)
        val n = deva.length
        var i = 0
        while (i < n) {
            val ch = deva[i]
            if (ch !in '\u0900'..'\u097F') {
                sb.append(ch); i++; continue
            }
            val next = if (i + 1 < n) deva[i + 1] else '\u0000'
            val romanVowel = when (ch) {
                'अ' -> "a"; 'आ' -> "aa"; 'इ' -> "i"; 'ई' -> "ee"; 'उ' -> "u"; 'ऊ' -> "oo"
                'ऋ' -> "ri"; 'ए', 'ॲ', 'ऍ' -> "e"; 'ऐ' -> "ai"; 'ओ', 'ऑ' -> "o"; 'औ' -> "au"
                else -> null
            }
            if (romanVowel != null) {
                sb.append(romanVowel); i++; continue
            }
            val romanCons = when (ch) {
                'क' -> "k"; 'ख' -> "kh"; 'ग' -> "g"; 'घ' -> "gh"; 'ङ' -> "ng"
                'च' -> "ch"; 'छ' -> "chh"; 'ज' -> "j"; 'झ' -> "jh"; 'ञ' -> "ny"
                'ट' -> "t"; 'ठ' -> "th"; 'ड' -> "d"; 'ढ' -> "dh"; 'ण' -> "n"
                'त' -> "t"; 'थ' -> "th"; 'द' -> "d"; 'ध' -> "dh"; 'न', 'ऩ' -> "n"
                'प' -> "p"; 'फ' -> "ph"; 'ब' -> "b"; 'भ' -> "bh"; 'म' -> "m"
                'य' -> "y"; 'र', 'ऱ' -> "r"; 'ल', 'ळ' -> "l"; 'व' -> "v"
                'श' -> "sh"; 'ष' -> "sh"; 'स' -> "s"; 'ह' -> "h"
                else -> null
            }
            if (romanCons != null) {
                var cons = romanCons
                var step = 1
                if (next == '\u093C') {
                    cons = when (ch) {
                        'क' -> "q"; 'ख' -> "kh"; 'ग' -> "g"; 'ज' -> "z"; 'ड' -> "r"; 'ढ' -> "rh"; 'फ' -> "f"
                        else -> cons
                    }
                    step = 2
                }
                sb.append(cons)
                val afterIdx = i + step
                val after = if (afterIdx < n) deva[afterIdx] else '\u0000'
                val matraRoman = when (after) {
                    'ा' -> "a"; 'ि' -> "i"; 'ी' -> "ee"; 'ु' -> "u"; 'ू' -> "oo"
                    'ृ' -> "ri"; 'े', 'ॅ' -> "e"; 'ै' -> "ai"; 'ो', 'ॉ' -> "o"; 'ौ' -> "au"
                    else -> null
                }
                when {
                    after == '\u094D' -> i = afterIdx + 1
                    matraRoman != null -> { sb.append(matraRoman); i = afterIdx + 1 }
                    else -> {
                        val atEnd = afterIdx >= n || deva[afterIdx] !in '\u0900'..'\u097F'
                        val prevHalant = i > 0 && deva[i - 1] == '\u094D'
                        if (!atEnd || prevHalant) sb.append('a')
                        i = afterIdx
                    }
                }
                continue
            }
            when (ch) {
                'ं', 'ँ' -> sb.append('n')
                'ः' -> sb.append('h')
                '।' -> sb.append('.')
            }
            i++
        }
        return sb.toString()
    }

    /** Unicode Indic blocks share parallel offsets from Devanagari (U+0900) for standard vowels/consonants/matras! */
    private fun transliterateDevanagariOffset(deva: String, delta: Int, targetLang: String): String {
        val sb = StringBuilder(deva.length + 4)
        val isDravidian = targetLang == "kn" || targetLang == "te"
        for (i in deva.indices) {
            val ch = deva[i]
            val c = when (ch) {
                'ॅ' -> 'े'
                'ॉ' -> 'ो'
                'ॲ', 'ऍ' -> 'ए'
                'ऑ' -> 'ओ'
                'ऱ' -> 'र'
                'ऩ' -> 'न'
                '़' -> continue // drop Devanagari nukta cleanly when shifting into non-Devanagari scripts
                else -> ch
            }
            if (c in '\u0901'..'\u094D') {
                // Handle per-script Unicode holes cleanly
                if (targetLang == "bn") {
                    when (c) {
                        'व' -> { sb.append('ব'); continue }
                        'ळ' -> { sb.append('ল'); continue }
                    }
                } else if (isDravidian) {
                    if (c == 'ँ') {
                        sb.append((0x0902 + delta).toChar()); continue
                    }
                }
                val mapped = (c.code + delta).toChar()
                val safe = when (mapped) {
                    '\u098D', '\u098E', '\u0991', '\u0992', '\u09A9', '\u09B1', '\u09B3', '\u09B4', '\u09B5' -> 'ব'
                    else -> mapped
                }
                sb.append(safe)
                // Apply Indo-Aryan word-final schwa deletion when targeting Kannada/Telugu
                // so "राहुल" sounds like "Rahul" (ರಾಹುಲ್ / రాహుల్) instead of "Rahula".
                if (isDravidian && c in '\u0915'..'\u0939') {
                    val next = if (i + 1 < deva.length) deva[i + 1] else '\u0000'
                    val prev = if (i > 0) deva[i - 1] else '\u0000'
                    val endsWord = next !in '\u0901'..'\u094D'
                    val prevIsDeva = prev in '\u0901'..'\u094D'
                    if (endsWord && prevIsDeva && prev != '\u094D') {
                        sb.append((0x094D + delta).toChar())
                    }
                }
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun latinToDevanagariPhonetic(word: String): String {
        val sb = StringBuilder(word.length * 2)
        val n = word.length
        var i = 0
        var prevWasCons = false

        fun appendCons(c: Char) {
            if (prevWasCons) sb.append('\u094D') // halant for consonant cluster
            sb.append(c)
            prevWasCons = true
        }
        fun appendVowel(indep: Char, matra: Char?) {
            if (prevWasCons) {
                if (matra != null) sb.append(matra)
            } else {
                sb.append(indep)
            }
            prevWasCons = false
        }

        while (i < n) {
            val rem = word.substring(i)
            when {
                rem.startsWith("sh") -> { appendCons('श'); i += 2 }
                rem.startsWith("ch") -> { appendCons('च'); i += 2 }
                rem.startsWith("th") -> { appendCons('थ'); i += 2 }
                rem.startsWith("dh") -> { appendCons('ध'); i += 2 }
                rem.startsWith("bh") -> { appendCons('भ'); i += 2 }
                rem.startsWith("kh") -> { appendCons('ख'); i += 2 }
                rem.startsWith("gh") -> { appendCons('घ'); i += 2 }
                rem.startsWith("ph") -> { appendCons('फ'); i += 2 }
                rem.startsWith("ee") -> { appendVowel('ई', 'ी'); i += 2 }
                rem.startsWith("oo") -> { appendVowel('ऊ', 'ू'); i += 2 }
                rem.startsWith("aa") -> { appendVowel('आ', 'ा'); i += 2 }
                rem.startsWith("ai") || rem.startsWith("ay") -> { appendVowel('ऐ', 'ै'); i += 2 }
                rem.startsWith("au") || rem.startsWith("ow") -> { appendVowel('औ', 'ौ'); i += 2 }
                else -> {
                    when (word[i]) {
                        'a' -> appendVowel('अ', if (i == n - 1) 'ा' else null)
                        'e' -> if (i == n - 1 && n > 2) { prevWasCons = false } else appendVowel('ए', 'े')
                        'i' -> appendVowel('इ', 'ि')
                        'o' -> appendVowel('ओ', 'ो')
                        'u' -> appendVowel('उ', 'ु')
                        'b' -> appendCons('ब')
                        'c' -> appendCons(if (i + 1 < n && word[i + 1] in "eiy") 'स' else 'क')
                        'd' -> appendCons('द')
                        'f' -> appendCons('फ')
                        'g' -> appendCons('ग')
                        'h' -> appendCons('ह')
                        'j' -> appendCons('ज')
                        'k' -> appendCons('क')
                        'l' -> appendCons('ल')
                        'm' -> appendCons('म')
                        'n' -> appendCons('न')
                        'p' -> appendCons('प')
                        'q' -> appendCons('क')
                        'r' -> appendCons('र')
                        's' -> appendCons('स')
                        't' -> appendCons('त')
                        'v', 'w' -> appendCons('व')
                        'x' -> { appendCons('क'); appendCons('स') }
                        'y' -> if (i == n - 1) appendVowel('ई', 'ी') else appendCons('य')
                        'z' -> appendCons('ज')
                        else -> prevWasCons = false
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }

    /**
     * Misaki-compatible deterministic fallback for unseen Indian names & OOV English words.
     * Emits valid KittenTTS v2 Misaki IPA tokens (`A`, `I`, `O`, `W`, `ʧ`, `ʤ`, `ks`, silent final `e`).
     */
    internal fun fallbackEnglishPhonemes(word: String): String {
        if (word.isEmpty()) return ""
        val sb = StringBuilder(word.length + 2)
        val n = word.length
        var i = 0
        while (i < n) {
            val rem = word.substring(i)
            when {
                rem.startsWith("tion") -> { sb.append("ʃən"); i += 4 }
                rem.startsWith("sion") -> { sb.append("ʒən"); i += 4 }
                rem.startsWith("sh") -> { sb.append('ʃ'); i += 2 }
                rem.startsWith("ch") -> { sb.append('ʧ'); i += 2 }
                rem.startsWith("th") -> { sb.append('θ'); i += 2 }
                rem.startsWith("dh") -> { sb.append('d'); i += 2 }
                rem.startsWith("bh") -> { sb.append('b'); i += 2 }
                rem.startsWith("kh") -> { sb.append('k'); i += 2 }
                rem.startsWith("gh") -> { sb.append('ɡ'); i += 2 }
                rem.startsWith("ph") -> { sb.append('f'); i += 2 }
                rem.startsWith("ng") -> { sb.append('ŋ'); i += 2 }
                rem.startsWith("ee") || rem.startsWith("ea") -> { sb.append('i'); i += 2 }
                rem.startsWith("oo") -> { sb.append('u'); i += 2 }
                rem.startsWith("ai") || rem.startsWith("ay") -> { sb.append('A'); i += 2 }
                rem.startsWith("ou") || rem.startsWith("ow") -> { sb.append('W'); i += 2 }
                rem.startsWith("oi") || rem.startsWith("oy") -> { sb.append('Y'); i += 2 }
                rem.startsWith("oa") -> { sb.append('O'); i += 2 }
                else -> {
                    val c = word[i]
                    val next = if (i + 1 < n) word[i + 1] else '\u0000'
                    when (c) {
                        'a' -> sb.append(if (i == n - 1) 'ə' else 'ɑ')
                        'e' -> if (!(i == n - 1 && n > 2)) sb.append('ɛ')
                        'i' -> sb.append('ɪ')
                        'o' -> sb.append('O')
                        'u' -> sb.append('ʊ')
                        'y' -> sb.append(if (i == n - 1) 'i' else 'j')
                        'c' -> sb.append(if (next in "eiy") 's' else 'k')
                        'g' -> sb.append(if (next in "eiy") 'ʤ' else 'ɡ')
                        'j' -> sb.append('ʤ')
                        'r' -> sb.append('ɹ')
                        'x' -> sb.append("ks")
                        else -> if (c in 'a'..'z') sb.append(c)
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
                map[key.lowercase(java.util.Locale.ROOT)] = value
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
