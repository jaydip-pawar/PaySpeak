package com.pp.payspeak.core.billing

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.ads.RewardedAdManager
import com.pp.payspeak.core.ota.RemoteConfigManager
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "BillingRepository"

enum class ProBillingStatus {
    IDLE,
    CONNECTING,
    READY,
    PENDING_MANDATE, // UPI AutoPay e-mandate awaiting user approval in UPI app
    PURCHASED,
    USED_ON_OTHER_DEVICE, // Subscription active on a different phone (1-tap transfer allowed)
    UNAVAILABLE,
    ERROR
}

data class ProEntitlement(
    val isPro: Boolean,
    val planId: String = "",
    val autoRenewing: Boolean = true,
    val purchaseTimeMs: Long = 0L,
    val expiryTimeMs: Long = 0L,
    val isDebugMock: Boolean = false,
    val subscriptionState: String = "",
    val expirySource: String = "NONE"
) {
    val isInGracePeriod: Boolean
        get() = isPro && subscriptionState == "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"

    val isCancelledButActive: Boolean
        get() = isPro && !isInGracePeriod && (!autoRenewing || subscriptionState == "SUBSCRIPTION_STATE_CANCELED")

    val hasVerifiedExpiry: Boolean
        get() = isPro && expiryTimeMs > 0L
}

data class ProPlanOffer(
    val basePlanId: String,
    val formattedPrice: String,
    val hasFreeTrial: Boolean,
    val productDetails: ProductDetails?,
    val offerToken: String?
)

/**
 * Pure JVM-testable Pro billing entitlement state transition policy:
 * - NEVER revokes cached Pro on non-OK Play Billing errors (network/disconnect/unavailable).
 * - Preserves debug mock Pro ONLY when `isDebugMock == true` (real Play License Test expiry revokes cleanly!).
 * - Accurately distinguishes `ACTIVE_RENEWING` vs `ACTIVE_CANCELLED` (`isAutoRenewing == false`) vs `EXPIRED`.
 */
object BillingEntitlementPolicy {
    data class SyncOutcome(
        val shouldApply: Boolean,
        val entitlement: ProEntitlement,
        val revoked: Boolean,
        val stateTag: String
    )

    fun evaluateEmptyActivePurchases(
        responseCode: Int,
        previous: ProEntitlement,
        isDebugBuild: Boolean
    ): SyncOutcome {
        if (responseCode != BillingClient.BillingResponseCode.OK) {
            return SyncOutcome(
                shouldApply = false,
                entitlement = previous,
                revoked = false,
                stateTag = "ERROR_KEPT"
            )
        }
        if (isDebugBuild && previous.isPro && previous.isDebugMock) {
            return SyncOutcome(
                shouldApply = false,
                entitlement = previous,
                revoked = false,
                stateTag = "DEBUG_MOCK"
            )
        }
        val wasPro = previous.isPro
        return SyncOutcome(
            shouldApply = true,
            entitlement = ProEntitlement(isPro = false, autoRenewing = false),
            revoked = wasPro,
            stateTag = "EXPIRED"
        )
    }

    fun evaluateActivePurchase(
        planId: String,
        autoRenewing: Boolean,
        purchaseTimeMs: Long,
        expiryTimeMs: Long = 0L,
        subscriptionState: String = "",
        expirySource: String = "NONE"
    ): SyncOutcome {
        val effectiveState = subscriptionState.ifBlank {
            if (autoRenewing) "SUBSCRIPTION_STATE_ACTIVE" else "SUBSCRIPTION_STATE_CANCELED"
        }
        val next = ProEntitlement(
            isPro = true,
            planId = planId,
            autoRenewing = autoRenewing,
            purchaseTimeMs = purchaseTimeMs,
            expiryTimeMs = expiryTimeMs,
            isDebugMock = false,
            subscriptionState = effectiveState,
            expirySource = if (expiryTimeMs > 0L) expirySource else "NONE"
        )
        val tag = when {
            next.isInGracePeriod -> "ACTIVE_GRACE"
            next.isCancelledButActive -> "ACTIVE_CANCELLED"
            else -> "ACTIVE_RENEWING"
        }
        return SyncOutcome(shouldApply = true, entitlement = next, revoked = false, stateTag = tag)
    }

    /**
     * Merges Google Play Client `Purchase` + Cloudflare Worker `subscriptionsv2.get` verification.
     *
     * Guardrails:
     * - Authoritative `playVerified == true` non-entitled states (`ON_HOLD`, `PAUSED`, `HTTP_410`,
     *   or `EXPIRED` with `expiry <= serverNow`) immediately revoke Pro even if Play Store's local
     *   client cache lags.
     * - Unverified / offline (`playVerified == false` or `NetworkUnavailable`) strictly FAILS OPEN
     *   and preserves previously cached future `expiryTimeMs` (never wipes to `0L`!).
     * - Stale `"CACHED"` Worker state NEVER overrides fresh local `localAutoRenewing == false`
     *   (user just cancelled in Play Store and returned).
     */
    fun mergeServerVerification(
        previous: ProEntitlement,
        localPlanId: String,
        localAutoRenewing: Boolean,
        localPurchaseTimeMs: Long,
        leaseResult: ProLeaseResult,
        nowMs: Long
    ): SyncOutcome {
        if (leaseResult is ProLeaseResult.ConflictOnOtherDevice) {
            return SyncOutcome(
                shouldApply = true,
                entitlement = ProEntitlement(isPro = false, autoRenewing = false),
                revoked = previous.isPro,
                stateTag = "LEASE_CONFLICT"
            )
        }

        val preservedExpiry = if (previous.isPro && !previous.isDebugMock && previous.expiryTimeMs > nowMs) {
            previous.expiryTimeMs
        } else {
            0L
        }
        val preservedSource = if (preservedExpiry > 0L) {
            previous.expirySource.takeIf { it != "NONE" } ?: "LOCAL_CACHE"
        } else {
            "NONE"
        }

        if (leaseResult !is ProLeaseResult.Active) {
            return evaluateActivePurchase(
                planId = localPlanId,
                autoRenewing = localAutoRenewing,
                purchaseTimeMs = localPurchaseTimeMs,
                expiryTimeMs = preservedExpiry,
                subscriptionState = if (localAutoRenewing) "SUBSCRIPTION_STATE_ACTIVE" else "SUBSCRIPTION_STATE_CANCELED",
                expirySource = if (preservedExpiry > 0L) "LOCAL_CACHE" else "NONE"
            )
        }

        val resolvedPlan = leaseResult.basePlanId
            .takeIf { it == BillingRepository.PLAN_MONTHLY || it == BillingRepository.PLAN_YEARLY }
            ?: localPlanId
        val serverNow = if (leaseResult.serverTimeMs > 1_700_000_000_000L) leaseResult.serverTimeMs else nowMs

        if (leaseResult.playVerified) {
            val st = leaseResult.subscriptionState
            val isTerminalNonEntitled =
                leaseResult.playVerifyStatus == "HTTP_410" ||
                    st == "SUBSCRIPTION_STATE_ON_HOLD" ||
                    st == "SUBSCRIPTION_STATE_PAUSED" ||
                    (st == "SUBSCRIPTION_STATE_EXPIRED" && (leaseResult.expiryTimeMs <= 0L || leaseResult.expiryTimeMs <= serverNow))
            if (isTerminalNonEntitled) {
                return SyncOutcome(
                    shouldApply = true,
                    entitlement = ProEntitlement(
                        isPro = false,
                        autoRenewing = false,
                        subscriptionState = st.ifBlank { "SUBSCRIPTION_STATE_EXPIRED" }
                    ),
                    revoked = previous.isPro,
                    stateTag = "EXPIRED"
                )
            }

            val isLive = leaseResult.playVerifyStatus == "LIVE"
            val isGrace = st == "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"
            val mergedAutoRenew = when {
                isGrace -> true
                !isLive && !localAutoRenewing -> false
                leaseResult.autoRenewing != null -> leaseResult.autoRenewing
                else -> localAutoRenewing
            }
            val mergedState = when {
                isGrace -> st
                !isLive && !localAutoRenewing -> "SUBSCRIPTION_STATE_CANCELED"
                st.isNotBlank() && st != "SUBSCRIPTION_STATE_UNSPECIFIED" -> st
                mergedAutoRenew -> "SUBSCRIPTION_STATE_ACTIVE"
                else -> "SUBSCRIPTION_STATE_CANCELED"
            }
            val mergedExpiry = if (leaseResult.expiryTimeMs > 0L) leaseResult.expiryTimeMs else preservedExpiry
            val sourceTag = when {
                leaseResult.expiryTimeMs > 0L && isLive -> "PLAY_API"
                leaseResult.expiryTimeMs > 0L -> "LEASE_CACHE"
                preservedExpiry > 0L -> preservedSource
                else -> "NONE"
            }
            return evaluateActivePurchase(
                planId = resolvedPlan,
                autoRenewing = mergedAutoRenew,
                purchaseTimeMs = localPurchaseTimeMs,
                expiryTimeMs = mergedExpiry,
                subscriptionState = mergedState,
                expirySource = sourceTag
            )
        }

        // Play verification unconfigured or failed transiently -> fail open, preserve cached expiry
        return evaluateActivePurchase(
            planId = resolvedPlan,
            autoRenewing = localAutoRenewing,
            purchaseTimeMs = localPurchaseTimeMs,
            expiryTimeMs = preservedExpiry,
            subscriptionState = if (localAutoRenewing) "SUBSCRIPTION_STATE_ACTIVE" else "SUBSCRIPTION_STATE_CANCELED",
            expirySource = preservedSource
        )
    }
}

/**
 * Production Google Play Billing Library v8.2.0 repository supporting India UPI AutoPay,
 * 7-day free trials, cancelled-but-active period tracking, serialized reconnection,
 * instant reactive UI entitlement updates, and clean Pro -> Free feature revocation.
 */
class BillingRepository private constructor(context: Context) : PurchasesUpdatedListener {

    companion object {
        const val SUB_PRODUCT_ID = "payspeak_pro"
        const val PLAN_MONTHLY = "monthly"
        const val PLAN_YEARLY = "yearly"
        const val FALLBACK_PRICE_MONTHLY = "₹99"
        const val FALLBACK_PRICE_YEARLY = "₹499"
        private const val SILENT_SYNC_THROTTLE_MS = 60_000L

        @Volatile private var INSTANCE: BillingRepository? = null

        fun getInstance(context: Context): BillingRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: BillingRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val prefs = PreferenceManager(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val leaseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastSilentSyncMs = AtomicLong(0L)
    private val leaseSyncSeq = AtomicLong(0L)
    private val leaseJobLock = Any()
    private var activeLeaseJob: Job? = null
    private var activeLeaseIsClaim: Boolean = false
    private var activeLeaseTokenHash: String = ""
    private val connectLock = Any()
    private var isConnecting = false
    private val pendingConnectCallbacks = mutableListOf<(Boolean) -> Unit>()

    @Volatile private var lastRequestedPlanId: String = PLAN_YEARLY
    @Volatile private var lastVerifiedPurchaseToken: String? = null
    @Volatile private var lastVerifiedAutoRenewing: Boolean = true
    @Volatile private var lastVerifiedPurchaseTimeMs: Long = 0L

    private val _status = MutableStateFlow(ProBillingStatus.IDLE)
    val status: StateFlow<ProBillingStatus> = _status.asStateFlow()

    private val _entitlement = MutableStateFlow(readPersistedEntitlement())
    val entitlement: StateFlow<ProEntitlement> = _entitlement.asStateFlow()

    private val _isPro = MutableStateFlow(_entitlement.value.isPro)
    val isPro: StateFlow<Boolean> = _isPro.asStateFlow()

    private val _leaseConflictDevice = MutableStateFlow("")
    val leaseConflictDevice: StateFlow<String> = _leaseConflictDevice.asStateFlow()

    private val _offers = MutableStateFlow(defaultFallbackOffers())
    val offers: StateFlow<Map<String, ProPlanOffer>> = _offers.asStateFlow()

    private val _newlyPurchasedEvent = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val newlyPurchasedEvent: SharedFlow<String> = _newlyPurchasedEvent.asSharedFlow()

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .enableAutoServiceReconnection()
        .build()

    private fun readPersistedEntitlement(): ProEntitlement = ProEntitlement(
        isPro = prefs.isProActive(),
        planId = prefs.getProPlan(),
        autoRenewing = prefs.isProAutoRenewing(),
        purchaseTimeMs = prefs.getProPurchaseTimeMs(),
        expiryTimeMs = prefs.getProExpiryTimeMs(),
        isDebugMock = prefs.isProDebugMock(),
        subscriptionState = prefs.getProSubscriptionState(),
        expirySource = prefs.getProExpirySource()
    )

    private fun trustedNowMs(): Long =
        runCatching { PassTimeManager.getInstance(appContext).getTrustedNowMs() }
            .getOrDefault(System.currentTimeMillis())

    private fun logCurrentEntitlement(stateTag: String, trigger: String) {
        val cur = _entitlement.value
        val remMs = if (cur.isPro && cur.expiryTimeMs > 0L) {
            (cur.expiryTimeMs - trustedNowMs()).coerceAtLeast(0L)
        } else {
            0L
        }
        DebugLogger.logBillingSync(
            trigger = trigger,
            state = stateTag,
            isPro = cur.isPro,
            autoRenew = cur.autoRenewing,
            revoked = false,
            plan = cur.planId,
            expiryMs = cur.expiryTimeMs,
            remMs = remMs,
            expirySrc = cur.expirySource
        )
    }

    private fun applyEntitlement(next: ProEntitlement, trigger: String, stateTag: String, revoked: Boolean) {
        val wasPro = _entitlement.value.isPro
        prefs.setProActive(
            active = next.isPro,
            planId = next.planId,
            autoRenewing = next.autoRenewing,
            purchaseTimeMs = next.purchaseTimeMs,
            expiryTimeMs = next.expiryTimeMs,
            isDebugMock = next.isDebugMock,
            subscriptionState = next.subscriptionState,
            expirySource = next.expirySource
        )
        _entitlement.value = next
        _isPro.value = next.isPro
        val remMs = if (next.isPro && next.expiryTimeMs > 0L) {
            (next.expiryTimeMs - trustedNowMs()).coerceAtLeast(0L)
        } else {
            0L
        }
        DebugLogger.logBillingSync(
            trigger = trigger,
            state = stateTag,
            isPro = next.isPro,
            autoRenew = next.autoRenewing,
            revoked = revoked || (wasPro && !next.isPro),
            plan = next.planId,
            expiryMs = next.expiryTimeMs,
            remMs = remMs,
            expirySrc = next.expirySource
        )
        if (wasPro && !next.isPro) {
            if (_status.value == ProBillingStatus.PURCHASED) {
                _status.value = ProBillingStatus.READY
            }
            runCatching { PassExpiryNotificationHelper.refresh(appContext) }
            if (RemoteConfigManager.current().rewardedAdsEnabled) {
                runCatching { RewardedAdManager.getInstance(appContext).initializeAndPreload() }
            }
        } else if (!wasPro && next.isPro) {
            runCatching { PassExpiryNotificationHelper.refresh(appContext) }
        }
    }

    /**
     * Debug-only QA helper: activates simulated Pro with realistic (or custom short) expiry
     * and notifies all reactive UI screens immediately.
     */
    fun activateDebugMock(
        planId: String,
        customDurationMs: Long? = null,
        autoRenewing: Boolean = true,
        subscriptionState: String = if (autoRenewing) "SUBSCRIPTION_STATE_ACTIVE" else "SUBSCRIPTION_STATE_CANCELED"
    ) {
        if (!BuildConfig.DEBUG) return
        leaseSyncSeq.incrementAndGet()
        synchronized(leaseJobLock) {
            activeLeaseJob?.cancel()
            activeLeaseJob = null
            activeLeaseIsClaim = false
        }
        val resolvedPlan = planId.ifBlank { PLAN_YEARLY }
        val now = trustedNowMs()
        val durationMs = customDurationMs ?: if (resolvedPlan == PLAN_MONTHLY) {
            30L * 86_400_000L
        } else {
            365L * 86_400_000L
        }
        val next = ProEntitlement(
            isPro = true,
            planId = resolvedPlan,
            autoRenewing = autoRenewing,
            purchaseTimeMs = now,
            expiryTimeMs = (now + durationMs).coerceAtLeast(now + 1_000L),
            isDebugMock = true,
            subscriptionState = subscriptionState,
            expirySource = "DEBUG_MOCK"
        )
        _leaseConflictDevice.value = ""
        _status.value = ProBillingStatus.PURCHASED
        applyEntitlement(next, trigger = "PURCHASE", stateTag = "DEBUG_MOCK", revoked = false)
    }

    /** Debug-only QA helper: deactivates Pro cleanly and notifies all reactive UI screens immediately. */
    fun deactivateDebugMock() {
        if (!BuildConfig.DEBUG) return
        leaseSyncSeq.incrementAndGet()
        synchronized(leaseJobLock) {
            activeLeaseJob?.cancel()
            activeLeaseJob = null
            activeLeaseIsClaim = false
        }
        val next = ProEntitlement(isPro = false, autoRenewing = false, isDebugMock = false)
        _leaseConflictDevice.value = ""
        _status.value = ProBillingStatus.READY
        applyEntitlement(next, trigger = "FORCE", stateTag = "EXPIRED", revoked = _entitlement.value.isPro)
    }

    /**
     * Serialized connection helper preventing concurrent `startConnection()` calls (`DEVELOPER_ERROR`
     * in Billing 8.x when `onCreate` + `onResume(force = true)` overlap).
     */
    private fun ensureConnected(onReady: (Boolean) -> Unit) {
        if (billingClient.isReady) {
            onReady(true)
            return
        }
        val shouldStart: Boolean
        synchronized(connectLock) {
            if (billingClient.isReady) {
                shouldStart = false
            } else {
                pendingConnectCallbacks.add(onReady)
                if (isConnecting) {
                    return
                }
                isConnecting = true
                shouldStart = true
            }
        }
        if (!shouldStart) {
            onReady(true)
            return
        }
        _status.value = ProBillingStatus.CONNECTING
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                val ok = result.responseCode == BillingClient.BillingResponseCode.OK
                if (ok) {
                    if (_status.value != ProBillingStatus.PURCHASED) {
                        _status.value = ProBillingStatus.READY
                    }
                } else {
                    DebugLogger.logParserDecision("BILLING", false, "setup_code_${result.responseCode}")
                    if (!_entitlement.value.isPro) {
                        _status.value = ProBillingStatus.UNAVAILABLE
                    }
                }
                val callbacks: List<(Boolean) -> Unit>
                synchronized(connectLock) {
                    isConnecting = false
                    callbacks = ArrayList(pendingConnectCallbacks)
                    pendingConnectCallbacks.clear()
                }
                callbacks.forEach { cb -> runCatching { cb(ok) } }
            }

            override fun onBillingServiceDisconnected() {
                synchronized(connectLock) {
                    isConnecting = false
                }
                if (!_entitlement.value.isPro) {
                    _status.value = ProBillingStatus.IDLE
                }
            }
        })
    }

    /**
     * Entitlement sync called from `MainActivity.onResume()` (throttled every 60s) or
     * `ProPlanActivity.onResume()` / Play Store return (`force = true`, 0s delay!).
     */
    fun syncEntitlementSilently(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force) {
            val prev = lastSilentSyncMs.get()
            if (now - prev < SILENT_SYNC_THROTTLE_MS) return
        }
        val trigger = if (force) "FORCE" else "RESUME"
        ensureConnected { connected ->
            if (connected) {
                queryExistingPurchases(trigger = trigger)
            } else {
                DebugLogger.logBillingSync(
                    trigger = trigger,
                    state = "ERROR_KEPT",
                    isPro = _entitlement.value.isPro,
                    autoRenew = _entitlement.value.autoRenewing,
                    revoked = false
                )
            }
        }
    }

    fun connectAndQuery() {
        ensureConnected { connected ->
            if (connected) {
                querySubscriptions()
                queryExistingPurchases(trigger = "FORCE")
            }
        }
    }

    private fun querySubscriptions() {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(SUB_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, queryResult ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) return@queryProductDetailsAsync
            val details = queryResult.productDetailsList.firstOrNull() ?: return@queryProductDetailsAsync
            val mapped = defaultFallbackOffers().toMutableMap()
            details.subscriptionOfferDetails.orEmpty().forEach { offer ->
                val baseId = offer.basePlanId
                if (baseId == PLAN_MONTHLY || baseId == PLAN_YEARLY) {
                    val phases = offer.pricingPhases.pricingPhaseList
                    val hasTrial = phases.any { it.priceAmountMicros == 0L }
                    val recurringPhase = phases.lastOrNull()
                    val price = recurringPhase?.formattedPrice ?: mapped[baseId]?.formattedPrice.orEmpty()
                    val existing = mapped[baseId]
                    if (existing?.offerToken == null || hasTrial) {
                        mapped[baseId] = ProPlanOffer(
                            basePlanId = baseId,
                            formattedPrice = price,
                            hasFreeTrial = hasTrial,
                            productDetails = details,
                            offerToken = offer.offerToken
                        )
                    }
                }
            }
            _offers.value = mapped
        }
    }

    fun queryExistingPurchases(
        trigger: String = "RESTORE",
        onRestored: ((Boolean) -> Unit)? = null
    ) {
        ensureConnected { connected ->
            if (!connected) {
                logCurrentEntitlement("ERROR_KEPT", trigger)
                onRestored?.invoke(_entitlement.value.isPro)
                return@ensureConnected
            }
            val params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
            billingClient.queryPurchasesAsync(params) { result, purchases ->
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    logCurrentEntitlement("ERROR_KEPT", trigger)
                    onRestored?.invoke(_entitlement.value.isPro)
                    return@queryPurchasesAsync
                }
                lastSilentSyncMs.set(System.currentTimeMillis())

                val active = purchases.firstOrNull {
                    it.products.contains(SUB_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                if (active != null) {
                    acknowledgeIfNeeded(active)
                    lastVerifiedPurchaseToken = active.purchaseToken
                    lastVerifiedAutoRenewing = active.isAutoRenewing
                    lastVerifiedPurchaseTimeMs = active.purchaseTime
                    val resolvedPlan = prefs.getProPlan().takeIf { it == PLAN_MONTHLY || it == PLAN_YEARLY }
                        ?: lastRequestedPlanId
                    val forceRefresh = trigger == "FORCE" ||
                        trigger == "RESTORE" ||
                        trigger == "PURCHASE" ||
                        active.isAutoRenewing != _entitlement.value.autoRenewing
                    verifySingleDeviceLease(
                        purchaseToken = active.purchaseToken,
                        planId = resolvedPlan,
                        autoRenewing = active.isAutoRenewing,
                        purchaseTimeMs = active.purchaseTime,
                        claimOnThisDevice = false,
                        forceRefresh = forceRefresh,
                        trigger = trigger
                    ) { allowed ->
                        onRestored?.invoke(allowed)
                    }
                } else {
                    val pending = purchases.any {
                        it.products.contains(SUB_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PENDING
                    }
                    if (pending) {
                        _status.value = ProBillingStatus.PENDING_MANDATE
                    }
                    val outcome = BillingEntitlementPolicy.evaluateEmptyActivePurchases(
                        responseCode = result.responseCode,
                        previous = _entitlement.value,
                        isDebugBuild = BuildConfig.DEBUG
                    )
                    if (outcome.shouldApply) {
                        leaseSyncSeq.incrementAndGet()
                        synchronized(leaseJobLock) {
                            activeLeaseJob?.cancel()
                            activeLeaseJob = null
                            activeLeaseIsClaim = false
                        }
                        applyEntitlement(
                            next = outcome.entitlement,
                            trigger = trigger,
                            stateTag = outcome.stateTag,
                            revoked = outcome.revoked
                        )
                    } else {
                        val cur = _entitlement.value
                        val remMs = if (cur.isPro && cur.expiryTimeMs > 0L) {
                            (cur.expiryTimeMs - trustedNowMs()).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        DebugLogger.logBillingSync(
                            trigger = trigger,
                            state = outcome.stateTag,
                            isPro = cur.isPro,
                            autoRenew = cur.autoRenewing,
                            revoked = false,
                            plan = cur.planId,
                            expiryMs = cur.expiryTimeMs,
                            remMs = remMs,
                            expirySrc = cur.expirySource
                        )
                    }
                    onRestored?.invoke(_entitlement.value.isPro)
                }
            }
        }
    }

    fun launchPurchase(activity: Activity, planId: String): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val offer = _offers.value[planId]
        val details = offer?.productDetails
        val token = offer?.offerToken
        if (!billingClient.isReady || details == null || token == null) {
            return false
        }
        lastRequestedPlanId = planId
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(token)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()
        return runCatching {
            val res = billingClient.launchBillingFlow(activity, flowParams)
            res.responseCode == BillingClient.BillingResponseCode.OK
        }.onFailure { err ->
            DebugLogger.logError(TAG, "launchBillingFlow threw", err)
        }.getOrDefault(false)
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: MutableList<Purchase>?) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases.orEmpty().forEach { purchase ->
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> {
                            acknowledgeIfNeeded(purchase)
                            val sameToken = purchase.purchaseToken == lastVerifiedPurchaseToken
                            lastVerifiedPurchaseToken = purchase.purchaseToken
                            lastVerifiedAutoRenewing = purchase.isAutoRenewing
                            lastVerifiedPurchaseTimeMs = purchase.purchaseTime
                            val plan = lastRequestedPlanId.takeIf { it == PLAN_MONTHLY || it == PLAN_YEARLY }
                                ?: PLAN_YEARLY
                            val preservedExpiry = if (sameToken && _entitlement.value.expiryTimeMs > trustedNowMs()) {
                                _entitlement.value.expiryTimeMs
                            } else {
                                0L
                            }
                            val outcome = BillingEntitlementPolicy.evaluateActivePurchase(
                                planId = plan,
                                autoRenewing = purchase.isAutoRenewing,
                                purchaseTimeMs = purchase.purchaseTime,
                                expiryTimeMs = preservedExpiry,
                                expirySource = if (preservedExpiry > 0L) "LOCAL_CACHE" else "NONE"
                            )
                            leaseSyncSeq.incrementAndGet()
                            _leaseConflictDevice.value = ""
                            _status.value = ProBillingStatus.PURCHASED
                            applyEntitlement(
                                next = outcome.entitlement,
                                trigger = "PURCHASE",
                                stateTag = outcome.stateTag,
                                revoked = false
                            )
                            _newlyPurchasedEvent.tryEmit(plan)
                            // Claim lease & fetch authoritative Play API v2 expiryTimeMs reactively
                            verifySingleDeviceLease(
                                purchaseToken = purchase.purchaseToken,
                                planId = plan,
                                autoRenewing = purchase.isAutoRenewing,
                                purchaseTimeMs = purchase.purchaseTime,
                                claimOnThisDevice = true,
                                forceRefresh = true,
                                trigger = "PURCHASE"
                            )
                        }
                        Purchase.PurchaseState.PENDING -> {
                            _status.value = ProBillingStatus.PENDING_MANDATE
                        }
                    }
                }
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                queryExistingPurchases(trigger = "PURCHASE")
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _status.value = ProBillingStatus.READY
            }
            else -> {
                DebugLogger.logParserDecision("BILLING", false, "purchase_code_${billingResult.responseCode}")
                _status.value = ProBillingStatus.ERROR
            }
        }
    }

    private fun acknowledgeIfNeeded(purchase: Purchase, attempt: Int = 0) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { res ->
            if (res.responseCode != BillingClient.BillingResponseCode.OK) {
                DebugLogger.logParserDecision("BILLING", false, "ack_code_${res.responseCode}")
                if (attempt < 2) {
                    mainHandler.postDelayed({ acknowledgeIfNeeded(purchase, attempt + 1) }, 2_500L * (attempt + 1))
                }
            }
        }
    }

    fun transferProToThisDevice(onDone: (Boolean) -> Unit) {
        val token = lastVerifiedPurchaseToken
        if (token.isNullOrBlank()) {
            queryExistingPurchases(trigger = "FORCE") { active ->
                val freshToken = lastVerifiedPurchaseToken
                if (freshToken.isNullOrBlank()) {
                    onDone(active)
                } else {
                    val plan = prefs.getProPlan().ifBlank { lastRequestedPlanId }
                    verifySingleDeviceLease(
                        purchaseToken = freshToken,
                        planId = plan,
                        autoRenewing = lastVerifiedAutoRenewing,
                        purchaseTimeMs = lastVerifiedPurchaseTimeMs,
                        claimOnThisDevice = true,
                        forceRefresh = true,
                        trigger = "FORCE",
                        onDone = onDone
                    )
                }
            }
            return
        }
        val plan = prefs.getProPlan().ifBlank { lastRequestedPlanId }
        verifySingleDeviceLease(
            purchaseToken = token,
            planId = plan,
            autoRenewing = lastVerifiedAutoRenewing,
            purchaseTimeMs = lastVerifiedPurchaseTimeMs,
            claimOnThisDevice = true,
            forceRefresh = true,
            trigger = "FORCE",
            onDone = onDone
        )
    }

    private fun verifySingleDeviceLease(
        purchaseToken: String,
        planId: String,
        autoRenewing: Boolean,
        purchaseTimeMs: Long,
        claimOnThisDevice: Boolean,
        forceRefresh: Boolean = false,
        trigger: String,
        onDone: ((Boolean) -> Unit)? = null
    ) {
        val tokenHash = ProDeviceLeaseClient.sha256Hex(purchaseToken)
        val seq: Long
        synchronized(leaseJobLock) {
            // Never let a non-claim `check` cancel or out-sequence an active `claim` for the same token!
            if (!claimOnThisDevice &&
                activeLeaseIsClaim &&
                activeLeaseJob?.isActive == true &&
                activeLeaseTokenHash == tokenHash
            ) {
                onDone?.invoke(_entitlement.value.isPro)
                return
            }
            activeLeaseJob?.cancel()
            seq = leaseSyncSeq.incrementAndGet()
            activeLeaseIsClaim = claimOnThisDevice
            activeLeaseTokenHash = tokenHash
            activeLeaseJob = leaseScope.launch {
                try {
                    val outcome = ProDeviceLeaseClient.verifyOrClaimLease(
                        purchaseToken = purchaseToken,
                        installId = prefs.getOrCreateAnonymousInstallId(),
                        planId = planId,
                        claimOnThisDevice = claimOnThisDevice,
                        forceRefresh = forceRefresh
                    )
                    // Drop stale response if a newer mutation or sync superseded this request
                    if (leaseSyncSeq.get() != seq) {
                        onDone?.invoke(_entitlement.value.isPro)
                        return@launch
                    }
                    val serverTimeMs = when (outcome) {
                        is ProLeaseResult.Active -> outcome.serverTimeMs
                        is ProLeaseResult.ConflictOnOtherDevice -> outcome.serverTimeMs
                        ProLeaseResult.NetworkUnavailable -> 0L
                    }
                    if (serverTimeMs > 1_700_000_000_000L) {
                        runCatching { PassTimeManager.getInstance(appContext).anchorServerTime(serverTimeMs) }
                    }

                    val eval = BillingEntitlementPolicy.mergeServerVerification(
                        previous = _entitlement.value,
                        localPlanId = planId,
                        localAutoRenewing = autoRenewing,
                        localPurchaseTimeMs = purchaseTimeMs,
                        leaseResult = outcome,
                        nowMs = trustedNowMs()
                    )
                    when {
                        outcome is ProLeaseResult.ConflictOnOtherDevice -> {
                            _leaseConflictDevice.value = outcome.activeDeviceHint
                            _status.value = ProBillingStatus.USED_ON_OTHER_DEVICE
                            applyEntitlement(
                                next = eval.entitlement,
                                trigger = trigger,
                                stateTag = "EXPIRED",
                                revoked = eval.revoked
                            )
                            DebugLogger.logParserDecision("BILLING", false, "pro_lease_conflict_other_device")
                            onDone?.invoke(false)
                        }
                        !eval.entitlement.isPro -> {
                            _leaseConflictDevice.value = ""
                            _status.value = ProBillingStatus.READY
                            applyEntitlement(
                                next = eval.entitlement,
                                trigger = trigger,
                                stateTag = eval.stateTag,
                                revoked = eval.revoked
                            )
                            onDone?.invoke(false)
                        }
                        else -> {
                            _leaseConflictDevice.value = ""
                            _status.value = ProBillingStatus.PURCHASED
                            applyEntitlement(
                                next = eval.entitlement,
                                trigger = trigger,
                                stateTag = eval.stateTag,
                                revoked = false
                            )
                            onDone?.invoke(true)
                        }
                    }
                } finally {
                    synchronized(leaseJobLock) {
                        if (leaseSyncSeq.get() == seq) {
                            activeLeaseIsClaim = false
                        }
                    }
                }
            }
        }
    }

    fun endConnection() {
        runCatching { billingClient.endConnection() }
    }

    private fun defaultFallbackOffers(): Map<String, ProPlanOffer> = mapOf(
        PLAN_MONTHLY to ProPlanOffer(PLAN_MONTHLY, FALLBACK_PRICE_MONTHLY, false, null, null),
        PLAN_YEARLY to ProPlanOffer(PLAN_YEARLY, FALLBACK_PRICE_YEARLY, false, null, null)
    )
}
