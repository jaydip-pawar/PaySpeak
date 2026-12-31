package com.pp.payspeak.core.shop

import android.content.Context
import com.pp.payspeak.core.ota.RemoteConfigManager
import com.pp.payspeak.core.parser.AppCatalogRegistry
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "ShopEventBridge"

/**
 * Shared Owner -> Worker publisher and Worker incoming-event dispatcher (used by both
 * `WorkerOnDutyService` WebSocket/catch-up AND the pluggable `ShopFcmHook` for future FCM push).
 */
object ShopEventBridge {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workerDispatchMutex = Mutex()
    private val seenEventIds = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 256
    }

    /**
     * Fire-and-forget Owner relay called immediately after a payment is verified on the Owner phone.
     * Strictly relays ONLY zero-PII fields (`amount_paise`, `txn_type`, `app_name`, `source_package`,
     * `bank_label`) — NEVER sender names, balances, OTPs, or raw SMS text!
     */
    fun relayOwnerPaymentAsync(context: Context, event: PaymentEvent) {
        val appCtx = context.applicationContext
        RemoteConfigManager.ensureLoaded(appCtx)
        if (!RemoteConfigManager.current().workerModeEnabled) return
        val shopPrefs = ShopTeamPrefs(appCtx)
        if (!shopPrefs.isOwnerRelayActive()) return
        val owner = shopPrefs.getOwnerState()
        if (!owner.isProvisioned) return

        ioScope.launch {
            // Match ShopTeamActivity gate: 0-day / expired owners cannot relay live payments until renewed.
            val hasAccess = com.pp.payspeak.utils.FeatureFlags.hasProAccess(
                com.pp.payspeak.utils.PreferenceManager(appCtx)
            ) || com.pp.payspeak.core.pass.PassTimeManager.getInstance(appCtx).getSnapshot().hasActiveTimeOrPro
            if (!hasAccess) return@launch
            runCatching {
                val brand = AppCatalogRegistry.resolveBrand(
                    context = appCtx,
                    appNameRaw = event.appName.name,
                    sourcePackage = event.sourcePackage,
                    sourceIdentifier = event.sourceIdentifier,
                    rawText = event.rawText,
                    fallbackBankLabel = ""
                )
                val eventId = "rel_${event.timestamp}_${event.amount}_${event.transactionType.name.first()}"
                ShopRelayClient.publishPaymentEvent(
                    shopId = owner.shopId,
                    ownerToken = owner.ownerToken,
                    payload = ShopPaymentRelayPayload(
                        eventId = eventId,
                        amountPaise = event.amount,
                        txnType = event.transactionType.name,
                        appName = event.appName.name,
                        sourcePackage = event.sourcePackage,
                        bankLabel = brand.displayName,
                        createdAtMs = event.timestamp,
                        currency = event.currency
                    )
                )
            }.onFailure {
                DebugLogger.logError(TAG, "Owner payment relay skipped", it)
            }
        }
    }

    /**
     * Serialized, deduplicated Worker event handler: optionally logs to Worker's Today ledger
     * (only if scope == VOICE_AND_TODAY) and announces the payment aloud in the Worker's language.
     * Guarded by [workerDispatchMutex] + [seenEventIds] so simultaneous WS/catch-up/FCM deliveries
     * can never drop out-of-order sequences or double-announce.
     */
    suspend fun handleIncomingWorkerPayment(context: Context, relayed: RelayedShopPayment): Boolean =
        workerDispatchMutex.withLock {
            val appCtx = context.applicationContext
            RemoteConfigManager.ensureLoaded(appCtx)
            if (!RemoteConfigManager.current().workerModeEnabled) return@withLock false
            val shopPrefs = ShopTeamPrefs(appCtx)
            val link = shopPrefs.getWorkerLink() ?: return@withLock false
            if (relayed.seq <= link.lastEventSeq) return@withLock false
            if (relayed.eventId.isNotBlank() && seenEventIds.containsKey(relayed.eventId)) return@withLock false

            shopPrefs.updateWorkerLastSeq(relayed.seq)
            if (relayed.eventId.isNotBlank()) {
                seenEventIds[relayed.eventId] = true
            }

            val appEnum = runCatching { PaymentApp.valueOf(relayed.appName.uppercase(java.util.Locale.ROOT)) }
                .getOrDefault(PaymentApp.BANK_SMS)
            val txnType = TransactionType.fromString(relayed.txnType)
            val source = if (relayed.sourcePackage.isNotBlank() && appEnum != PaymentApp.BANK_SMS) {
                PaymentSource.NOTIFICATION
            } else {
                PaymentSource.SMS
            }

            if (link.scope == WorkerScope.VOICE_AND_TODAY) {
                runCatching {
                    val dao = PaySpeakDatabase.getInstance(appCtx).announcedPaymentDao()
                    dao.insertAnnouncedPayment(
                        AnnouncedPayment(
                            amount = relayed.amountPaise,
                            sender = link.shopName,
                            appName = appEnum.name,
                            timestamp = relayed.createdAtMs,
                            language = PreferenceManager(appCtx).getLanguage().code,
                            rawText = "",
                            source = "SHOP_RELAY",
                            sourceIdentifier = relayed.bankLabel.ifBlank { "shop_owner" },
                            confidence = 1.0f,
                            modelVersion = "shop_relay",
                            transactionType = txnType.name,
                            sourcePackage = relayed.sourcePackage,
                            currency = relayed.currency
                        )
                    )
                }
            }

            val paymentEvent = PaymentEvent(
                amount = relayed.amountPaise,
                sender = "",
                appName = appEnum,
                success = true,
                source = source,
                confidenceScore = 1.0f,
                rawText = "",
                timestamp = relayed.createdAtMs,
                sourceIdentifier = relayed.bankLabel,
                modelVersion = "shop_relay",
                transactionType = txnType,
                sourcePackage = relayed.sourcePackage,
                currency = relayed.currency
            )
            PaymentAnnouncerController.getInstance(appCtx).announceRelayedShopPayment(paymentEvent)
            true
        }
}
