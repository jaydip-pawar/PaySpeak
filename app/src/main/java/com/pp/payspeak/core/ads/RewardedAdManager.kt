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
import com.pp.payspeak.utils.DebugLogger
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "RewardedAdManager"
private const val AD_LOAD_TIMEOUT_MS = 12_000L

/**
 * High-fill Google Mobile Ads (AdMob + Open Bidding Mediation ready) Rewarded Video manager.
 *
 * Reliability guarantees:
 * - Strictly 100% voluntary opt-in per video advertisement (never auto-chains ads).
 * - Queues all `onReady` waiters while an ad load is already in flight (fixes stuck-grey button
 *   after dismissing a prior ad via the Back button while the next ad is preloading!).
 * - Supports explicit cancellation (on Back press or Fragment view destroy) and cleans up timed-out
 *   waiters immediately with zero `Activity` memory leaks.
 * - Guards against re-entrant `show()` calls, synchronous SDK load exceptions, and dropped callbacks.
 * - Never exposes raw AdError codes or technical details in user-facing UI.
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
    private val pendingReadyCallbacks = mutableListOf<(Boolean) -> Unit>()

    @Volatile private var rewardedAd: RewardedAd? = null
    @Volatile private var isLoadingFlag = false
    @Volatile private var showingAd = false

    fun initializeAndPreload() {
        if (initialized.compareAndSet(false, true)) {
            runCatching {
                MobileAds.initialize(appContext) {
                    preload()
                }
            }.onFailure {
                initialized.set(false)
                DebugLogger.logError(TAG, "MobileAds init failed", it)
            }
        } else {
            preload()
        }
    }

    fun isReady(): Boolean = rewardedAd != null

    fun isLoading(): Boolean = isLoadingFlag

    fun isShowingAd(): Boolean = showingAd

    fun preload(onReady: ((Boolean) -> Unit)? = null) {
        val generation: Long
        synchronized(loadLock) {
            if (rewardedAd != null) {
                if (onReady != null) {
                    mainHandler.post { onReady(true) }
                }
                return
            }
            if (onReady != null) {
                pendingReadyCallbacks.add(onReady)
            }
            if (isLoadingFlag) {
                return
            }
            isLoadingFlag = true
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
                                    isLoadingFlag = false
                                }
                                rewardedAd = ad
                                waiters = ArrayList(pendingReadyCallbacks)
                                pendingReadyCallbacks.clear()
                            }
                            DebugLogger.logParserDecision(TAG, true, "rewarded_loaded")
                            waiters.forEach { cb -> runCatching { cb(true) } }
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            val waiters: List<(Boolean) -> Unit>
                            synchronized(loadLock) {
                                if (loadGenSeq.get() == generation) {
                                    isLoadingFlag = false
                                }
                                waiters = ArrayList(pendingReadyCallbacks)
                                pendingReadyCallbacks.clear()
                            }
                            DebugLogger.logParserDecision(TAG, false, "rewarded_load_err_${error.code}")
                            waiters.forEach { cb -> runCatching { cb(false) } }
                        }
                    }
                )
            } catch (t: Throwable) {
                val waiters: List<(Boolean) -> Unit>
                synchronized(loadLock) {
                    if (loadGenSeq.get() == generation) {
                        isLoadingFlag = false
                    }
                    waiters = ArrayList(pendingReadyCallbacks)
                    pendingReadyCallbacks.clear()
                }
                DebugLogger.logError(TAG, "RewardedAd.load threw synchronously", t)
                waiters.forEach { cb -> runCatching { cb(false) } }
            }
        }
    }

    /**
     * Shows a ready Rewarded Ad or attaches to an in-flight/new load with a 12-second timeout.
     * Returns a cancellable lambda that detaches this UI waiter cleanly (e.g. on Back press or
     * Fragment `onDestroyView`) so a late load never pops over another tab or leaks `Activity`.
     */
    fun show(
        activity: Activity,
        onEarnedReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit
    ): () -> Unit {
        if (showingAd) {
            return {}
        }

        val readyAd = synchronized(loadLock) { rewardedAd }
        if (readyAd != null) {
            showLoadedAd(activity, onEarnedReward, onDismissedWithoutReward, onUnavailable)
            return {}
        }

        val activityRef = WeakReference(activity)
        val resolved = AtomicBoolean(false)
        lateinit var waiter: (Boolean) -> Unit

        val timeoutTask = Runnable {
            if (resolved.compareAndSet(false, true)) {
                synchronized(loadLock) {
                    pendingReadyCallbacks.remove(waiter)
                    // If SDK silently dropped the callback and nobody else is waiting, unblock future loads
                    if (pendingReadyCallbacks.isEmpty() && rewardedAd == null) {
                        isLoadingFlag = false
                    }
                }
                DebugLogger.logParserDecision(TAG, false, "rewarded_load_timeout")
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
                synchronized(loadLock) {
                    pendingReadyCallbacks.remove(waiter)
                }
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
            val current = rewardedAd
            if (current != null) {
                rewardedAd = null
            }
            current
        }
        if (ad == null) {
            onUnavailable()
            return
        }
        var earned = false
        val finished = AtomicBoolean(false)
        showingAd = true

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                showingAd = false
                preload()
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post {
                    if (earned) {
                        onEarnedReward()
                    } else {
                        onDismissedWithoutReward()
                    }
                }
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                showingAd = false
                preload()
                DebugLogger.logParserDecision(TAG, false, "rewarded_show_err_${adError.code}")
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post { onUnavailable() }
            }
        }

        runCatching {
            ad.show(activity) {
                earned = true
                DebugLogger.logParserDecision(TAG, true, "rewarded_earned")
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
