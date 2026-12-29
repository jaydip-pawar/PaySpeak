package com.pp.payspeak.core.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.core.analytics.OperationalMetricsClient
import com.pp.payspeak.utils.DebugLogger
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "RewardedAdManager"
private const val AD_LOAD_TIMEOUT_MS = 12_000L

/**
 * Mediated Rewarded Video Manager powered by **Google AdMob Mediation**:
 * - Mediates **Google AdMob + InMobi** (via `com.google.ads.mediation:inmobi` Google SDK Bidding /
 *   Waterfall) plus any additional bidding networks configured inside the AdMob Mediation Group.
 * - Debug builds automatically force Google's official test ad unit via `app/build.gradle.kts`
 *   so local QA never risks an AdMob Invalid Traffic strike.
 *
 * Reliability guarantees:
 * - Strictly 100% voluntary opt-in per video advertisement (never auto-chains ads).
 * - Supports explicit cancellation (Back press during loading or Fragment `onDestroyView`).
 * - Queues waiters cleanly across in-flight preloads with 12s timeout and zero `Activity` leaks.
 * - Guards against re-entrant `show()` calls, synchronous SDK throws, and stale generation callbacks.
 */
class RewardedAdManager private constructor(private val appContext: Context) {

    companion object {
        @Volatile private var INSTANCE: RewardedAdManager? = null

        fun getInstance(context: Context): RewardedAdManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: RewardedAdManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initialized = AtomicBoolean(false)
    private val loadLock = Any()
    private val loadGenSeq = AtomicLong(0L)
    private val pendingWaiters = mutableListOf<(Boolean) -> Unit>()
    @Volatile private var loadedRewardedAd: RewardedAd? = null
    @Volatile private var isLoadingAd = false
    @Volatile private var showingAd = false

    fun initializeAndPreload() {
        if (initialized.compareAndSet(false, true)) {
            runCatching {
                MobileAds.initialize(appContext) { status ->
                    if (BuildConfig.DEBUG) {
                        val readyAdapters = status.adapterStatusMap.entries
                            .count { it.value.initializationState.name == "READY" }
                        DebugLogger.logParserDecision(TAG, true, "admob_mediation_init_ready_$readyAdapters")
                    }
                    preload()
                }
            }.onFailure { err ->
                initialized.set(false)
                DebugLogger.logError(TAG, "MobileAds init failed", err)
            }
        } else {
            preload()
        }
    }

    fun isReady(): Boolean = loadedRewardedAd != null

    fun isLoading(): Boolean = isLoadingAd

    fun isShowingAd(): Boolean = showingAd

    private fun detectNetType(): String = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return@runCatching "other"
        val net = cm.activeNetwork ?: return@runCatching "offline"
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching "offline"
        when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "other"
            else -> "other"
        }
    }.getOrDefault("other")

    fun preload(onReady: ((Boolean) -> Unit)? = null) {
        val generation: Long
        synchronized(loadLock) {
            if (loadedRewardedAd != null) {
                if (onReady != null) {
                    mainHandler.post { onReady(true) }
                }
                return
            }
            if (onReady != null) {
                pendingWaiters.add(onReady)
            }
            if (isLoadingAd) {
                return
            }
            isLoadingAd = true
            generation = loadGenSeq.incrementAndGet()
        }

        mainHandler.post {
            try {
                val request = AdRequest.Builder().build()
                RewardedAd.load(
                    appContext,
                    BuildConfig.ADMOB_REWARDED_UNIT_ID,
                    request,
                    object : RewardedAdLoadCallback() {
                        override fun onAdLoaded(ad: RewardedAd) {
                            val waiters: List<(Boolean) -> Unit>
                            synchronized(loadLock) {
                                if (loadGenSeq.get() == generation) {
                                    isLoadingAd = false
                                }
                                loadedRewardedAd = ad
                                waiters = ArrayList(pendingWaiters)
                                pendingWaiters.clear()
                            }
                            val adapterName = ad.responseInfo.mediationAdapterClassName
                                ?.substringAfterLast('.') ?: "admob"
                            DebugLogger.logParserDecision(TAG, true, "rewarded_loaded_$adapterName")
                            waiters.forEach { cb -> runCatching { cb(true) } }
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            val waiters: List<(Boolean) -> Unit>
                            val hadWaiter: Boolean
                            synchronized(loadLock) {
                                if (loadGenSeq.get() != generation) return
                                isLoadingAd = false
                                hadWaiter = pendingWaiters.isNotEmpty()
                                waiters = ArrayList(pendingWaiters)
                                pendingWaiters.clear()
                            }
                            DebugLogger.logParserDecision(TAG, false, "rewarded_load_err_${error.code}")
                            OperationalMetricsClient.recordAdLoadFailed(
                                context = appContext,
                                failStage = if (hadWaiter) "on_demand" else "preload",
                                failCode = "err_${error.code}",
                                netType = detectNetType()
                            )
                            waiters.forEach { cb -> runCatching { cb(false) } }
                        }
                    }
                )
            } catch (t: Throwable) {
                val waiters: List<(Boolean) -> Unit>
                val hadWaiter: Boolean
                synchronized(loadLock) {
                    if (loadGenSeq.get() == generation) {
                        isLoadingAd = false
                    }
                    hadWaiter = pendingWaiters.isNotEmpty()
                    waiters = ArrayList(pendingWaiters)
                    pendingWaiters.clear()
                }
                DebugLogger.logError(TAG, "RewardedAd.load threw synchronously", t)
                OperationalMetricsClient.recordAdLoadFailed(
                    context = appContext,
                    failStage = if (hadWaiter) "on_demand" else "sync_throw",
                    failCode = "sync_throw",
                    netType = detectNetType()
                )
                waiters.forEach { cb -> runCatching { cb(false) } }
            }
        }
    }

    /**
     * Shows a Google AdMob Mediation rewarded video ad (AdMob + InMobi bidding/waterfall).
     * Returns a cancellable handle that detaches this UI waiter cleanly on Back press or Fragment view destroy.
     */
    fun show(
        activity: Activity,
        onEarnedReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit
    ): () -> Unit {
        if (showingAd) return {}

        // 1. Instant hit: mediated rewarded ad already preloaded
        val readyAd = synchronized(loadLock) { loadedRewardedAd }
        if (readyAd != null) {
            showLoadedAd(activity, onEarnedReward, onDismissedWithoutReward, onUnavailable)
            return {}
        }

        // 2. On-demand mediated load with 12s timeout & WeakReference activity guard
        val activityRef = WeakReference(activity)
        val resolved = AtomicBoolean(false)
        lateinit var waiter: (Boolean) -> Unit

        val timeoutTask = Runnable {
            if (resolved.compareAndSet(false, true)) {
                synchronized(loadLock) {
                    pendingWaiters.remove(waiter)
                    if (pendingWaiters.isEmpty() && loadedRewardedAd == null) isLoadingAd = false
                }
                DebugLogger.logParserDecision(TAG, false, "rewarded_load_timeout")
                OperationalMetricsClient.recordAdLoadFailed(
                    context = appContext,
                    failStage = "timeout",
                    failCode = "timeout_12s",
                    netType = detectNetType()
                )
                val act = activityRef.get()
                if (act != null && !act.isFinishing && !act.isDestroyed) {
                    act.runOnUiThread { onUnavailable() }
                }
            }
        }

        waiter = { loaded ->
            mainHandler.removeCallbacks(timeoutTask)
            if (resolved.compareAndSet(false, true)) {
                val act = activityRef.get()
                if (act != null && !act.isFinishing && !act.isDestroyed) {
                    if (loaded) {
                        act.runOnUiThread {
                            showLoadedAd(act, onEarnedReward, onDismissedWithoutReward, onUnavailable)
                        }
                    } else {
                        act.runOnUiThread { onUnavailable() }
                    }
                }
            }
        }

        mainHandler.postDelayed(timeoutTask, AD_LOAD_TIMEOUT_MS)
        preload(waiter)

        return {
            if (resolved.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutTask)
                synchronized(loadLock) { pendingWaiters.remove(waiter) }
            }
        }
    }

    private fun showLoadedAd(
        activity: Activity,
        onEarnedReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit
    ) {
        if (showingAd) return
        val ad = synchronized(loadLock) {
            val current = loadedRewardedAd
            if (current != null) {
                loadedRewardedAd = null
            }
            current
        }
        if (ad == null) {
            onUnavailable()
            return
        }
        var earned = false
        val finished = AtomicBoolean(false)
        val impressionLogged = AtomicBoolean(false)
        val adapterClass = ad.responseInfo.mediationAdapterClassName
        showingAd = true

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
                if (impressionLogged.compareAndSet(false, true)) {
                    OperationalMetricsClient.recordAdImpression(appContext, adapterClass)
                }
            }

            override fun onAdImpression() {
                if (impressionLogged.compareAndSet(false, true)) {
                    OperationalMetricsClient.recordAdImpression(appContext, adapterClass)
                }
            }

            override fun onAdDismissedFullScreenContent() {
                showingAd = false
                preload()
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post {
                    if (earned) {
                        onEarnedReward()
                    } else {
                        com.pp.payspeak.core.analytics.ActionAnalyticsTracker.track(
                            appContext,
                            com.pp.payspeak.core.analytics.ActionAnalyticsTracker.EV_AD_DISMISS_NO_REWARD
                        )
                        onDismissedWithoutReward()
                    }
                }
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                showingAd = false
                preload()
                DebugLogger.logParserDecision(TAG, false, "rewarded_show_err_${adError.code}")
                OperationalMetricsClient.recordAdLoadFailed(
                    context = appContext,
                    failStage = "show",
                    failCode = "err_${adError.code}",
                    netType = detectNetType()
                )
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post { onUnavailable() }
            }
        }

        runCatching {
            ad.show(activity) {
                earned = true
                DebugLogger.logParserDecision(TAG, true, "rewarded_earned")
                OperationalMetricsClient.recordAdRewardEarned(appContext, adapterClass)
            }
        }.onFailure { err ->
            showingAd = false
            preload()
            DebugLogger.logError(TAG, "ad.show() failed", err)
            if (finished.compareAndSet(false, true)) {
                mainHandler.post { onUnavailable() }
            }
        }
    }
}
