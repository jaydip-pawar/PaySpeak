package com.pp.payspeak

import android.app.Application
import com.pp.payspeak.services.ModelSyncWorker
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.utils.PreferenceManager

class PaySpeakApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        MotionExtensions.applySavedTheme(PreferenceManager(this))
        // Kick off OTA download of the Smart Payment Detector (ONNX NER) & active voice packs
        // as early as possible on launch, even before onboarding completes.
        runCatching {
            ModelSyncWorker.enqueueImmediate(this)
            ModelSyncWorker.schedulePeriodic(this)
        }
    }
}
