package com.pp.payspeak.core.billing

import android.app.Activity
import android.content.Context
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
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import android.os.Handler
import android.os.Looper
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

data class ProPlanOffer(
    val basePlanId: String,
    val formattedPrice: String,
    val hasFreeTrial: Boolean,
    val productDetails: ProductDetails?,
    val offerToken: String?
)

/**
 * Production Google Play Billing Library v8.x repository supporting India UPI AutoPay,
 * 7-day free trials, pending mandate states, purchase acknowledgement, and Restore Purchase.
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
    private val leaseScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private val lastSilentSyncMs = AtomicLong(0L)
    @Volatile private var lastRequestedPlanId: String = PLAN_YEARLY
    @Volatile private var lastVerifiedPurchaseToken: String? = null

    private val _status = MutableStateFlow(ProBillingStatus.IDLE)
    val status: StateFlow<ProBillingStatus> = _status.asStateFlow()

    private val _isPro = MutableStateFlow(prefs.isProActive())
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

    /** Lightweight entitlement sync called from MainActivity.onResume() (throttled every 60s). */
    fun syncEntitlementSilently() {
        val now = System.currentTimeMillis()
        val prev = lastSilentSyncMs.get()
        if (now - prev < SILENT_SYNC_THROTTLE_MS) return
        if (!lastSilentSyncMs.compareAndSet(prev, now)) return
        if (billingClient.isReady) {
            queryExistingPurchases()
        } else {
            connectAndQuery()
        }
    }

    fun connectAndQuery() {
        if (billingClient.isReady) {
            querySubscriptions()
            queryExistingPurchases()
            return
        }
        _status.value = ProBillingStatus.CONNECTING
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    _status.value = ProBillingStatus.READY
                    querySubscriptions()
                    queryExistingPurchases()
                } else {
                    DebugLogger.logParserDecision("BILLING", false, "setup_code_${result.responseCode}")
                    _status.value = ProBillingStatus.UNAVAILABLE
                }
            }

            override fun onBillingServiceDisconnected() {
                _status.value = ProBillingStatus.IDLE
            }
        })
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
                    // Prefer trial offer if available for this basePlanId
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

    fun queryExistingPurchases(onRestored: ((Boolean) -> Unit)? = null) {
        if (!billingClient.isReady) {
            onRestored?.invoke(prefs.isProActive())
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        billingClient.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                onRestored?.invoke(prefs.isProActive())
                return@queryPurchasesAsync
            }
            val active = purchases.firstOrNull {
                it.products.contains(SUB_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            if (active != null) {
                acknowledgeIfNeeded(active)
                lastVerifiedPurchaseToken = active.purchaseToken
                val resolvedPlan = prefs.getProPlan().takeIf { it == PLAN_MONTHLY || it == PLAN_YEARLY }
                    ?: lastRequestedPlanId
                verifySingleDeviceLease(
                    purchaseToken = active.purchaseToken,
                    planId = resolvedPlan,
                    claimOnThisDevice = false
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
                // Preserve debug test Pro state when Play Store has no real SKU published yet
                if (!com.pp.payspeak.BuildConfig.DEBUG || !prefs.isProActive()) {
                    prefs.setProActive(false)
                    _isPro.value = false
                }
                onRestored?.invoke(prefs.isProActive())
            }
        }
    }

    fun launchPurchase(activity: Activity, planId: String): Boolean {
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
        val res = billingClient.launchBillingFlow(activity, flowParams)
        return res.responseCode == BillingClient.BillingResponseCode.OK
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: MutableList<Purchase>?) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases.orEmpty().forEach { purchase ->
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> {
                            acknowledgeIfNeeded(purchase)
                            lastVerifiedPurchaseToken = purchase.purchaseToken
                            val plan = lastRequestedPlanId.takeIf { it == PLAN_MONTHLY || it == PLAN_YEARLY }
                                ?: PLAN_YEARLY
                            prefs.setProActive(true, plan)
                            _isPro.value = true
                            _leaseConflictDevice.value = ""
                            _status.value = ProBillingStatus.PURCHASED
                            _newlyPurchasedEvent.tryEmit(plan)
                            // Claim single-device lease for this phone immediately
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
                            // UPI AutoPay e-mandate awaiting user approval inside their UPI app
                            _status.value = ProBillingStatus.PENDING_MANDATE
                        }
                    }
                }
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                queryExistingPurchases()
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

    /**
     * Transfers an active Google Play Pro subscription to this phone (revoking the older phone's
     * single-device lease on its next check).
     */
    fun transferProToThisDevice(onDone: (Boolean) -> Unit) {
        val token = lastVerifiedPurchaseToken
        if (token.isNullOrBlank()) {
            queryExistingPurchases { active ->
                val freshToken = lastVerifiedPurchaseToken
                if (freshToken.isNullOrBlank()) {
                    onDone(active)
                } else {
                    val plan = prefs.getProPlan().ifBlank { lastRequestedPlanId }
                    verifySingleDeviceLease(freshToken, plan, claimOnThisDevice = true, onDone = onDone)
                }
            }
            return
        }
        val plan = prefs.getProPlan().ifBlank { lastRequestedPlanId }
        verifySingleDeviceLease(token, plan, claimOnThisDevice = true, onDone = onDone)
    }

    private fun verifySingleDeviceLease(
        purchaseToken: String,
        planId: String,
        claimOnThisDevice: Boolean,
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
                    prefs.setProActive(false)
                    _isPro.value = false
                    _leaseConflictDevice.value = outcome.activeDeviceHint
                    _status.value = ProBillingStatus.USED_ON_OTHER_DEVICE
                    DebugLogger.logParserDecision("BILLING", false, "pro_lease_conflict_other_device")
                    onDone?.invoke(false)
                }
                is ProLeaseResult.Active, ProLeaseResult.NetworkUnavailable -> {
                    // Fail-open offline so a paying Pro merchant without internet is never locked out
                    prefs.setProActive(true, planId)
                    _isPro.value = true
                    _leaseConflictDevice.value = ""
                    _status.value = ProBillingStatus.PURCHASED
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
