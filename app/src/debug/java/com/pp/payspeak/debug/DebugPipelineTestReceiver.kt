package com.pp.payspeak.debug

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.ml.OnnxPaymentNerEngine
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.services.SMSBroadcastReceiver
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-only live diagnostic trigger (compiled strictly in `src/debug`, 0 bytes in Release APKs).
 * Exercises the real NotificationListenerServiceImpl & SMSBroadcastReceiver paths end-to-end.
 */
class DebugPipelineTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        when (intent.action) {
            "com.pp.payspeak.debug.PREP_DEVICE" -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val prefs = PreferenceManager(appCtx)
                        prefs.setMasterAnnouncementsEnabled(true)
                        prefs.setOnboardingCompleted(true)
                        PassTimeManager.getInstance(appCtx).debugSetPassState(remainingMs = 7L * 24 * 3_600_000L)
                        intent.getStringExtra("lang")?.let { code ->
                            val lang = Language.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
                                ?: Language.ENGLISH
                            prefs.setLanguage(lang)
                        }
                        intent.getStringExtra("chime")?.let { ch ->
                            prefs.setChimeSound(ChimeSound.fromId(ch))
                        }
                        if (intent.getBooleanExtra("clear_dedup", false)) {
                            PaymentEventManager.clearInMemoryState()
                        }
                        if (intent.getBooleanExtra("download_pack", false)) {
                            val packId = intent.getStringExtra("pack_id")
                            val artifact = packId?.let { ModelCatalog.findById(it) }
                                ?: ModelCatalog.voicePackForLanguage(prefs.getLanguage().code)
                            if (artifact != null) {
                                val mgr = ModelDownloadManager.getInstance(appCtx)
                                val ok = mgr.downloadArtifact(artifact.id)
                                Log.d("PaySpeak", "[DebugPrep] downloadPack id=${artifact.id} ok=$ok")
                            }
                        }
                        if (intent.getBooleanExtra("download_ner", false)) {
                            val mgr = ModelDownloadManager.getInstance(appCtx)
                            val ok = mgr.downloadArtifact(ModelCatalog.NER_PAYMENT_ID)
                            Log.d("PaySpeak", "[DebugPrep] downloadNer ok=$ok")
                        }
                        if (intent.getBooleanExtra("invalidate_voice", false)) {
                            PaymentAnnouncerController.getInstance(appCtx).invalidateVoiceCache()
                            Log.d("PaySpeak", "[DebugPrep] voiceCacheInvalidated=true")
                        }
                        if (intent.getBooleanExtra("warm_up", false)) {
                            val t0 = SystemClock.elapsedRealtime()
                            OnnxPaymentNerEngine.getInstance(appCtx).warmUp()
                            val tNer = SystemClock.elapsedRealtime() - t0
                            val langCode = prefs.getLanguage().code
                            PaymentAnnouncerController.getInstance(appCtx).warmUp()
                            Log.d("PaySpeak", "[DebugPrep] warmUpRequested nerWarmMs=$tNer lang=$langCode")
                        }
                        if (intent.getBooleanExtra("prebake_bank", false)) {
                            val tBake = SystemClock.elapsedRealtime()
                            val langCode = prefs.getLanguage().code
                            val essentialOnly = intent.getBooleanExtra("essential_only", true)
                            val (baked, skipped) = PaymentAnnouncerController.getInstance(appCtx)
                                .prebakeVoiceBankBlocking(langCode, essentialOnly = essentialOnly)
                            val bakeMs = SystemClock.elapsedRealtime() - tBake
                            Log.d("PaySpeak", "[DebugPrep] prebakeBankDone lang=$langCode baked=$baked skipped=$skipped ms=$bakeMs")
                        }
                        val mgr = ModelDownloadManager.getInstance(appCtx)
                        val installed = ModelCatalog.defaultArtifacts
                            .filter { mgr.isInstalled(it.id) }
                            .joinToString(",") { "${it.id}@${mgr.getInstalledVersion(it.id)}" }
                        val hasSms = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECEIVE_SMS) ==
                            PackageManager.PERMISSION_GRANTED
                        val isFast = PaymentAnnouncerController.getInstance(appCtx).isReadyForFastSmsSpeech()
                        Log.d(
                            "PaySpeak",
                            "[DebugPrep] lang=${prefs.getLanguage().code} chime=${prefs.getChimeSound().id} " +
                                "vol=${prefs.getVoiceVolume()} receiveSms=$hasSms voiceWarm=$isFast installed=[$installed]"
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }

            "com.pp.payspeak.debug.POST_TEST_NOTIF" -> {
                val title = intent.getStringExtra("title")
                    ?: "₹1.00 received from MAYUR BHAGWAN PAWAR"
                val body = intent.getStringExtra("body")
                    ?: "Deposited in your GS co-op bank on 17 December at 07:48 PM. Tap to view details"
                val tag = intent.getStringExtra("tag") ?: "debug_supermoney_${System.currentTimeMillis()}"
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val ch = NotificationChannel(
                        "debug_test_payment_channel",
                        "Transaction",
                        NotificationManager.IMPORTANCE_HIGH
                    )
                    nm.createNotificationChannel(ch)
                }
                val notif = NotificationCompat.Builder(appCtx, "debug_test_payment_channel")
                    .setSmallIcon(R.drawable.ic_soundwave_brand)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                val notifId = (System.currentTimeMillis() % 100_000L).toInt()
                Log.d("PaySpeak", "[DebugTrigger] posting_real_notif tag=$tag id=$notifId")
                nm.notify(tag, notifId, notif)
            }

            "com.pp.payspeak.debug.TEST_SMS_PIPELINE" -> {
                val forceDebug = intent.getBooleanExtra("force_debug", false)
                val hasSmsPerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECEIVE_SMS) ==
                    PackageManager.PERMISSION_GRANTED
                if (!hasSmsPerm && !forceDebug) {
                    Log.d("PaySpeak", "[DebugTrigger] sms_blocked_permission_revoked")
                    return
                }
                val sender = intent.getStringExtra("sender") ?: "AX-GSCOOP-S"
                val body = intent.getStringExtra("body")
                    ?: "Dear Customer, Rs.1.00 credited to your A/c XX4331 via UPI on 17-Dec-26. Ref No 635291048211."
                Log.d("PaySpeak", "[DebugTrigger] invoking_real_sms_pipeline senderLen=${sender.length} bodyLen=${body.length}")
                val pending = goAsync()
                SMSBroadcastReceiver().processGroupedMessages(
                    appContext = appCtx,
                    groupedMessages = listOf(sender to body),
                    receiveStartMs = SystemClock.elapsedRealtime(),
                    pendingResult = pending
                )
            }
        }
    }
}
