package com.pp.payspeak.core.parser

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.utils.MiniJson
import com.pp.payspeak.model.PaymentApp
import java.util.Locale
import kotlin.math.abs

data class CatalogPackageEntry(
    val packagePrefix: String,
    val displayName: String,
    val brandColorHex: String,
    val monogram: String,
    val category: String = "UPI",
    val iconSlug: String = ""
)

data class CatalogBankEntry(
    val id: String,
    val displayName: String,
    val shortName: String,
    val brandColorHex: String,
    val monogram: String,
    val codes: List<String>,
    val iconSlug: String = ""
)

data class ResolvedAppBrand(
    val displayName: String,
    val brandColorHex: String,
    val monogram: String,
    val matchedPackage: String = "",
    val iconSlug: String = ""
)

/**
 * Universal UPI & Bank App Registry backed by:
 * 1. OTA-updatable `apps_catalog.json` (synced from Cloudflare R2, with bundled asset default)
 * 2. Live Android `PackageManager` discovery of ALL installed `upi://pay` handler apps (Play-safe `<queries>`)
 * 3. Strict anti-spoof denylist + safe banking package classifier so ANY Indian UPI or Bank app
 *    works automatically while blocking chat, SMS, email, browser, social, and gaming apps.
 */
object AppCatalogRegistry {

    private const val BUNDLED_ASSET_NAME = "apps_catalog_default.json"
    private const val UPI_DISCOVERY_TTL_MS = 15L * 60_000L

    private val lock = Any()
    @Volatile private var loaded = false
    @Volatile private var catalogVersion: String = "bundled"
    @Volatile private var iconsBaseUrl: String = ""
    @Volatile private var iconsEnabled: Boolean = false
    @Volatile private var iconsVersion: Int = 1
    private val safeIconSlugRe = Regex("^[a-z0-9_-]{1,48}$")
    @Volatile private var packageEntries: List<CatalogPackageEntry> = emptyList()
    @Volatile private var bankEntries: List<CatalogBankEntry> = emptyList()
    @Volatile private var bankCodeLookup: Map<String, CatalogBankEntry> = emptyMap()
    @Volatile private var bankCodesSortedDesc: List<Pair<String, CatalogBankEntry>> = emptyList()
    private val dynamicEligibilityCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    @Volatile private var discoveredUpiPackages: Set<String> = emptySet()
    @Volatile private var lastUpiDiscoveryMs: Long = 0L

    private val FALLBACK_PALETTE = listOf(
        "#1A73E8", "#007A53", "#5B4CE2", "#0891B2",
        "#B45309", "#9333EA", "#BE123C", "#0F766E"
    )

    // Strict anti-spoof blocklist: NEVER accept arbitrary notifications from chat, SMS, email,
    // browser, social, video, gaming, or system UI apps via the dynamic universal classifier.
    // (WhatsApp is handled separately by PackageAppMapper + NotificationListenerServiceImpl's
    // strict anti-spoof validator.)
    private val BLOCKED_EXACT_OR_PREFIX = listOf(
        "com.pp.payspeak",
        "com.whatsapp",
        "org.telegram",
        "org.thoughtcrime.securesms",
        "com.facebook",
        "com.instagram",
        "com.snapchat",
        "com.discord",
        "com.Slack",
        "com.microsoft.teams",
        "com.viber",
        "jp.naver.line",
        "com.tencent.mm",
        "com.truecaller",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "com.android.messaging",
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.yahoo.mobile.client.android.mail",
        "ch.protonmail",
        "com.android.chrome",
        "org.mozilla.firefox",
        "com.microsoft.emmx",
        "com.opera",
        "com.brave.browser",
        "com.sec.android.app.sbrowser",
        "com.google.android.youtube",
        "com.twitter.android",
        "com.reddit.frontpage",
        "com.linkedin.android",
        "in.mohalla.sharechat",
        "com.android.systemui",
        "com.android.settings",
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.phone",
        "com.android.dialer",
        "com.google.android.dialer"
    )

    private val BLOCKED_SUBSTRING_KEYWORDS = listOf(
        "messenger", "telegram", "instagram", "facebook", "snapchat", "discord",
        "twitter", "reddit", "youtube", "tiktok", "rummy", "poker", "ludo",
        "dream11", "fantasy", "casino", "betting", "teenpatti", "browser",
        "chrome", "firefox", "gmail", "outlook", "launcher", "keyboard", "inputmethod"
    )

    private val BLOCKED_EXACT_SEGMENTS = listOf(
        "chat", "sms", "mms", "mail", "email", "opera", "signal", "slack",
        "game", "gaming", "news", "weather", "music", "video", "camera",
        "gallery", "clock", "calendar", "calculator", "notes"
    )

    private val BANK_OR_UPI_PACKAGE_RE = Regex(
        """(?:^|[._])(?:upi|bhim|bank|bnk|mbanking|mbank|mconnect|imobile|netbanking|mobilebanking|gramin|grameen|sahakari|coopbank|sfb|payzapp|bharatpe|soundbox|finserv|paymentsbank|merchantpay|psp)(?:$|[._\d])""",
        RegexOption.IGNORE_CASE
    )

    private val BANK_LABEL_RE = Regex(
        """\b(?:bank|upi|bhim|pay|finserv|sahakari|gramin|grameen|co-?op|payments?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val DLT_HEADER_SPLIT_RE = Regex("""^[A-Za-z]{2}[-:\s]+([A-Za-z0-9]{3,12})(?:[-:\s]+[A-Za-z])?$""")

    fun getCatalogVersion(): String = catalogVersion

    fun ensureLoaded(context: Context) {
        if (loaded) return
        reload(context)
    }

    fun reload(context: Context) {
        val appCtx = context.applicationContext
        val otaFile = runCatching { ModelDownloadManager.getInstance(appCtx).getAppsCatalogFile() }.getOrNull()
        val otaText = if (otaFile != null && otaFile.isFile && otaFile.length() > 0L) {
            runCatching { otaFile.readText() }.getOrNull()
        } else {
            null
        }
        val bundledText = runCatching {
            appCtx.assets.open(BUNDLED_ASSET_NAME).bufferedReader().use { it.readText() }
        }.getOrNull()

        val otaVer = otaText?.let { peekNumericVersion(it) } ?: -1
        val bundledVer = bundledText?.let { peekNumericVersion(it) } ?: -1
        val chosen = when {
            !otaText.isNullOrBlank() && !bundledText.isNullOrBlank() ->
                if (bundledVer > otaVer) listOf(bundledText, otaText) else listOf(otaText, bundledText)
            !otaText.isNullOrBlank() -> listOf(otaText)
            !bundledText.isNullOrBlank() -> listOf(bundledText)
            else -> emptyList()
        }
        var parsedAny = false
        for (candidate in chosen) {
            if (loadFromJsonString(candidate)) {
                parsedAny = true
                break
            }
        }
        if (!parsedAny) {
            loaded = true
        }
        refreshInstalledUpiPackages(appCtx, force = true)
    }

    private fun peekNumericVersion(rawJson: String): Int = runCatching {
        val root = MiniJson.parseObject(rawJson) ?: return -1
        com.pp.payspeak.core.ota.RemoteConfigParser.parseNumericVersion(root["version"])
    }.getOrDefault(-1)

    /** Pure JVM entrypoint for loading & unit-testing the catalog JSON directly. */
    @Suppress("UNCHECKED_CAST")
    fun loadFromJsonString(rawJson: String): Boolean {
        return runCatching {
            val root = MiniJson.parseObject(rawJson) ?: return false
            val version = (root["version"] as? String)?.trim().orEmpty().ifBlank { "v1" }
            val rawBaseUrl = (root["icons_base_url"] as? String)?.trim().orEmpty()
            val parsedBaseUrl = if (rawBaseUrl.startsWith("https://", ignoreCase = true)) {
                if (rawBaseUrl.endsWith("/")) rawBaseUrl else "$rawBaseUrl/"
            } else {
                ""
            }
            val parsedIconsEnabled = (root["icons_enabled"] as? Boolean) ?: parsedBaseUrl.isNotEmpty()
            val parsedIconsVersion = com.pp.payspeak.core.ota.RemoteConfigParser
                .parseNumericVersion(root["icons_version"])
                .coerceAtLeast(1)
            val pkgs = mutableListOf<CatalogPackageEntry>()
            val pkgsObj = root["packages"] as? Map<String, Any?>
            if (pkgsObj != null) {
                for ((rawPkg, rawVal) in pkgsObj) {
                    val pkg = rawPkg.trim()
                    val item = rawVal as? Map<String, Any?> ?: continue
                    val name = (item["name"] as? String)?.trim().orEmpty()
                    if (pkg.isEmpty() || name.isEmpty()) continue
                    val rawIcon = (item["icon"] as? String)?.trim()?.lowercase(Locale.US).orEmpty()
                    val iconSlug = if (safeIconSlugRe.matches(rawIcon)) rawIcon else ""
                    pkgs.add(
                        CatalogPackageEntry(
                            packagePrefix = pkg,
                            displayName = name,
                            brandColorHex = sanitizeHex((item["color"] as? String).orEmpty().ifBlank { "#007A53" }),
                            monogram = (item["mono"] as? String)?.trim().orEmpty().ifEmpty { deriveMonogram(name) },
                            category = (item["category"] as? String).orEmpty().ifBlank { "UPI" }.uppercase(Locale.US),
                            iconSlug = iconSlug
                        )
                    )
                }
            }
            // Longest prefix first so `.merchant` / `.business` matches before base consumer package
            pkgs.sortByDescending { it.packagePrefix.length }

            val banks = mutableListOf<CatalogBankEntry>()
            val codeMap = HashMap<String, CatalogBankEntry>()
            val banksArr = root["banks"] as? List<Any?>
            if (banksArr != null) {
                for (rawBank in banksArr) {
                    val item = rawBank as? Map<String, Any?> ?: continue
                    val id = (item["id"] as? String)?.trim().orEmpty()
                    val name = (item["name"] as? String)?.trim().orEmpty()
                    if (name.isEmpty()) continue
                    val shortName = (item["short"] as? String)?.trim().orEmpty().ifEmpty { name }
                    val color = sanitizeHex((item["color"] as? String).orEmpty().ifBlank { "#D97706" })
                    val mono = (item["mono"] as? String)?.trim().orEmpty().ifEmpty { deriveMonogram(shortName) }
                    val rawIcon = (item["icon"] as? String)?.trim()?.lowercase(Locale.US).orEmpty()
                    val iconSlug = if (safeIconSlugRe.matches(rawIcon)) rawIcon else ""
                    val codesArr = item["codes"] as? List<Any?>
                    val codes = mutableListOf<String>()
                    if (codesArr != null) {
                        for (rawCode in codesArr) {
                            val c = (rawCode as? String)?.trim()?.lowercase(Locale.US).orEmpty()
                            if (c.isNotEmpty()) codes.add(c)
                        }
                    }
                    val entry = CatalogBankEntry(
                        id = id.ifEmpty { shortName.lowercase(Locale.US) },
                        displayName = name,
                        shortName = shortName,
                        brandColorHex = color,
                        monogram = mono,
                        codes = codes,
                        iconSlug = iconSlug
                    )
                    banks.add(entry)
                    for (code in codes) {
                        codeMap.putIfAbsent(code, entry)
                    }
                }
            }

            synchronized(lock) {
                catalogVersion = version
                iconsBaseUrl = parsedBaseUrl
                iconsEnabled = parsedIconsEnabled
                iconsVersion = parsedIconsVersion
                packageEntries = pkgs
                bankEntries = banks
                bankCodeLookup = codeMap
                bankCodesSortedDesc = codeMap.entries
                    .filter { it.key.length >= 3 }
                    .sortedByDescending { it.key.length }
                    .map { it.key to it.value }
                dynamicEligibilityCache.clear()
                loaded = true
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Play-policy-compliant runtime discovery of ALL installed UPI apps on the phone via
     * `<queries><intent><action VIEW/><data scheme="upi"/></intent></queries>`.
     */
    fun refreshInstalledUpiPackages(context: Context, force: Boolean = false): Set<String> {
        val now = System.currentTimeMillis()
        if (!force && (now - lastUpiDiscoveryMs) < UPI_DISCOVERY_TTL_MS && discoveredUpiPackages.isNotEmpty()) {
            return discoveredUpiPackages
        }
        val discovered = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay"))
            val resolved = context.packageManager.queryIntentActivities(intent, 0)
            resolved.mapNotNull { it.activityInfo?.packageName?.trim()?.takeIf { p -> p.isNotEmpty() } }
                .filterNot { isBlockedNonPaymentPackage(it) }
                .toSet()
        }.getOrDefault(emptySet())
        synchronized(lock) {
            discoveredUpiPackages = discovered
            lastUpiDiscoveryMs = now
        }
        return discovered
    }

    fun isBlockedNonPaymentPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase(Locale.US)
        if (pkg.isEmpty()) return true
        val extraBlocked = com.pp.payspeak.core.ota.RemoteConfigManager.current().extraBlockedPackages
        for (prefix in extraBlocked) {
            if (pkg == prefix || pkg.startsWith("$prefix.")) return true
        }
        for (prefix in BLOCKED_EXACT_OR_PREFIX) {
            val p = prefix.lowercase(Locale.US)
            if (pkg == p || pkg.startsWith("$p.")) return true
        }
        val segments = pkg.split('.', '_', '-')
        if (segments.any { seg ->
            BLOCKED_EXACT_SEGMENTS.any { kw -> seg == kw } ||
                BLOCKED_SUBSTRING_KEYWORDS.any { kw -> kw in seg }
        }) {
            return true
        }
        return false
    }

    /**
     * Pure JVM-testable package eligibility check for dynamic/universal UPI & Bank apps.
     */
    fun isEligiblePackagePure(
        packageName: String,
        discoveredUpiSet: Set<String> = emptySet(),
        appLabel: String? = null,
        isSystemApp: Boolean = false
    ): Boolean {
        if (packageName.isBlank()) return false
        if (PackageAppMapper.isSupported(packageName)) return true
        if (isBlockedNonPaymentPackage(packageName)) return false
        val pkgLower = packageName.trim().lowercase(Locale.US)
        val extraAllowed = com.pp.payspeak.core.ota.RemoteConfigManager.current().extraAllowedPackages
        if (extraAllowed.any { pkgLower == it || pkgLower.startsWith("$it.") }) return true
        if (findPackageEntry(packageName) != null) return true
        if (packageName in discoveredUpiSet) return true
        if (isSystemApp) return false

        if (BANK_OR_UPI_PACKAGE_RE.containsMatchIn(packageName)) return true
        if (!appLabel.isNullOrBlank() && BANK_LABEL_RE.containsMatchIn(appLabel)) {
            val lowerLabel = appLabel.lowercase(Locale.US)
            if (BLOCKED_SUBSTRING_KEYWORDS.none { it in lowerLabel } &&
                BLOCKED_EXACT_SEGMENTS.none { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(lowerLabel) }
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Runtime Android universal eligibility check called by `NotificationListenerServiceImpl`.
     */
    fun isLoaded(): Boolean = loaded

    fun clearDynamicEligibilityCache() {
        dynamicEligibilityCache.clear()
    }

    fun isEligiblePaymentPackage(context: Context, packageName: String): Boolean {
        if (PackageAppMapper.isSupported(packageName)) return true
        if (isBlockedNonPaymentPackage(packageName)) return false
        val pkgLower = packageName.trim().lowercase(Locale.US)
        val extraAllowed = com.pp.payspeak.core.ota.RemoteConfigManager.current().extraAllowedPackages
        if (extraAllowed.any { pkgLower == it || pkgLower.startsWith("$it.") }) return true
        dynamicEligibilityCache[packageName]?.let { return it }

        ensureLoaded(context)
        if (findPackageEntry(packageName) != null) {
            dynamicEligibilityCache[packageName] = true
            return true
        }

        val upiSet = refreshInstalledUpiPackages(context)
        if (packageName in upiSet) {
            dynamicEligibilityCache[packageName] = true
            return true
        }

        val appInfo = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
        val isSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        val label = appInfo?.let { runCatching { context.packageManager.getApplicationLabel(it)?.toString() }.getOrNull() }
        val eligible = isEligiblePackagePure(
            packageName = packageName,
            discoveredUpiSet = upiSet,
            appLabel = label,
            isSystemApp = isSystem
        )
        if (dynamicEligibilityCache.size < 256) {
            dynamicEligibilityCache[packageName] = eligible
        }
        return eligible
    }

    fun findPackageEntry(packageName: String): CatalogPackageEntry? {
        if (packageName.isBlank()) return null
        val list = packageEntries
        return list.firstOrNull { entry ->
            val prefix = entry.packagePrefix
            if (prefix.endsWith('.')) {
                packageName.startsWith(prefix, ignoreCase = true)
            } else {
                packageName.equals(prefix, ignoreCase = true) ||
                    packageName.startsWith("$prefix.", ignoreCase = true)
            }
        }
    }

    fun findBankFromSmsOrText(sourceIdentifier: String, rawText: String = ""): CatalogBankEntry? {
        val lookup = bankCodeLookup
        if (lookup.isEmpty()) return null

        // 1. Exact TRAI DLT header code match (e.g. "VM-PNBSMS", "JX-HDFCBK-S", "AD-SBIBNK")
        val cleanId = sourceIdentifier.trim()
        if (cleanId.isNotEmpty()) {
            val headerCode = DLT_HEADER_SPLIT_RE.find(cleanId)?.groupValues?.getOrNull(1)
                ?: cleanId.replace(Regex("[^A-Za-z0-9]"), "")
            val codeLower = headerCode.lowercase(Locale.US)
            lookup[codeLower]?.let { return it }
            // Deterministic longest-first substring match so e.g. `uboi`/`jiobnk`/`paytmb` win over shorter codes
            for ((code, entry) in bankCodesSortedDesc) {
                if (codeLower.contains(code)) return entry
            }
        }

        // 2. Match explicit bank short/full name in SMS text (trailing "-PNB", "HDFC Bank", etc.)
        if (rawText.isNotBlank()) {
            val lowerText = rawText.lowercase(Locale.US)
            for (bank in bankEntries) {
                if (bank.displayName.length >= 5 && lowerText.contains(bank.displayName.lowercase(Locale.US))) {
                    return bank
                }
            }
            for (bank in bankEntries) {
                val shortLower = bank.shortName.lowercase(Locale.US)
                if (shortLower.length >= 3 &&
                    Regex("""(?<![a-z0-9])${Regex.escape(shortLower)}(?![a-z0-9])""").containsMatchIn(lowerText)
                ) {
                    return bank
                }
            }
        }
        return null
    }

    fun isRemoteIconsEnabled(): Boolean = iconsEnabled && iconsBaseUrl.startsWith("https://", ignoreCase = true)

    fun getIconsVersion(): Int = iconsVersion

    fun iconUrlForSlug(slug: String): String? {
        if (!isRemoteIconsEnabled()) return null
        val norm = slug.trim().lowercase(Locale.US)
        if (!safeIconSlugRe.matches(norm)) return null
        return "$iconsBaseUrl$norm.png?v=$iconsVersion"
    }

    /**
     * Resolves a brand purely by its human display name (for SupportedAppsActivity rows).
     * Exact matches win first, then longest contained name/short name.
     */
    fun resolveBrandByDisplayName(context: Context?, name: String): ResolvedAppBrand {
        if (context != null) ensureLoaded(context)
        val raw = name.trim()
        val norm = raw.lowercase(Locale.US)
        val stripped = raw.replace(Regex("""\([^)]*\)"""), "").trim().lowercase(Locale.US)

        // 1. Exact package display name
        packageEntries.firstOrNull {
            val dn = it.displayName.lowercase(Locale.US)
            dn == norm || dn == stripped
        }?.let { pkg ->
            return ResolvedAppBrand(
                displayName = pkg.displayName,
                brandColorHex = pkg.brandColorHex,
                monogram = pkg.monogram,
                matchedPackage = pkg.packagePrefix,
                iconSlug = pkg.iconSlug
            )
        }

        // 2. Exact bank display name or short name
        bankEntries.firstOrNull {
            val dn = it.displayName.lowercase(Locale.US)
            val sn = it.shortName.lowercase(Locale.US)
            dn == norm || sn == norm || dn == stripped || sn == stripped
        }?.let { bank ->
            return ResolvedAppBrand(
                displayName = bank.shortName,
                brandColorHex = bank.brandColorHex,
                monogram = bank.monogram,
                iconSlug = bank.iconSlug
            )
        }

        // 3. Multi-brand slash lists (legacy cached legal JSON) use generic payment emblem instead of picking a random longest name
        if (raw.count { it == '/' } >= 3) {
            return ResolvedAppBrand(
                displayName = raw,
                brandColorHex = "#0E4E53",
                monogram = "UP",
                iconSlug = "upi_generic"
            )
        }

        // 4. Longest matching package or bank entry inside directory label (e.g. "State Bank of India (SBI)")
        val pkgMatch = packageEntries
            .filter { it.displayName.length >= 3 && norm.contains(it.displayName.lowercase(Locale.US)) }
            .maxByOrNull { it.displayName.length }
        val bankMatch = bankEntries
            .flatMap { b -> listOf(b.displayName to b, b.shortName to b) }
            .filter { (lbl, _) -> lbl.length >= 3 && norm.contains(lbl.lowercase(Locale.US)) }
            .maxByOrNull { it.first.length }

        return when {
            bankMatch != null && (pkgMatch == null || bankMatch.first.length >= pkgMatch.displayName.length) -> {
                val b = bankMatch.second
                ResolvedAppBrand(b.shortName, b.brandColorHex, b.monogram, iconSlug = b.iconSlug)
            }
            pkgMatch != null -> {
                ResolvedAppBrand(pkgMatch.displayName, pkgMatch.brandColorHex, pkgMatch.monogram, pkgMatch.packagePrefix, pkgMatch.iconSlug)
            }
            else -> {
                ResolvedAppBrand(raw, deterministicColorHex(raw), deriveMonogram(raw))
            }
        }
    }

    /**
     * Resolves display name, brand color, and crisp 2-char monogram for ANY UPI app, Bank app,
     * Bank SMS sender, or Worker-relayed payment.
     */
    fun resolveBrand(
        context: Context?,
        appNameRaw: String,
        sourcePackage: String = "",
        sourceIdentifier: String = "",
        rawText: String = "",
        fallbackBankLabel: String = "Bank"
    ): ResolvedAppBrand {
        if (context != null) ensureLoaded(context)

        // 1. Exact/prefix match on Android package in OTA catalog
        if (sourcePackage.isNotBlank()) {
            findPackageEntry(sourcePackage)?.let { pkg ->
                return ResolvedAppBrand(
                    displayName = pkg.displayName,
                    brandColorHex = pkg.brandColorHex,
                    monogram = pkg.monogram,
                    matchedPackage = sourcePackage,
                    iconSlug = pkg.iconSlug
                )
            }
        }

        // 2. Bank match from DLT SMS header or SMS body (gives PNB / SBI / HDFC / Canara / AU SFB badges!)
        if (sourceIdentifier.isNotBlank() || rawText.isNotBlank()) {
            findBankFromSmsOrText(sourceIdentifier, rawText)?.let { bank ->
                return ResolvedAppBrand(
                    displayName = bank.shortName,
                    brandColorHex = bank.brandColorHex,
                    monogram = bank.monogram,
                    matchedPackage = sourcePackage,
                    iconSlug = bank.iconSlug
                )
            }
        }

        // 3. Installed app label via PackageManager ONLY when called off the UI thread (non-blocking)
        if (context != null &&
            sourcePackage.isNotBlank() &&
            "." in sourcePackage &&
            android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
        ) {
            val label = runCatching {
                val info = context.packageManager.getApplicationInfo(sourcePackage, 0)
                context.packageManager.getApplicationLabel(info)?.toString()?.trim()
            }.getOrNull()
            if (!label.isNullOrBlank()) {
                return ResolvedAppBrand(
                    displayName = label,
                    brandColorHex = deterministicColorHex(sourcePackage),
                    monogram = deriveMonogram(label),
                    matchedPackage = sourcePackage
                )
            }
        }

        // 4. Known PaymentApp enum mapping
        val normalizedRaw = appNameRaw.trim().uppercase(Locale.US).replace(Regex("[\\s-]+"), "_")
        val appEnum = runCatching { PaymentApp.valueOf(normalizedRaw) }
            .getOrDefault(PaymentApp.UNKNOWN)
        val primaryPkg = PackageAppMapper.primaryPackageFor(appEnum)
        if (primaryPkg != null) {
            findPackageEntry(primaryPkg)?.let { pkg ->
                return ResolvedAppBrand(
                    displayName = pkg.displayName,
                    brandColorHex = pkg.brandColorHex,
                    monogram = pkg.monogram,
                    matchedPackage = primaryPkg,
                    iconSlug = pkg.iconSlug
                )
            }
        }
        // 4b. When only a display name or underscore key exists (e.g. from Transactions Breakdown), match catalog directly
        if (appEnum == PaymentApp.UNKNOWN &&
            normalizedRaw.isNotEmpty() &&
            normalizedRaw != "UNKNOWN" &&
            normalizedRaw != "BANK_SMS"
        ) {
            val cleanedName = appNameRaw.replace('_', ' ').trim()
            val byName = resolveBrandByDisplayName(context = null, name = cleanedName)
            if (byName.iconSlug.isNotBlank()) {
                return byName
            }
        }

        val (hex, mono, name) = when (appEnum) {
            PaymentApp.PHONEPE, PaymentApp.PHONEPE_BUSINESS -> Triple("#5B4CE2", "Pe", "PhonePe")
            PaymentApp.GOOGLE_PAY, PaymentApp.GOOGLE_PAY_BUSINESS -> Triple("#2563EB", "GP", "Google Pay")
            PaymentApp.PAYTM, PaymentApp.PAYTM_BUSINESS -> Triple("#0891B2", "Pt", "Paytm")
            PaymentApp.WHATSAPP -> Triple("#10B981", "WA", "WhatsApp")
            PaymentApp.BHARATPE -> Triple("#0D9488", "Bp", "BharatPe")
            PaymentApp.BHIM -> Triple("#4338CA", "BH", "BHIM")
            PaymentApp.AMAZON_PAY -> Triple("#EA580C", "Az", "Amazon Pay")
            PaymentApp.CRED -> Triple("#1E293B", "CR", "CRED")
            PaymentApp.SUPER_MONEY -> Triple("#7C3AED", "SM", "super.money")
            PaymentApp.NAVI -> Triple("#16A34A", "Nv", "Navi")
            PaymentApp.MOBIKWIK -> Triple("#0284C7", "Mk", "MobiKwik")
            PaymentApp.AIRTEL_THANKS -> Triple("#DC2626", "Ai", "Airtel")
            PaymentApp.SBI_PAY -> Triple("#1D4ED8", "SB", "SBI")
            PaymentApp.HDFC_BANK -> Triple("#004C8F", "HD", "HDFC Bank")
            PaymentApp.ICICI_IMOBILE -> Triple("#EA580C", "IC", "ICICI Bank")
            PaymentApp.AXIS_PAY -> Triple("#97144D", "AX", "Axis Bank")
            PaymentApp.KOTAK_BANK -> Triple("#DC2626", "KT", "Kotak Bank")
            PaymentApp.BANK_SMS, PaymentApp.UNKNOWN -> Triple("#D97706", "₹", fallbackBankLabel)
            else -> Triple("#007A53", deriveMonogram(appEnum.name.replace('_', ' ')), appEnum.name.replace('_', ' '))
        }
        val fallbackIcon = when (appEnum) {
            PaymentApp.PHONEPE -> "phonepe"
            PaymentApp.PHONEPE_BUSINESS -> "phonepe_business"
            PaymentApp.GOOGLE_PAY -> "google_pay"
            PaymentApp.GOOGLE_PAY_BUSINESS -> "google_pay_business"
            PaymentApp.PAYTM -> "paytm"
            PaymentApp.PAYTM_BUSINESS -> "paytm_business"
            PaymentApp.WHATSAPP -> "whatsapp"
            PaymentApp.BHARATPE -> "bharatpe"
            PaymentApp.BHIM -> "bhim"
            PaymentApp.AMAZON_PAY -> "amazon_pay"
            PaymentApp.CRED -> "cred"
            PaymentApp.SUPER_MONEY -> "super_money"
            PaymentApp.NAVI -> "navi"
            PaymentApp.MOBIKWIK -> "mobikwik"
            PaymentApp.AIRTEL_THANKS -> "airtel_thanks"
            PaymentApp.SBI_PAY -> "sbi"
            PaymentApp.HDFC_BANK -> "hdfc"
            PaymentApp.ICICI_IMOBILE -> "icici"
            PaymentApp.AXIS_PAY -> "axis"
            PaymentApp.KOTAK_BANK -> "kotak"
            else -> ""
        }
        return ResolvedAppBrand(
            displayName = name,
            brandColorHex = hex,
            monogram = mono,
            matchedPackage = sourcePackage.ifBlank { primaryPkg.orEmpty() },
            iconSlug = fallbackIcon
        )
    }

    /**
     * Resolves a clean spoken app name for English announcements of newly discovered UPI/Bank apps
     * while preserving verified native-script pronunciations for all 7 languages.
     */
    fun resolveSpokenAppName(
        context: Context,
        appEnum: PaymentApp,
        sourcePackage: String,
        languageManager: LanguageManager
    ): String {
        val coreLocalized = languageManager.getAppNameInCurrentLanguage(appEnum.name)
        if (coreLocalized.isNotBlank()) return coreLocalized
        // For newly discovered/catalog apps without native-script pronunciation yet:
        // speak the clean brand name in English, and omit cleanly in Indic scripts to avoid garbled TTS!
        if (languageManager.getCurrentLanguage() == Language.ENGLISH && sourcePackage.isNotBlank()) {
            ensureLoaded(context)
            findPackageEntry(sourcePackage)?.displayName?.let { return it }
        }
        return ""
    }

    private fun sanitizeHex(raw: String): String {
        val t = raw.trim()
        return if (Regex("^#[0-9A-Fa-f]{6}$").matches(t)) t else "#007A53"
    }

    private fun deterministicColorHex(seed: String): String {
        val idx = abs(seed.hashCode()) % FALLBACK_PALETTE.size
        return FALLBACK_PALETTE[idx]
    }

    internal fun deriveMonogram(name: String): String {
        val words = name.trim().split(Regex("[\\s._-]+")).filter { it.isNotEmpty() }
        return when {
            words.size >= 2 -> "${words[0].first().uppercaseChar()}${words[1].first().uppercaseChar()}"
            words.size == 1 && words[0].length >= 2 -> words[0].take(2).replaceFirstChar { it.uppercaseChar() }
            words.size == 1 -> words[0].uppercase(Locale.US)
            else -> "₹"
        }
    }
}
