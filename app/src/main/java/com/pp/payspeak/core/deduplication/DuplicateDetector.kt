package com.pp.payspeak.core.deduplication

import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

private data class RecentEvent(
    val keyHash: String,
    val amount: Long,
    val senderNorm: String,
    val app: PaymentApp,
    val source: PaymentSource,
    val transactionType: com.pp.payspeak.model.TransactionType,
    val rawHash: String,
    val utrs: Set<String>,
    val timestamp: Long
)

class PaymentEventManager(
    private val database: PaySpeakDatabase? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val eventWindowMs = 20_000L          // strict identical same-source suppression
    private val txnWindowMs = 5 * 60_000L        // cross-source correlation window
    private val smsUpgradeWindowMs = 45_000L     // upgrade SMS row in-place if richer Notification arrives within 45s

    private val sourcePriority = mapOf(
        PaymentSource.NOTIFICATION to 3,
        PaymentSource.SMS to 1,
        PaymentSource.UNKNOWN to 0
    )

    companion object {
        private val recent = ArrayDeque<RecentEvent>()
        private val lock = Any()

        // Contextual UTR / Ref extractor catches 8-22 char refs (including 8-digit PNB `UPI:12342323`)
        private val CONTEXTUAL_UTR_REGEX = Regex(
            """\b(?:utr|rrn|ref(?:\s*no\.?|\s*id)?|upi\s*(?:ref(?:\s*no\.?)?|id)?|txn\s*(?:id|ref|no\.?))\s*[:#/\-]?\s*([A-Z0-9]{8,22})\b""",
            RegexOption.IGNORE_CASE
        )
        // Generic fallback UTR / txn ref must contain at least one digit and be 10..22 alphanumeric chars
        private val UTR_REGEX = Regex("""\b(?=[A-Z0-9]*\d)[A-Z0-9]{10,22}\b""", RegexOption.IGNORE_CASE)
        // Exclude masked bank account/card tokens (e.g. XXXXXX1234, XX4331, SBIXX12345, 1234XXXX5678)
        private val MASKED_ACCOUNT_REGEX = Regex("""^(?:[A-Z]{0,4}[X*]{2,}\d{2,6}|\d{2,6}[X*]{2,}\d{2,6})$""", RegexOption.IGNORE_CASE)
        // Exclude Indian 10-digit mobile numbers & 91-prefixed 12-digit mobile numbers
        private val INDIAN_MOBILE_REGEX = Regex("""^(?:91)?[6-9]\d{9}$""")
        // Exclude Indian bank toll-free / helpline numbers (1800..., 1860...) so they NEVER collide across customers!
        private val TOLL_FREE_HELPLINE_REGEX = Regex("""^(?:1800|1860)\d{6,9}$""")
        // Exclude 11-char Indian IFSC codes (e.g. UTIB0000802, SBIN0001234) so NEFT transfers from same bank never collide!
        private val IFSC_CODE_REGEX = Regex("""^[A-Z]{4}0[A-Z0-9]{6}$""")

        fun clearInMemoryState() {
            synchronized(lock) { recent.clear() }
        }

        /**
         * Removes a recent NOTIFICATION dedup record when notification speech synthesis failed,
         * allowing a trailing Bank SMS for the same payment to rescue the announcement cleanly.
         */
        fun forgetNotificationForSmsRescue(
            amount: Long,
            transactionType: com.pp.payspeak.model.TransactionType,
            utrs: Set<String>
        ) {
            synchronized(lock) {
                val it = recent.iterator()
                while (it.hasNext()) {
                    val item = it.next()
                    if (item.source == PaymentSource.NOTIFICATION &&
                        item.amount == amount &&
                        item.transactionType == transactionType
                    ) {
                        val disjointUtrs = utrs.isNotEmpty() && item.utrs.isNotEmpty() &&
                            item.utrs.intersect(utrs).isEmpty()
                        if (!disjointUtrs) {
                            it.remove()
                        }
                    }
                }
            }
        }

        private fun isInvalidUtrToken(tok: String): Boolean {
            if (tok.length !in 8..22 || tok.none(Char::isDigit)) return true
            return MASKED_ACCOUNT_REGEX.matches(tok) ||
                INDIAN_MOBILE_REGEX.matches(tok) ||
                TOLL_FREE_HELPLINE_REGEX.matches(tok) ||
                IFSC_CODE_REGEX.matches(tok) ||
                tok.count { it == 'X' } >= 4
        }

        fun extractUtrsStatic(text: String): Set<String> {
            val out = LinkedHashSet<String>()
            CONTEXTUAL_UTR_REGEX.findAll(text)
                .map { it.groupValues[1].uppercase() }
                .filterNot(::isInvalidUtrToken)
                .forEach { out.add(it) }
            UTR_REGEX.findAll(text)
                .map { it.value.uppercase() }
                .filterNot(::isInvalidUtrToken)
                .forEach { out.add(it) }
            return out
        }
    }

    suspend fun procesPaymentEvent(event: PaymentEvent, currentLanguage: String = "en"): PaymentEvent? =
        withContext(Dispatchers.Default) {
            val now = clock()
            val senderNorm = normalize(event.sender)
            val rawHash = sha1(event.rawText)
            val utrs = extractUtrs(event.rawText)
            val evPriority = sourcePriority[event.source] ?: 0

            var upgradedFromSms = false
            val result: PaymentEvent? = synchronized(lock) {
                prune(now)

                // 1. Strict identical payload from the same source within 20s
                val sameEvent = recent.firstOrNull {
                    it.source == event.source && it.rawHash == rawHash && (now - it.timestamp) <= eventWindowMs
                }
                if (sameEvent != null) {
                    DebugLogger.logDuplicateDetected(event.amount, "strict_same_source")
                    return@synchronized null
                }

                // 2. Fuzzy correlation across sources or identical transactions
                var bestScore = 0.0
                var bestMatch: RecentEvent? = null
                var exactUtrMatch = false
                recent.forEach { prev ->
                    val timeDelta = now - prev.timestamp
                    if (timeDelta > txnWindowMs) return@forEach
                    if (prev.amount != event.amount) return@forEach
                    if (prev.transactionType != event.transactionType) return@forEach

                    // If both events carry valid UTRs and share NONE, they are provably distinct transactions!
                    val utrOverlap = prev.utrs.intersect(utrs)
                    if (utrs.isNotEmpty() && prev.utrs.isNotEmpty() && utrOverlap.isEmpty()) {
                        return@forEach
                    }

                    // If same source (e.g., two separate Notification payments for ₹20 at a shop),
                    // only treat as duplicate if rawHash matches, UTR matches, or same known sender within 15s.
                    val isSameSource = prev.source == event.source
                    if (isSameSource && prev.rawHash != rawHash && utrOverlap.isEmpty()) {
                        val sameKnownSender = senderNorm.isNotEmpty() &&
                            senderNorm != "unknown" &&
                            prev.senderNorm == senderNorm &&
                            timeDelta <= 15_000L
                        if (!sameKnownSender) return@forEach
                    }

                    var score = 0.0
                    if (prev.rawHash == rawHash) score += 0.6
                    if (utrOverlap.isNotEmpty()) {
                        score += 0.85 // Identical UTR within 5 min is an unconditional match
                        exactUtrMatch = true
                    }
                    val senderOverlap = tokenOverlap(prev.senderNorm, senderNorm)
                    if (senderOverlap >= 0.3) score += 0.2 else if (senderOverlap >= 0.15) score += 0.1
                    if (prev.app == event.appName && event.appName != PaymentApp.UNKNOWN) score += 0.05
                    score += when {
                        timeDelta <= 30_000L -> 0.15
                        timeDelta <= 120_000L -> 0.10
                        timeDelta <= 300_000L -> 0.05
                        else -> 0.0
                    }
                    if ((sourcePriority[prev.source] ?: 0) >= evPriority) score += 0.05

                    if (score > bestScore) {
                        bestScore = score
                        bestMatch = prev
                    }
                }

                // Cross-source fallback: if a higher-priority source (Notification) already announced
                // this exact amount within 2 min, suppress the trailing lower-priority SMS UNLESS:
                // - disjoint UTRs proved distinct txns (filtered above), OR
                // - both have known distinct senders with zero overlap after >15s (two different shop customers paying same price!)
                val shouldSuppressCrossSourceLowerPriority = bestMatch?.let { prev ->
                    val isCrossSource = prev.source != event.source
                    val higher = (sourcePriority[prev.source] ?: 0) > evPriority
                    val timeDelta = now - prev.timestamp
                    val bothKnownDistinctSenders = !exactUtrMatch &&
                        senderNorm.isNotEmpty() && senderNorm != "unknown" &&
                        prev.senderNorm.isNotEmpty() && prev.senderNorm != "unknown" &&
                        tokenOverlap(prev.senderNorm, senderNorm) == 0.0 &&
                        timeDelta > 15_000L
                    isCrossSource && higher && timeDelta <= 120_000L && !bothKnownDistinctSenders
                } ?: false

                // Cross-source upgrade: if SMS arrived first and richer Notification arrives within 45s
                // (or anytime with matching UTR), upgrade the Room row in-place instead of inserting a 2nd row!
                // Speech dedup inside PaymentAnnouncerController prevents speaking twice if SMS already spoke.
                val allowCrossSourceUpgrade = bestMatch?.let { prev ->
                    val isCrossSource = prev.source != event.source
                    val incomingHigher = evPriority > (sourcePriority[prev.source] ?: 0)
                    val timeDelta = now - prev.timestamp
                    val compatibleSenders = exactUtrMatch ||
                        senderNorm == "unknown" || prev.senderNorm == "unknown" ||
                        tokenOverlap(prev.senderNorm, senderNorm) > 0.0 ||
                        timeDelta <= 15_000L
                    isCrossSource && incomingHigher && compatibleSenders && (timeDelta <= smsUpgradeWindowMs || exactUtrMatch)
                } ?: false

                if (!allowCrossSourceUpgrade && (bestScore >= 0.7 || shouldSuppressCrossSourceLowerPriority)) {
                    DebugLogger.logDuplicateDetected(
                        event.amount,
                        "fuzzy_or_cross_source src=${event.source.name} score=${"%.2f".format(bestScore)} utrs=${utrs.size}"
                    )
                    null
                } else {
                    upgradedFromSms = allowCrossSourceUpgrade
                    val recentEvent = RecentEvent(
                        keyHash = "$rawHash:${event.source}:${event.appName}:${event.transactionType}",
                        amount = event.amount,
                        senderNorm = senderNorm,
                        app = event.appName,
                        source = event.source,
                        transactionType = event.transactionType,
                        rawHash = rawHash,
                        utrs = utrs,
                        timestamp = now
                    )
                    recent.addFirst(recentEvent)
                    event
                }
            }

            result?.also { storeForHistory(it, currentLanguage, upgradedFromSms) }
        }

    /**
     * Unlimited payment history retention per product policy — Room records are preserved.
     * Only the in-memory dedup queue is pruned to [txnWindowMs].
     */
    suspend fun cleanupDatabase() = withContext(Dispatchers.Default) {
        synchronized(lock) { prune(clock()) }
    }

    private fun prune(now: Long) {
        while (recent.isNotEmpty()) {
            val last = recent.last()
            if (now - last.timestamp > txnWindowMs) recent.removeLast() else break
        }
    }

    private suspend fun storeForHistory(event: PaymentEvent, language: String, upgradedFromSms: Boolean = false) {
        val db = database ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                val dao = db.announcedPaymentDao()
                if (upgradedFromSms && event.source == PaymentSource.NOTIFICATION) {
                    val existingSms = dao.findRecentSmsForUpgrade(
                        amount = event.amount,
                        txnType = event.transactionType.name,
                        sinceMs = event.timestamp - smsUpgradeWindowMs
                    )
                    if (existingSms != null) {
                        dao.upgradeSmsToNotification(
                            id = existingSms.id,
                            appName = event.appName.name,
                            sender = event.sender,
                            rawText = event.rawText,
                            sourceIdentifier = event.sourceIdentifier,
                            sourcePackage = event.sourcePackage,
                            confidence = event.confidenceScore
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
                    sourcePackage = event.sourcePackage
                )
                dao.insertAnnouncedPayment(announcedPayment)
            }.onFailure { DebugLogger.logError("DuplicateDetector", "Error storing announced payment", it) }
        }
    }

    private fun normalize(input: String): String = input.lowercase().replace("\\s+".toRegex(), "").take(128)

    private fun sha1(text: String): String = try {
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        text.hashCode().toString()
    }

    internal fun extractUtrs(text: String): Set<String> = extractUtrsStatic(text)

    private fun tokenOverlap(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val toksA = a.chunked(3).toSet()
        val toksB = b.chunked(3).toSet()
        if (toksA.isEmpty() || toksB.isEmpty()) return 0.0
        val inter = toksA.intersect(toksB).size.toDouble()
        val union = (toksA.size + toksB.size - inter).toDouble()
        return if (union == 0.0) 0.0 else inter / union
    }
}
