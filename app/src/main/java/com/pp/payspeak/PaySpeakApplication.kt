package com.pp.payspeak

import android.app.Application
import android.content.ComponentCallbacks2
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.speech.SpeechEngine
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.services.ModelSyncWorker
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.utils.AppLocaleHelper
import com.pp.payspeak.utils.ListenerHealthTracker
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PaySpeakApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Sync first-launch chosen language to Android 13+ LocaleManager before any Activity exists
        // so System Settings stays in sync with ZERO Activity recreate / #000000 flash.
        AppLocaleHelper.syncSystemLocaleIfNeeded(this)
        MotionExtensions.applySavedTheme(PreferenceManager(this))
        PaymentEventManager.dbWriteListener = { ok, errName ->
            ListenerHealthTracker.recordDbWrite(applicationContext, ok, errName)
        }
        // Preload OTA/bundled remote config, apps catalog, DB, ONNX NER, Neural Voice,
        // cold-start dedup ring, and stranded volume recovery in parallel off the main thread!
        appScope.launch {
            runCatching { ListenerHealthTracker.warmUp(applicationContext) }
            runCatching { SpeechEngine.recoverStrandedVolume(applicationContext) }
            runCatching {
                // Reclaim legacy ONNX voice packs, payspeak_voice_cache/, stale .zip.part, and
                // obsolete ner_* dirs locally on cold start (works offline & even if OEM blocks MY_PACKAGE_REPLACED).
                com.pp.payspeak.core.models.ModelDownloadManager.getInstance(applicationContext)
                    .cleanupObsoleteVoicePacks()
            }
            runCatching { PreferenceManager(applicationContext).removeLegacyVoicePreferences() }
            runCatching {
                com.pp.payspeak.core.ota.RemoteConfigManager.ensureLoaded(applicationContext)
                com.pp.payspeak.core.parser.AppCatalogRegistry.ensureLoaded(applicationContext)
            }
            runCatching {
                val db = PaySpeakDatabase.getInstance(applicationContext)
                PaymentEventManager(db).hydrateFromDatabaseIfNeeded()
            }
        }
        appScope.launch {
            runCatching { OnnxPaymentNerEngine.getInstance(applicationContext).warmUp() }
        }
        appScope.launch {
            runCatching { PaymentAnnouncerController.getInstance(applicationContext).warmUp() }
        }
        // Kick off OTA download of the Smart Payment Detector (ONNX NER) & active voice packs
        // as early as possible on launch, even before onboarding completes.
        runCatching {
            ModelSyncWorker.enqueueImmediate(this)
            ModelSyncWorker.schedulePeriodic(this)
            com.pp.payspeak.services.MerchantStatsUploadWorker.schedule(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            runCatching { PreferenceManager(this).isOnboardingCompleted() }.getOrDefault(false)
        ) {
            AppLocaleHelper.syncSystemLocaleIfNeeded(this)
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            runCatching { PaymentAnnouncerController.getInstance(applicationContext).trimMemory() }
        }
    }
}
