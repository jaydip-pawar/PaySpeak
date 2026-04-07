package com.pp.payspeak.services

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.os.SystemClock
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.LanguageManager
import com.pp.payspeak.core.speech.SpeechEngine
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.ui.MainActivity
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "PaymentAnnouncerService"
private const val NOTIFICATION_ID = 1
private const val CHANNEL_ID = "com.pp.payspeak.announcement"
private const val COOLDOWN_MS = 3_000L

class PaymentAnnouncerService : Service() {

    companion object {
        /** True while the service is alive. Read by watchdog and receivers to avoid redundant starts. */
        @Volatile var isRunning: Boolean = false
    }

    private lateinit var speechEngine: SpeechEngine
    private lateinit var languageManager: LanguageManager
    private lateinit var eventManager: PaymentEventManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var paymentBroadcastReceiver: PaymentBroadcastReceiver
    private lateinit var preferenceManager: com.pp.payspeak.utils.PreferenceManager
    private val serviceJob = SupervisorJob()
    private val coroutineScope = CoroutineScope(Dispatchers.Default + serviceJob)

    private val recentAnnouncements = object : LinkedHashMap<String, Long>(20, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            val expiry = System.currentTimeMillis() - 60_000
            return (eldest?.value ?: 0L) < expiry || size > 50
        }
    }

    private class PendingAnnouncement(
        @Volatile var bestIntent: Intent,
        @Volatile var sourcePriority: Int,
        val job: Job
    )
    private val pendingByAmount = HashMap<Long, PendingAnnouncement>()
    private val pendingLock = Any()

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        Log.d(TAG, "Service created")
        DebugLogger.logServiceStart("PaymentAnnouncerService")

        preferenceManager = com.pp.payspeak.utils.PreferenceManager(this)
        speechEngine = SpeechEngine(this)
        languageManager = LanguageManager().apply { setLanguage(preferenceManager.getLanguage()) }
        eventManager = PaymentEventManager(PaySpeakDatabase.getInstance(this))
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        coroutineScope.launch {
            eventManager.cleanupDatabase()
            while (true) {
                delay(60 * 60_000L)
                eventManager.cleanupDatabase()
            }
        }

        createNotificationChannel()
        val notification = createServiceNotification()
        val foregroundResult = runCatching { startForeground(NOTIFICATION_ID, notification) }
        if (foregroundResult.isFailure) {
            Log.e(TAG, "Failed to promote to foreground", foregroundResult.exceptionOrNull())
            showForegroundFailureNotification()
            stopSelf()
            return
        }

        paymentBroadcastReceiver = PaymentBroadcastReceiver()
        val filter = IntentFilter("com.pp.payspeak.PAYMENT_DETECTED")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(paymentBroadcastReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(paymentBroadcastReceiver, filter)
        }

        // Request NLS rebind every time the service starts. On OEM devices the system does
        // not automatically reconnect NotificationListenerService after a process death, so
        // we nudge it here whenever the foreground service comes back up.
        requestNlsRebind()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service started")
        val notification = createServiceNotification()
        runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
        // Re-broadcast payment data passed directly from SMSBroadcastReceiver when the
        // service was dead. By this point onCreate() has already registered the receiver.
        intent?.let { rebroadcastIfPaymentExtras(it) }
        return START_STICKY
    }

    private fun rebroadcastIfPaymentExtras(intent: Intent) {
        if (intent.getLongExtra("amount", -1L) < 0) return
        Log.d(TAG, "Rebroadcasting direct payment extras from start intent")
        val rebroadcast = Intent("com.pp.payspeak.PAYMENT_DETECTED").apply {
            putExtras(intent)
            setPackage(packageName)
        }
        sendBroadcast(rebroadcast)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Called when the user removes our task from the recents list ("clear all").
     * On OEM devices (MIUI/Samsung/etc.) that block self-triggered alarms, we skip the alarm —
     * scheduling it actually poisons MIUI's ProcessStarter "frequent died" state, blocking
     * even the system-delivered SMS and NLS wakeups that would otherwise work.
     * On stock Android, we schedule a 1-second AlarmManager wakeup so the service restarts
     * quickly via ServiceRestartReceiver.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val mfr = Build.MANUFACTURER.lowercase()
        val isOem = mfr in setOf("xiaomi", "redmi", "poco", "samsung", "huawei", "honor", "oppo", "vivo", "oneplus", "realme")
        if (isOem) {
            // On MIUI/OEM: don't set the alarm. Our callerPkg=com.pp.payspeak alarm would be
            // flagged as "frequent died" by ProcessStarter (isStartingApp=false) and would also
            // block subsequent SMS/NLS wakeups from system packages.
            Log.d(TAG, "onTaskRemoved on OEM device — skipping alarm, relying on SMS/NLS system wakeup")
            return
        }
        Log.d(TAG, "onTaskRemoved — scheduling restart alarm")
        val restartIntent = Intent(this, ServiceRestartReceiver::class.java).apply {
            action = "com.pp.payspeak.RESTART_SERVICE"
        }
        val pendingIntent = PendingIntent.getBroadcast(
            this, 101, restartIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.set(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 1_000L,
            pendingIntent
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        Log.d(TAG, "Service destroyed")
        DebugLogger.logServiceStop("PaymentAnnouncerService")
        if (::paymentBroadcastReceiver.isInitialized) {
            try { unregisterReceiver(paymentBroadcastReceiver) } catch (e: Exception) {
                Log.e(TAG, "Error unregistering receiver", e)
            }
        }
        if (::speechEngine.isInitialized) {
            try { speechEngine.release() } catch (e: Exception) {
                Log.e(TAG, "Error releasing speech engine", e)
            }
        }
        serviceJob.cancel()
    }

    private fun requestNlsRebind() {
        val nlsEnabled = NotificationManagerCompat
            .getEnabledListenerPackages(this)
            .contains(packageName)
        if (!nlsEnabled) {
            Log.w(TAG, "NLS permission not granted — skipping rebind request")
            return
        }
        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(this, NotificationListenerServiceImpl::class.java)
            )
            Log.d(TAG, "NLS rebind requested from PaymentAnnouncerService")
        }.onFailure {
            Log.e(TAG, "Failed to request NLS rebind", it)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_HIGH).apply {
                description = getString(R.string.notification_channel_description)
                enableVibration(true)
                enableLights(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createServiceNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.service_listening))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun showForegroundFailureNotification() {
        val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, settingsIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("PaySpeak could not start in the background. Tap to open app settings.")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { notificationManager.notify(NOTIFICATION_ID + 1, notification) }
    }

    private inner class PaymentBroadcastReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            Log.d(TAG, "[•] BroadcastReceiver.onReceive: action=${intent?.action}")
            if (intent?.action != "com.pp.payspeak.PAYMENT_DETECTED") {
                Log.w(TAG, "  SKIP unrecognized action: ${intent?.action}")
                return
            }
            try {
                val amount = intent.getLongExtra("amount", 0L)
                val sourceStr = intent.getStringExtra("source") ?: PaymentSource.UNKNOWN.name
                val src = runCatching { PaymentSource.valueOf(sourceStr) }.getOrDefault(PaymentSource.UNKNOWN)
                val incomingPriority = src.priority

                val needsJob = synchronized(pendingLock) {
                    val existing = pendingByAmount[amount]
                    if (existing != null) {
                        if (incomingPriority < existing.sourcePriority) {
                            existing.bestIntent = intent
                            existing.sourcePriority = incomingPriority
                            Log.d(TAG, "Cooldown: upgraded source to $src (priority=$incomingPriority) for amount=$amount")
                        } else {
                            Log.d(TAG, "Cooldown: keeping existing source (priority=${existing.sourcePriority}), ignoring $src (priority=$incomingPriority) for amount=$amount")
                        }
                        false
                    } else {
                        true
                    }
                }

                if (!needsJob) {
                    Log.d(TAG, "Cooldown already running for amount=$amount — intent updated if higher priority")
                    return
                }

                val job = coroutineScope.launch {
                    delay(COOLDOWN_MS)
                    val pending = synchronized(pendingLock) { pendingByAmount.remove(amount) }
                    if (pending == null) {
                        Log.w(TAG, "Cooldown fired but no pending entry for amount=$amount — already consumed?")
                    } else {
                        handleAnnouncement(pending.bestIntent)
                    }
                }

                synchronized(pendingLock) {
                    pendingByAmount[amount] = PendingAnnouncement(intent, incomingPriority, job)
                }

                Log.d(TAG, "Cooldown started: source=$src, amount=$amount, wait=${COOLDOWN_MS}ms")
            } catch (e: Exception) {
                Log.e(TAG, "Error processing payment broadcast", e)
            }
        }
    }

    private fun handleAnnouncement(intent: Intent) {
        try {
            val amount = intent.getLongExtra("amount", 0L)
            val sender = intent.getStringExtra("sender") ?: "Unknown"
            val appName = intent.getStringExtra("app") ?: ""
            val source = intent.getStringExtra("source") ?: PaymentSource.UNKNOWN.name
            val announcementKey = "$amount|$sender|$appName"
            Log.d(TAG, "── handleAnnouncement ─────────────────────────────")
            Log.d(TAG, "  amount=$amount, sender=$sender, app=$appName, source=$source")

            synchronized(recentAnnouncements) {
                val now = System.currentTimeMillis()
                if (recentAnnouncements.containsKey(announcementKey)) {
                    Log.w(TAG, "  SKIP recentAnnouncements dedup hit for key=$announcementKey")
                    return
                }
                recentAnnouncements[announcementKey] = now
            }

            coroutineScope.launch {
                try {
                    val src = runCatching { PaymentSource.valueOf(source) }.getOrDefault(PaymentSource.UNKNOWN)
                    val displayApp = if (appName.equals("UNKNOWN", true)) "" else languageManager.getAppNameInCurrentLanguage(appName)
                    val announcement = if (src == PaymentSource.SMS) {
                        languageManager.formatSmsAnnouncement(amount)
                    } else {
                        languageManager.formatAnnouncement(amount, displayApp)
                    }
                    Log.d(TAG, "  announcement text : $announcement")
                    Log.d(TAG, "  language          : ${languageManager.getCurrentLanguage().code}")
                    Log.d(TAG, "  speechEngine ready: ${speechEngine.isReady()}")
                    DebugLogger.logLanguageSelection(languageManager.getCurrentLanguage().code, announcement)

                    // announcePayment() queues internally if TTS not yet ready (cold start case)
                    DebugLogger.logSpeechStart(announcement, languageManager.getCurrentLanguage().code)
                    speechEngine.announcePayment(announcement, languageManager.getCurrentLanguage().code) {
                        Log.d(TAG, "  TTS complete for: $announcement")
                        DebugLogger.logSpeechComplete()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error announcing payment", e)
                    DebugLogger.logSpeechError("Announcement failed", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in handleAnnouncement", e)
        }
    }
}
