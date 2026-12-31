package com.pp.payspeak.core.shopname

import org.json.JSONArray
import org.json.JSONObject

/**
 * Represents an approved, reusable Custom Shop / Business Name saved on the server and device.
 * Approved names are never deleted when a merchant requests a new name.
 */
data class SavedShopName(
    val nameKey: String,
    val displayName: String,
    val ending: ShopGreetingEnding,
    val version: Int = 1,
    val langsReady: Set<String> = emptySet(),
    val clipUrls: Map<String, String> = emptyMap(),
    val reviewedAt: Long = 0L
) {
    companion object {
        fun fromJson(obj: JSONObject?): SavedShopName? {
            if (obj == null) return null
            val key = obj.optString("name_key", "").trim()
            val name = obj.optString("display_name", "").trim()
            if (key.isBlank() || name.isBlank()) return null
            val langsArr = obj.optJSONArray("langs_ready")
            val langs = buildSet {
                if (langsArr != null) {
                    for (i in 0 until langsArr.length()) {
                        langsArr.optString(i).takeIf { it.length == 2 }?.let { add(it) }
                    }
                }
            }
            val urlsObj = obj.optJSONObject("clip_urls")
            val urls = buildMap {
                if (urlsObj != null) {
                    val it = urlsObj.keys()
                    while (it.hasNext()) {
                        val lang = it.next()
                        val url = urlsObj.optString(lang)
                        if (lang.length == 2 && url.startsWith("https://")) {
                            put(lang, url)
                        }
                    }
                }
            }
            return SavedShopName(
                nameKey = key,
                displayName = name,
                ending = ShopGreetingEnding.fromId(obj.optString("ending_id", "SHOP_VISIT")),
                version = obj.optInt("version", 1).coerceAtLeast(1),
                langsReady = langs,
                clipUrls = urls,
                reviewedAt = obj.optLong("reviewed_at", 0L)
            )
        }

        fun listFromJsonArray(arr: JSONArray?): List<SavedShopName> {
            if (arr == null) return emptyList()
            val out = mutableListOf<SavedShopName>()
            val seen = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val entry = fromJson(arr.optJSONObject(i)) ?: continue
                if (seen.add(entry.nameKey)) out.add(entry)
            }
            return out
        }

        fun listToStorageString(list: List<SavedShopName>): String {
            val enc = java.util.Base64.getEncoder()
            fun b64(s: String): String = enc.encodeToString(s.toByteArray(Charsets.UTF_8))
            return list.joinToString("\n") { entry ->
                val urlsEncoded = entry.clipUrls.entries
                    .sortedBy { it.key }
                    .joinToString(",") { "${it.key}=${b64(it.value)}" }
                listOf(
                    b64(entry.nameKey),
                    b64(entry.displayName),
                    b64(entry.ending.id),
                    entry.version.coerceAtLeast(1).toString(),
                    entry.langsReady.sorted().joinToString(","),
                    urlsEncoded,
                    entry.reviewedAt.toString()
                ).joinToString("|")
            }
        }

        fun listFromStorageString(raw: String?): List<SavedShopName> {
            if (raw.isNullOrBlank()) return emptyList()
            val dec = java.util.Base64.getDecoder()
            fun unb64(s: String): String = String(dec.decode(s), Charsets.UTF_8)
            val out = mutableListOf<SavedShopName>()
            val seen = mutableSetOf<String>()
            for (line in raw.lineSequence()) {
                if (line.isBlank()) continue
                val parts = line.split("|")
                if (parts.size < 7) continue
                val parsed = runCatching {
                    val key = unb64(parts[0]).trim()
                    val name = unb64(parts[1]).trim()
                    if (key.isBlank() || name.isBlank()) return@runCatching null
                    val ending = ShopGreetingEnding.fromId(unb64(parts[2]))
                    val version = parts[3].toIntOrNull()?.coerceAtLeast(1) ?: 1
                    val langs = parts[4].split(",").map { it.trim() }.filter { it.length == 2 }.toSet()
                    val urls = buildMap {
                        if (parts[5].isNotBlank()) {
                            for (pair in parts[5].split(",")) {
                                val eq = pair.indexOf('=')
                                if (eq <= 0) continue
                                val lang = pair.substring(0, eq).trim()
                                val url = unb64(pair.substring(eq + 1))
                                if (lang.length == 2 && url.startsWith("https://")) put(lang, url)
                            }
                        }
                    }
                    val reviewedAt = parts[6].toLongOrNull() ?: 0L
                    SavedShopName(key, name, ending, version, langs, urls, reviewedAt)
                }.getOrNull() ?: continue
                if (seen.add(parsed.nameKey)) out.add(parsed)
            }
            return out
        }
    }
}

enum class ShopNameSubmitAction {
    DISABLED_SAME_PENDING,
    DISABLED_SAME_ACTIVE,
    DISABLED_LIMIT_REACHED,
    SWITCH_EXISTING_SAVED,
    CONFIRM_REPLACE_PENDING,
    CONFIRM_NEW_KEEP_APPROVED,
    SUBMIT_DIRECT
}

/**
 * Pure decision matrix for the Custom Shop Name Submit button.
 *
 * Guarantees:
 * 1. Exact same name + ending as a PENDING request or active APPROVED name disables Submit.
 * 2. Changing text or ending while PENDING asks to confirm replacing the older pending request
 *    (reusing its monthly slot, so it stays allowed even if changesLeft == 0).
 * 3. Changing text or ending while an APPROVED name exists asks a distinct warning confirming
 *    the approved name stays saved for switching back anytime.
 * 4. Typing a different already-saved APPROVED name switches immediately with zero quota used.
 */
fun resolveShopNameSubmitAction(
    typedRawName: String,
    selectedEnding: ShopGreetingEnding,
    latestRequestStatus: String,
    latestRequestKey: String,
    activeApprovedKey: String,
    savedApprovedKeys: Set<String>,
    changesLeft: Int
): ShopNameSubmitAction {
    val cleanName = ShopGreetingEnding.sanitizeDisplayName(typedRawName)
    val typedKey = if (cleanName.length >= ShopGreetingEnding.MIN_NAME_LENGTH) {
        ShopGreetingEnding.computeNameKey(cleanName, selectedEnding)
    } else {
        ""
    }
    val hasPending = latestRequestStatus == "PENDING"
    val hasApproved = savedApprovedKeys.isNotEmpty() || activeApprovedKey.isNotBlank()

    if (hasPending && typedKey.isNotBlank() && typedKey == latestRequestKey) {
        return ShopNameSubmitAction.DISABLED_SAME_PENDING
    }
    if (hasPending) {
        return ShopNameSubmitAction.CONFIRM_REPLACE_PENDING
    }
    if (activeApprovedKey.isNotBlank() && typedKey.isNotBlank() && typedKey == activeApprovedKey) {
        return ShopNameSubmitAction.DISABLED_SAME_ACTIVE
    }
    if (typedKey.isNotBlank() && typedKey in savedApprovedKeys) {
        return ShopNameSubmitAction.SWITCH_EXISTING_SAVED
    }
    if (changesLeft <= 0) {
        return ShopNameSubmitAction.DISABLED_LIMIT_REACHED
    }
    if (hasApproved) {
        return ShopNameSubmitAction.CONFIRM_NEW_KEEP_APPROVED
    }
    return ShopNameSubmitAction.SUBMIT_DIRECT
}
