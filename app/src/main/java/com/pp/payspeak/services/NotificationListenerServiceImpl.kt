package com.pp.payspeak.services

import android.app.Notification
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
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
            val packageName = sbn.packageName ?: return
            val appHint = PackageAppMapper.mapPackage(packageName)
            if (appHint == PaymentApp.UNKNOWN) return

            val notification = sbn.notification ?: return
            // Skip group summary wrappers ("2 new messages") and ongoing service banners
            val flags = notification.flags
            if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
            if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return

            val text = extractNotificationText(notification)
            if (text.isEmpty()) return

            if (appHint == PaymentApp.WHATSAPP && !isLikelyWhatsAppPayment(text)) {
                return
            }

            DebugLogger.logNotificationDetected(text.length, appHint.name)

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

    internal fun extractNotificationText(notification: Notification): String {
        val extras = notification.extras ?: return ""
        val parts = LinkedHashSet<String>()

        fun addIfNonBlank(cs: CharSequence?) {
            val s = cs?.toString()?.trim()
            if (!s.isNullOrBlank()) parts.add(s)
        }

        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_TITLE))
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
        val mainText = extras.getCharSequence(Notification.EXTRA_TEXT)
        addIfNonBlank(bigText ?: mainText)
        if (bigText != null && mainText != null && !bigText.toString().contains(mainText.toString())) {
            addIfNonBlank(mainText)
        }
        addIfNonBlank(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

        // InboxStyle lines (stacked notifications from GPay / PhonePe / Paytm)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (textLines != null && textLines.isNotEmpty()) {
            // Take latest line first to catch newest payment in stacked inbox notifications
            addIfNonBlank(textLines.last())
        }

        // MessagingStyle messages (WhatsApp Pay notifications on Android 12-16)
        val messages = extractMessagingStyleTexts(extras)
        for (msg in messages) {
            addIfNonBlank(msg)
        }

        return parts.joinToString("\n")
    }

    @Suppress("DEPRECATION")
    private fun extractMessagingStyleTexts(extras: Bundle): List<String> {
        val out = mutableListOf<String>()
        val rawArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        } else {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        } ?: return out

        // Only inspect the most recent message in the MessagingStyle bundle so old chat lines don't re-trigger
        val latest = rawArray.lastOrNull() as? Bundle ?: return out
        latest.getCharSequence("text")?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        return out
    }

    override fun onDestroy() {
        super.onDestroy()
        DebugLogger.logServiceStop(TAG)
        serviceJob.cancel()
    }

    companion object {
        private val WHATSAPP_CURRENCY_RE = Regex("""(?:₹|rs\.?|inr|rupees?)\s*\d|\d\s*(?:rs\.?|inr|rupees?)""", RegexOption.IGNORE_CASE)
        private val WHATSAPP_CREDIT_RE = Regex(
            """\b(?:received|credited\s+to\s+your\s+bank|credited|paid\s+you|sent\s+you|payment\s+received)\b|प्राप्त|जमा""",
            RegexOption.IGNORE_CASE
        )
        private val WHATSAPP_CHAT_NOISE_RE = Regex(
            """\?|\b(?:will\s+send|will\s+pay|will\s+transfer|tomorrow|later|did\s+you|please\s+send|send\s+me|photo|video|document|voice\s+message|sticker|gif|missed\s+voice|missed\s+video|calling)\b""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Accepts genuine WhatsApp Pay notifications such as:
         * - "Received ₹1 from Jaydip Bhagwan Pawar\nCredited to your bank account on 12-12-26 15:37:09"
         * - "Payment received: ₹500 from Rahul"
         * - "Jaydip Bhagwan Pawar\nReceived ₹1 from Jaydip Bhagwan Pawar"
         * while blocking casual WhatsApp chats ("Bro I will send ₹500 tomorrow", "Did you receive ₹1000?", photos).
         */
        internal fun isLikelyWhatsAppPayment(text: String): Boolean {
            if (WHATSAPP_CHAT_NOISE_RE.containsMatchIn(text)) return false
            return WHATSAPP_CURRENCY_RE.containsMatchIn(text) && WHATSAPP_CREDIT_RE.containsMatchIn(text)
        }
    }
}
