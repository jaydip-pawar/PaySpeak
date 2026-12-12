package com.pp.payspeak

import android.app.Application
import com.pp.payspeak.ui.components.MotionExtensions
import com.pp.payspeak.utils.PreferenceManager

class PaySpeakApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        MotionExtensions.applySavedTheme(PreferenceManager(this))
    }
}
