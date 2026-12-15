package com.pp.payspeak.utils

/**
 * Centralized feature flag gate for PaySpeak Pro & Free Pass enforcement.
 *
 * - `PRO_PAYWALL_ENFORCED = true`: Pro merchant tools (Shop Name voice prefix, Min Announcement
 *   Amount filter, Shop Quiet Hours, Monthly/Yearly Analytics & CSV/WhatsApp Exports, and Zero-Ads
 *   uninterrupted alerts) require an active Pro subscription (real Google Play Billing in release,
 *   plus Debug-only test checkout in debug builds for full end-to-end verification).
 * - `FREE_PASS_ENFORCED = true`: Non-Pro users activate & extend free voice alerts by watching
 *   1 short rewarded video (First time = 7 Days Free bonus, ongoing = +1 Day Free per video).
 *   (3-video mode can be re-enabled anytime via `PassTimeManager.ADS_PER_TOPUP = 3`.)
 */
object FeatureFlags {
    const val PRO_PAYWALL_ENFORCED = true
    const val FREE_PASS_ENFORCED = true

    fun hasProAccess(prefs: PreferenceManager): Boolean =
        !PRO_PAYWALL_ENFORCED || prefs.isProActive()
}
