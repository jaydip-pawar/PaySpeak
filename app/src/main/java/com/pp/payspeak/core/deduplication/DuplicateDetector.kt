package com.pp.payspeak.core.deduplication

import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

enum class ChannelSlot {
    UPI_APP,
    BANK_APP,
    BANK_SMS
}

data class ExtractedRefs(
    val npciUtrs: Set<String>,
    val pspRefs: Set<String>
) {
    val allRefs: Set<String> get() = npciUtrs + pspRefs
}

data class DeduplicationDecision(
    val event: PaymentEvent?,
    val shouldSpeak: Boolean,
    val upgradedExistingSms: Boolean = false,
    val dedupRecordId: Long = 0L,
    val reason: String = "accepted",
    val clusterId: Long = 0L,
    val slot: ChannelSlot = ChannelSlot.UPI_APP
)

private data class RecentEvent(
    val id: Long,
    val clusterId: Long,
    val amount: Long,
    val senderRaw: String,
    val senderNorm: String,
    val senderVpaHandle: String,
    val senderHasVpa: Boolean,
    val senderIsHighConfidenceHuman: Boolean,
    val app: PaymentApp,
    val source: PaymentSource,
    val slot: ChannelSlot,
    val occupiedSlots: MutableSet<ChannelSlot>,
    val transactionType: TransactionType,
    val rawHash: String,
    val normalizedBodyHash: String,
    val notificationKey: String,
    val notificationWhen: Long,
    val npciUtrs: MutableSet<String>,
    val pspRefs: MutableSet<String>,
    val timestamp: Long,
    val currency: String = "INR",
    var isPendingSmsGrace: Boolean = false,
    var supersededByNotification: Boolean = false
)

private data class SuppressedSmsShadow(
    val amount: Long,
    val transactionType: TransactionType,
    val rawHash: String,
    val normalizedBodyHash: String,
    val npciUtrs: Set<String>,
    val pspRefs: Set<String>,
    val timestamp: Long,
    val currency: String = "INR"
)

class PaymentEventManager(
    private val database: PaySpeakDatabase? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val notifRepostWindowMs = 20_000L           // legacy/keyless notification duplicate guard
    private val notifKeyBurstWindowMs = 3_000L          // rapid duplicate burst across distinct keys
    private val sameSbnKeyUpdateWindowMs = 10 * 60_000L // same Android sbn.key in-place update guard (e.g. cashback text edit)
    private val carrierSmsDupWindowMs = 5 * 60_000L     // telecom carrier SMS retry suppression (5 min)
    private val utrDupWindowMs = 15 * 60_000L           // exact 12-digit NPCI UTR deduplication across ANY source (15 min)
    private val notifFirstSmsWindowMs = 180_000L        // UPI/Bank Notif first -> delayed Bank SMS 1-to-1 window (3 min)
    private val smsFirstNotifWindowMs = 180_000L        // Bank SMS first -> delayed Notification 1-to-1 window (3 min)
    private val dualNotifClusterWindowMs = 45_000L      // UPI_APP notif <-> BANK_APP notif cross-app burst window (45s)

    companion object {
        const val SMS_GRACE_WINDOW_MS = 900L

        private val idGenerator = AtomicLong(1L)
        private val clusterIdGenerator = AtomicLong(1L)
        private val recent = ArrayDeque<RecentEvent>()
        private val suppressedSmsShadows = ArrayDeque<SuppressedSmsShadow>()
        private val lock = Any()
        private val hydratedFromDb = AtomicBoolean(false)

        // Process-wide single-threaded DB write dispatcher: decouples Room disk writes from the
        // speech critical path (0ms wait) while guaranteeing strict FIFO ordering between SMS INSERT
        // and subsequent Notification UPDATE/upgrade (zero thread leak across SMSBroadcastReceiver!).
        private val dbWriteDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "PaySpeak-DedupDbWriter").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        private val dbWriteScope = CoroutineScope(SupervisorJob() + dbWriteDispatcher)

        // Strip helpline / fraud-block / URL clauses BEFORE scanning for UTRs so bank contact numbers
        // NEVER get extracted as fake UTRs and collide across two genuine payments from the same bank!
        private val URL_STRIP_RE = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
        private val HELPLINE_CLAUSE_RE = Regex(
            """\b(?:call|dial|helpline|customer\s*care|toll\s*free|contact|report\s+(?:fraud|unauthorized)|sms\s+block\w*|fwd(?:\s+this\s+sms)?|forward(?:\s+this\s+sms)?|not\s+you\??|if\s+not\s+(?:u|you|done))\b[^.\n]{0,75}""",
            RegexOption.IGNORE_CASE
        )

        // Contextual UTR / Ref extractors:
        // - Axis / BOB / HDFC / SBI: `UPI/P2P/634712345678/NAME`, `UPI/CR/634712345678/NAME`, `UPI/435123456789/rahul@okaxis`
        // - Standard: `Ref 634712345678`, `Refno 634712345678`, `UPI Ref No 634712345678`, `UTR`, `RRN`, `Txn ID`
        private val CONTEXTUAL_UPI_SLASH_UTR_REGEX = Regex(
            """\bUPI/(?:(?:P2P|P2M|P2A|CR|DR)/)?([A-Z0-9]{8,22})\b(?!@)""",
            RegexOption.IGNORE_CASE
        )
        private val CONTEXTUAL_UTR_REGEX = Regex(
            """\b(?:utr|rrn|ref(?:\s*no\.?|\s*id)?|upi\s*(?:ref(?:\s*no\.?)?|txn(?:\s*id)?|transaction\s+(?:id|ref(?:erence)?(?:\s*(?:no\.?|number))?(?:\s+is)?))|txn\s*(?:id|ref|no\.?)|transaction\s*(?:id|ref(?:erence)?\s*(?:no\.?|number)?))\s*(?:is\s*)?[:#/\-]?\s*([A-Z0-9]{8,22})\b(?!@)""",
            RegexOption.IGNORE_CASE
        )
        // Generic unlabelled fallback token (10..22 chars with >= 6 digits; never match VPA user@handle prefix)
        private val UTR_REGEX = Regex("""\b(?=[A-Z0-9]*\d)[A-Z0-9]{10,22}\b(?!@)""", RegexOption.IGNORE_CASE)
        // Strict NPCI 12-digit numeric RRN/UTR (standard across all Indian UPI & IMPS rails)
        private val NPCI_12_DIGIT_UTR_REGEX = Regex("""^\d{12}$""")

        // Exclude masked bank account/card tokens (e.g. XXXXXX1234, XX4331, SBIXX12345, 1234XXXX5678)
        private val MASKED_ACCOUNT_REGEX = Regex("""^(?:[A-Z]{0,4}[X*]{2,}\d{2,6}|\d{2,6}[X*]{2,}\d{2,6})$""", RegexOption.IGNORE_CASE)
        // Exclude Indian 10-digit mobile numbers & 0-/91-prefixed mobile numbers (ONLY applied to unlabelled fallback!)
        private val INDIAN_MOBILE_REGEX = Regex("""^(?:0|91)?[6-9]\d{9}$""")
        // Exclude Indian STD landline helplines (ONLY applied to unlabelled fallback!)
        private val INDIAN_LANDLINE_REGEX = Regex("""^0\d{9,11}$""")
        // Exclude Indian bank toll-free / helpline numbers (1800..., 1860...)
        private val TOLL_FREE_HELPLINE_REGEX = Regex("""^(?:1800|1860)\d{5,9}$""")
        // Exclude 11-char Indian IFSC codes (e.g. UTIB0000802, SBIN0001234)
        private val IFSC_CODE_REGEX = Regex("""^[A-Z]{4}0[A-Z0-9]{6}$""")
        private val BODY_NORM_STRIP_RE = Regex("""[\s\u00A0\u200B-\u200F\uFEFF]+""")
        private val VPA_HANDLE_RE = Regex("""\b([a-z0-9._-]{2,32})@[a-z0-9.-]{2,20}\b""", RegexOption.IGNORE_CASE)
        private val NON_ALPHA_SPACE_RE = Regex("""[^a-z\s]""")

        private val EXPLICIT_BANK_APPS = setOf(
            PaymentApp.SBI_PAY,
            PaymentApp.HDFC_BANK,
            PaymentApp.ICICI_IMOBILE,
            PaymentApp.AXIS_PAY,
            PaymentApp.KOTAK_BANK
        )
        private val BANK_PACKAGE_HINT_RE = Regex(
            """(?:\b|_|\.)(?:bank|hdfc|icici|imobile|sbi|lotusintouch|yono|axis|kotak|kbank|pnb|bob|baroda|canara|unionbank|uboi|boi|indusind|idfc|idbi|federal|fedmobile|rbl|bandhan|equitas|ujjivan|ippb|saraswat|aubank|yesbank|irisbyyes|centralbank|mahamobile|uco|iob|indoasis|csb|karnataka|southindian|tmb|kvb|dcb|cityunion)(?:\b|_|\.)""",
            RegexOption.IGNORE_CASE
        )
        private val NOISE_SENDER_TOKENS = setOf(
            "upi", "imps", "neft", "rtgs", "vpa", "p2p", "p2m", "p2a", "bank", "payment",
            "payments", "pay", "transfer", "credited", "debited", "received", "from", "to",
            "via", "info", "ref", "utr", "txn", "merchant", "customer", "unknown", "self",
            "hdfc", "icici", "sbi", "axis", "kotak", "pnb", "bob", "canara", "yes", "idfc",
            "phonepe", "gpay", "google", "paytm", "supermoney", "super", "bhim", "amazon",
            "whatsapp", "bharatpe", "cred", "navi", "mobikwik", "freecharge", "airtel", "jio",
            "mr", "mrs", "ms", "shri", "smt", "dr", "ltd", "pvt", "private", "limited"
        )

        fun clearInMemoryState() {
            synchronized(lock) {
                recent.clear()
                suppressedSmsShadows.clear()
                hydratedFromDb.set(false)
            }
        }

        fun markSmsSpeechStarted(dedupRecordId: Long) {
            if (dedupRecordId <= 0L) return
            synchronized(lock) {
                recent.firstOrNull { it.id == dedupRecordId }?.let {
                    it.isPendingSmsGrace = false
                }
            }
        }

        fun wasSmsSupersededByNotification(dedupRecordId: Long): Boolean {
            if (dedupRecordId <= 0L) return false
            synchronized(lock) {
                return recent.firstOrNull { it.id == dedupRecordId }?.supersededByNotification == true
            }
        }

        /**
         * Removes a recent NOTIFICATION dedup record when notification speech synthesis failed,
         * allowing a trailing Bank SMS for the same payment to rescue the announcement cleanly.
         */
        fun forgetNotificationForSmsRescue(
            amount: Long,
            transactionType: TransactionType,
            utrs: Set<String>
        ) {
            val npciSet = utrs.filter { NPCI_12_DIGIT_UTR_REGEX.matches(it) }.toSet()
            synchronized(lock) {
                val it = recent.iterator()
                while (it.hasNext()) {
                    val item = it.next()
                    if (item.source == PaymentSource.NOTIFICATION &&
                        item.amount == amount &&
                        item.transactionType == transactionType
                    ) {
                        val disjointNpci = npciSet.isNotEmpty() && item.npciUtrs.isNotEmpty() &&
                            item.npciUtrs.intersect(npciSet).isEmpty()
                        if (!disjointNpci) {
                            it.remove()
                        }
                    }
                }
            }
        }

        private fun isInvalidUtrToken(tok: String, isContextualLabelled: Boolean): Boolean {
            if (tok.length !in 8..22 || tok.count(Char::isDigit) < 6) return true
            if (MASKED_ACCOUNT_REGEX.matches(tok) ||
                TOLL_FREE_HELPLINE_REGEX.matches(tok) ||
                IFSC_CODE_REGEX.matches(tok) ||
                tok.count { it == 'X' } >= 4
            ) {
                return true
            }
            // Only exempt mobile/landline patterns for explicit contextual 12-digit NPCI UTRs
            // (e.g. `UPI/919876543210/...` or `Ref 012345678901`). 10-digit Indian mobile numbers
            // are NEVER valid UTRs/PSP refs even when adjacent to a label.
            val isContextualNpci12 = isContextualLabelled && NPCI_12_DIGIT_UTR_REGEX.matches(tok)
            if (!isContextualNpci12 && (INDIAN_MOBILE_REGEX.matches(tok) || INDIAN_LANDLINE_REGEX.matches(tok))) {
                return true
            }
            return false
        }

        /**
         * Partitions extracted transaction references into:
         * - `npciUtrs`: strict 12-digit numeric NPCI RRN/UTR shared identically across UPI apps & Bank SMS
         * - `pspRefs`: app-specific alphanumeric order/txn IDs (`SM...`, `T2612...`, `CIC...`)
         *
         * Following `AkashPriyadarshii/kharcha-core`, ONLY disjoint `npciUtrs` prove two distinct
         * payments — a `PSP_REF` from SuperMoney/PhonePe NEVER vetoes pairing with a Bank SMS `NPCI_UTR`!
         */
        fun extractRefsStatic(text: String): ExtractedRefs {
            if (text.isBlank()) return ExtractedRefs(emptySet(), emptySet())
            val cleaned = HELPLINE_CLAUSE_RE.replace(URL_STRIP_RE.replace(text, " "), " ")
            val npci = LinkedHashSet<String>()
            val psp = LinkedHashSet<String>()

            fun addToken(rawTok: String, isContextual: Boolean) {
                val tok = rawTok.uppercase(Locale.US)
                if (isInvalidUtrToken(tok, isContextual)) return
                if (NPCI_12_DIGIT_UTR_REGEX.matches(tok)) {
                    npci.add(tok)
                } else {
                    psp.add(tok)
                }
            }

            CONTEXTUAL_UPI_SLASH_UTR_REGEX.findAll(cleaned)
                .forEach { addToken(it.groupValues[1], isContextual = true) }
            CONTEXTUAL_UTR_REGEX.findAll(cleaned)
                .forEach { addToken(it.groupValues[1], isContextual = true) }

            if (npci.isEmpty() && psp.isEmpty()) {
                UTR_REGEX.findAll(cleaned)
                    .forEach { addToken(it.value, isContextual = false) }
            }
            return ExtractedRefs(npciUtrs = npci, pspRefs = psp)
        }

        fun extractUtrsStatic(text: String): Set<String> = extractRefsStatic(text).allRefs

        internal fun classifyChannelSlot(
            source: PaymentSource,
            app: PaymentApp,
            sourcePackage: String
        ): ChannelSlot {
            if (source == PaymentSource.SMS) return ChannelSlot.BANK_SMS
            if (app in EXPLICIT_BANK_APPS) return ChannelSlot.BANK_APP
            val pkg = sourcePackage.trim().lowercase(Locale.US)
            if (pkg.isNotEmpty()) {
                val catalogEntry = runCatching { AppCatalogRegistry.findPackageEntry(pkg) }.getOrNull()
                if (catalogEntry != null) {
                    return if (catalogEntry.category.equals("BANK", ignoreCase = true)) {
                        ChannelSlot.BANK_APP
                    } else {
                        ChannelSlot.UPI_APP
                    }
                }
                if (BANK_PACKAGE_HINT_RE.containsMatchIn(pkg)) {
                    return ChannelSlot.BANK_APP
                }
            }
            return ChannelSlot.UPI_APP
        }

        internal fun extractVpaHandle(sender: String, rawText: String): String {
            val fromSender = VPA_HANDLE_RE.find(sender)?.groupValues?.getOrNull(1)
            val candidate = fromSender ?: VPA_HANDLE_RE.find(rawText)?.groupValues?.getOrNull(1) ?: ""
            return candidate.lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")
        }

        internal fun extractCleanNameWords(sender: String): List<String> {
            if (sender.isBlank() || '@' in sender) return emptyList()
            val cleaned = NON_ALPHA_SPACE_RE.replace(sender.lowercase(Locale.US), " ")
            return cleaned.split(Regex("""\s+"""))
                .filter { it.length >= 2 && it !in NOISE_SENDER_TOKENS }
        }

        /**
         * High-confidence human name: at least 2 distinct alphabetic words after stripping
         * bank/UPI/noise tokens (e.g., "Rahul Sharma", "Priya Verma"). Prevents bank labels,
         * masked accounts, phone numbers, VPAs, or single truncated initials from triggering
         * a false distinct-payer veto!
         */
        internal fun isHighConfidenceHumanName(sender: String): Boolean {
            val words = extractCleanNameWords(sender)
            if (words.size < 2) return false
            val totalAlphaChars = words.sumOf { it.length }
            return totalAlphaChars >= 5
        }

        internal fun computeSenderSimilarity(
            senderRawA: String,
            vpaHandleA: String,
            senderRawB: String,
            vpaHandleB: String
        ): Double {
            val wordsA = extractCleanNameWords(senderRawA).toSet()
            val wordsB = extractCleanNameWords(senderRawB).toSet()

            // Word-level Jaccard (handles "Rahul Sharma" vs "Sharma Rahul" cleanly!)
            val wordSim = if (wordsA.isNotEmpty() && wordsB.isNotEmpty()) {
                val inter = wordsA.intersect(wordsB).size.toDouble()
                val union = (wordsA.size + wordsB.size - inter).toDouble()
                if (union == 0.0) 0.0 else inter / union
            } else {
                0.0
            }

            // Sliding 3-gram Dice coefficient (fixes broken non-overlapping .chunked(3)!)
            val compactA = wordsA.sorted().joinToString("")
            val compactB = wordsB.sorted().joinToString("")
            val trigramSim = slidingTrigramDice(compactA, compactB)

            // Cross-check VPA handle local-part against human name words (e.g. rahul@okaxis <-> Rahul Sharma)
            var vpaSim = 0.0
            if (vpaHandleA.isNotEmpty() && vpaHandleB.isNotEmpty()) {
                vpaSim = if (vpaHandleA == vpaHandleB) 1.0 else slidingTrigramDice(vpaHandleA, vpaHandleB)
            } else if (vpaHandleA.isNotEmpty() && wordsB.isNotEmpty()) {
                if (wordsB.any { it.length >= 3 && it in vpaHandleA }) vpaSim = 0.75
            } else if (vpaHandleB.isNotEmpty() && wordsA.isNotEmpty()) {
                if (wordsA.any { it.length >= 3 && it in vpaHandleB }) vpaSim = 0.75
            }

            return maxOf(wordSim, trigramSim, vpaSim)
        }

        internal fun slidingTrigramDice(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            if (a == b) return 1.0
            if (a.length < 3 || b.length < 3) {
                return if (a in b || b in a) 0.7 else 0.0
            }
            val gramsA = a.windowed(3, 1).toSet()
            val gramsB = b.windowed(3, 1).toSet()
            if (gramsA.isEmpty() || gramsB.isEmpty()) return 0.0
            val inter = gramsA.intersect(gramsB).size.toDouble()
            return (2.0 * inter) / (gramsA.size + gramsB.size).toDouble()
        }
    }

    /**
     * One-time cold-start hydration of the last 180s of announced payments from Room so an OS/MIUI
     * process restart between a UPI notification and a delayed Bank SMS never causes a duplicate!
     * Runs strictly once per process (`hydratedFromDb` flag) and never touches SQLite inside `synchronized(lock)`.
     */
    suspend fun hydrateFromDatabaseIfNeeded() {
        val db = database ?: return
        if (!hydratedFromDb.compareAndSet(false, true)) return
        val now = clock()
        val rows = withContext(Dispatchers.IO) {
            runCatching {
                db.announcedPaymentDao().getRecentPayments(now - notifFirstSmsWindowMs)
                    .filter { !it.reportedFalse }
            }.getOrDefault(emptyList())
        }
        if (rows.isEmpty()) return
        synchronized(lock) {
            prune(now)
            for (row in rows) {
                val rawHash = sha1(row.rawText)
                if (recent.any { it.rawHash == rawHash && abs(it.timestamp - row.timestamp) <= 1_000L }) {
                    continue
                }
                val src = runCatching { PaymentSource.valueOf(row.source) }.getOrDefault(PaymentSource.NOTIFICATION)
                val app = runCatching { PaymentApp.valueOf(row.appName) }.getOrDefault(PaymentApp.UNKNOWN)
                val txn = row.resolvedType()
                val slot = classifyChannelSlot(src, app, row.sourcePackage)
                val refs = extractRefsStatic(row.rawText)
                val recId = idGenerator.getAndIncrement()
                val cId = clusterIdGenerator.getAndIncrement()
                recent.addLast(
                    RecentEvent(
                        id = recId,
                        clusterId = cId,
                        amount = row.amount,
                        senderRaw = row.sender,
                        senderNorm = normalize(row.sender),
                        senderVpaHandle = extractVpaHandle(row.sender, row.rawText),
                        senderHasVpa = '@' in row.sender,
                        senderIsHighConfidenceHuman = isHighConfidenceHumanName(row.sender),
                        app = app,
                        source = src,
                        slot = slot,
                        occupiedSlots = mutableSetOf(slot),
                        transactionType = txn,
                        rawHash = rawHash,
                        normalizedBodyHash = sha1(BODY_NORM_STRIP_RE.replace(row.rawText.trim().lowercase(Locale.US), " ")),
                        notificationKey = "",
                        notificationWhen = row.timestamp,
                        npciUtrs = refs.npciUtrs.toMutableSet(),
                        pspRefs = refs.pspRefs.toMutableSet(),
                        timestamp = row.timestamp,
                        currency = row.resolvedCurrency(),
                        isPendingSmsGrace = false,
                        supersededByNotification = false
                    )
                )
            }
        }
    }

    suspend fun procesPaymentEvent(event: PaymentEvent, currentLanguage: String = "en"): PaymentEvent? =
        processPaymentEventWithDecision(event, currentLanguage).event

    /**
     * Unified 6-scenario deduplication & non-blocking persistence decision engine:
     * 1. Typed Ref Partitioning (`npciUtrs` 12-digit vs `pspRefs`): ONLY disjoint 12-digit NPCI UTRs veto pairing!
     *    Exact 12-digit NPCI UTR deduplicates across ANY source up to 15 minutes.
     * 2. Same `sbn.key` in-place update suppression (even if cashback text alters `rawHash`) unless
     *    `notificationWhen` jumped >= 4s or NPCI UTRs are disjoint.
     * 3. 3-Slot Channel Cluster (`{UPI_APP, BANK_APP, BANK_SMS}`) with strict 1-to-1 slot occupancy:
     *    - UPI Notification + Bank App Notification + Bank SMS for 1 payment fill the 3 slots -> spoken ONCE!
     *    - Two back-to-back kirana customers paying the same ₹50 get 2 distinct `UPI_APP` notifs (new `sbn.key`) ->
     *      `UPI_APP` slot is already occupied -> Cluster #2 opens immediately -> BOTH speak!
     *    - High-confidence distinct human names (`Rahul Sharma` vs `Priya Verma`) NEVER merge regardless of `delta`.
     * 4. Symmetric 180s cross-channel pairing + Room cold-start hydration + async FIFO DB persistence (0ms speech delay!).
     */
    suspend fun processPaymentEventWithDecision(
        event: PaymentEvent,
        currentLanguage: String = "en",
        awaitDbWrite: Boolean = false
    ): DeduplicationDecision {
        // Hydrate once on cold process start if PaySpeakApplication hasn't finished yet (zero DB hit on steady state)
        if (!hydratedFromDb.get() && database != null) {
            hydrateFromDatabaseIfNeeded()
        }

        val now = clock()
        val slot = classifyChannelSlot(event.source, event.appName, event.sourcePackage)
        val senderNorm = normalize(event.sender)
        val senderHasVpa = '@' in event.sender
        val senderVpaHandle = extractVpaHandle(event.sender, event.rawText)
        val senderHuman = isHighConfidenceHumanName(event.sender)
        val rawHash = sha1(event.rawText)
        val normalizedBodyHash = sha1(BODY_NORM_STRIP_RE.replace(event.rawText.trim().lowercase(Locale.US), " "))
        val refs = extractRefsStatic(event.rawText)
        val npciUtrs = refs.npciUtrs
        val pspRefs = refs.pspRefs

        val decision: DeduplicationDecision = synchronized(lock) {
            prune(now)

            // ── RULE 1: Same-source carrier SMS retry & Android notification re-post / same-sbn.key update ──
            if (event.source == PaymentSource.SMS) {
                val dupActiveSms = recent.firstOrNull {
                    it.source == PaymentSource.SMS &&
                        (it.rawHash == rawHash || it.normalizedBodyHash == normalizedBodyHash) &&
                        (now - it.timestamp) <= carrierSmsDupWindowMs
                }
                val dupShadowSms = suppressedSmsShadows.firstOrNull {
                    (it.rawHash == rawHash || it.normalizedBodyHash == normalizedBodyHash) &&
                        (now - it.timestamp) <= carrierSmsDupWindowMs
                }
                if (dupActiveSms != null || dupShadowSms != null) {
                    val cid = dupActiveSms?.clusterId ?: 0L
                    DebugLogger.logDuplicateDetected(event.amount, "duplicate_carrier_sms")
                    logDecision(cid, slot, event, npciUtrs, pspRefs, false, "SUPPRESS_DUP", "duplicate_carrier_sms")
                    return@synchronized DeduplicationDecision(
                        event = null,
                        shouldSpeak = false,
                        reason = "duplicate_carrier_sms",
                        clusterId = cid,
                        slot = slot
                    )
                }
            } else if (event.source == PaymentSource.NOTIFICATION) {
                val dupNotif = recent.firstOrNull { prev ->
                    if (prev.source != PaymentSource.NOTIFICATION) return@firstOrNull false
                    val age = now - prev.timestamp
                    val disjointNpci = npciUtrs.isNotEmpty() && prev.npciUtrs.isNotEmpty() &&
                        prev.npciUtrs.intersect(npciUtrs).isEmpty()
                    if (disjointNpci) return@firstOrNull false

                    // Case 1A: Exact same Android sbn.key + same (amount, txnType, currency) ->
                    // suppress BOTH exact reposts AND in-place updates (e.g. cashback text added to notification!)
                    // unless notification.when jumped >= 4s (genuine new payment reusing a single summary slot).
                    if (event.notificationKey.isNotEmpty() && prev.notificationKey == event.notificationKey) {
                        val samePayload = prev.rawHash == rawHash || prev.normalizedBodyHash == normalizedBodyHash
                        val samePaymentCore = prev.amount == event.amount &&
                            prev.transactionType == event.transactionType &&
                            prev.currency == event.currency
                        val distinctNewPost = event.notificationWhen > 0L && prev.notificationWhen > 0L &&
                            abs(event.notificationWhen - prev.notificationWhen) >= 4_000L
                        return@firstOrNull (samePayload || samePaymentCore) && !distinctNewPost && age <= sameSbnKeyUpdateWindowMs
                    }

                    val samePayload = prev.rawHash == rawHash || prev.normalizedBodyHash == normalizedBodyHash
                    if (!samePayload) return@firstOrNull false
                    when {
                        // Distinct Android sbn.key with identical payload: only block rapid <= 3s burst
                        event.notificationKey.isNotEmpty() && prev.notificationKey.isNotEmpty() ->
                            age <= notifKeyBurstWindowMs
                        // Legacy/test events without sbn.key metadata
                        else -> age <= notifRepostWindowMs
                    }
                }
                if (dupNotif != null) {
                    val isSameKey = event.notificationKey.isNotEmpty() && dupNotif.notificationKey == event.notificationKey
                    val reason = if (isSameKey && dupNotif.rawHash != rawHash) {
                        "duplicate_same_sbn_key_update"
                    } else {
                        "duplicate_notification_repost"
                    }
                    dupNotif.npciUtrs.addAll(npciUtrs)
                    dupNotif.pspRefs.addAll(pspRefs)
                    DebugLogger.logDuplicateDetected(event.amount, reason)
                    logDecision(dupNotif.clusterId, slot, event, npciUtrs, pspRefs, isSameKey, "SUPPRESS_DUP", reason)
                    return@synchronized DeduplicationDecision(
                        event = null,
                        shouldSpeak = false,
                        reason = reason,
                        clusterId = dupNotif.clusterId,
                        slot = slot
                    )
                }
            }

            // ── RULE 2: Exact 12-digit NPCI UTR (or same-namespace PSP ref) match within 15 minutes ──
            if (npciUtrs.isNotEmpty() || pspRefs.isNotEmpty()) {
                val shadowUtrHit = suppressedSmsShadows.firstOrNull { prev ->
                    val disjointNpci = npciUtrs.isNotEmpty() && prev.npciUtrs.isNotEmpty() &&
                        prev.npciUtrs.intersect(npciUtrs).isEmpty()
                    val sharedNpci = npciUtrs.isNotEmpty() && prev.npciUtrs.intersect(npciUtrs).isNotEmpty()
                    val sharedPsp = !disjointNpci && pspRefs.isNotEmpty() && prev.pspRefs.intersect(pspRefs).isNotEmpty()
                    prev.amount == event.amount &&
                        prev.transactionType == event.transactionType &&
                        prev.currency == event.currency &&
                        (now - prev.timestamp) <= utrDupWindowMs &&
                        (sharedNpci || sharedPsp)
                }
                if (shadowUtrHit != null && event.source == PaymentSource.SMS) {
                    DebugLogger.logDuplicateDetected(event.amount, "duplicate_carrier_sms_utr")
                    logDecision(0L, slot, event, npciUtrs, pspRefs, false, "SUPPRESS_DUP", "duplicate_carrier_sms_utr")
                    return@synchronized DeduplicationDecision(
                        event = null,
                        shouldSpeak = false,
                        reason = "duplicate_carrier_sms_utr",
                        clusterId = 0L,
                        slot = slot
                    )
                }

                val utrMatch = recent.firstOrNull { prev ->
                    val disjointNpci = npciUtrs.isNotEmpty() && prev.npciUtrs.isNotEmpty() &&
                        prev.npciUtrs.intersect(npciUtrs).isEmpty()
                    val sharedNpci = npciUtrs.isNotEmpty() && prev.npciUtrs.intersect(npciUtrs).isNotEmpty()
                    val sharedPsp = !disjointNpci && pspRefs.isNotEmpty() && prev.pspRefs.intersect(pspRefs).isNotEmpty()
                    prev.amount == event.amount &&
                        prev.transactionType == event.transactionType &&
                        prev.currency == event.currency &&
                        (now - prev.timestamp) <= utrDupWindowMs &&
                        (sharedNpci || sharedPsp)
                }
                if (utrMatch != null) {
                    utrMatch.occupiedSlots.add(slot)
                    utrMatch.npciUtrs.addAll(npciUtrs)
                    utrMatch.pspRefs.addAll(pspRefs)
                    if (utrMatch.source == event.source) {
                        DebugLogger.logDuplicateDetected(event.amount, "exact_utr_same_source")
                        logDecision(utrMatch.clusterId, slot, event, npciUtrs, pspRefs, false, "SUPPRESS_DUP", "exact_utr_same_source")
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = "exact_utr_same_source",
                            clusterId = utrMatch.clusterId,
                            slot = slot
                        )
                    }
                    if (utrMatch.source == PaymentSource.NOTIFICATION && event.source == PaymentSource.SMS) {
                        recordSuppressedSmsShadow(event, rawHash, normalizedBodyHash, npciUtrs, pspRefs, now)
                        DebugLogger.logDuplicateDetected(event.amount, "exact_utr_sms_after_notif")
                        logDecision(utrMatch.clusterId, slot, event, npciUtrs, pspRefs, false, "SUPPRESS_DUP", "exact_utr_sms_after_notif")
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = "exact_utr_sms_after_notif",
                            clusterId = utrMatch.clusterId,
                            slot = slot
                        )
                    }
                    if (utrMatch.source == PaymentSource.SMS && event.source == PaymentSource.NOTIFICATION) {
                        return@synchronized handleNotificationUpgradingSms(
                            smsPrev = utrMatch,
                            notifEvent = event,
                            slot = slot,
                            senderNorm = senderNorm,
                            senderVpaHandle = senderVpaHandle,
                            senderHasVpa = senderHasVpa,
                            senderHuman = senderHuman,
                            rawHash = rawHash,
                            normalizedBodyHash = normalizedBodyHash,
                            npciUtrs = npciUtrs,
                            pspRefs = pspRefs,
                            now = now,
                            matchTag = "utr"
                        )
                    }
                }
            }

            // ── RULE 3 & 4: 3-Slot 1-to-1 Cross-Channel Pairing ({UPI_APP, BANK_APP, BANK_SMS}) ──
            if (event.source == PaymentSource.NOTIFICATION || event.source == PaymentSource.SMS) {
                val crossMatch = findBestUnpairedClusterMatch(
                    incoming = event,
                    incomingSlot = slot,
                    senderRaw = event.sender,
                    senderVpaHandle = senderVpaHandle,
                    senderHuman = senderHuman,
                    npciUtrs = npciUtrs,
                    now = now
                )
                if (crossMatch != null) {
                    crossMatch.occupiedSlots.add(slot)
                    crossMatch.npciUtrs.addAll(npciUtrs)
                    crossMatch.pspRefs.addAll(pspRefs)

                    // Case 3A: Notification first -> trailing Bank SMS (up to 180s)
                    if (crossMatch.source == PaymentSource.NOTIFICATION && event.source == PaymentSource.SMS) {
                        recordSuppressedSmsShadow(event, rawHash, normalizedBodyHash, npciUtrs, pspRefs, now)
                        DebugLogger.logDuplicateDetected(event.amount, "paired_sms_after_notification")
                        logDecision(crossMatch.clusterId, slot, event, npciUtrs, pspRefs, false, "SUPPRESS_DUP", "paired_sms_after_notification")
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = "paired_sms_after_notification",
                            clusterId = crossMatch.clusterId,
                            slot = slot
                        )
                    }

                    // Case 3B: Cross-app dual notification (UPI_APP <-> BANK_APP within 45s) -> suppress 2nd!
                    if (crossMatch.source == PaymentSource.NOTIFICATION && event.source == PaymentSource.NOTIFICATION) {
                        val reason = "paired_cross_app_notification"
                        DebugLogger.logDuplicateDetected(event.amount, reason)
                        logDecision(crossMatch.clusterId, slot, event, npciUtrs, pspRefs, false, "SUPPRESS_DUP", reason)
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = reason,
                            clusterId = crossMatch.clusterId,
                            slot = slot
                        )
                    }

                    // Case 3C: Bank SMS first -> trailing UPI/Bank Notification (up to 180s)
                    if (crossMatch.source == PaymentSource.SMS && event.source == PaymentSource.NOTIFICATION) {
                        return@synchronized handleNotificationUpgradingSms(
                            smsPrev = crossMatch,
                            notifEvent = event,
                            slot = slot,
                            senderNorm = senderNorm,
                            senderVpaHandle = senderVpaHandle,
                            senderHasVpa = senderHasVpa,
                            senderHuman = senderHuman,
                            rawHash = rawHash,
                            normalizedBodyHash = normalizedBodyHash,
                            npciUtrs = npciUtrs,
                            pspRefs = pspRefs,
                            now = now,
                            matchTag = "cross_pair"
                        )
                    }
                }
            }

            // ── RULE 5: Distinct new payment — open a fresh 3-slot cluster and announce! ──
            val recId = idGenerator.getAndIncrement()
            val clusterId = clusterIdGenerator.getAndIncrement()
            recent.addFirst(
                RecentEvent(
                    id = recId,
                    clusterId = clusterId,
                    amount = event.amount,
                    senderRaw = event.sender,
                    senderNorm = senderNorm,
                    senderVpaHandle = senderVpaHandle,
                    senderHasVpa = senderHasVpa,
                    senderIsHighConfidenceHuman = senderHuman,
                    app = event.appName,
                    source = event.source,
                    slot = slot,
                    occupiedSlots = mutableSetOf(slot),
                    transactionType = event.transactionType,
                    rawHash = rawHash,
                    normalizedBodyHash = normalizedBodyHash,
                    notificationKey = event.notificationKey,
                    notificationWhen = event.notificationWhen,
                    npciUtrs = npciUtrs.toMutableSet(),
                    pspRefs = pspRefs.toMutableSet(),
                    timestamp = now,
                    currency = event.currency,
                    isPendingSmsGrace = event.source == PaymentSource.SMS,
                    supersededByNotification = false
                )
            )
            logDecision(clusterId, slot, event, npciUtrs, pspRefs, false, "SPEAK_NEW", "accepted_new")
            DeduplicationDecision(
                event = event,
                shouldSpeak = true,
                upgradedExistingSms = false,
                dedupRecordId = recId,
                reason = "accepted_new",
                clusterId = clusterId,
                slot = slot
            )
        }

        decision.event?.let { toStore ->
            if (awaitDbWrite) {
                withContext(dbWriteDispatcher) {
                    storeForHistoryBlocking(toStore, currentLanguage, decision.upgradedExistingSms)
                }
            } else {
                // Non-blocking FIFO Room persistence (0ms speech delay; strictly serialized insert -> upgrade!)
                dbWriteScope.launch {
                    storeForHistoryBlocking(toStore, currentLanguage, decision.upgradedExistingSms)
                }
            }
        }
        return decision
    }

    private fun handleNotificationUpgradingSms(
        smsPrev: RecentEvent,
        notifEvent: PaymentEvent,
        slot: ChannelSlot,
        senderNorm: String,
        senderVpaHandle: String,
        senderHasVpa: Boolean,
        senderHuman: Boolean,
        rawHash: String,
        normalizedBodyHash: String,
        npciUtrs: Set<String>,
        pspRefs: Set<String>,
        now: Long,
        matchTag: String
    ): DeduplicationDecision {
        val smsStillWaitingInGrace = smsPrev.isPendingSmsGrace && (now - smsPrev.timestamp) < SMS_GRACE_WINDOW_MS
        if (smsStillWaitingInGrace) {
            smsPrev.isPendingSmsGrace = false
            smsPrev.supersededByNotification = true
        }

        val sharedSlots = smsPrev.occupiedSlots.apply { add(slot) }
        val combinedNpci = (smsPrev.npciUtrs + npciUtrs).toMutableSet()
        val combinedPsp = (smsPrev.pspRefs + pspRefs).toMutableSet()
        smsPrev.npciUtrs.addAll(npciUtrs)
        smsPrev.pspRefs.addAll(pspRefs)

        val notifRecId = idGenerator.getAndIncrement()
        recent.addFirst(
            RecentEvent(
                id = notifRecId,
                clusterId = smsPrev.clusterId,
                amount = notifEvent.amount,
                senderRaw = notifEvent.sender,
                senderNorm = senderNorm,
                senderVpaHandle = senderVpaHandle,
                senderHasVpa = senderHasVpa,
                senderIsHighConfidenceHuman = senderHuman,
                app = notifEvent.appName,
                source = PaymentSource.NOTIFICATION,
                slot = slot,
                occupiedSlots = sharedSlots, // Shared slot set: BANK_SMS already occupied so Payment #2's SMS won't be swallowed!
                transactionType = notifEvent.transactionType,
                rawHash = rawHash,
                normalizedBodyHash = normalizedBodyHash,
                notificationKey = notifEvent.notificationKey,
                notificationWhen = notifEvent.notificationWhen,
                npciUtrs = combinedNpci,
                pspRefs = combinedPsp,
                timestamp = now,
                currency = notifEvent.currency,
                isPendingSmsGrace = false,
                supersededByNotification = false
            )
        )

        val reason = if (smsStillWaitingInGrace) {
            "upgraded_pending_sms_before_speech_$matchTag"
        } else {
            "upgraded_spoken_sms_silent_$matchTag"
        }
        val action = if (smsStillWaitingInGrace) "SPEAK_NEW" else "SILENT_UPGRADE"
        if (!smsStillWaitingInGrace) {
            DebugLogger.logDuplicateDetected(notifEvent.amount, reason)
        }
        logDecision(smsPrev.clusterId, slot, notifEvent, npciUtrs, pspRefs, false, action, reason)
        return DeduplicationDecision(
            event = notifEvent,
            shouldSpeak = smsStillWaitingInGrace,
            upgradedExistingSms = true,
            dedupRecordId = notifRecId,
            reason = reason,
            clusterId = smsPrev.clusterId,
            slot = slot
        )
    }

    private fun findBestUnpairedClusterMatch(
        incoming: PaymentEvent,
        incomingSlot: ChannelSlot,
        senderRaw: String,
        senderVpaHandle: String,
        senderHuman: Boolean,
        npciUtrs: Set<String>,
        now: Long
    ): RecentEvent? {
        var best: RecentEvent? = null
        var bestScore = -1.0
        for (prev in recent) {
            // Strict 1-to-1 per channel slot: if this cluster already has `incomingSlot` occupied
            // (e.g. a second UPI_APP notification for a 2nd kirana customer paying ₹50!), NEVER merge!
            if (incomingSlot in prev.occupiedSlots) continue
            if (prev.amount != incoming.amount) continue
            if (prev.transactionType != incoming.transactionType) continue
            if (prev.currency != incoming.currency) continue

            val windowMs = when {
                prev.source == PaymentSource.NOTIFICATION && incoming.source == PaymentSource.SMS ->
                    notifFirstSmsWindowMs
                prev.source == PaymentSource.SMS && incoming.source == PaymentSource.NOTIFICATION ->
                    smsFirstNotifWindowMs
                prev.source == PaymentSource.NOTIFICATION && incoming.source == PaymentSource.NOTIFICATION ->
                    dualNotifClusterWindowMs
                else -> continue
            }
            val delta = now - prev.timestamp
            if (delta < 0L || delta > windowMs) continue

            // ONLY disjoint 12-digit NPCI UTRs prove two distinct payments!
            // A PSP order ref (`SM...` / `T...`) on one side vs a 12-digit NPCI UTR on the other NEVER vetoes!
            if (npciUtrs.isNotEmpty() && prev.npciUtrs.isNotEmpty() && prev.npciUtrs.intersect(npciUtrs).isEmpty()) {
                continue
            }

            val similarity = computeSenderSimilarity(
                senderRawA = prev.senderRaw,
                vpaHandleA = prev.senderVpaHandle,
                senderRawB = senderRaw,
                vpaHandleB = senderVpaHandle
            )

            // Zero-kirana-false-positive guard: when BOTH sides carry high-confidence human names
            // (e.g., "Rahul Sharma" vs "Priya Verma") with negligible overlap (< 0.30, ignoring
            // incidental 3-letter Indian surname suffixes like "-rma"), NEVER merge at ANY delta (even 5s!).
            // When either side lacks a high-confidence human name (VPA / Unknown / bank label / truncated),
            // gracefully fall back to 1-to-1 channel-slot pairing!
            if (senderHuman && prev.senderIsHighConfidenceHuman && similarity < 0.30) {
                continue
            }

            // Cross-app dual notifications (UPI_APP <-> BANK_APP) without a shared UTR only pair
            // within 45s (already checked above); prefer matching sender/VPA and closest timestamp.
            val timeScore = 1.0 - (delta.toDouble() / windowMs.toDouble())
            val score = timeScore + (similarity * 1.5)
            if (score > bestScore) {
                bestScore = score
                best = prev
            }
        }
        return best
    }

    private fun recordSuppressedSmsShadow(
        event: PaymentEvent,
        rawHash: String,
        normalizedBodyHash: String,
        npciUtrs: Set<String>,
        pspRefs: Set<String>,
        now: Long
    ) {
        suppressedSmsShadows.addFirst(
            SuppressedSmsShadow(
                amount = event.amount,
                transactionType = event.transactionType,
                rawHash = rawHash,
                normalizedBodyHash = normalizedBodyHash,
                npciUtrs = npciUtrs,
                pspRefs = pspRefs,
                timestamp = now,
                currency = event.currency
            )
        )
        while (suppressedSmsShadows.size > 64) {
            suppressedSmsShadows.removeLast()
        }
    }

    private fun logDecision(
        clusterId: Long,
        slot: ChannelSlot,
        event: PaymentEvent,
        npciUtrs: Set<String>,
        pspRefs: Set<String>,
        sameSbnKey: Boolean,
        action: String,
        reason: String
    ) {
        DebugLogger.logDedupDecision(
            clusterId = clusterId,
            slot = slot.name,
            paise = event.amount,
            dir = event.transactionType.name,
            npciUtrCount = npciUtrs.size,
            pspRefCount = pspRefs.size,
            sameSbnKey = sameSbnKey,
            action = action,
            reason = reason
        )
    }

    suspend fun cleanupDatabase() = withContext(Dispatchers.Default) {
        synchronized(lock) { prune(clock()) }
    }

    private fun prune(now: Long) {
        while (recent.isNotEmpty()) {
            val last = recent.last()
            if (now - last.timestamp > utrDupWindowMs) recent.removeLast() else break
        }
        while (suppressedSmsShadows.isNotEmpty()) {
            val last = suppressedSmsShadows.last()
            if (now - last.timestamp > utrDupWindowMs) suppressedSmsShadows.removeLast() else break
        }
    }

    private suspend fun storeForHistoryBlocking(event: PaymentEvent, language: String, upgradedFromSms: Boolean = false) {
        val db = database ?: return
        runCatching {
            val dao = db.announcedPaymentDao()
            if (upgradedFromSms && event.source == PaymentSource.NOTIFICATION) {
                val existingSms = dao.findRecentSmsForUpgrade(
                    amount = event.amount,
                    txnType = event.transactionType.name,
                    sinceMs = event.timestamp - smsFirstNotifWindowMs,
                    currency = event.currency
                )
                if (existingSms != null) {
                    dao.upgradeSmsToNotification(
                        id = existingSms.id,
                        appName = event.appName.name,
                        sender = event.sender,
                        rawText = event.rawText,
                        sourceIdentifier = event.sourceIdentifier,
                        sourcePackage = event.sourcePackage,
                        confidence = event.confidenceScore,
                        currency = event.currency
                    )
                    return@runCatching
                }
            }
            val announcedPayment = AnnouncedPayment(
                amount = event.amount,
                sender = event.sender,
                appName = event.appName.name,
                timestamp = event.timestamp,
                language = language,
                rawText = event.rawText,
                source = event.source.name,
                sourceIdentifier = event.sourceIdentifier,
                confidence = event.confidenceScore,
                modelVersion = event.modelVersion,
                reportedFalse = false,
                transactionType = event.transactionType.name,
                sourcePackage = event.sourcePackage,
                currency = event.currency
            )
            dao.insertAnnouncedPayment(announcedPayment)
        }.onFailure { DebugLogger.logError("DuplicateDetector", "Error storing announced payment", it) }
    }

    private fun normalize(input: String): String = input.lowercase(Locale.US).replace("\\s+".toRegex(), "").take(128)

    private fun sha1(text: String): String = try {
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        text.hashCode().toString()
    }

    internal fun extractUtrs(text: String): Set<String> = extractUtrsStatic(text)
}
