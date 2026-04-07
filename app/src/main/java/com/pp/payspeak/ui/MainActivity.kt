package com.pp.payspeak.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.view.View
import android.widget.ImageButton
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.pp.payspeak.R
import com.pp.payspeak.services.PaymentAnnouncerService
import com.pp.payspeak.services.SetupReminderWorker
import com.pp.payspeak.utils.OemAutoStartHelper
import com.pp.payspeak.utils.PreferenceManager
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var preferenceManager: PreferenceManager
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var btnHeaderSettings: ImageButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        preferenceManager = PreferenceManager(this)

        if (!preferenceManager.isOnboardingCompleted()) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        if (!preferenceManager.isSetupCompleted()) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        // Handle edge-to-edge insets: top padding on header, bottom on nav
        val appHeader = findViewById<View>(R.id.appHeader)
        val bottomNavView = findViewById<BottomNavigationView>(R.id.bottomNav)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            appHeader.setPadding(
                appHeader.paddingStart,
                systemBars.top,
                appHeader.paddingEnd,
                appHeader.paddingBottom
            )
            bottomNavView.setPadding(
                0, 0, 0, systemBars.bottom
            )
            insets
        }

        bottomNav = bottomNavView
        btnHeaderSettings = findViewById(R.id.btnHeaderSettings)

        createSetupReminderChannel()
        scheduleSetupReminder()
        // Ensure the service watchdog is always registered. This covers the case where
        // the app was never rebooted since install (BootReceiver never fired).
        com.pp.payspeak.services.ServiceWatchdogWorker.schedule(this)

        if (savedInstanceState == null) {
            loadFragment(HomeFragment())
        }

        bottomNav.setOnItemSelectedListener { item ->
            val fragment: Fragment = when (item.itemId) {
                R.id.nav_home -> HomeFragment()
                R.id.nav_activity -> ActivityFragment()
                R.id.nav_voice -> VoiceFragment()
                R.id.nav_settings -> SettingsHomeFragment()
                else -> return@setOnItemSelectedListener false
            }
            loadFragment(fragment)
            true
        }

        btnHeaderSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        startPaymentAnnouncerService()
        if (isNotificationListenerGranted()) {
            NotificationListenerService.requestRebind(
                ComponentName(this, com.pp.payspeak.services.NotificationListenerServiceImpl::class.java)
            )
        }
        refreshSettingsBadge()
        maybeRepromptSetup()
    }

    private fun loadFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
    }

    private fun startPaymentAnnouncerService() {
        startForegroundService(Intent(this, PaymentAnnouncerService::class.java))
    }

    private fun createSetupReminderChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel("setup_reminder") == null) {
            val channel = NotificationChannel(
                "setup_reminder",
                getString(R.string.setup_reminder_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.setup_reminder_channel_description)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun scheduleSetupReminder() {
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "setup_reminder",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SetupReminderWorker>(1, TimeUnit.DAYS).build()
        )
    }

    private fun refreshSettingsBadge() {
        if (preferenceManager.isSetupDeferred() && !allRecommendedGranted()) {
            bottomNav.getOrCreateBadge(R.id.nav_settings)
        } else {
            bottomNav.removeBadge(R.id.nav_settings)
        }
    }

    private fun maybeRepromptSetup() {
        if (!preferenceManager.isSetupDeferred()) return
        if (allRecommendedGranted()) {
            preferenceManager.setSetupDeferred(false)
            bottomNav.removeBadge(R.id.nav_settings)
            return
        }
        val elapsed = System.currentTimeMillis() - preferenceManager.getSetupDeferredAt()
        if (elapsed >= 24L * 60 * 60 * 1000) {
            // Reset the timer so the next prompt is 24h from now
            preferenceManager.setSetupDeferred(true)
            startActivity(Intent(this, SetupActivity::class.java))
        }
    }

    private fun allRecommendedGranted(): Boolean {
        val nlsGranted = NotificationManagerCompat
            .getEnabledListenerPackages(this)
            .contains(packageName)
        val batteryGranted = getSystemService(android.os.PowerManager::class.java)
            .isIgnoringBatteryOptimizations(packageName)
        val oemGranted = if (OemAutoStartHelper.isRequired(this)) {
            OemAutoStartHelper.isGranted(this)
        } else true
        return nlsGranted && batteryGranted && oemGranted
    }

    private fun isNotificationListenerGranted(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
}
