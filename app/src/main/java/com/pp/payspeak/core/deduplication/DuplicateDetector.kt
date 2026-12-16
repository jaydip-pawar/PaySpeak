package com.pp.payspeak.core.deduplication

import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class DeduplicationDecision(
    val event: PaymentEvent?,
    val shouldSpeak: Boolean,
    val upgradedExistingSms: Boolean = false,
    val dedupRecordId: Long = 0L,
    val reason: String = "accepted"
)

private data class RecentEvent(
    val id: Long,
    val amount: Long,
    val senderNorm: String,
    val senderHasVpa: Boolean,
    val app: PaymentApp,
    val source: PaymentSource,
    val transactionType: TransactionType,
    val rawHash: String,
    val normalizedBodyHash: String,
    val notificationKey: String,
    val notificationWhen: Long,
    val utrs: MutableSet<String>,
    val timestamp: Long,
    val currency: String = "INR",
    var pairedCrossSource: Boolean = false,
    var isPendingSmsGrace: Boolean = false,
    var supersededByNotification: Boolean = false
)

private data class SuppressedSmsShadow(
    val amount: Long,
    val transactionType: TransactionType,
    val rawHash: String,
    val normalizedBodyHash: String,
    val utrs: Set<String>,
    val timestamp: Long,
    val currency: String = "INR"
)

class PaymentEventManager(
    private val database: PaySpeakDatabase? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val notifRepostWindowMs = 20_000L           // legacy/keyless notification duplicate guard
    private val notifKeyBurstWindowMs = 3_000L          // rapid duplicate burst across distinct keys
    private val carrierSmsDupWindowMs = 5 * 60_000L     // telecom carrier SMS retry suppression (5 min)
    private val utrDupWindowMs = 10 * 60_000L           // exact UTR deduplication across any source (10 min)
    private val notifFirstSmsWindowMs = 120_000L        // Notif first -> delayed Bank SMS 1-to-1 window (2 min)
    private val smsFirstNotifWindowMs = 60_000L         // SMS first -> delayed Notification 1-to-1 window (1 min)

    companion object {
        const val SMS_GRACE_WINDOW_MS = 900L

        private val idGenerator = AtomicLong(1L)
        private val recent = ArrayDeque<RecentEvent>()
        private val suppressedSmsShadows = ArrayDeque<SuppressedSmsShadow>()
        private val lock = Any()

        // Strip helpline / fraud-block / URL clauses BEFORE scanning for UTRs so bank contact numbers
        // (e.g. 02226535353, 1800111109, 9223008333, 9264092640, 7308080808, 919951860002) NEVER
        // get extracted as fake UTRs and collide across two genuine payments from the same bank!
        private val URL_STRIP_RE = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
        private val HELPLINE_CLAUSE_RE = Regex(
            """\b(?:call|dial|helpline|customer\s*care|toll\s*free|contact|report\s+(?:fraud|unauthorized)|sms\s+block\w*|fwd(?:\s+this\s+sms)?|forward(?:\s+this\s+sms)?|not\s+you\??|if\s+not\s+(?:u|you|done))\b[^.\n]{0,75}""",
            RegexOption.IGNORE_CASE
        )

        // Contextual UTR / Ref extractor catches 8-22 char refs including:
        // - PNB `UPI:12342323`
        // - Axis / BOB `UPI/P2P/634712345678/NAME`, `UPI/CR/634712345678/NAME`, `UPI/DR/634712345678/NAME`
        // - Standard `Ref 634712345678`, `Refno 634712345678`, `UPI Ref No 634712345678`, `UTR`, `RRN`, `Txn ID`
        private val CONTEXTUAL_UPI_SLASH_UTR_REGEX = Regex(
            """\bUPI/(?:P2P|P2M|P2A|CR|DR)/([A-Z0-9]{8,22})\b""",
            RegexOption.IGNORE_CASE
        )
        private val CONTEXTUAL_UTR_REGEX = Regex(
            """\b(?:utr|rrn|ref(?:\s*no\.?|\s*id)?|upi\s*(?:ref(?:\s*no\.?)?|id|transaction\s+reference\s+number\s+is)?|txn\s*(?:id|ref|no\.?)|transaction\s*(?:id|ref(?:erence)?\s*(?:no\.?|number)?))\s*(?:is\s*)?[:#/\-]?\s*([A-Z0-9]{8,22})\b""",
            RegexOption.IGNORE_CASE
        )
        // Generic fallback UTR / txn ref must contain at least 6 digits and be 10..22 alphanumeric chars
        private val UTR_REGEX = Regex("""\b(?=[A-Z0-9]*\d)[A-Z0-9]{10,22}\b""", RegexOption.IGNORE_CASE)
        // Exclude masked bank account/card tokens (e.g. XXXXXX1234, XX4331, SBIXX12345, 1234XXXX5678)
        private val MASKED_ACCOUNT_REGEX = Regex("""^(?:[A-Z]{0,4}[X*]{2,}\d{2,6}|\d{2,6}[X*]{2,}\d{2,6})$""", RegexOption.IGNORE_CASE)
        // Exclude Indian 10-digit mobile numbers & 0-/91-prefixed mobile numbers
        private val INDIAN_MOBILE_REGEX = Regex("""^(?:0|91)?[6-9]\d{9}$""")
        // Exclude Indian STD landline helplines (022..., 011..., 080..., 044..., etc.)
        private val INDIAN_LANDLINE_REGEX = Regex("""^0\d{9,11}$""")
        // Exclude Indian bank toll-free / helpline numbers (1800..., 1860...)
        private val TOLL_FREE_HELPLINE_REGEX = Regex("""^(?:1800|1860)\d{5,9}$""")
        // Exclude 11-char Indian IFSC codes (e.g. UTIB0000802, SBIN0001234)
        private val IFSC_CODE_REGEX = Regex("""^[A-Z]{4}0[A-Z0-9]{6}$""")
        // Exclude whitespace/punctuation noise for normalized body hashing
        private val BODY_NORM_STRIP_RE = Regex("""[\s\u00A0\u200B-\u200F\uFEFF]+""")

        fun clearInMemoryState() {
            synchronized(lock) {
                recent.clear()
                suppressedSmsShadows.clear()
            }
        }

        /**
         * Marks an accepted SMS record as past its 900ms grace window (it has committed to speaking
         * or was intentionally muted by user preference). Any later Notification for the same payment
         * will silently upgrade the Room row WITHOUT speaking a second time.
         */
        fun markSmsSpeechStarted(dedupRecordId: Long) {
            if (dedupRecordId <= 0L) return
            synchronized(lock) {
                recent.firstOrNull { it.id == dedupRecordId }?.let {
                    it.isPendingSmsGrace = false
                }
            }
        }

        /**
         * True if a Notification arrived during the 900ms SMS grace window and took over speech
         * 1-to-1 for this exact SMS record.
         */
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
            if (tok.length !in 8..22 || tok.count(Char::isDigit) < 6) return true
            return MASKED_ACCOUNT_REGEX.matches(tok) ||
                INDIAN_MOBILE_REGEX.matches(tok) ||
                INDIAN_LANDLINE_REGEX.matches(tok) ||
                TOLL_FREE_HELPLINE_REGEX.matches(tok) ||
                IFSC_CODE_REGEX.matches(tok) ||
                tok.count { it == 'X' } >= 4
        }

        fun extractUtrsStatic(text: String): Set<String> {
            if (text.isBlank()) return emptySet()
            val cleaned = HELPLINE_CLAUSE_RE.replace(URL_STRIP_RE.replace(text, " "), " ")
            val out = LinkedHashSet<String>()
            CONTEXTUAL_UPI_SLASH_UTR_REGEX.findAll(cleaned)
                .map { it.groupValues[1].uppercase(Locale.US) }
                .filterNot(::isInvalidUtrToken)
                .forEach { out.add(it) }
            CONTEXTUAL_UTR_REGEX.findAll(cleaned)
                .map { it.groupValues[1].uppercase(Locale.US) }
                .filterNot(::isInvalidUtrToken)
                .forEach { out.add(it) }
            // Only fall back to bare alphanumeric scan when no explicit labeled UTR was found,
            // preventing random customer IDs or numbers elsewhere in the SMS from polluting UTR sets.
            if (out.isEmpty()) {
                UTR_REGEX.findAll(cleaned)
                    .map { it.value.uppercase(Locale.US) }
                    .filterNot(::isInvalidUtrToken)
                    .forEach { out.add(it) }
            }
            return out
        }
    }

    /**
     * Legacy convenience API returning `event` if persisted/upgraded or `null` if suppressed.
     * Prefer [processPaymentEventWithDecision] in services so silent SMS->Notification upgrades
     * never speak twice.
     */
    suspend fun procesPaymentEvent(event: PaymentEvent, currentLanguage: String = "en"): PaymentEvent? =
        processPaymentEventWithDecision(event, currentLanguage).event

    /**
     * Unified 4-scenario deduplication & persistence decision engine:
     * 1. Carrier duplicate SMS retry (identical or whitespace-variant body within 5m, or same UTR within 10m) -> suppressed.
     * 2. Notification + SMS for the same payment -> 1-to-1 symmetric pairing within 2m; first arriver speaks ONCE.
     *    - Notification first -> trailing SMS suppressed (zero duplicate DB row, zero 2nd speech).
     *    - SMS first -> if Notification arrives inside 900ms SMS grace, Notification takes over speech;
     *      if Notification arrives AFTER SMS already spoke (1s–120s later), Room row upgrades silently (`shouldSpeak = false`).
     * 3. Same customer paying the same amount twice -> disjoint UTRs, distinct notification posts, or already-paired
     *    Payment #1 entries NEVER block Payment #2.
     * 4. Credit & Debit events are strictly isolated by `(amount, transactionType)`.
     */
    suspend fun processPaymentEventWithDecision(
        event: PaymentEvent,
        currentLanguage: String = "en"
    ): DeduplicationDecision = withContext(Dispatchers.Default) {
        val now = clock()
        val senderNorm = normalize(event.sender)
        val senderHasVpa = '@' in event.sender
        val rawHash = sha1(event.rawText)
        val normalizedBodyHash = sha1(BODY_NORM_STRIP_RE.replace(event.rawText.trim().lowercase(Locale.US), " "))
        val utrs = extractUtrs(event.rawText)

        val decision: DeduplicationDecision = synchronized(lock) {
            prune(now)

            // ── RULE 1: Same-source exact/carrier-retry & Android notification re-post guard ──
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
                    DebugLogger.logDuplicateDetected(event.amount, "duplicate_carrier_sms")
                    return@synchronized DeduplicationDecision(
                        event = null,
                        shouldSpeak = false,
                        reason = "duplicate_carrier_sms"
                    )
                }
            } else if (event.source == PaymentSource.NOTIFICATION) {
                val dupNotif = recent.firstOrNull { prev ->
                    if (prev.source != PaymentSource.NOTIFICATION) return@firstOrNull false
                    if (prev.rawHash != rawHash && prev.normalizedBodyHash != normalizedBodyHash) return@firstOrNull false
                    val age = now - prev.timestamp
                    when {
                        // Same Android sbn.key with same text: re-post/shade refresh UNLESS notification.when jumped >= 4s
                        event.notificationKey.isNotEmpty() && prev.notificationKey == event.notificationKey -> {
                            val distinctNewPost = event.notificationWhen > 0L && prev.notificationWhen > 0L &&
                                abs(event.notificationWhen - prev.notificationWhen) >= 4_000L
                            !distinctNewPost && age <= notifFirstSmsWindowMs
                        }
                        // Distinct Android sbn.key: only block rapid <= 3s burst; allow repeat payments after 3s!
                        event.notificationKey.isNotEmpty() && prev.notificationKey.isNotEmpty() -> {
                            age <= notifKeyBurstWindowMs
                        }
                        // Legacy/test events without sbn.key metadata: preserve 20s identical-payload guard
                        else -> age <= notifRepostWindowMs
                    }
                }
                if (dupNotif != null) {
                    DebugLogger.logDuplicateDetected(event.amount, "duplicate_notification_repost")
                    return@synchronized DeduplicationDecision(
                        event = null,
                        shouldSpeak = false,
                        reason = "duplicate_notification_repost"
                    )
                }
            }

            // ── RULE 2: Exact UTR match across ANY source within 10 minutes ──
            if (utrs.isNotEmpty()) {
                val shadowUtrHit = suppressedSmsShadows.firstOrNull {
                    it.amount == event.amount &&
                        it.transactionType == event.transactionType &&
                        it.currency == event.currency &&
                        (now - it.timestamp) <= utrDupWindowMs &&
                        it.utrs.intersect(utrs).isNotEmpty()
                }
                if (shadowUtrHit != null && event.source == PaymentSource.SMS) {
                    DebugLogger.logDuplicateDetected(event.amount, "duplicate_carrier_sms_utr")
                    return@synchronized DeduplicationDecision(
                        event = null,
                        shouldSpeak = false,
                        reason = "duplicate_carrier_sms_utr"
                    )
                }

                val utrMatch = recent.firstOrNull { prev ->
                    prev.amount == event.amount &&
                        prev.transactionType == event.transactionType &&
                        prev.currency == event.currency &&
                        (now - prev.timestamp) <= utrDupWindowMs &&
                        prev.utrs.intersect(utrs).isNotEmpty()
                }
                if (utrMatch != null) {
                    if (utrMatch.source == event.source) {
                        DebugLogger.logDuplicateDetected(event.amount, "exact_utr_same_source")
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = "exact_utr_same_source"
                        )
                    }
                    // Cross-source exact UTR match
                    if (utrMatch.source == PaymentSource.NOTIFICATION && event.source == PaymentSource.SMS) {
                        utrMatch.pairedCrossSource = true
                        utrMatch.utrs.addAll(utrs)
                        recordSuppressedSmsShadow(event, rawHash, normalizedBodyHash, utrs, now)
                        DebugLogger.logDuplicateDetected(event.amount, "exact_utr_sms_after_notif")
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = "exact_utr_sms_after_notif"
                        )
                    }
                    if (utrMatch.source == PaymentSource.SMS && event.source == PaymentSource.NOTIFICATION) {
                        return@synchronized handleNotificationUpgradingSms(
                            smsPrev = utrMatch,
                            notifEvent = event,
                            senderNorm = senderNorm,
                            senderHasVpa = senderHasVpa,
                            rawHash = rawHash,
                            normalizedBodyHash = normalizedBodyHash,
                            utrs = utrs,
                            now = now,
                            matchTag = "utr"
                        )
                    }
                }
            }

            // ── RULE 3 & 4: Symmetric 1-to-1 Cross-Source Pairing (Notification <-> SMS within 120s) ──
            if (event.source == PaymentSource.NOTIFICATION || event.source == PaymentSource.SMS) {
                val crossMatch = findBestUnpairedCrossSourceMatch(
                    incoming = event,
                    senderNorm = senderNorm,
                    senderHasVpa = senderHasVpa,
                    utrs = utrs,
                    now = now
                )
                if (crossMatch != null) {
                    if (crossMatch.source == PaymentSource.NOTIFICATION && event.source == PaymentSource.SMS) {
                        crossMatch.pairedCrossSource = true
                        crossMatch.utrs.addAll(utrs)
                        recordSuppressedSmsShadow(event, rawHash, normalizedBodyHash, utrs, now)
                        DebugLogger.logDuplicateDetected(event.amount, "paired_sms_after_notification")
                        return@synchronized DeduplicationDecision(
                            event = null,
                            shouldSpeak = false,
                            reason = "paired_sms_after_notification"
                        )
                    }
                    if (crossMatch.source == PaymentSource.SMS && event.source == PaymentSource.NOTIFICATION) {
                        return@synchronized handleNotificationUpgradingSms(
                            smsPrev = crossMatch,
                            notifEvent = event,
                            senderNorm = senderNorm,
                            senderHasVpa = senderHasVpa,
                            rawHash = rawHash,
                            normalizedBodyHash = normalizedBodyHash,
                            utrs = utrs,
                            now = now,
                            matchTag = "cross_pair"
                        )
                    }
                }
            }

            // ── RULE 5: Distinct new payment — record and announce! ──
            val recId = idGenerator.getAndIncrement()
            recent.addFirst(
                RecentEvent(
                    id = recId,
                    amount = event.amount,
                    senderNorm = senderNorm,
                    senderHasVpa = senderHasVpa,
                    app = event.appName,
                    source = event.source,
                    transactionType = event.transactionType,
                    rawHash = rawHash,
                    normalizedBodyHash = normalizedBodyHash,
                    notificationKey = event.notificationKey,
                    notificationWhen = event.notificationWhen,
                    utrs = utrs.toMutableSet(),
                    timestamp = now,
                    currency = event.currency,
                    pairedCrossSource = false,
                    isPendingSmsGrace = event.source == PaymentSource.SMS,
                    supersededByNotification = false
                )
            )
            DeduplicationDecision(
                event = event,
                shouldSpeak = true,
                upgradedExistingSms = false,
                dedupRecordId = recId,
                reason = "accepted_new"
            )
        }

        decision.event?.also { storeForHistory(it, currentLanguage, decision.upgradedExistingSms) }
        decision
    }

    private fun handleNotificationUpgradingSms(
        smsPrev: RecentEvent,
        notifEvent: PaymentEvent,
        senderNorm: String,
        senderHasVpa: Boolean,
        rawHash: String,
        normalizedBodyHash: String,
        utrs: Set<String>,
        now: Long,
        matchTag: String
    ): DeduplicationDecision {
        smsPrev.pairedCrossSource = true
        val smsStillWaitingInGrace = smsPrev.isPendingSmsGrace && (now - smsPrev.timestamp) < SMS_GRACE_WINDOW_MS
        if (smsStillWaitingInGrace) {
            smsPrev.isPendingSmsGrace = false
            smsPrev.supersededByNotification = true
        }

        val combinedUtrs = (smsPrev.utrs + utrs).toMutableSet()
        smsPrev.utrs.addAll(utrs)

        val notifRecId = idGenerator.getAndIncrement()
        recent.addFirst(
            RecentEvent(
                id = notifRecId,
                amount = notifEvent.amount,
                senderNorm = senderNorm,
                senderHasVpa = senderHasVpa,
                app = notifEvent.appName,
                source = PaymentSource.NOTIFICATION,
                transactionType = notifEvent.transactionType,
                rawHash = rawHash,
                normalizedBodyHash = normalizedBodyHash,
                notificationKey = notifEvent.notificationKey,
                notificationWhen = notifEvent.notificationWhen,
                utrs = combinedUtrs,
                timestamp = now,
                currency = notifEvent.currency,
                pairedCrossSource = true, // Already paired 1-to-1 with smsPrev so it never swallows Payment #2's SMS!
                isPendingSmsGrace = false,
                supersededByNotification = false
            )
        )

        val reason = if (smsStillWaitingInGrace) {
            "upgraded_pending_sms_before_speech_$matchTag"
        } else {
            "upgraded_spoken_sms_silent_$matchTag"
        }
        if (!smsStillWaitingInGrace) {
            DebugLogger.logDuplicateDetected(notifEvent.amount, reason)
        }
        return DeduplicationDecision(
            event = notifEvent,
            shouldSpeak = smsStillWaitingInGrace,
            upgradedExistingSms = true,
            dedupRecordId = notifRecId,
            reason = reason
        )
    }

    private fun findBestUnpairedCrossSourceMatch(
        incoming: PaymentEvent,
        senderNorm: String,
        senderHasVpa: Boolean,
        utrs: Set<String>,
        now: Long
    ): RecentEvent? {
        var best: RecentEvent? = null
        var bestScore = -1.0
        for (prev in recent) {
            if (prev.source == incoming.source) continue
            if (prev.pairedCrossSource) continue
            if (prev.amount != incoming.amount) continue
            if (prev.transactionType != incoming.transactionType) continue
            if (prev.currency != incoming.currency) continue
            val windowMs = if (prev.source == PaymentSource.NOTIFICATION) notifFirstSmsWindowMs else smsFirstNotifWindowMs
            val delta = now - prev.timestamp
            if (delta < 0L || delta > windowMs) continue

            // Disjoint valid UTRs prove two distinct transactions even 1s apart!
            val utrOverlap = prev.utrs.intersect(utrs)
            if (utrs.isNotEmpty() && prev.utrs.isNotEmpty() && utrOverlap.isEmpty()) continue

            // Allow pairing when either side is Unknown, either is a VPA (e.g. 9876543210@ybl vs "Jaydip Pawar"),
            // names overlap, or arrival is within 30s. Only separate when BOTH have distinct non-VPA human names > 30s apart.
            val bothKnownHumanNames = !senderHasVpa && !prev.senderHasVpa &&
                senderNorm.isNotEmpty() && senderNorm != "unknown" &&
                prev.senderNorm.isNotEmpty() && prev.senderNorm != "unknown"
            val nameOverlap = tokenOverlap(prev.senderNorm, senderNorm)
            if (bothKnownHumanNames && nameOverlap == 0.0 && delta > 30_000L) {
                continue
            }

            // Prefer closest-in-time & best name overlap unpaired twin
            val timeScore = 1.0 - (delta.toDouble() / windowMs.toDouble())
            val score = timeScore + nameOverlap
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
        utrs: Set<String>,
        now: Long
    ) {
        suppressedSmsShadows.addFirst(
            SuppressedSmsShadow(
                amount = event.amount,
                transactionType = event.transactionType,
                rawHash = rawHash,
                normalizedBodyHash = normalizedBodyHash,
                utrs = utrs,
                timestamp = now,
                currency = event.currency
            )
        )
        while (suppressedSmsShadows.size > 64) {
            suppressedSmsShadows.removeLast()
        }
    }

    /**
     * Unlimited payment history retention per product policy — Room records are preserved.
     * Only the in-memory dedup queue is pruned to [utrDupWindowMs].
     */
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

    private suspend fun storeForHistory(event: PaymentEvent, language: String, upgradedFromSms: Boolean = false) {
        val db = database ?: return
        withContext(Dispatchers.IO) {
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
    }

    private fun normalize(input: String): String = input.lowercase(Locale.US).replace("\\s+".toRegex(), "").take(128)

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
