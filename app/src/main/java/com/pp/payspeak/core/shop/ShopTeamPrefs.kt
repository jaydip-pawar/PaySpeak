package com.pp.payspeak.core.shop

import android.content.Context
import android.content.SharedPreferences

enum class ShopRole {
    OWNER,
    WORKER
}

enum class WorkerScope(val apiValue: String) {
    VOICE_ONLY("VOICE_ONLY"),
    VOICE_AND_TODAY("VOICE_AND_TODAY");

    companion object {
        fun fromApi(raw: String?): WorkerScope =
            if (raw.equals("VOICE_AND_TODAY", ignoreCase = true)) VOICE_AND_TODAY else VOICE_ONLY
    }
}

data class OwnerShopState(
    val shopId: String,
    val shopName: String,
    val ownerToken: String,
    val relayEnabled: Boolean
) {
    val isProvisioned: Boolean get() = shopId.isNotBlank() && ownerToken.isNotBlank()
}

data class WorkerShopLink(
    val shopId: String,
    val shopName: String,
    val workerId: String,
    val workerName: String,
    val workerToken: String,
    val scope: WorkerScope,
    val lastEventSeq: Long,
    val onDutyEnabled: Boolean
) {
    val isLinked: Boolean get() = shopId.isNotBlank() && workerToken.isNotBlank()
}

/**
 * Dedicated local state store for Zero-Login Shop Owner & Worker accounts.
 * Requires zero Room database schema bump and stores zero customer PII.
 */
class ShopTeamPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getRole(): ShopRole =
        if (prefs.getString(KEY_ROLE, ShopRole.OWNER.name) == ShopRole.WORKER.name && isWorkerLinked()) {
            ShopRole.WORKER
        } else {
            ShopRole.OWNER
        }

    fun isWorkerMode(): Boolean = getRole() == ShopRole.WORKER

    fun isWorkerLinked(): Boolean =
        !prefs.getString(KEY_WORKER_SHOP_ID, null).isNullOrBlank() &&
            !prefs.getString(KEY_WORKER_TOKEN, null).isNullOrBlank()

    fun getOwnerState(): OwnerShopState = OwnerShopState(
        shopId = prefs.getString(KEY_OWNER_SHOP_ID, "").orEmpty(),
        shopName = prefs.getString(KEY_OWNER_SHOP_NAME, "").orEmpty(),
        ownerToken = prefs.getString(KEY_OWNER_TOKEN, "").orEmpty(),
        relayEnabled = prefs.getBoolean(KEY_OWNER_RELAY_ENABLED, false)
    )

    fun isOwnerRelayActive(): Boolean {
        if (isWorkerMode()) return false
        val owner = getOwnerState()
        return owner.isProvisioned && owner.relayEnabled
    }

    fun saveOwnerShop(shopId: String, shopName: String, ownerToken: String, enableRelay: Boolean = true) {
        prefs.edit()
            .putString(KEY_ROLE, ShopRole.OWNER.name)
            .putString(KEY_OWNER_SHOP_ID, shopId)
            .putString(KEY_OWNER_SHOP_NAME, shopName.trim().take(48))
            .putString(KEY_OWNER_TOKEN, ownerToken)
            .putBoolean(KEY_OWNER_RELAY_ENABLED, enableRelay)
            .apply()
    }

    fun setOwnerRelayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OWNER_RELAY_ENABLED, enabled).apply()
    }

    fun setOwnerShopName(name: String) {
        prefs.edit().putString(KEY_OWNER_SHOP_NAME, name.trim().take(48)).apply()
    }

    fun getWorkerLink(): WorkerShopLink? {
        val shopId = prefs.getString(KEY_WORKER_SHOP_ID, "").orEmpty()
        val token = prefs.getString(KEY_WORKER_TOKEN, "").orEmpty()
        if (shopId.isBlank() || token.isBlank()) return null
        return WorkerShopLink(
            shopId = shopId,
            shopName = prefs.getString(KEY_WORKER_SHOP_NAME, "").orEmpty().ifBlank { "My Shop" },
            workerId = prefs.getString(KEY_WORKER_ID, "").orEmpty(),
            workerName = prefs.getString(KEY_WORKER_NAME, "").orEmpty(),
            workerToken = token,
            scope = WorkerScope.fromApi(prefs.getString(KEY_WORKER_SCOPE, null)),
            lastEventSeq = prefs.getLong(KEY_WORKER_LAST_SEQ, 0L),
            onDutyEnabled = prefs.getBoolean(KEY_WORKER_ON_DUTY, false)
        )
    }

    fun saveWorkerLink(
        shopId: String,
        shopName: String,
        workerId: String,
        workerName: String,
        workerToken: String,
        scope: WorkerScope,
        initialSeq: Long
    ) {
        prefs.edit()
            .putString(KEY_ROLE, ShopRole.WORKER.name)
            .putString(KEY_WORKER_SHOP_ID, shopId)
            .putString(KEY_WORKER_SHOP_NAME, shopName.trim().take(48))
            .putString(KEY_WORKER_ID, workerId)
            .putString(KEY_WORKER_NAME, workerName.trim().take(40))
            .putString(KEY_WORKER_TOKEN, workerToken)
            .putString(KEY_WORKER_SCOPE, scope.apiValue)
            .putLong(KEY_WORKER_LAST_SEQ, initialSeq.coerceAtLeast(0L))
            .putBoolean(KEY_WORKER_ON_DUTY, true)
            .apply()
    }

    fun updateWorkerLastSeq(seq: Long) {
        val cur = prefs.getLong(KEY_WORKER_LAST_SEQ, 0L)
        if (seq > cur) {
            prefs.edit().putLong(KEY_WORKER_LAST_SEQ, seq).apply()
        }
    }

    fun updateWorkerScope(scope: WorkerScope) {
        prefs.edit().putString(KEY_WORKER_SCOPE, scope.apiValue).apply()
    }

    fun setWorkerOnDutyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WORKER_ON_DUTY, enabled).apply()
    }

    fun clearWorkerLink() {
        prefs.edit()
            .putString(KEY_ROLE, ShopRole.OWNER.name)
            .remove(KEY_WORKER_SHOP_ID)
            .remove(KEY_WORKER_SHOP_NAME)
            .remove(KEY_WORKER_ID)
            .remove(KEY_WORKER_NAME)
            .remove(KEY_WORKER_TOKEN)
            .remove(KEY_WORKER_SCOPE)
            .remove(KEY_WORKER_LAST_SEQ)
            .putBoolean(KEY_WORKER_ON_DUTY, false)
            .apply()
    }

    fun getFcmToken(): String = prefs.getString(KEY_FCM_TOKEN, "").orEmpty()

    fun setFcmToken(token: String) {
        prefs.edit().putString(KEY_FCM_TOKEN, token.trim()).apply()
    }

    companion object {
        private const val PREFS_NAME = "com.pp.payspeak.shop_team"
        private const val KEY_ROLE = "shop_role"
        private const val KEY_OWNER_SHOP_ID = "owner_shop_id"
        private const val KEY_OWNER_SHOP_NAME = "owner_shop_name"
        private const val KEY_OWNER_TOKEN = "owner_token"
        private const val KEY_OWNER_RELAY_ENABLED = "owner_relay_enabled"
        private const val KEY_WORKER_SHOP_ID = "worker_shop_id"
        private const val KEY_WORKER_SHOP_NAME = "worker_shop_name"
        private const val KEY_WORKER_ID = "worker_id"
        private const val KEY_WORKER_NAME = "worker_name"
        private const val KEY_WORKER_TOKEN = "worker_token"
        private const val KEY_WORKER_SCOPE = "worker_scope"
        private const val KEY_WORKER_LAST_SEQ = "worker_last_seq"
        private const val KEY_WORKER_ON_DUTY = "worker_on_duty"
        private const val KEY_FCM_TOKEN = "fcm_token"
    }
}
