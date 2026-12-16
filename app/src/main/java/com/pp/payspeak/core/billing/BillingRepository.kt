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
import com.pp.payspeak.services.PassExpiryNotificationHelper
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
    val isDebugMock: Boolean = false
) {
    val isCancelledButActive: Boolean get() = isPro && !autoRenewing && !isDebugMock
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
        expiryTimeMs: Long = 0L
    ): SyncOutcome {
        val next = ProEntitlement(
            isPro = true,
            planId = planId,
            autoRenewing = autoRenewing,
            purchaseTimeMs = purchaseTimeMs,
            expiryTimeMs = expiryTimeMs,
            isDebugMock = false
        )
        val tag = if (autoRenewing) "ACTIVE_RENEWING" else "ACTIVE_CANCELLED"
        return SyncOutcome(shouldApply = true, entitlement = next, revoked = false, stateTag = tag)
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
        isDebugMock = prefs.isProDebugMock()
    )

    private fun applyEntitlement(next: ProEntitlement, trigger: String, stateTag: String, revoked: Boolean) {
        val wasPro = _entitlement.value.isPro
        prefs.setProActive(
            active = next.isPro,
            planId = next.planId,
            autoRenewing = next.autoRenewing,
            purchaseTimeMs = next.purchaseTimeMs,
            expiryTimeMs = next.expiryTimeMs,
            isDebugMock = next.isDebugMock
        )
        _entitlement.value = next
        _isPro.value = next.isPro
        DebugLogger.logBillingSync(
            trigger = trigger,
            state = stateTag,
            isPro = next.isPro,
            autoRenew = next.autoRenewing,
            revoked = revoked || (wasPro && !next.isPro)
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

    /** Debug-only QA helper: activates simulated Pro and notifies all reactive UI screens. */
    fun activateDebugMock(planId: String) {
        if (!BuildConfig.DEBUG) return
        val next = ProEntitlement(
            isPro = true,
            planId = planId.ifBlank { PLAN_YEARLY },
            autoRenewing = true,
            purchaseTimeMs = System.currentTimeMillis(),
            expiryTimeMs = 0L,
            isDebugMock = true
        )
        _leaseConflictDevice.value = ""
        _status.value = ProBillingStatus.PURCHASED
        applyEntitlement(next, trigger = "PURCHASE", stateTag = "DEBUG_MOCK", revoked = false)
    }

    /** Debug-only QA helper: deactivates Pro cleanly and notifies all reactive UI screens immediately. */
    fun deactivateDebugMock() {
        if (!BuildConfig.DEBUG) return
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
                DebugLogger.logBillingSync(
                    trigger = trigger,
                    state = "ERROR_KEPT",
                    isPro = _entitlement.value.isPro,
                    autoRenew = _entitlement.value.autoRenewing,
                    revoked = false
                )
                onRestored?.invoke(_entitlement.value.isPro)
                return@ensureConnected
            }
            val params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
            billingClient.queryPurchasesAsync(params) { result, purchases ->
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    DebugLogger.logBillingSync(
                        trigger = trigger,
                        state = "ERROR_KEPT",
                        isPro = _entitlement.value.isPro,
                        autoRenew = _entitlement.value.autoRenewing,
                        revoked = false
                    )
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
                    verifySingleDeviceLease(
                        purchaseToken = active.purchaseToken,
                        planId = resolvedPlan,
                        autoRenewing = active.isAutoRenewing,
                        purchaseTimeMs = active.purchaseTime,
                        claimOnThisDevice = false,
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
                        applyEntitlement(
                            next = outcome.entitlement,
                            trigger = trigger,
                            stateTag = outcome.stateTag,
                            revoked = outcome.revoked
                        )
                    } else {
                        DebugLogger.logBillingSync(
                            trigger = trigger,
                            state = outcome.stateTag,
                            isPro = _entitlement.value.isPro,
                            autoRenew = _entitlement.value.autoRenewing,
                            revoked = false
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
                            lastVerifiedPurchaseToken = purchase.purchaseToken
                            lastVerifiedAutoRenewing = purchase.isAutoRenewing
                            lastVerifiedPurchaseTimeMs = purchase.purchaseTime
                            val plan = lastRequestedPlanId.takeIf { it == PLAN_MONTHLY || it == PLAN_YEARLY }
                                ?: PLAN_YEARLY
                            val outcome = BillingEntitlementPolicy.evaluateActivePurchase(
                                planId = plan,
                                autoRenewing = purchase.isAutoRenewing,
                                purchaseTimeMs = purchase.purchaseTime
                            )
                            _leaseConflictDevice.value = ""
                            _status.value = ProBillingStatus.PURCHASED
                            applyEntitlement(
                                next = outcome.entitlement,
                                trigger = "PURCHASE",
                                stateTag = outcome.stateTag,
                                revoked = false
                            )
                            _newlyPurchasedEvent.tryEmit(plan)
                            leaseScope.launch {
                                ProDeviceLeaseClient.verifyOrClaimLease(
                                    purchaseToken = purchase.purchaseToken,
                                    installId = prefs.getOrCreateAnonymousInstallId(),
                                    planId = plan,
                                    claimOnThisDevice = true
                                )
                            }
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
        trigger: String,
        onDone: ((Boolean) -> Unit)? = null
    ) {
        leaseScope.launch {
            val outcome = ProDeviceLeaseClient.verifyOrClaimLease(
                purchaseToken = purchaseToken,
                installId = prefs.getOrCreateAnonymousInstallId(),
                planId = planId,
                claimOnThisDevice = claimOnThisDevice
            )
            when (outcome) {
                is ProLeaseResult.ConflictOnOtherDevice -> {
                    _leaseConflictDevice.value = outcome.activeDeviceHint
                    _status.value = ProBillingStatus.USED_ON_OTHER_DEVICE
                    applyEntitlement(
                        next = ProEntitlement(isPro = false, autoRenewing = false),
                        trigger = trigger,
                        stateTag = "EXPIRED",
                        revoked = _entitlement.value.isPro
                    )
                    DebugLogger.logParserDecision("BILLING", false, "pro_lease_conflict_other_device")
                    onDone?.invoke(false)
                }
                is ProLeaseResult.Active, ProLeaseResult.NetworkUnavailable -> {
                    val eval = BillingEntitlementPolicy.evaluateActivePurchase(
                        planId = planId,
                        autoRenewing = autoRenewing,
                        purchaseTimeMs = purchaseTimeMs
                    )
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
        }
    }

    fun endConnection() {
        runCatching { billingClient.endConnection() }
    }

    private fun defaultFallbackOffers(): Map<String, ProPlanOffer> = mapOf(
        PLAN_MONTHLY to ProPlanOffer(PLAN_MONTHLY, FALLBACK_PRICE_MONTHLY, false, null, null),
        PLAN_YEARLY to ProPlanOffer(PLAN_YEARLY, FALLBACK_PRICE_YEARLY, true, null, null)
    )
}
