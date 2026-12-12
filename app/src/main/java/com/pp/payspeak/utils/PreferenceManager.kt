package com.pp.payspeak.utils

import android.content.Context
import android.content.SharedPreferences
import com.pp.payspeak.core.language.Language

class PreferenceManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("com.pp.payspeak.preferences", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_LANGUAGE = "language"
        private const val KEY_TTS_SPEED = "tts_speed"
        private const val KEY_VOICE_VOLUME = "voice_volume"
        private const val KEY_ANNOUNCE_SENDER = "announce_sender"
        private const val KEY_USE_ONNX_NER = "use_onnx_ner"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_IMPROVE_DETECTION = "improve_detection"
        private const val KEY_SETUP_DEFERRED = "setup_deferred"
        private const val KEY_SETUP_DEFERRED_AT = "setup_deferred_at"
        private const val KEY_CARD_SNOOZE_PREFIX = "card_snooze_"
        private const val KEY_INSTALL_ID = "anon_install_id"
        private const val KEY_CHIME_SOUND = "chime_sound"
        private const val KEY_SPEAKER_PREFIX = "voice_speaker_"
    }

    fun getLanguage(): Language {
        val languageCode = prefs.getString(KEY_LANGUAGE, "en") ?: "en"
        return Language.values().find { it.code == languageCode } ?: Language.ENGLISH
    }

    fun setLanguage(language: Language) {
        prefs.edit().putString(KEY_LANGUAGE, language.code).apply()
    }

    fun getTTSSpeed(): Float = prefs.getFloat(KEY_TTS_SPEED, 1.0f).coerceIn(0.5f, 2.0f)
    fun setTTSSpeed(speed: Float) { prefs.edit().putFloat(KEY_TTS_SPEED, speed.coerceIn(0.5f, 2.0f)).apply() }

    fun getVoiceVolume(): Int = prefs.getInt(KEY_VOICE_VOLUME, 80).coerceIn(0, 100)
    fun setVoiceVolume(volume: Int) { prefs.edit().putInt(KEY_VOICE_VOLUME, volume.coerceIn(0, 100)).apply() }

    fun isAnnounceSenderEnabled(): Boolean = prefs.getBoolean(KEY_ANNOUNCE_SENDER, true)
    fun setAnnounceSenderEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_ANNOUNCE_SENDER, enabled).apply() }

    fun isUseOnnxNerEnabled(): Boolean = prefs.getBoolean(KEY_USE_ONNX_NER, true)
    fun setUseOnnxNerEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_USE_ONNX_NER, enabled).apply() }

    fun getChimeSound(): com.pp.payspeak.core.speech.ChimeSound =
        com.pp.payspeak.core.speech.ChimeSound.fromId(prefs.getString(KEY_CHIME_SOUND, "bell"))

    fun setChimeSound(chime: com.pp.payspeak.core.speech.ChimeSound) {
        prefs.edit().putString(KEY_CHIME_SOUND, chime.id).apply()
    }

    fun getVoiceSpeaker(languageCode: String): String? =
        prefs.getString(KEY_SPEAKER_PREFIX + languageCode.lowercase(), null)?.takeIf { it.isNotBlank() }

    fun setVoiceSpeaker(languageCode: String, speakerKey: String) {
        prefs.edit().putString(KEY_SPEAKER_PREFIX + languageCode.lowercase(), speakerKey).apply()
    }

    /** Random opaque per-install UUID used strictly for report deduplication (never PII). */
    fun getOrCreateAnonymousInstallId(): String {
        val existing = prefs.getString(KEY_INSTALL_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(KEY_INSTALL_ID, generated).apply()
        return generated
    }

    fun isOnboardingCompleted(): Boolean = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
    fun setOnboardingCompleted(completed: Boolean) { prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply() }

    fun isSetupCompleted(): Boolean = prefs.getBoolean(KEY_SETUP_COMPLETED, false)
    fun setSetupCompleted(completed: Boolean) { prefs.edit().putBoolean(KEY_SETUP_COMPLETED, completed).apply() }

    fun isImproveDetectionEnabled(): Boolean = prefs.getBoolean(KEY_IMPROVE_DETECTION, true)
    fun setImproveDetectionEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_IMPROVE_DETECTION, enabled).apply() }

    fun isSetupDeferred(): Boolean = prefs.getBoolean(KEY_SETUP_DEFERRED, false)
    fun setSetupDeferred(deferred: Boolean) {
        prefs.edit()
            .putBoolean(KEY_SETUP_DEFERRED, deferred)
            .putLong(KEY_SETUP_DEFERRED_AT, if (deferred) System.currentTimeMillis() else 0L)
            .apply()
    }
    fun getSetupDeferredAt(): Long = prefs.getLong(KEY_SETUP_DEFERRED_AT, 0L)

    fun setCardSnoozedUntil(key: String, untilMs: Long) {
        prefs.edit().putLong(KEY_CARD_SNOOZE_PREFIX + key, untilMs).apply()
    }
    fun getCardSnoozedUntil(key: String): Long = prefs.getLong(KEY_CARD_SNOOZE_PREFIX + key, 0L)

    fun clearAll() { prefs.edit().clear().apply() }
}
