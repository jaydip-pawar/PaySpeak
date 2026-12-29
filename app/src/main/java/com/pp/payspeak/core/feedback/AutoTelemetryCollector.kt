package com.pp.payspeak.core.feedback

import android.content.Context
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.PendingFeedbackReport
import com.pp.payspeak.services.FeedbackUploadWorker
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val TAG = "AutoTelemetryCollector"
private const val TELEMETRY_PREFS = "com.pp.payspeak.auto_telemetry"
private const val KEY_HASH_CACHE = "seen_hashes_json"
private const val KEY_APP_VERSION = "cache_app_version"
private const val KEY_DAILY_DATE = "daily_date_utc"
private const val KEY_DAILY_COUNT = "daily_count"

private const val MAX_SEEN_HASHES = 200
private const val HASH_TTL_MS = 30L * 24L * 60L * 60L * 1000L
private const val MAX_DAILY_AUTO_REPORTS = 5
private const val MAX_PENDING_QUEUE_SIZE = 15

/**
 * Privacy-safe, consent-gated background collector for three narrow ML retraining gaps:
 *   1. `AUTO_AMOUNT_NOT_FOUND:<reason>` — payment-looking Bank SMS or UPI app notification where
 *      extraction failed / amount could not be parsed (never WhatsApp chats, OTPs, promos, or vetoes).
 *   2. `AUTO_MISSING_BANK_APP` — detected payment where no app or recognized bank name could be
 *      resolved (e.g., new TPAP or unseen regional/co-op bank template).
 *   3. `AUTO_LOW_CONFIDENCE_ONNX:<kind>` — active-learning trigger for borderline model decisions:
 *      ONNX uncertain/low-confidence disagreed and rescued by fallback rules, borderline ONNX
 *      acceptance (0.78–0.86), or borderline ONNX rejection (0.55–0.88) on a payment-looking
 *      known bank SMS / catalogued UPI app alert (never WhatsApp, OTPs, or arbitrary unknown apps).
 *
 * All messages pass through [PrivacyScrubber.scrubForAutoTelemetry] BEFORE touching SQLite or
 * network (stripping names, exact amounts, balances, phones, accounts, OTPs, UTRs, dates, times,
 * and URL paths), deduplicated locally for 30 days, capped at 5/day, and uploaded lazily on
 * battery-not-low network via [FeedbackUploadWorker.enqueueDeferred].
 */
class AutoTelemetryCollector(private val appContext: Context) {

    private val prefs = PreferenceManager(appContext.applicationContext)
    private val telemetryPrefs = appContext.applicationContext.getSharedPreferences(TELEMETRY_PREFS, Context.MODE_PRIVATE)
    private val db = PaySpeakDatabase.getInstance(appContext.applicationContext)

    suspend fun maybeCollectFailedExtraction(
        rawText: String,
        source: PaymentSource,
        sourceIdentifier: String,
        appHint: PaymentApp,
        reason: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (!com.pp.payspeak.core.ota.RemoteConfigManager.current().autoTelemetryEnabled) return@withContext false
        if (!prefs.isImproveDetectionEnabled()) return@withContext false
        if (!shouldAutoCollectFailure(rawText, source, appHint, reason)) return@withContext false

        val subReason = "AUTO_AMOUNT_NOT_FOUND:${reason.take(40)}"
        enqueueAutoReport(
            rawText = rawText,
            subReason = subReason,
            source = source.name,
            sourceIdentifier = sourceIdentifier,
            appName = appHint.name
        )
    }

    suspend fun maybeCollectUnrecognizedBankOrApp(event: PaymentEvent): Boolean = withContext(Dispatchers.IO) {
        if (!com.pp.payspeak.core.ota.RemoteConfigManager.current().autoTelemetryEnabled) return@withContext false
        if (!prefs.isImproveDetectionEnabled()) return@withContext false
        if (!shouldAutoCollectMissingBankOrApp(event)) return@withContext false

        enqueueAutoReport(
            rawText = event.rawText,
            subReason = "AUTO_MISSING_BANK_APP",
            source = event.source.name,
            sourceIdentifier = event.sourceIdentifier,
            appName = event.appName.name
        )
    }

    suspend fun maybeCollectLowConfidenceOnnx(
        rawText: String,
        source: PaymentSource,
        sourceIdentifier: String,
        appHint: PaymentApp,
        outcome: PaymentExtractionEngine.ExtractionOutcome
    ): Boolean = withContext(Dispatchers.IO) {
        if (!com.pp.payspeak.core.ota.RemoteConfigManager.current().autoTelemetryEnabled) return@withContext false
        if (!prefs.isImproveDetectionEnabled()) return@withContext false
        val decision = evaluateLowConfidenceOnnx(
            rawText = rawText,
            source = source,
            sourceIdentifier = sourceIdentifier,
            appHint = appHint,
            outcome = outcome
        )
        if (!decision.shouldCollect) return@withContext false

        enqueueAutoReport(
            rawText = rawText,
            reportType = decision.reportType,
            subReason = decision.subReason,
            source = source.name,
            sourceIdentifier = sourceIdentifier,
            appName = appHint.name
        )
    }

    private suspend fun enqueueAutoReport(
        rawText: String,
        subReason: String,
        source: String,
        sourceIdentifier: String,
        appName: String,
        reportType: String = "FALSE_NEGATIVE"
    ): Boolean {
        return runCatching {
            val scrubbed = PrivacyScrubber.scrubForAutoTelemetry(rawText)
            if (scrubbed.length < 6) return false
            val scrubbedSrcId = PrivacyScrubber.scrubSourceIdentifier(sourceIdentifier)
            val hash = PrivacyScrubber.structuralHash(subReason, source, scrubbedSrcId, scrubbed)

            val dao = db.pendingFeedbackDao()
            if (dao.getPendingCount() >= MAX_PENDING_QUEUE_SIZE) return false

            synchronized(LOCK) {
                val now = System.currentTimeMillis()
                if (!reserveQuotaAndDedup(hash, now)) return false
            }

            val modelVer = runCatching {
                OnnxPaymentNerEngine.getInstance(appContext).installedModelVersion()
            }.getOrDefault("unknown")

            dao.insert(
                PendingFeedbackReport(
                    reportType = reportType,
                    subReason = subReason,
                    source = source,
                    sourceIdentifier = scrubbedSrcId,
                    appName = appName,
                    scrubbedText = scrubbed,
                    detectedAmountPaise = 0L,
                    expectedAmountPaise = 0L,
                    expectedSender = "",
                    modelVersion = modelVer
                )
            )
            FeedbackUploadWorker.enqueueDeferred(appContext)
            true
        }.onFailure {
            DebugLogger.logError(TAG, "Auto-telemetry enqueue skipped", it)
        }.getOrDefault(false)
    }

    private fun reserveQuotaAndDedup(hash: String, nowMs: Long): Boolean {
        val currentVersion = BuildConfig.VERSION_CODE
        val cachedVersion = telemetryPrefs.getInt(KEY_APP_VERSION, -1)
        val map = LinkedHashMap<String, Long>()
        if (cachedVersion == currentVersion) {
            val rawJson = telemetryPrefs.getString(KEY_HASH_CACHE, null)
            if (!rawJson.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(rawJson)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val ts = obj.optLong(k, 0L)
                        if (nowMs - ts < HASH_TTL_MS) {
                            map[k] = ts
                        }
                    }
                }
            }
        }
        if (map.containsKey(hash)) return false

        val todayUtc = utcDayStamp(nowMs)
        val lastDay = telemetryPrefs.getString(KEY_DAILY_DATE, "")
        val todayCount = if (lastDay == todayUtc) telemetryPrefs.getInt(KEY_DAILY_COUNT, 0) else 0
        if (todayCount >= MAX_DAILY_AUTO_REPORTS) return false

        map[hash] = nowMs
        while (map.size > MAX_SEEN_HASHES) {
            val eldest = map.entries.firstOrNull()?.key ?: break
            map.remove(eldest)
        }
        val outObj = JSONObject()
        for ((k, v) in map) {
            outObj.put(k, v)
        }
        telemetryPrefs.edit()
            .putInt(KEY_APP_VERSION, currentVersion)
            .putString(KEY_HASH_CACHE, outObj.toString())
            .putString(KEY_DAILY_DATE, todayUtc)
            .putInt(KEY_DAILY_COUNT, todayCount + 1)
            .apply()
        return true
    }

    companion object {
        private val LOCK = Any()

        private val EXCLUDED_REASONS = setOf(
            "onnx_ner_rejected_otp_or_info",
            "onnx_ner_rejected_spam_or_promo",
            "onnx_ner_rejected_collect_request",
            "sms_cat_informational",
            "sms_cat_spam_promotional",
            "sms_cat_phishing_lookalike",
            "sms_cat_bill_statement",
            "notif_non_transaction_veto",
            "notif_promo_or_summary_veto",
            "untrusted_sms_sender",
            "skip_whatsapp_filter"
        )

        internal data class LowConfidenceAutoDecision(
            val shouldCollect: Boolean,
            val reportType: String = "FALSE_NEGATIVE",
            val subReason: String = ""
        )

        private const val BORDERLINE_ACCEPT_MIN_CONF = 0.78f
        private const val BORDERLINE_ACCEPT_MAX_CONF = 0.86f
        private const val BORDERLINE_REJECT_MIN_CONF = 0.55f
        private const val BORDERLINE_REJECT_MAX_CONF = 0.88f

        private val OTP_HARD_SKIP_RE = Regex(
            """(?i)\b(?:otp|one[- ]time\s+password|verification\s+code|login\s+code|mpin|cvv|passcode)\b"""
        )

        private val HARD_SKIP_TEXT_RE = Regex(
            """(?i)\b(?:otp|one[- ]time\s+password|verification\s+code|login\s+code|mpin|cvv|rummy|dream11|winzo|jackpot|scratch\s+card|loan\s+approved|affordable\s+loans?|pre-?approved|pay\s+any\s+account\s+by\s+credit\s+card|(?:1st|first)\s+transaction\s+free|limited\s+time(?:\s+offer|\s+only|!)|end\s+of\s+season\s+sale|eoss|tonight'?s\s+deals?|flash\s+sale|lowest\s+prices?|collect\s+request|statement\s+generated|bill\s+generated|bill\s+reminder|due\s+on|due\s+in|min(?:imum)?\s+(?:amt|amount)\s+due|please\s+pay\s+[^\n]{0,30}\s+using\s+(?:secure\s+)?link|complete\s+your\s+payment\s+[^\n]{0,30}\s+using\s+(?:secure\s+)?link|failed|declined|unsuccessful|pending|expired|cancelled|canceled|mandate|autopay|standing\s+instruction|complete\s+kyc|update\s+kyc|kyc|cashback|reward|voucher|refer\s+a\s+friend|referral|will\s+be\s+(?:debited|credited|deducted)|scheduled\s+(?:on|to\s+be)|daily\s+summary|weekly\s+summary|settlement)\b"""
        )

        private val PAYMENT_INTENT_SIGNAL_RE = Regex(
            """(?i)\b(?:credited|debited|received|deposited|transferred|withdrawn|deducted|paid|payment|upi|neft|imps|rtgs|nach|aeps|bbps|bharatqr|cr\.?|dr\.?|a/c|acct|account)\b|प्राप्त|जमा|डेबिट|मिळाले|રૂપિયા|મળ્યા|টাকা|ರೂಪಾಯಿ|రూపాయలు"""
        )

        private val AMOUNT_OR_CURRENCY_SIGNAL_RE = Regex(
            """(?i)(?:₹|\brs\.?|\binr\b|\brupees?\b|\bamt\b|\bamount\b|\d+(?:,\d+)*(?:\.\d{1,2})?)"""
        )

        private val KNOWN_BANK_SENDER_RE = Regex(
            """(?i)(?:sbi|hdfc|icici|axis|kotak|pnb|bob|baroda|canara|union|ubi|uboi|boi|indbnk|iob|uco|cbi|centbk|mahabk|mahb|psbank|psbbnk|idbi|idfc|indus|yesb|yesbnk|fedbnk|fdrl|rbl|bndnbk|bdnsms|aubank|aubl|equitas|equtas|ujjivn|ssfbnk|esaf|janabk|utkbnk|utksfb|utkrsh|csfbnk|shvsfb|shivbk|unityb|usfbin|nesfbl|ippb|airbnk|jiopay|jiobnk|jiopb|fino|nsdl|paytm|pytm|phonepe|gpay|bharatpe|bhim|karbnk|kblbnk|krnbnk|kvb|cub|sib|csb|dcb|tmb|dhanbk|dlxbnk|jkb|jkbank|ntlbnk|srcbkl|cosmos|csmbnk|svcbnk|tjsb|acblbk|gsmcbl|mahanagar|hsbc|citi|scbank|dbs|deutbk|amex|sbmbnk|rzrpay|cshfre|payuin|ccaven|bldesk|instmj|easebz|gramin|grameen|gramen)"""
        )

        private val KNOWN_BANK_BODY_RE = Regex(
            """(?i)\b(?:sbi|state\s+bank|hdfc|icici|axis|kotak|pnb|punjab\s+national|bob|bank\s+of\s+baroda|baroda|canara|union\s+bank|boi|bank\s+of\s+india|indian\s+bank|iob|indian\s+overseas|uco\s+bank|central\s+bank|mahabank|bank\s+of\s+maharashtra|punjab\s+and\s+sind|psb\s+bank|idbi|idfc|indusind|yes\s*bank|federal\s+bank|rbl\s+bank|bandhan\s+bank|equitas|au\s*(?:small\s+finance\s+)?bank|ujjivan|suryoday|esaf|jana\s+(?:small\s+finance\s+)?bank|utkarsh|capital\s+sfb|capital\s+small\s+finance|shivalik|unity\s+(?:small\s+finance\s+)?bank|slice\s+(?:small\s+finance\s+)?bank|ippb|india\s+post\s+payments|airtel\s+payments|jio\s+payments|fino\s+payments|nsdl\s+payments|paytm|phonepe|gpay|google\s+pay|bharatpe|bhim|amazon\s+pay|cred\s+(?:app|upi|pay)|navi\s+(?:upi|pay)|jupiter|mobikwik|freecharge|karnataka\s+bank|karur\s+vysya|kvb|city\s+union\s+bank|south\s+indian\s+bank|csb\s+bank|dcb\s+bank|tamilnad\s+mercantile|tmb|dhanlaxmi|j&k\s+bank|jammu\s+(?:and|&)\s+kashmir\s+bank|nainital\s+bank|saraswat|cosmos\s+(?:co-?operative\s+)?bank|svc\s+(?:co-?operative\s+)?bank|tjsb|abhyudaya|gs\s+mahanagar|mahanagar\s+bank|hsbc|citibank|standard\s+chartered|dbs\s+bank|deutsche\s+bank|amex|american\s+express|sbm\s+bank|razorpay|cashfree|payu(?:money)?|ccavenue|billdesk|instamojo|easebuzz|gramin\s+bank|grameen\s+bank|grameena\s+bank|grama\s+bank|rural\s+bank)\b"""
        )

        internal fun shouldAutoCollectFailure(
            rawText: String,
            source: PaymentSource,
            appHint: PaymentApp,
            reason: String
        ): Boolean {
            if (rawText.isBlank()) return false
            // Strictly NEVER auto-collect WhatsApp chats
            if (appHint == PaymentApp.WHATSAPP) return false
            if (reason in EXCLUDED_REASONS) return false
            if (HARD_SKIP_TEXT_RE.containsMatchIn(rawText)) return false
            return PAYMENT_INTENT_SIGNAL_RE.containsMatchIn(rawText) &&
                AMOUNT_OR_CURRENCY_SIGNAL_RE.containsMatchIn(rawText)
        }

        internal fun shouldAutoCollectMissingBankOrApp(event: PaymentEvent): Boolean {
            if (event.rawText.isBlank()) return false
            if (event.appName == PaymentApp.WHATSAPP) return false
            return when (event.source) {
                // Notification detected from an uncatalogued TPAP or bank app whose brand/name is unknown
                PaymentSource.NOTIFICATION ->
                    (event.appName == PaymentApp.BANK_SMS || event.appName == PaymentApp.UNKNOWN) &&
                        com.pp.payspeak.core.parser.AppCatalogRegistry.findPackageEntry(event.sourcePackage) == null
                // Bank SMS parsed cleanly, but neither DLT sender ID nor body matches our known bank roster
                PaymentSource.SMS ->
                    !isRecognizedBankSms(event.sourceIdentifier, event.rawText)
                PaymentSource.UNKNOWN -> false
            }
        }

        internal fun evaluateLowConfidenceOnnx(
            rawText: String,
            source: PaymentSource,
            sourceIdentifier: String,
            appHint: PaymentApp,
            outcome: PaymentExtractionEngine.ExtractionOutcome,
            isCataloguedNotificationPackage: Boolean =
                source == PaymentSource.NOTIFICATION &&
                    AppCatalogRegistry.findPackageEntry(sourceIdentifier) != null
        ): LowConfidenceAutoDecision {
            if (rawText.isBlank()) return LowConfidenceAutoDecision(false)
            // Strictly NEVER collect WhatsApp chats or OTP/security codes
            if (appHint == PaymentApp.WHATSAPP) return LowConfidenceAutoDecision(false)
            if (OTP_HARD_SKIP_RE.containsMatchIn(rawText)) return LowConfidenceAutoDecision(false)

            when (source) {
                PaymentSource.NOTIFICATION -> {
                    // Only known UPI/banking apps (never arbitrary unknown/personal chat apps)
                    if (appHint == PaymentApp.UNKNOWN) return LowConfidenceAutoDecision(false)
                    if (appHint == PaymentApp.BANK_SMS && !isCataloguedNotificationPackage) {
                        return LowConfidenceAutoDecision(false)
                    }
                }
                PaymentSource.SMS -> Unit
                PaymentSource.UNKNOWN -> return LowConfidenceAutoDecision(false)
            }

            // ONNX must have actively evaluated the message (skip disabled/unavailable or deterministic 1.0 vetoes)
            if (outcome.onnxState == "DISABLED" || outcome.onnxState == "UNAVAILABLE") {
                return LowConfidenceAutoDecision(false)
            }
            if (outcome.onnxConfidence >= 0.999f) {
                return LowConfidenceAutoDecision(false)
            }

            // Trigger A: ONNX was uncertain or low-conf rejected, yet hardened fallback rules rescued a payment
            if (outcome.event != null && outcome.reason.startsWith("rules_fallback_")) {
                val tag = outcome.onnxState.lowercase(Locale.US).replace(Regex("[^a-z0-9_]"), "").take(24)
                return LowConfidenceAutoDecision(
                    shouldCollect = true,
                    reportType = "FALSE_NEGATIVE",
                    subReason = "AUTO_LOW_CONFIDENCE_ONNX:fallback_${tag.ifBlank { "uncertain" }}"
                )
            }

            // Trigger B: ONNX accepted the alert right near the 0.78 decision boundary (0.78..0.86)
            if (outcome.event != null &&
                (outcome.reason == "onnx_ner_credit" || outcome.reason == "onnx_ner_debit") &&
                outcome.onnxConfidence in BORDERLINE_ACCEPT_MIN_CONF..BORDERLINE_ACCEPT_MAX_CONF
            ) {
                return LowConfidenceAutoDecision(
                    shouldCollect = true,
                    reportType = "FALSE_POSITIVE",
                    subReason = "AUTO_LOW_CONFIDENCE_ONNX:borderline_accept"
                )
            }

            // Trigger C: ONNX rejected with borderline confidence (0.55..0.88) on a payment-looking bank/UPI alert
            if (outcome.event == null &&
                outcome.onnxState.startsWith("REJECTED_") &&
                outcome.onnxConfidence in BORDERLINE_REJECT_MIN_CONF..BORDERLINE_REJECT_MAX_CONF &&
                !HARD_SKIP_TEXT_RE.containsMatchIn(rawText) &&
                PAYMENT_INTENT_SIGNAL_RE.containsMatchIn(rawText) &&
                AMOUNT_OR_CURRENCY_SIGNAL_RE.containsMatchIn(rawText)
            ) {
                return LowConfidenceAutoDecision(
                    shouldCollect = true,
                    reportType = "FALSE_NEGATIVE",
                    subReason = "AUTO_LOW_CONFIDENCE_ONNX:borderline_reject"
                )
            }

            return LowConfidenceAutoDecision(false)
        }

        internal fun isRecognizedBankSms(sender: String, body: String): Boolean =
            KNOWN_BANK_SENDER_RE.containsMatchIn(sender) || KNOWN_BANK_BODY_RE.containsMatchIn(body)

        private fun utcDayStamp(nowMs: Long): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return fmt.format(Date(nowMs))
        }
    }
}
