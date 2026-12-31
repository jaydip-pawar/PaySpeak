package com.pp.payspeak.core.backup

import com.pp.payspeak.core.language.CurrencyFormatter
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.core.utils.MiniJson
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.utils.PreferenceManager

data class MerchantSettingsSnapshot(
    val voiceLanguageCode: String = "en",
    val appLanguageCode: String = "en",
    val announcementModeId: String = AnnouncementMode.CREDIT_ONLY.id,
    val ttsSpeed: Float = 1.0f,
    val voiceVolume: Int = 85,
    val chimeId: String = ChimeSound.BELL.id,
    val soundStyleId: String = "natural",
    val speakInDnd: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val quietStartMin: Int = 22 * 60,
    val quietEndMin: Int = 7 * 60,
    val minAnnounceRupees: Int = 0,
    val customShopName: String = "",
    val shopPincode: String = "",
    val shopCity: String = ""
)

data class ParsedMerchantBackup(
    val schemaVersion: Int,
    val exportedAtMs: Long,
    val settings: MerchantSettingsSnapshot?,
    val payments: List<AnnouncedPayment>
)

data class RestoreSummary(
    val restoredPayments: Int,
    val skippedDuplicates: Int,
    val restoredSettings: Boolean
)

/**
 * Zero-login, offline-first JSON backup & restore serializer for merchant history and settings.
 * Strictly excludes tamper-proof free-pass clocks, Pro purchase state, anonymous install IDs,
 * and Shop Staff relay bearer tokens so backups are completely safe to save on Google Drive or share.
 */
object MerchantBackupManager {

    const val SCHEMA_VERSION = 1
    private const val MAX_RESTORE_PAYMENTS = 25_000

    fun captureSettings(prefs: PreferenceManager): MerchantSettingsSnapshot = MerchantSettingsSnapshot(
        voiceLanguageCode = prefs.getLanguage().code,
        appLanguageCode = prefs.getAppLanguage().code,
        announcementModeId = prefs.getAnnouncementMode().id,
        ttsSpeed = prefs.getTTSSpeed(),
        voiceVolume = prefs.getVoiceVolume(),
        chimeId = prefs.getChimeSound().id,
        soundStyleId = "natural",
        speakInDnd = prefs.isSpeakInDndEnabled(),
        quietHoursEnabled = prefs.isQuietHoursEnabled(),
        quietStartMin = prefs.getQuietHoursStartMinutes(),
        quietEndMin = prefs.getQuietHoursEndMinutes(),
        minAnnounceRupees = prefs.getMinAnnouncementAmountRupees(),
        customShopName = prefs.getCustomShopName(),
        shopPincode = prefs.getShopPincode(),
        shopCity = prefs.getShopCity()
    )

    fun applySettings(prefs: PreferenceManager, snapshot: MerchantSettingsSnapshot) {
        Language.entries.firstOrNull { it.code == snapshot.voiceLanguageCode }?.let { prefs.setLanguage(it) }
        Language.entries.firstOrNull { it.code == snapshot.appLanguageCode }?.let { prefs.setAppLanguage(it) }
        prefs.setAnnouncementMode(AnnouncementMode.fromId(snapshot.announcementModeId))
        prefs.setTTSSpeed(snapshot.ttsSpeed)
        prefs.setVoiceVolume(snapshot.voiceVolume)
        prefs.setChimeSound(ChimeSound.fromId(snapshot.chimeId))
        prefs.setSpeakInDndEnabled(snapshot.speakInDnd)
        prefs.setQuietHoursEnabled(snapshot.quietHoursEnabled)
        prefs.setQuietHoursStartMinutes(snapshot.quietStartMin)
        prefs.setQuietHoursEndMinutes(snapshot.quietEndMin)
        prefs.setMinAnnouncementAmountRupees(snapshot.minAnnounceRupees)
        // Preserve already-approved active shop names on restore (e.g., same-phone backup restore);
        // ShopNameRepository.syncStatus() restores approved clips authoritatively when online.
        val restoredShopName = snapshot.customShopName.trim().take(40)
        if (restoredShopName.isNotEmpty() &&
            !(prefs.isCustomShopNameActive() && restoredShopName == prefs.getCustomShopName())
        ) {
            prefs.setCustomShopName(restoredShopName)
        }
        prefs.setShopPincode(snapshot.shopPincode)
        prefs.setShopCity(snapshot.shopCity)
    }

    /** Pure-Kotlin JSON serializer (JVM-testable without org.json Android stub issues). */
    fun buildBackupJson(
        payments: List<AnnouncedPayment>,
        settings: MerchantSettingsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val esc = MiniJson::escape
        return buildString(capacity = 512 + payments.size * 180) {
            append('{')
            append("\"format\":\"payspeak_backup\",")
            append("\"schemaVersion\":").append(SCHEMA_VERSION).append(',')
            append("\"exportedAtMs\":").append(exportedAtMs).append(',')
            append("\"settings\":{")
            append("\"voiceLanguageCode\":\"").append(esc(settings.voiceLanguageCode)).append("\",")
            append("\"appLanguageCode\":\"").append(esc(settings.appLanguageCode)).append("\",")
            append("\"announcementModeId\":\"").append(esc(settings.announcementModeId)).append("\",")
            append("\"ttsSpeed\":").append(settings.ttsSpeed).append(',')
            append("\"voiceVolume\":").append(settings.voiceVolume).append(',')
            append("\"chimeId\":\"").append(esc(settings.chimeId)).append("\",")
            append("\"soundStyleId\":\"").append(esc(settings.soundStyleId)).append("\",")
            append("\"speakInDnd\":").append(settings.speakInDnd).append(',')
            append("\"quietHoursEnabled\":").append(settings.quietHoursEnabled).append(',')
            append("\"quietStartMin\":").append(settings.quietStartMin).append(',')
            append("\"quietEndMin\":").append(settings.quietEndMin).append(',')
            append("\"minAnnounceRupees\":").append(settings.minAnnounceRupees).append(',')
            append("\"customShopName\":\"").append(esc(settings.customShopName)).append("\",")
            append("\"shopPincode\":\"").append(esc(settings.shopPincode)).append("\",")
            append("\"shopCity\":\"").append(esc(settings.shopCity)).append("\"")
            append("},")
            append("\"payments\":[")
            payments.filter { !it.reportedFalse }.forEachIndexed { idx, p ->
                if (idx > 0) append(',')
                append('{')
                append("\"amount\":").append(p.amount).append(',')
                append("\"sender\":\"").append(esc(p.sender.take(60))).append("\",")
                append("\"appName\":\"").append(esc(p.appName.take(40))).append("\",")
                append("\"timestamp\":").append(p.timestamp).append(',')
                append("\"language\":\"").append(esc(p.language.take(8))).append("\",")
                append("\"source\":\"").append(esc(p.source.take(24))).append("\",")
                append("\"sourceIdentifier\":\"").append(esc(p.sourceIdentifier.take(80))).append("\",")
                append("\"transactionType\":\"").append(esc(p.resolvedType().name)).append("\",")
                append("\"sourcePackage\":\"").append(esc(p.sourcePackage.take(100))).append("\",")
                append("\"currency\":\"").append(esc(p.resolvedCurrency())).append("\"")
                append('}')
            }
            append("]}")
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseBackupJson(rawJson: String): ParsedMerchantBackup? {
        if (rawJson.isBlank()) return null
        val root = runCatching { MiniJson.parseObject(rawJson) }.getOrNull() ?: return null
        if ((root["format"] as? String) != "payspeak_backup") return null
        val schemaVersion = (root["schemaVersion"] as? Number)?.toInt() ?: return null
        if (schemaVersion <= 0 || schemaVersion > SCHEMA_VERSION + 2) return null
        val exportedAtMs = (root["exportedAtMs"] as? Number)?.toLong() ?: 0L

        val settingsMap = root["settings"] as? Map<String, Any?>
        val settings = settingsMap?.let { m ->
            MerchantSettingsSnapshot(
                voiceLanguageCode = (m["voiceLanguageCode"] as? String) ?: "en",
                appLanguageCode = (m["appLanguageCode"] as? String) ?: "en",
                announcementModeId = (m["announcementModeId"] as? String) ?: AnnouncementMode.CREDIT_ONLY.id,
                ttsSpeed = ((m["ttsSpeed"] as? Number)?.toFloat() ?: 1.0f).coerceIn(0.5f, 2.0f),
                voiceVolume = ((m["voiceVolume"] as? Number)?.toInt() ?: 85).coerceIn(0, 100),
                chimeId = (m["chimeId"] as? String) ?: ChimeSound.BELL.id,
                soundStyleId = (m["soundStyleId"] as? String) ?: "natural",
                speakInDnd = (m["speakInDnd"] as? Boolean) ?: false,
                quietHoursEnabled = (m["quietHoursEnabled"] as? Boolean) ?: false,
                quietStartMin = ((m["quietStartMin"] as? Number)?.toInt() ?: (22 * 60)).coerceIn(0, 1439),
                quietEndMin = ((m["quietEndMin"] as? Number)?.toInt() ?: (7 * 60)).coerceIn(0, 1439),
                minAnnounceRupees = ((m["minAnnounceRupees"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
                customShopName = ((m["customShopName"] as? String) ?: "").take(40),
                shopPincode = ((m["shopPincode"] as? String) ?: "").filter(Char::isDigit).take(10),
                shopCity = ((m["shopCity"] as? String) ?: "").take(48)
            )
        }

        val rawList = (root["payments"] as? List<Any?>).orEmpty()
        val parsedPayments = ArrayList<AnnouncedPayment>(minOf(rawList.size, MAX_RESTORE_PAYMENTS))
        for (item in rawList) {
            if (parsedPayments.size >= MAX_RESTORE_PAYMENTS) break
            val m = item as? Map<String, Any?> ?: continue
            val amount = (m["amount"] as? Number)?.toLong() ?: continue
            val ts = (m["timestamp"] as? Number)?.toLong() ?: continue
            if (amount <= 0L || ts <= 0L) continue
            parsedPayments.add(
                AnnouncedPayment(
                    amount = amount,
                    sender = ((m["sender"] as? String) ?: "Unknown").take(60),
                    appName = ((m["appName"] as? String) ?: "UNKNOWN").take(40),
                    timestamp = ts,
                    language = ((m["language"] as? String) ?: "en").take(8),
                    rawText = "",
                    source = ((m["source"] as? String) ?: "UNKNOWN").take(24),
                    sourceIdentifier = ((m["sourceIdentifier"] as? String) ?: "").take(80),
                    confidence = 1.0f,
                    modelVersion = "restored_backup",
                    reportedFalse = false,
                    transactionType = TransactionType.fromString(m["transactionType"] as? String).name,
                    sourcePackage = ((m["sourcePackage"] as? String) ?: "").take(100),
                    currency = CurrencyFormatter.normalizeCurrency(m["currency"] as? String)
                )
            )
        }

        return ParsedMerchantBackup(
            schemaVersion = schemaVersion,
            exportedAtMs = exportedAtMs,
            settings = settings,
            payments = parsedPayments
        )
    }

    /** Deduplicates [incoming] payments against [existing] using `(timestamp, amount, type, currency, appName)`. */
    fun filterNonDuplicatePayments(
        existing: List<AnnouncedPayment>,
        incoming: List<AnnouncedPayment>
    ): Pair<List<AnnouncedPayment>, Int> {
        val seen = HashSet<String>(existing.size + incoming.size)
        for (p in existing) {
            seen.add(dedupKey(p))
        }
        val toInsert = ArrayList<AnnouncedPayment>()
        var skipped = 0
        for (p in incoming) {
            val k = dedupKey(p)
            if (seen.add(k)) {
                toInsert.add(p)
            } else {
                skipped++
            }
        }
        return toInsert to skipped
    }

    private fun dedupKey(p: AnnouncedPayment): String =
        "${p.timestamp}|${p.amount}|${p.resolvedType().name}|${p.resolvedCurrency()}|${p.appName}"
}
