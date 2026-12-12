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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "BillingRepository"

enum class ProBillingStatus {
    IDLE,
    CONNECTING,
    READY,
    PENDING_MANDATE, // UPI AutoPay e-mandate awaiting user approval in UPI app
    PURCHASED,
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
class BillingRepository(context: Context) : PurchasesUpdatedListener {

    companion object {
        const val SUB_PRODUCT_ID = "payspeak_pro"
        const val PLAN_MONTHLY = "monthly"
        const val PLAN_YEARLY = "yearly"
        const val FALLBACK_PRICE_MONTHLY = "₹99"
        const val FALLBACK_PRICE_YEARLY = "₹499"
    }

    private val appContext = context.applicationContext
    private val prefs = PreferenceManager(appContext)

    private val _status = MutableStateFlow(ProBillingStatus.IDLE)
    val status: StateFlow<ProBillingStatus> = _status.asStateFlow()

    private val _isPro = MutableStateFlow(prefs.isProActive())
    val isPro: StateFlow<Boolean> = _isPro.asStateFlow()

    private val _offers = MutableStateFlow(defaultFallbackOffers())
    val offers: StateFlow<Map<String, ProPlanOffer>> = _offers.asStateFlow()

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .build()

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
                prefs.setProActive(true, active.products.firstOrNull().orEmpty())
                _isPro.value = true
                _status.value = ProBillingStatus.PURCHASED
                onRestored?.invoke(true)
            } else {
                val pending = purchases.any {
                    it.products.contains(SUB_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PENDING
                }
                if (pending) {
                    _status.value = ProBillingStatus.PENDING_MANDATE
                }
                prefs.setProActive(false)
                _isPro.value = false
                onRestored?.invoke(false)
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
                            prefs.setProActive(true, purchase.products.firstOrNull().orEmpty())
                            _isPro.value = true
                            _status.value = ProBillingStatus.PURCHASED
                        }
                        Purchase.PurchaseState.PENDING -> {
                            // UPI AutoPay e-mandate awaiting user approval inside their UPI app
                            _status.value = ProBillingStatus.PENDING_MANDATE
                        }
                    }
                }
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

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { res ->
            if (res.responseCode != BillingClient.BillingResponseCode.OK) {
                DebugLogger.logParserDecision("BILLING", false, "ack_code_${res.responseCode}")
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
