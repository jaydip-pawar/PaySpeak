package com.pp.payspeak.utils

/**
 * Centralized feature flag gate for PaySpeak Pro.
 *
 * Currently `PRO_PAYWALL_ENFORCED = false` so ALL Pro merchant features (7 studio voices,
 * 4 voice styles per language, custom chimes, monthly/yearly analytics, CSV/WhatsApp exports,
 * shop quiet hours, minimum announcement amount filter, custom shop name prefix, and 1-tap
 * daily closing voice summary) are unlocked for everyone during early rollout.
 *
 * Flipping `PRO_PAYWALL_ENFORCED = true` later seamlessly gates these features behind an
 * active Google Play subscription or Daily Ad Free Pass without restructuring any screens.
 */
object FeatureFlags {
    const val PRO_PAYWALL_ENFORCED = false

    fun hasProAccess(prefs: PreferenceManager): Boolean =
        !PRO_PAYWALL_ENFORCED || prefs.isProActive()
}
