package com.pp.payspeak.core.ads

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.utils.DebugLogger
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "RewardedAdManager"

/**
 * High-fill Google Mobile Ads (AdMob + Open Bidding Mediation ready) Rewarded Video manager.
 *
 * - Strictly 100% voluntary opt-in per video (never auto-chains ads).
 * - Immediately preloads the next video upon dismissal so 3-dot top-ups flow smoothly.
 * - Uses official Google Test Rewarded Unit ID until `PAYSPEAK_ADMOB_REWARDED_ID` is configured.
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

    private val initialized = AtomicBoolean(false)
    @Volatile private var rewardedAd: RewardedAd? = null
    @Volatile private var isLoading = false

    fun initializeAndPreload() {
        if (initialized.compareAndSet(false, true)) {
            runCatching {
                MobileAds.initialize(appContext) {
                    preload()
                }
            }.onFailure {
                DebugLogger.logError(TAG, "MobileAds init failed", it)
            }
        } else {
            preload()
        }
    }

    fun isReady(): Boolean = rewardedAd != null

    fun preload(onReady: ((Boolean) -> Unit)? = null) {
        if (rewardedAd != null) {
            onReady?.invoke(true)
            return
        }
        if (isLoading) return
        isLoading = true

        val request = AdRequest.Builder().build()
        RewardedAd.load(
            appContext,
            BuildConfig.ADMOB_REWARDED_UNIT_ID,
            request,
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    isLoading = false
                    rewardedAd = ad
                    DebugLogger.logParserDecision(TAG, true, "rewarded_loaded")
                    onReady?.invoke(true)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    isLoading = false
                    rewardedAd = null
                    DebugLogger.logParserDecision(TAG, false, "rewarded_load_err_${error.code}")
                    onReady?.invoke(false)
                }
            }
        )
    }

    fun show(
        activity: Activity,
        onEarnedReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit
    ) {
        val ad = rewardedAd
        if (ad == null) {
            // Try one immediate load before reporting unavailable
            preload { loaded ->
                if (loaded && !activity.isFinishing && !activity.isDestroyed) {
                    activity.runOnUiThread {
                        showLoadedAd(activity, onEarnedReward, onDismissedWithoutReward, onUnavailable)
                    }
                } else {
                    activity.runOnUiThread { onUnavailable() }
                }
            }
            return
        }
        showLoadedAd(activity, onEarnedReward, onDismissedWithoutReward, onUnavailable)
    }

    private fun showLoadedAd(
        activity: Activity,
        onEarnedReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit
    ) {
        val ad = rewardedAd
        if (ad == null) {
            onUnavailable()
            return
        }
        var earned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                rewardedAd = null
                preload()
                if (earned) {
                    onEarnedReward()
                } else {
                    onDismissedWithoutReward()
                }
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                rewardedAd = null
                preload()
                DebugLogger.logParserDecision(TAG, false, "rewarded_show_err_${adError.code}")
                onUnavailable()
            }
        }
        ad.show(activity) {
            earned = true
            DebugLogger.logParserDecision(TAG, true, "rewarded_earned")
        }
    }
}
