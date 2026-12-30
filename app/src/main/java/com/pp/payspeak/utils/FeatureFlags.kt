package com.pp.payspeak.utils

/**
 * Centralized feature flag gate for PaySpeak Pro & Free Pass enforcement.
 *
 * - `PRO_PAYWALL_ENFORCED = true`: Pro merchant tools (Custom Shop Name closing voice alerts, Min Announcement
 *   Amount filter, Shop Quiet Hours, Monthly/Yearly Analytics & CSV/WhatsApp Exports, and Zero-Ads
 *   uninterrupted alerts) require an active Pro subscription (real Google Play Billing in release,
 *   plus Debug-only test checkout in debug builds for full end-to-end verification).
 * - `FREE_PASS_ENFORCED = true`: Non-Pro users activate & extend free voice alerts by watching
 *   1 short rewarded video (First time = 7 Days Free bonus, ongoing = +1 Day Free per video).
 *   (3-video mode can be re-enabled anytime via `PassTimeManager.ADS_PER_TOPUP = 3`.)
 * - `USE_SARVAM_VOICE_PACK_LANGS`: Languages served by pre-generated Sarvam Opus voice packs
 *   (`PSVP` v1). Other languages use PaySpeak's bundled/Cloudflare-hosted ONNX voice packs.
 * - `USE_DIRECT_BATTERY_POPUP`: Option B — triggers the native 1-tap
 *   `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dialog first on Play Store & Direct APK builds.
 *   To revert if Google Play rejects the declaration, flip this to `false` and remove
 *   `app/src/playStore/AndroidManifest.xml` (legacy App Info copy & voice clips stay intact).
 */
object FeatureFlags {
    const val PRO_PAYWALL_ENFORCED = true
    const val FREE_PASS_ENFORCED = true
    const val USE_DIRECT_BATTERY_POPUP = true

    val USE_SARVAM_VOICE_PACK_LANGS: Set<String> = setOf("mr", "hi", "gu", "en", "bn", "kn", "te")

    fun hasProAccess(prefs: PreferenceManager): Boolean =
        !PRO_PAYWALL_ENFORCED || prefs.isProActive()

    fun usesSarvamVoicePack(languageCode: String?): Boolean {
        if (languageCode.isNullOrBlank()) return false
        val base = languageCode.trim().lowercase(java.util.Locale.ROOT).substringBefore('-').substringBefore('_')
        return base in USE_SARVAM_VOICE_PACK_LANGS || (base == "mar" && "mr" in USE_SARVAM_VOICE_PACK_LANGS)
    }
}
