package com.pp.payspeak.core.speech.voicepack

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Pure-Kotlin multi-language Sarvam voice-pack clip sequence formatter (zero Android dependencies).
 *
 * Matches `tools/voicepack/grammar/{en,hi,mr,gu,bn,kn,te}.json` (schema v3, Single Mode, amount-first):
 *   - Cap: 0.01 to 99,99,999.99 (Indian numbering: thousand, lakh)
 *   - INR uses continuing rupee/paisa clips (`F*c`, `T*c`, `T*p`, `L*c`, `L*p`, `PA*`, `PO*`)
 *   - Non-INR supported currencies compose bare numbers (`L*c`/`L1e`, `T*c`, `H1..H9`, `N1..N100`) + `CURR_*` clips
 *     (using plural `CURR_*_PL` units automatically when present, e.g. English/Telugu `2 dollars`, `5 cents`)
 *   - Followed by an app/bank/generic final tail clip.
 *   - Never returns partial clip sequences; any unsupported input or missing clip ID
 *     returns [FormatResult.Fallback] so the caller can speak a safe no-amount tail.
 */
object SarvamVoicePackFormatter {

    const val MAX_RUPEES = 9_999_999L
    private const val MAX_PAISE = 999_999_999L // ₹99,99,999.99

    enum class FallbackReason {
        INVALID_AMOUNT,
        OUT_OF_RANGE,
        UNSUPPORTED_CURRENCY,
        MISSING_CLIP,
        PACK_NOT_READY,
        DECODE_ERROR
    }

    sealed class FormatResult {
        data class Clips(
            val clipIds: List<String>,
            val rounded: Boolean = false
        ) : FormatResult()

        data class Fallback(val reason: FallbackReason) : FormatResult()
    }

    /** Maps PaySpeak app enum / catalog label keys -> `APP_*` / `BANK_*` clip base IDs. */
    private val APP_ENUM_TO_CLIP_BASE: Map<String, String> = mapOf(
        "PHONEPE" to "APP_PHONEPE",
        "PHONEPE_BUSINESS" to "APP_PHONEPE_BUSINESS",
        "GOOGLE_PAY" to "APP_GOOGLE_PAY",
        "GPAY" to "APP_GOOGLE_PAY",
        "GOOGLE_PAY_BUSINESS" to "APP_GOOGLE_PAY_BUSINESS",
        "GPAY_BUSINESS" to "APP_GOOGLE_PAY_BUSINESS",
        "PAYTM" to "APP_PAYTM",
        "PAYTM_BUSINESS" to "APP_PAYTM_BUSINESS",
        "BHIM" to "APP_BHIM",
        "BHARATPE" to "APP_BHARATPE",
        "POSTPE" to "APP_POSTPE",
        "AMAZON_PAY" to "APP_AMAZON_PAY",
        "WHATSAPP" to "APP_WHATSAPP",
        "WHATSAPP_BUSINESS" to "APP_WHATSAPP_BUSINESS",
        "CRED" to "APP_CRED",
        "SUPER_MONEY" to "APP_SUPER_MONEY",
        "MOBIKWIK" to "APP_MOBIKWIK",
        "FREECHARGE" to "APP_FREECHARGE",
        "AIRTEL_THANKS" to "APP_AIRTEL_THANKS",
        "FAMPAY" to "APP_FAMPAY",
        "NAVI" to "APP_NAVI",
        "GROWW" to "APP_GROWW",
        "POP" to "APP_POP",
        "BAJAJ_PAY" to "APP_BAJAJ_PAY",
        "JIO_PAY" to "APP_JIO_PAY",
        "SAMSUNG_WALLET" to "APP_SAMSUNG_WALLET",
        "FLIPKART" to "APP_FLIPKART",
        "JUPITER" to "APP_JUPITER",
        "FI_MONEY" to "APP_FI_MONEY",
        "KIWI" to "APP_KIWI",
        "SLICE" to "APP_SLICE",
        "TATA_NEU" to "APP_TATA_NEU",
        "PAYZAPP" to "APP_PAYZAPP",
        "SHRIRAM_ONE" to "APP_SHRIRAM_ONE",
        "MONEYVIEW" to "APP_MONEYVIEW",
        "KREDITPE" to "APP_KREDITPE",
        "FREO" to "APP_FREO",
        "SALARYSE" to "APP_SALARYSE",
        "CURIE_MONEY" to "APP_CURIE_MONEY",
        "ZET" to "APP_ZET",
        "SCAPIA" to "APP_SCAPIA",
        "SNAPMINT" to "APP_SNAPMINT",
        "LXME" to "APP_LXME",
        "OMNICARD" to "APP_OMNICARD",
        "CTRLPAY" to "APP_CTRLPAY",
        "DIGIKHATA" to "APP_DIGIKHATA",
        "TIMEPAY" to "APP_TIMEPAY",
        "INDMONEY" to "APP_INDMONEY",
        "ONECARD" to "APP_ONECARD",
        "NIYO" to "APP_NIYO",
        "HERO_FINCORP" to "APP_HERO_FINCORP",
        "CHEQ" to "APP_CHEQ",
        "RIO" to "APP_RIO",
        "KHATABOOK" to "APP_KHATABOOK",
        "OKCREDIT" to "APP_OKCREDIT",
        "RAZORPAY" to "APP_RAZORPAY",
        "PAYU" to "APP_PAYU",
        "CASHFREE" to "APP_CASHFREE",
        "INSTAMOJO" to "APP_INSTAMOJO",
        "TIDE" to "APP_TIDE",
        "FAVE" to "APP_FAVE",
        "ULTRACASH" to "APP_ULTRACASH",
        "TVAM" to "APP_TVAM",
        "WIZELY" to "APP_WIZELY",
        "DAKPAY" to "APP_DAKPAY",
        "LAZYPAY" to "APP_LAZYPAY",
        "SIMPL" to "APP_SIMPL",
        "PLUXEE" to "APP_PLUXEE",
        // Direct bank enum mappings
        "SBI_PAY" to "BANK_SBI",
        "HDFC_BANK" to "BANK_HDFC",
        "ICICI_IMOBILE" to "BANK_ICICI",
        "AXIS_PAY" to "BANK_AXIS",
        "KOTAK_BANK" to "BANK_KOTAK"
    )

    private val DISPLAY_NAME_TO_CLIP_BASE: Map<String, String> = mapOf(
        "phonepe" to "APP_PHONEPE",
        "phonepe business" to "APP_PHONEPE_BUSINESS",
        "google pay" to "APP_GOOGLE_PAY",
        "gpay" to "APP_GOOGLE_PAY",
        "google pay business" to "APP_GOOGLE_PAY_BUSINESS",
        "paytm" to "APP_PAYTM",
        "paytm for business" to "APP_PAYTM_BUSINESS",
        "paytm business" to "APP_PAYTM_BUSINESS",
        "bhim" to "APP_BHIM",
        "bharatpe" to "APP_BHARATPE",
        "bharatpe merchant" to "APP_BHARATPE",
        "postpe" to "APP_POSTPE",
        "amazon pay" to "APP_AMAZON_PAY",
        "whatsapp" to "APP_WHATSAPP",
        "whatsapp business" to "APP_WHATSAPP_BUSINESS",
        "cred" to "APP_CRED",
        "super.money" to "APP_SUPER_MONEY",
        "mobikwik" to "APP_MOBIKWIK",
        "freecharge" to "APP_FREECHARGE",
        "airtel thanks" to "APP_AIRTEL_THANKS",
        "airtel merchant" to "APP_AIRTEL_THANKS",
        "airtel payments bank" to "BANK_AIRTEL_PB",
        "fampay" to "APP_FAMPAY",
        "navi upi" to "APP_NAVI",
        "groww upi" to "APP_GROWW",
        "pop upi" to "APP_POP",
        "bajaj pay" to "APP_BAJAJ_PAY",
        "bajaj markets" to "APP_BAJAJ_PAY",
        "jiopay" to "APP_JIO_PAY",
        "jiopay business" to "APP_JIO_PAY",
        "jiofinance" to "APP_JIO_PAY",
        "jiomoney" to "APP_JIO_PAY",
        "samsung wallet" to "APP_SAMSUNG_WALLET",
        "flipkart upi" to "APP_FLIPKART",
        "jupiter" to "APP_JUPITER",
        "fi money" to "APP_FI_MONEY",
        "kiwi" to "APP_KIWI",
        "slice" to "APP_SLICE",
        "tata neu" to "APP_TATA_NEU",
        "hdfc payzapp" to "APP_PAYZAPP",
        "payzapp" to "APP_PAYZAPP",
        "shriram one" to "APP_SHRIRAM_ONE",
        "shriram finance" to "APP_SHRIRAM_ONE",
        "moneyview" to "APP_MONEYVIEW",
        "kredit.pe" to "APP_KREDITPE",
        "freo" to "APP_FREO",
        "freo pay" to "APP_FREO",
        "salaryse" to "APP_SALARYSE",
        "curie money" to "APP_CURIE_MONEY",
        "zet upi" to "APP_ZET",
        "scapia" to "APP_SCAPIA",
        "snapmint" to "APP_SNAPMINT",
        "lxme" to "APP_LXME",
        "omnicard" to "APP_OMNICARD",
        "ctrlpay" to "APP_CTRLPAY",
        "digikhata" to "APP_DIGIKHATA",
        "timepay" to "APP_TIMEPAY",
        "indmoney" to "APP_INDMONEY",
        "onecard" to "APP_ONECARD",
        "niyo global" to "APP_NIYO",
        "hero fincorp" to "APP_HERO_FINCORP",
        "cheq" to "APP_CHEQ",
        "rio upi" to "APP_RIO",
        "khatabook" to "APP_KHATABOOK",
        "okcredit" to "APP_OKCREDIT",
        "razorpay" to "APP_RAZORPAY",
        "payu business" to "APP_PAYU",
        "cashfree" to "APP_CASHFREE",
        "instamojo" to "APP_INSTAMOJO",
        "tide india" to "APP_TIDE",
        "pine labs fave" to "APP_FAVE",
        "ultracash" to "APP_ULTRACASH",
        "tvam" to "APP_TVAM",
        "wizely" to "APP_WIZELY",
        "dakpay" to "APP_DAKPAY",
        "lazypay" to "APP_LAZYPAY",
        "simpl" to "APP_SIMPL",
        "pluxee" to "APP_PLUXEE",
        // Banks
        "state bank of india" to "BANK_SBI",
        "sbi" to "BANK_SBI",
        "yono sbi" to "BANK_SBI",
        "yono lite sbi" to "BANK_SBI",
        "bhim sbi pay" to "BANK_SBI",
        "sbi pay" to "BANK_SBI",
        "punjab national bank" to "BANK_PNB",
        "pnb one" to "BANK_PNB",
        "bhim pnb" to "BANK_PNB",
        "pnb upi" to "BANK_PNB",
        "bank of baroda" to "BANK_BOB",
        "bob world" to "BANK_BOB",
        "bhim baroda pay" to "BANK_BOB",
        "canara bank" to "BANK_CANARA",
        "canara ai1" to "BANK_CANARA",
        "union bank of india" to "BANK_UNION_BANK",
        "union vyom" to "BANK_UNION_BANK",
        "bank of india" to "BANK_BOI",
        "boi mobile" to "BANK_BOI",
        "bhim boi upi" to "BANK_BOI",
        "indian bank" to "BANK_INDIAN_BANK",
        "indian overseas bank" to "BANK_IOB",
        "iob mobile" to "BANK_IOB",
        "bhim iob" to "BANK_IOB",
        "central bank" to "BANK_CENTRAL_BANK",
        "central bank of india" to "BANK_CENTRAL_BANK",
        "uco bank" to "BANK_UCO",
        "uco mbanking" to "BANK_UCO",
        "bhim uco" to "BANK_UCO",
        "bank of maharashtra" to "BANK_BOM",
        "punjab & sind bank" to "BANK_PSB",
        "hdfc bank" to "BANK_HDFC",
        "hdfc smarthub" to "BANK_HDFC",
        "icici bank" to "BANK_ICICI",
        "icici imobile" to "BANK_ICICI",
        "icici pockets" to "BANK_ICICI",
        "icici eazypay" to "BANK_ICICI",
        "icici instabiz" to "BANK_ICICI",
        "axis bank" to "BANK_AXIS",
        "axis mobile" to "BANK_AXIS",
        "bhim axis pay" to "BANK_AXIS",
        "kotak bank" to "BANK_KOTAK",
        "kotak mahindra bank" to "BANK_KOTAK",
        "kotak 811" to "BANK_KOTAK",
        "kotak upi" to "BANK_KOTAK",
        "idfc first" to "BANK_IDFC_FIRST",
        "idfc first bank" to "BANK_IDFC_FIRST",
        "bhim idfc" to "BANK_IDFC_FIRST",
        "indusind indie" to "BANK_INDUSIND",
        "indusmobile" to "BANK_INDUSIND",
        "bhim induspay" to "BANK_INDUSIND",
        "yes bank" to "BANK_YES_BANK",
        "yes bank iris" to "BANK_YES_BANK",
        "yes merchant" to "BANK_YES_BANK",
        "federal bank" to "BANK_FEDERAL",
        "federal lotza" to "BANK_FEDERAL",
        "rbl bank" to "BANK_RBL",
        "idbi bank" to "BANK_IDBI",
        "bandhan bank" to "BANK_BANDHAN",
        "south indian bank" to "BANK_SOUTH_INDIAN",
        "karur vysya bank" to "BANK_KVB",
        "kvb upi" to "BANK_KVB",
        "city union bank" to "BANK_CUB",
        "karnataka bank" to "BANK_KARNATAKA",
        "dcb bank" to "BANK_DCB",
        "tmb bank" to "BANK_TMB",
        "tamilnad mercantile bank" to "BANK_TMB",
        "csb bank" to "BANK_CSB",
        "j&k bank" to "BANK_JK_BANK",
        "j&k bank upi" to "BANK_JK_BANK",
        "dhanlaxmi bank" to "BANK_DHANLAXMI",
        "nainital bank" to "BANK_NAINITAL",
        "au 0101" to "BANK_AU_SFB",
        "au small finance bank" to "BANK_AU_SFB",
        "equitas bank" to "BANK_EQUITAS_SFB",
        "ujjivan bank" to "BANK_UJJIVAN_SFB",
        "jana bank" to "BANK_JANA_SFB",
        "suryoday bank" to "BANK_SURYODAY_SFB",
        "utkarsh bank" to "BANK_UTKARSH_SFB",
        "esaf bank" to "BANK_ESAF_SFB",
        "unity bank" to "BANK_UNITY_SFB",
        "shivalik bank" to "BANK_SHIVALIK_SFB",
        "capital bank" to "BANK_CAPITAL_SFB",
        "north east small finance bank" to "BANK_NORTH_EAST_SFB",
        "ippb mobile" to "BANK_IPPB",
        "india post payments bank" to "BANK_IPPB",
        "jio payments bank" to "BANK_JIO_PB",
        "finopay" to "BANK_FINO_PB",
        "nsdl jiffy" to "BANK_NSDL_PB",
        "paytm payments bank" to "BANK_PAYTM_PB",
        "saraswat bank" to "BANK_SARASWAT",
        "cosmos bank" to "BANK_COSMOS",
        "tjsb bank" to "BANK_TJSB",
        "svc bank" to "BANK_SVC",
        "abhyudaya bank" to "BANK_ABHYUDAYA",
        "mehsana bank" to "BANK_MEHSANA",
        "nkgsb bank" to "BANK_NKGSB",
        "hsbc india" to "BANK_HSBC",
        "standard chartered" to "BANK_SCB",
        "dbs digibank" to "BANK_DBS",
        "citibank" to "BANK_CITI",
        "american express" to "BANK_AMEX",
        "american express card" to "BANK_AMEX",
        "amex" to "BANK_AMEX",
        "deutsche bank" to "BANK_DEUTSCHE",
        "sbm bank" to "BANK_SBM",
        // Previously unmapped 28 banks (all 92 banks in grammar JSONs now resolve cleanly)
        "sbi card" to "BANK_SBI_CARD",
        "sbi cards" to "BANK_SBI_CARD",
        "slice small finance bank" to "BANK_SLICE_SFB",
        "barclays" to "BANK_BARCLAYS",
        "barclays bank" to "BANK_BARCLAYS",
        "bank of america" to "BANK_BOFA",
        "bofa" to "BANK_BOFA",
        "gs mahanagar co-op bank" to "BANK_GS_MAHANAGAR",
        "gs mahanagar" to "BANK_GS_MAHANAGAR",
        "mahanagar cooperative bank" to "BANK_GS_MAHANAGAR",
        "mahanagar co-op bank" to "BANK_GS_MAHANAGAR",
        "janata sahakari bank" to "BANK_JANATA_SAHAKARI",
        "kalupur bank" to "BANK_KALUPUR",
        "kalupur commercial co-op bank" to "BANK_KALUPUR",
        "bharat cooperative bank" to "BANK_BHARAT_COOP",
        "bharat co-op bank" to "BANK_BHARAT_COOP",
        "apna sahakari bank" to "BANK_APNA_SAHAKARI",
        "apna bank" to "BANK_APNA_SAHAKARI",
        "bassein catholic bank" to "BANK_BASSEIN_CATHOLIC",
        "vasai catholic bank" to "BANK_BASSEIN_CATHOLIC",
        "mumbai district central bank" to "BANK_MDCC",
        "mdcc bank" to "BANK_MDCC",
        "pune district central bank" to "BANK_PDCC",
        "pdcc bank" to "BANK_PDCC",
        "rajkot nagarik sahakari bank" to "BANK_RAJKOT_NAGARIK",
        "zoroastrian cooperative bank" to "BANK_ZOROASTRIAN",
        "zoroastrian co-op bank" to "BANK_ZOROASTRIAN",
        "maharashtra state cooperative bank" to "BANK_MSC_BANK",
        "msc bank" to "BANK_MSC_BANK",
        "maharashtra gramin bank" to "BANK_MGB",
        "mgb" to "BANK_MGB",
        "vidharbha konkan gramin bank" to "BANK_VKGB",
        "vkgb" to "BANK_VKGB",
        "baroda gujarat gramin bank" to "BANK_BGGB",
        "gujarat gramin bank" to "BANK_BGGB",
        "bggb" to "BANK_BGGB",
        "baroda up bank" to "BANK_BUPB",
        "uttar pradesh gramin bank" to "BANK_BUPB",
        "bupb" to "BANK_BUPB",
        "prathama up gramin bank" to "BANK_PRATHAMA_UP",
        "aryavart bank" to "BANK_ARYAVART",
        "karnataka gramin bank" to "BANK_KARNATAKA_GB",
        "karnataka vikas grameena bank" to "BANK_KARNATAKA_GB",
        "kerala gramin bank" to "BANK_KERALA_GB",
        "andhra pradesh grameena vikas bank" to "BANK_APGVB",
        "andhra pradesh grameena bank" to "BANK_APGVB",
        "apgvb" to "BANK_APGVB",
        "saptagiri grameena bank" to "BANK_SAPTAGIRI_GB",
        "telangana grameena bank" to "BANK_TELANGANA_GB",
        "rajasthan marudhara gramin bank" to "BANK_RMGB",
        "rajasthan gramin bank" to "BANK_RMGB",
        "rmgb" to "BANK_RMGB",
        "punjab gramin bank" to "BANK_PUNJAB_GB"
    )

    /** Resolves an app/bank identifier (enum name or catalog display name) to a tail clip ID. */
    fun resolveTailClipId(appEnumOrLabel: String?, isDebit: Boolean): String {
        val dir = if (isDebit) "DEBIT" else "CREDIT"
        val key = appEnumOrLabel?.trim().orEmpty()
        if (key.isEmpty() || key.equals("UNKNOWN", true) || key.equals("BANK_SMS", true) || key.equals("BANK SMS", true)) {
            return if (isDebit) "SENT_AMT_DEBIT_TAIL" else "SENT_AMT_CREDIT_TAIL"
        }
        val base = APP_ENUM_TO_CLIP_BASE[key.uppercase(java.util.Locale.ROOT)]
            ?: DISPLAY_NAME_TO_CLIP_BASE[key.lowercase(java.util.Locale.ROOT)]
        return if (base != null) "${base}_$dir" else if (isDebit) "SENT_AMT_DEBIT_TAIL" else "SENT_AMT_CREDIT_TAIL"
    }

    /** Formats a decimal string (e.g. "₹1,234.50" or "12.345") strictly with BigDecimal half-up rounding. */
    fun formatDecimalString(
        rawAmount: String,
        currency: String = "INR",
        isDebit: Boolean = false,
        tailAppOrLabel: String? = null,
        availableClipIds: Set<String>? = null,
        languageCode: String = "mr"
    ): FormatResult {
        val cleaned = rawAmount
            .replace("₹", "")
            .replace(",", "")
            .replace(" ", "")
            .trim()
        if (cleaned.isEmpty() || !Regex("""^\d+(\.\d+)?$""").matches(cleaned)) {
            return FormatResult.Fallback(FallbackReason.INVALID_AMOUNT)
        }
        val bd = runCatching { BigDecimal(cleaned) }.getOrNull()
            ?: return FormatResult.Fallback(FallbackReason.INVALID_AMOUNT)
        val rounded = bd.scale() > 2
        val scaled = bd.setScale(2, RoundingMode.HALF_UP)
        val paise = runCatching { scaled.movePointRight(2).longValueExact() }.getOrNull()
            ?: return FormatResult.Fallback(FallbackReason.OUT_OF_RANGE)
        return formatAmountPaise(
            amountPaise = paise,
            currency = currency,
            isDebit = isDebit,
            tailAppOrLabel = tailAppOrLabel,
            availableClipIds = availableClipIds,
            rounded = rounded,
            languageCode = languageCode
        )
    }

    private data class ForeignCurrencyClips(
        val majorClip: String,
        val majorPluralClip: String?,
        val minorClip: String?,
        val minorPluralClip: String?
    )

    private val FOREIGN_CURRENCY_CLIPS: Map<String, ForeignCurrencyClips> = mapOf(
        "USD" to ForeignCurrencyClips("CURR_USD", "CURR_USD_PL", "CURR_CENT", "CURR_CENT_PL"),
        "EUR" to ForeignCurrencyClips("CURR_EUR", "CURR_EUR_PL", "CURR_CENT", "CURR_CENT_PL"),
        "GBP" to ForeignCurrencyClips("CURR_GBP", "CURR_GBP_PL", "CURR_PENCE", null),
        "AED" to ForeignCurrencyClips("CURR_AED", "CURR_AED_PL", "CURR_FILS", null),
        "SGD" to ForeignCurrencyClips("CURR_SGD", "CURR_SGD_PL", "CURR_CENT", "CURR_CENT_PL"),
        "AUD" to ForeignCurrencyClips("CURR_AUD", "CURR_AUD_PL", "CURR_CENT", "CURR_CENT_PL"),
        "CAD" to ForeignCurrencyClips("CURR_CAD", "CURR_CAD_PL", "CURR_CENT", "CURR_CENT_PL"),
        "JPY" to ForeignCurrencyClips("CURR_JPY", null, null, null)
    )

    private fun pickCurrencyClip(
        singular: String,
        plural: String?,
        value: Long,
        usePlurals: Boolean,
        availableClipIds: Set<String>?
    ): String {
        if (usePlurals && value != 1L && plural != null &&
            (availableClipIds == null || availableClipIds.contains(plural))
        ) {
            return plural
        }
        return singular
    }

    /** Formats an integer minor-unit value (1..999_999_999, i.e. ×100) into Single Mode amount-first clip IDs. */
    fun formatAmountPaise(
        amountPaise: Long,
        currency: String = "INR",
        isDebit: Boolean = false,
        tailAppOrLabel: String? = null,
        availableClipIds: Set<String>? = null,
        rounded: Boolean = false,
        appendClipIds: List<String> = emptyList(),
        languageCode: String = "mr"
    ): FormatResult {
        val code = currency.trim().uppercase(java.util.Locale.US).ifEmpty { "INR" }
        val isInr = code == "INR"
        val foreignSpec = if (isInr) null else FOREIGN_CURRENCY_CLIPS[code]
        if (!isInr && foreignSpec == null) {
            return FormatResult.Fallback(FallbackReason.UNSUPPORTED_CURRENCY)
        }
        if (amountPaise < 1L || amountPaise > MAX_PAISE) {
            return FormatResult.Fallback(FallbackReason.OUT_OF_RANGE)
        }
        val major = amountPaise / 100L
        val minor = (amountPaise % 100L).toInt()
        val normLang = languageCode.trim().lowercase(java.util.Locale.US)
        val useCurrencyPlurals = normLang.startsWith("en") || normLang.startsWith("te")
        val ids = ArrayList<String>(10)
        if (isInr) {
            appendNumberClips(major, minor, ids)
        } else {
            val spec = foreignSpec!!
            if (spec.minorClip == null && major < 1L) {
                return FormatResult.Fallback(FallbackReason.OUT_OF_RANGE)
            }
            if (major > 0L) {
                appendBareNumberClips(major, ids, availableClipIds)
                ids.add(pickCurrencyClip(spec.majorClip, spec.majorPluralClip, major, useCurrencyPlurals, availableClipIds))
                if (spec.minorClip != null && minor > 0) {
                    ids.add("CURR_AND")
                    appendBareNumberClips(minor.toLong(), ids, availableClipIds)
                    ids.add(pickCurrencyClip(spec.minorClip, spec.minorPluralClip, minor.toLong(), useCurrencyPlurals, availableClipIds))
                }
            } else if (spec.minorClip != null && minor > 0) {
                appendBareNumberClips(minor.toLong(), ids, availableClipIds)
                ids.add(pickCurrencyClip(spec.minorClip, spec.minorPluralClip, minor.toLong(), useCurrencyPlurals, availableClipIds))
            }
        }

        val tailId = resolveTailClipId(tailAppOrLabel, isDebit)
        ids.add(tailId)
        ids.addAll(appendClipIds)

        if (availableClipIds != null) {
            for (id in ids) {
                if (!availableClipIds.contains(id)) {
                    return FormatResult.Fallback(FallbackReason.MISSING_CLIP)
                }
            }
        }
        return FormatResult.Clips(clipIds = ids, rounded = rounded)
    }

    /** Resolves a fixed sentence clip ID (verifies existence if [availableClipIds] provided). */
    fun resolveFixedSentence(clipId: String, availableClipIds: Set<String>? = null): FormatResult {
        if (availableClipIds != null && !availableClipIds.contains(clipId)) {
            return FormatResult.Fallback(FallbackReason.MISSING_CLIP)
        }
        return FormatResult.Clips(listOf(clipId))
    }

    /**
     * Resolves a no-amount payment clip (e.g. for ₹1 Cr+ or currencies not yet in the pack)
     * so we speak "payment received / debited" in our own voice instead of falling back to System TTS.
     */
    fun formatNoAmountTail(
        tailAppOrLabel: String?,
        isDebit: Boolean,
        appendClipIds: List<String> = emptyList()
    ): List<String> = buildList {
        add(resolveTailClipId(tailAppOrLabel, isDebit))
        addAll(appendClipIds)
    }

    /**
     * Builds a daily summary clip sequence using only clips inside `voice.psvp`
     * (whole-rupee amount clips + `SENT_DAILY_SUMMARY_*`).
     */
    fun formatDailySummaryClips(
        creditPaise: Long,
        debitPaise: Long,
        debitCount: Int
    ): List<String>? {
        val creditRupees = (creditPaise / 100L).coerceAtLeast(0L)
        val debitRupees = (debitPaise / 100L).coerceAtLeast(0L)
        val out = ArrayList<String>(12)
        out.add("SENT_DAILY_SUMMARY_PREFIX")
        if (creditRupees in 1L..MAX_RUPEES) {
            appendNumberClips(creditRupees, 0, out)
            out.add("SENT_DAILY_SUMMARY_CREDIT_END")
        } else {
            return null
        }
        if (debitCount > 0 && debitRupees in 1L..MAX_RUPEES) {
            out.add("SENT_DAILY_SUMMARY_DEBIT_JOINER")
            appendNumberClips(debitRupees, 0, out)
            out.add("SENT_DAILY_SUMMARY_DEBIT_END")
        }
        return out
    }

    /** Clean complete expiring-soon prompt (avoids missing bare hour/minute number clips). */
    fun formatExpiringSoonClips(): List<String> = listOf("SENT_GREETING_EXPIRING_SUFFIX")

    /**
     * Pure-JVM natural inter-clip silence pause (ms) for tightly trimmed Sarvam clips (~18 ms pad).
     * Separates intra-amount groups (`55 ms`) from clause boundaries (`110 ms`) so speech never
     * sounds rushed at default `1.0x` without distorting pitch/formants through time-stretching.
     */
    fun pauseAfterClipMs(prevClipId: String, nextClipId: String): Int {
        fun isClauseTail(id: String): Boolean =
            id.startsWith("APP_") ||
                id.startsWith("BANK_") ||
                id.startsWith("SENT_AMT_") ||
                id.startsWith("SENT_GRACE_") ||
                id.startsWith("SHOP_") ||
                id.startsWith("SENT_SHOP_") ||
                id == "SENT_DAILY_SUMMARY_CREDIT_END" ||
                id == "SENT_DAILY_SUMMARY_DEBIT_END"

        fun isClauseLead(id: String): Boolean =
            id == "SENT_DAILY_SUMMARY_PREFIX" ||
                id == "SENT_DAILY_SUMMARY_DEBIT_JOINER"

        return when {
            isClauseLead(prevClipId) || isClauseTail(nextClipId) || nextClipId == "SENT_DAILY_SUMMARY_DEBIT_JOINER" -> 110
            isClauseTail(prevClipId) -> 110
            else -> 55
        }
    }

    private fun appendNumberClips(rupees: Long, paise: Int, out: MutableList<String>) {
        if (rupees == 0L) {
            if (paise > 0) out.add("PO$paise")
            return
        }
        val lakhs = ((rupees / 100_000L) % 100L).toInt()
        val thousands = ((rupees / 1_000L) % 100L).toInt()
        val finalGroup = (rupees % 1_000L).toInt()

        if (lakhs > 0) {
            if (thousands == 0 && finalGroup == 0) {
                out.add("L${lakhs}p")
            } else {
                out.add("L${lakhs}c")
            }
        }
        if (thousands > 0) {
            if (finalGroup == 0) {
                out.add("T${thousands}p")
            } else {
                out.add("T${thousands}c")
            }
        }
        if (finalGroup > 0) {
            out.add("F${finalGroup}c")
        }
        if (paise > 0) {
            out.add("PA$paise")
        }
    }

    /** Appends unitless continuing clips for 1..9,999,999 using existing `L*c`/`L1e`/`T*c` plus `H1..H9`/`N1..N100`. */
    private fun appendBareNumberClips(
        value: Long,
        out: MutableList<String>,
        availableClipIds: Set<String>? = null
    ) {
        val lakhs = ((value / 100_000L) % 100L).toInt()
        val thousands = ((value / 1_000L) % 100L).toInt()
        val rem = (value % 1_000L).toInt()
        if (lakhs > 0) {
            if (lakhs == 1 && thousands == 0 && rem == 0 && availableClipIds?.contains("L1e") == true) {
                out.add("L1e")
            } else {
                out.add("L${lakhs}c")
            }
        }
        if (thousands > 0) out.add("T${thousands}c")
        when {
            rem in 1..100 -> out.add("N$rem")
            rem > 100 -> {
                out.add("H${rem / 100}")
                val tail = rem % 100
                if (tail > 0) out.add("N$tail")
            }
        }
    }
}
