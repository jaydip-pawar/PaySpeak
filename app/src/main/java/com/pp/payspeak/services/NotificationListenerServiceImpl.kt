package com.pp.payspeak.services

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.parser.PackageAppMapper
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.utils.DebugLogger
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val TAG = "NotificationListener"

class NotificationListenerServiceImpl : NotificationListenerService() {
    private lateinit var extractionEngine: PaymentExtractionEngine
    private lateinit var eventManager: PaymentEventManager
    private lateinit var preferenceManager: PreferenceManager
    private lateinit var announcerController: PaymentAnnouncerController
    private val serviceJob = SupervisorJob()
    private val coroutineScope = CoroutineScope(Dispatchers.Default + serviceJob)

    override fun onCreate() {
        super.onCreate()
        DebugLogger.logServiceStart(TAG)
        extractionEngine = PaymentExtractionEngine(applicationContext)
        eventManager = PaymentEventManager(PaySpeakDatabase.getInstance(this))
        preferenceManager = PreferenceManager(this)
        announcerController = PaymentAnnouncerController.getInstance(this)
        announcerController.warmUp()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        DebugLogger.logServiceStart("NotificationListener:CONNECTED")
        announcerController.warmUp()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        DebugLogger.logServiceStop("NotificationListener:DISCONNECTED")
        runCatching {
            requestRebind(ComponentName(this, NotificationListenerServiceImpl::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val packageName = sbn.packageName
            val appHint = PackageAppMapper.mapPackage(packageName)
            if (appHint == PaymentApp.UNKNOWN) return

            val text = extractNotificationText(sbn.notification)
            if (text.isEmpty()) return

            if (appHint == PaymentApp.WHATSAPP) {
                val startsWithPayment = text.trimStart().startsWith("payment", ignoreCase = true)
                val hasCurrency = text.contains(Regex("\u20b9|rs|rupee", RegexOption.IGNORE_CASE))
                val isCreditLike = text.contains(Regex("credited|received|got|added|to you|to u", RegexOption.IGNORE_CASE))
                if (!(startsWithPayment && hasCurrency && isCreditLike)) return
            }

            DebugLogger.logNotificationDetected(text.length, appHint.name)

            if (!PackageAppMapper.isSupported(packageName)) return

            coroutineScope.launch {
                try {
                    val event = extractionEngine.extractPayment(text, PaymentSource.NOTIFICATION, appHint)
                    if (event != null) {
                        val adjusted = event.copy(appName = appHint)
                        DebugLogger.logExtractionResult(
                            adjusted.amount,
                            adjusted.appName.name,
                            adjusted.success,
                            adjusted.confidenceScore
                        )
                        val lang = preferenceManager.getLanguage().code
                        val processed = eventManager.procesPaymentEvent(adjusted, lang)
                        if (processed != null) {
                            // Speak directly & instantaneously (0ms delay) inside OS-bound NLS process
                            announcerController.announcePayment(processed)
                        } else {
                            DebugLogger.logDuplicateDetected(adjusted.amount, "notification")
                        }
                    }
                } catch (e: Exception) {
                    DebugLogger.logError(TAG, "Error processing notification", e)
                }
            }
        } catch (e: Exception) {
            DebugLogger.logError(TAG, "Error in onNotificationPosted", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {}

    private fun extractNotificationText(notification: android.app.Notification): String {
        val extras = notification.extras
        val title = extras.getCharSequence("android.title")?.toString()
        val text = extras.getCharSequence("android.text")?.toString()
        val subText = extras.getCharSequence("android.subText")?.toString()
        val bigText = extras.getCharSequence("android.bigText")?.toString()
        return listOfNotNull(title, bigText ?: text, subText)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    override fun onDestroy() {
        super.onDestroy()
        DebugLogger.logServiceStop(TAG)
        serviceJob.cancel()
    }
}
