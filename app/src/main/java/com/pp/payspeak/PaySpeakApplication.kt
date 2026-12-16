package com.pp.payspeak

import android.app.Application
import com.pp.payspeak.services.ModelSyncWorker
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.launch

class PaySpeakApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        MotionExtensions.applySavedTheme(PreferenceManager(this))
        // Preload OTA/bundled remote config & UPI/Bank apps catalog off the main thread.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching {
                com.pp.payspeak.core.ota.RemoteConfigManager.ensureLoaded(applicationContext)
                com.pp.payspeak.core.parser.AppCatalogRegistry.ensureLoaded(applicationContext)
            }
        }
        // Kick off OTA download of the Smart Payment Detector (ONNX NER) & active voice packs
        // as early as possible on launch, even before onboarding completes.
        runCatching {
            ModelSyncWorker.enqueueImmediate(this)
            ModelSyncWorker.schedulePeriodic(this)
            com.pp.payspeak.services.MerchantStatsUploadWorker.schedule(this)
        }
    }
}
