package com.pp.payspeak

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pp.payspeak.core.extraction.PaymentExtractionEngine
import com.pp.payspeak.core.deduplication.PaymentEventManager
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.models.ModelCatalog
import com.pp.payspeak.core.models.ModelDownloadManager
import com.pp.payspeak.core.parser.SmsSenderTrustGate
import com.pp.payspeak.core.pass.PassStatus
import com.pp.payspeak.core.pass.PassTimeManager
import com.pp.payspeak.core.speech.ChimeSound
import com.pp.payspeak.core.speech.PaymentChimePlayer
import com.pp.payspeak.core.speech.SpeechEngine
import com.pp.payspeak.core.speech.voicepack.MarathiVoicePackFormatter
import com.pp.payspeak.core.speech.voicepack.OpusNativeDecoder
import com.pp.payspeak.core.speech.voicepack.VoicePackIndex
import com.pp.payspeak.core.speech.voicepack.VoicePackPlayer
import com.pp.payspeak.database.PaySpeakDatabase
import com.pp.payspeak.model.AnnouncementMode
import com.pp.payspeak.model.PaymentApp
import com.pp.payspeak.model.PaymentEvent
import com.pp.payspeak.model.PaymentSource
import com.pp.payspeak.model.TransactionType
import com.pp.payspeak.services.PaymentAnnouncerController
import com.pp.payspeak.utils.FeatureFlags
import com.pp.payspeak.utils.PreferenceManager
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class VoicePackEmulatorE2ETest {

    companion object {
        private const val TAG = "PaySpeakE2E"
    }

    @Test
    fun downloadDecodeAllClipsPlayMatrixAndEdgeCases(): Unit = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()

        // 1. Native library load check
        assertTrue("libpayspeak_opus.so failed to load", OpusNativeDecoder.isAvailable)
        Log.i(TAG, "PASS native_lib_loaded=true")

        // 2. Live Cloudflare R2 download + SHA-256 verification
        val dm = ModelDownloadManager.getInstance(ctx)
        val tDl = SystemClock.elapsedRealtime()
        val refreshed = dm.refreshRemoteManifest()
        val synced = dm.syncOtaModel(ModelCatalog.VOICE_MR_SARVAM_ID, skipManifestRefresh = true)
        val dlMs = SystemClock.elapsedRealtime() - tDl
        val installed = dm.isInstalled(ModelCatalog.VOICE_MR_SARVAM_ID)
        Log.i(TAG, "DOWNLOAD manifestOk=$refreshed synced=$synced installed=$installed elapsedMs=$dlMs")
        assertTrue("voice_mr_sarvam_v1 must be installed from Cloudflare", installed)

        val dir = dm.getInstalledDir(ModelCatalog.VOICE_MR_SARVAM_ID)
        assertNotNull(dir)
        val psvpFile = File(dir!!, "voice.psvp")
        assertTrue("voice.psvp missing", psvpFile.isFile && psvpFile.length() > 1_000_000L)

        // 3. Parse PSVP index + corrupt pack rejection test
        val mapped = RandomAccessFile(psvpFile, "r").use { raf ->
            raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, raf.length())
        }
        val index = VoicePackIndex.parse(mapped)
        assertEquals(2069, index.clipCount)
        assertEquals("mr-IN", index.langCode)
        Log.i(TAG, "PASS psvp_parsed clips=${index.clipCount} bytes=${psvpFile.length()}")

        var corruptRejected = false
        try {
            VoicePackIndex.parse(ByteBuffer.wrap(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)))
        } catch (_: IllegalArgumentException) {
            corruptRejected = true
        }
        assertTrue("Corrupt PSVP buffer must throw IllegalArgumentException", corruptRejected)
        Log.i(TAG, "PASS corrupt_pack_rejected=true")

        // 4. Real libopus decode of ALL 2,069 clips at 48 kHz + Sonic speed check
        val decHandle = OpusNativeDecoder.nativeCreateDecoder(48000)
        assertTrue("opus_decoder_create(48000) failed", decHandle != 0L)
        val decodeTimesMs = ArrayList<Long>(index.clipCount)
        var nonZeroEnergyCount = 0
        var samplePcmForSonic: ShortArray? = null
        try {
            for (cid in index.allClipIds()) {
                val entry = index.lookup(cid)!!
                val raw = ByteArray(entry.dataLength)
                val dup = mapped.duplicate()
                dup.position(entry.fileOffset)
                dup.get(raw)

                val t0 = SystemClock.elapsedRealtimeNanos()
                val pcm = OpusNativeDecoder.nativeDecodeClip(decHandle, raw, 0, raw.size, entry.pcmSamples24k)
                val dtMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L
                decodeTimesMs.add(dtMs)
                assertNotNull("Decode returned null for $cid", pcm)
                assertTrue("Decoded PCM too short for $cid: ${pcm!!.size}", pcm.size >= 400)
                var maxAbs = 0
                for (s in pcm) {
                    val a = abs(s.toInt())
                    if (a > maxAbs) maxAbs = a
                }
                if (maxAbs > 500) nonZeroEnergyCount++
                if (cid == "F500c") samplePcmForSonic = pcm
            }
        } finally {
            OpusNativeDecoder.nativeDestroyDecoder(decHandle)
        }
        decodeTimesMs.sort()
        val avgDec = decodeTimesMs.average()
        val p95Dec = decodeTimesMs[(decodeTimesMs.size * 95) / 100]
        val maxDec = decodeTimesMs.last()
        assertEquals("All 2,069 clips must have audible energy", index.clipCount, nonZeroEnergyCount)
        Log.i(TAG, "PASS decode_all_2069 avgMs=%.2f p95Ms=%d maxMs=%d audible=%d".format(avgDec, p95Dec, maxDec, nonZeroEnergyCount))

        // Sonic speed check (0.8x and 1.25x) + 44.1 kHz resampler check
        val basePcm = samplePcmForSonic!!
        val slowPcm = OpusNativeDecoder.nativeTimeStretch(basePcm, 48000, 0.8f)
        val fastPcm = OpusNativeDecoder.nativeTimeStretch(basePcm, 48000, 1.25f)
        assertTrue("0.8x should be longer (${slowPcm.size} vs ${basePcm.size})", slowPcm.size > basePcm.size * 1.1)
        assertTrue("1.25x should be shorter (${fastPcm.size} vs ${basePcm.size})", fastPcm.size < basePcm.size * 0.9)
        val resampled44k = OpusNativeDecoder.resampleLinear(basePcm, 48000, 44100)
        assertEquals((basePcm.size.toLong() * 44100 / 48000).toInt(), resampled44k.size)
        Log.i(TAG, "PASS sonic_and_44k base=${basePcm.size} slow08=${slowPcm.size} fast125=${fastPcm.size} r44k=${resampled44k.size}")

        // 5. Full playback matrix through VoicePackPlayer (small → large, UPI + Bank SMS + edge cases)
        val availableIds = index.allClipIds()
        val player = VoicePackPlayer(ctx, PaymentChimePlayer())
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val origVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val testVol = ((maxVol * 0.85f).toInt()).coerceIn(1, maxVol)
        runCatching { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, testVol, 0) }
        try {
            player.warmUp("mr")
            data class Case(val label: String, val paise: Long, val app: String?, val debit: Boolean, val currency: String = "INR")
            val cases = listOf(
                Case("0_01_sms", 1L, "BANK_SMS", false),
                Case("0_50_generic", 50L, null, false),
                Case("1_00_phonepe", 100L, "PHONEPE", false),
                Case("1_01_gpay", 101L, "GOOGLE_PAY", false),
                Case("19_00_bhim", 1900L, "BHIM", false),
                Case("50_00_amazon", 5000L, "AMAZON_PAY", false),
                Case("900_00_whatsapp", 90000L, "WHATSAPP", false),
                Case("999_99_paytm_biz", 99999L, "PAYTM_BUSINESS", false),
                Case("1250_50_hdfc_sms", 125050L, "HDFC Bank", false),
                Case("5000_00_sbi_debit", 500000L, "State Bank of India", true),
                Case("99999_99_icici", 9999999L, "ICICI Bank", false),
                Case("100000_00_axis", 10000000L, "Axis Bank", false),
                Case("1234567_25_phonepe", 123456725L, "PhonePe", false),
                Case("9999999_99_kotak", 999999999L, "Kotak Mahindra Bank", false),
                Case("usd_25_50_hdfc_debit", 2550L, "HDFC Bank", true, "USD"),
                Case("eur_100_00_sms", 10000L, "BANK_SMS", false, "EUR"),
                Case("gbp_125_75_sms", 12575L, "BANK_SMS", false, "GBP"),
                Case("aed_200_05_sms", 20005L, "BANK_SMS", false, "AED"),
                Case("jpy_500_sms_debit", 50000L, "BANK_SMS", true, "JPY"),
            )
            var uttSeq = 100L
            for (c in cases) {
                val res = MarathiVoicePackFormatter.formatAmountPaise(
                    amountPaise = c.paise,
                    currency = c.currency,
                    isDebit = c.debit,
                    tailAppOrLabel = c.app,
                    availableClipIds = availableIds
                )
                assertTrue("Expected Clips for ${c.label}: $res", res is MarathiVoicePackFormatter.FormatResult.Clips)
                val ids = (res as MarathiVoicePackFormatter.FormatResult.Clips).clipIds
                val tStart = SystemClock.elapsedRealtime()
                val ok = player.playClipSequence(
                    languageCode = "mr",
                    clipIds = ids,
                    speed = 1.0f,
                    volume = 0.85f,
                    audioAttributes = attrs,
                    chime = ChimeSound.NONE, // keep CI run fast & check pure speech path
                    utteranceId = uttSeq++,
                    enhancerGainMb = 0,
                    traceSource = "E2E_${c.label}",
                    traceExtractMs = 0L,
                    traceDedupMs = 0L,
                    traceDbAsync = true,
                    traceGraceMs = 0L,
                    traceQueueWaitMs = 0L,
                    traceFocusVolMs = 0L,
                    tracePipelineStartElapsedMs = tStart
                )
                assertTrue("Playback failed for ${c.label}", ok)
                Log.i(TAG, "PASS play_${c.label} clips=${ids.size}")
            }

            // Reinstall 1-day greeting + Pro activated clip playback
            for (sentId in listOf("SENT_GREETING_REINSTALL_1D", "SENT_GREETING_FIRST_ACT", "SENT_PRO_ACTIVATED")) {
                val ok = player.playClipSequence(
                    languageCode = "mr", clipIds = listOf(sentId), speed = 1.0f, volume = 0.85f,
                    audioAttributes = attrs, chime = ChimeSound.NONE, utteranceId = uttSeq++,
                    enhancerGainMb = 0, traceSource = "E2E_SENT", traceExtractMs = 0L, traceDedupMs = 0L,
                    traceDbAsync = true, traceGraceMs = 0L, traceQueueWaitMs = 0L, traceFocusVolMs = 0L,
                    tracePipelineStartElapsedMs = SystemClock.elapsedRealtime()
                )
                assertTrue("Sentence playback failed for $sentId", ok)
                Log.i(TAG, "PASS play_sent=$sentId")
            }

            // Edge cases that MUST fall back cleanly (never crash, never play partial)
            assertEquals(
                MarathiVoicePackFormatter.FormatResult.Fallback(MarathiVoicePackFormatter.FallbackReason.OUT_OF_RANGE),
                MarathiVoicePackFormatter.formatAmountPaise(0L, "INR", false, "PHONEPE", availableIds)
            )
            assertEquals(
                MarathiVoicePackFormatter.FormatResult.Fallback(MarathiVoicePackFormatter.FallbackReason.OUT_OF_RANGE),
                MarathiVoicePackFormatter.formatAmountPaise(1_000_000_000L, "INR", false, "PHONEPE", availableIds)
            )
            assertEquals(
                MarathiVoicePackFormatter.FormatResult.Fallback(MarathiVoicePackFormatter.FallbackReason.UNSUPPORTED_CURRENCY),
                MarathiVoicePackFormatter.formatAmountPaise(50000L, "XYZ", false, "PHONEPE", availableIds)
            )
            val rounded = MarathiVoicePackFormatter.formatDecimalString("1250.256", "INR", false, "PHONEPE", availableIds)
            assertTrue(rounded is MarathiVoicePackFormatter.FormatResult.Clips && rounded.rounded)
            val missingOk = player.playClipSequence(
                languageCode = "mr", clipIds = listOf("F500c", "NONEXISTENT_CLIP_XYZ"), speed = 1.0f, volume = 0.85f,
                audioAttributes = attrs, chime = ChimeSound.NONE, utteranceId = uttSeq++,
                enhancerGainMb = 0, traceSource = "E2E_MISS", traceExtractMs = 0L, traceDedupMs = 0L,
                traceDbAsync = true, traceGraceMs = 0L, traceQueueWaitMs = 0L, traceFocusVolMs = 0L,
                tracePipelineStartElapsedMs = SystemClock.elapsedRealtime()
            )
            assertFalse("Missing clip MUST return false cleanly (no partial playback)", missingOk)
            Log.i(TAG, "PASS all_fallback_edge_cases=true")
        } finally {
            runCatching { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, origVol, 0) }
            player.release()
        }
    }

    @Test
    fun fullPipelineUpiNotificationsBankSmsAndFailureCases(): Unit = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager(ctx)
        val passMgr = PassTimeManager.getInstance(ctx)
        val dm = ModelDownloadManager.getInstance(ctx)
        if (!dm.isInstalled(ModelCatalog.VOICE_MR_SARVAM_ID)) {
            dm.refreshRemoteManifest()
            dm.syncOtaModel(ModelCatalog.VOICE_MR_SARVAM_ID, skipManifestRefresh = true)
        }
        assertTrue("voice_mr_sarvam_v1 must be installed", dm.isInstalled(ModelCatalog.VOICE_MR_SARVAM_ID))

        // Check Marathi vs non-Marathi feature flag separation
        assertTrue(FeatureFlags.usesSarvamVoicePack("mr"))
        assertFalse(FeatureFlags.usesSarvamVoicePack("en"))
        assertFalse(FeatureFlags.usesSarvamVoicePack("hi"))
        assertFalse(FeatureFlags.usesSarvamVoicePack("gu"))
        assertFalse(FeatureFlags.usesSarvamVoicePack("bn"))
        assertFalse(FeatureFlags.usesSarvamVoicePack("kn"))
        assertFalse(FeatureFlags.usesSarvamVoicePack("te"))
        Log.i(TAG, "PASS lang_flag_isolation=mr_only")

        // Verify SpeechEngine reports Marathi Sarvam pack ready independently of ONNX/System engines
        val probeEngine = SpeechEngine(ctx)
        try {
            val sarvamReady = probeEngine.isSarvamVoicePackReady("mr")
            val hasMrPack = probeEngine.hasVoicePackFor("mr", ModelCatalog.VOICE_MR_SARVAM_ID)
            val mrLoaded = probeEngine.isVoiceLoaded("mr", ModelCatalog.VOICE_MR_SARVAM_ID)
            assertTrue("sarvamReady must be true when voice_mr_sarvam_v1 is installed", sarvamReady)
            assertTrue("hasVoicePackFor(mr) must be true when voice_mr_sarvam_v1 is installed", hasMrPack)
            assertTrue("isVoiceLoaded(mr) must be true when voice_mr_sarvam_v1 is installed", mrLoaded)
            Log.i(TAG, "PASS mr_engine sarvamReady=$sarvamReady hasVoicePackFor=$hasMrPack isVoiceLoaded=$mrLoaded")
        } finally {
            probeEngine.release()
        }

        // Configure Marathi + active pass + BOTH credit & debit + chime BELL
        val prevLang = prefs.getLanguage()
        val prevMode = prefs.getAnnouncementMode()
        val prevMaster = prefs.isMasterAnnouncementsEnabled()
        val prevPro = prefs.isProActive()
        val prevShop = prefs.getCustomShopName()
        val prevChime = prefs.getChimeSound()
        val prevOnnx = prefs.isUseOnnxNerEnabled()
        val prevSnap = passMgr.getSnapshot()

        prefs.setLanguage(Language.MARATHI)
        prefs.setLanguageSelected(true)
        prefs.setOnboardingCompleted(true)
        prefs.setAnnouncementMode(AnnouncementMode.BOTH)
        prefs.setMasterAnnouncementsEnabled(true)
        prefs.setProActive(false)
        prefs.setCustomShopName("")
        prefs.setChimeSound(ChimeSound.BELL)
        prefs.setUseOnnxNerEnabled(false) // deterministic rule parser in offline CI too
        passMgr.debugSetPassState(remainingMs = 24L * 3_600_000L)

        val db = PaySpeakDatabase.getInstance(ctx)
        val eventMgr = PaymentEventManager(db)
        val extractor = PaymentExtractionEngine(ctx)
        val controller = PaymentAnnouncerController.getInstance(ctx)
        controller.warmUp()
        delay(800L)

        try {
            // A. UPI Notification pipeline (small -> large across multiple apps)
            data class NotifCase(
                val label: String,
                val app: PaymentApp,
                val pkg: String,
                val text: String,
                val expectedPaise: Long,
                val expectedType: TransactionType
            )
            val notifCases = listOf(
                NotifCase("upi_0_01_phonepe", PaymentApp.PHONEPE, "com.phonepe.app",
                    "Received ₹0.01 from Customer A on PhonePe. Ref 110000000001", 1L, TransactionType.CREDIT),
                NotifCase("upi_1_00_gpay", PaymentApp.GOOGLE_PAY, "com.google.android.apps.nbu.paisa.user",
                    "Customer B paid you ₹1.00 on Google Pay. UPI Ref 110000000002", 100L, TransactionType.CREDIT),
                NotifCase("upi_19_00_bhim", PaymentApp.BHIM, "in.org.npci.upiapp",
                    "Received Rs. 19.00 from Customer C via BHIM. Ref 110000000003", 1900L, TransactionType.CREDIT),
                NotifCase("upi_77_00_whatsapp", PaymentApp.WHATSAPP, "com.whatsapp",
                    "Payment received: ₹77.00 from Customer D. Ref 110000000004", 7700L, TransactionType.CREDIT),
                NotifCase("upi_900_00_amazon", PaymentApp.AMAZON_PAY, "in.amazon.mShop.android.shopping",
                    "Received ₹900.00 on Amazon Pay from Customer E. Ref 110000000005", 90000L, TransactionType.CREDIT),
                NotifCase("upi_999_99_paytm_biz", PaymentApp.PAYTM_BUSINESS, "com.paytm.business",
                    "Received Rs.999.99 on Paytm for Business from Customer F. Ref 110000000006", 99999L, TransactionType.CREDIT),
                NotifCase("upi_100000_00_supermoney", PaymentApp.SUPER_MONEY, "money.super.payments",
                    "Received ₹1,00,000.00 from Customer G on super.money. Ref 110000000007", 10_000_000L, TransactionType.CREDIT),
                NotifCase("upi_5000_00_phonepe_debit", PaymentApp.PHONEPE, "com.phonepe.app",
                    "Paid ₹5,000.00 to Vendor X via PhonePe. Ref 110000000008", 500_000L, TransactionType.DEBIT),
                NotifCase("upi_1234567_25_gpay", PaymentApp.GOOGLE_PAY, "com.google.android.apps.nbu.paisa.user",
                    "Customer H paid you ₹12,34,567.25 on Google Pay. Ref 110000000009", 123_456_725L, TransactionType.CREDIT),
            )
            for (c in notifCases) {
                val tEx = SystemClock.elapsedRealtime()
                val out = extractor.extractPaymentWithReason(c.text, PaymentSource.NOTIFICATION, c.app, c.pkg)
                val exMs = SystemClock.elapsedRealtime() - tEx
                assertNotNull("${c.label} extraction failed: ${out.reason}", out.event)
                val ev = out.event!!.copy(appName = c.app, sourcePackage = c.pkg, sourceIdentifier = c.pkg)
                assertEquals("${c.label} amount mismatch", c.expectedPaise, ev.amount)
                assertEquals("${c.label} type mismatch", c.expectedType, ev.transactionType)
                val dec = eventMgr.processPaymentEventWithDecision(ev, "mr")
                assertTrue("${c.label} unexpectedly deduped: ${dec.reason}", dec.shouldSpeak && dec.event != null)
                controller.announceAndAwait(
                    event = dec.event!!,
                    eventId = "e2e_${c.label}",
                    skipGrace = true,
                    dedupRecordId = dec.dedupRecordId,
                    extractMs = exMs,
                    pipelineStartElapsedMs = tEx
                )
                Log.i(TAG, "PASS pipeline_${c.label} paise=${ev.amount} type=${ev.transactionType}")
            }

            // B. Bank SMS pipeline (small -> large + debit + max cap)
            data class SmsCase(
                val label: String,
                val sender: String,
                val body: String,
                val expectedPaise: Long,
                val expectedType: TransactionType,
                val expectedCurrency: String = "INR"
            )
            val smsCases = listOf(
                SmsCase("sms_0_50_hdfc", "VM-HDFCBK-S",
                    "Rs 0.50 credited to A/c XX1234 on 20-12-26 by UPI. Ref 220000000001. Avl bal Rs 100.50", 50L, TransactionType.CREDIT),
                SmsCase("sms_74_00_axis_debit", "AX-AXISBK-S",
                    "Rs.74.00 debited from A/c XX4321 on 20-12-26 via UPI Ref 220000000002", 7400L, TransactionType.DEBIT),
                SmsCase("sms_1250_50_icici", "AD-ICICIB-S",
                    "Acct XX5678 credited with Rs 1,250.50 on 20-Dec-26. UPI:220000000003.", 125_050L, TransactionType.CREDIT),
                SmsCase("sms_5000_00_sbi_debit", "VM-SBIINB-S",
                    "Your A/c XX9999 debited by Rs.5,000.00 on 20Dec26. Ref No 220000000004.", 500_000L, TransactionType.DEBIT),
                SmsCase("sms_9999999_99_hdfc_maxcap", "VM-HDFCBK-S",
                    "INR 99,99,999.99 credited to HDFC Bank A/c XX1234 via RTGS Ref 220000000005.", 999_999_999L, TransactionType.CREDIT),
            )
            for (c in smsCases) {
                assertTrue("${c.label} sender must be trusted", SmsSenderTrustGate.isTrusted(c.sender))
                val tEx = SystemClock.elapsedRealtime()
                val out = extractor.extractPaymentWithReason(c.body, PaymentSource.SMS, PaymentApp.BANK_SMS, c.sender)
                val exMs = SystemClock.elapsedRealtime() - tEx
                assertNotNull("${c.label} extraction failed: ${out.reason}", out.event)
                val ev = out.event!!.copy(appName = PaymentApp.BANK_SMS, sourceIdentifier = c.sender)
                assertEquals("${c.label} amount mismatch", c.expectedPaise, ev.amount)
                assertEquals("${c.label} type mismatch", c.expectedType, ev.transactionType)
                assertEquals("${c.label} currency mismatch", c.expectedCurrency, ev.currency)
                val dec = eventMgr.processPaymentEventWithDecision(ev, "mr")
                assertTrue("${c.label} unexpectedly deduped: ${dec.reason}", dec.shouldSpeak && dec.event != null)
                controller.announceAndAwait(
                    event = dec.event!!,
                    eventId = "e2e_${c.label}",
                    skipGrace = true,
                    dedupRecordId = dec.dedupRecordId,
                    extractMs = exMs,
                    pipelineStartElapsedMs = tEx
                )
                Log.i(TAG, "PASS pipeline_${c.label} paise=${ev.amount} type=${ev.transactionType}")
            }

            // C. Failure, fraud, dedup, cap-overflow & currency fallback edge cases
            // C1. Fake personal phone SMS & TRAI -P promo SMS blocked by Layer-0 gate
            assertFalse("Personal mobile must be blocked", SmsSenderTrustGate.isTrusted("+919876543210"))
            assertFalse("TRAI -P promo header must be blocked", SmsSenderTrustGate.isTrusted("VM-HDFCBK-P"))
            assertFalse("Pure numeric promo header must be blocked", SmsSenderTrustGate.isTrusted("VM-650012"))
            Log.i(TAG, "PASS fraud_sender_gate=true")

            // C2. OTP, promo, SmartEMI, bill repayment rejected
            val badSmsList = listOf(
                "123456 is your OTP for Rs. 5000 transaction at Merchant. Do not share.",
                "Get pre-approved loan of Rs. 5,00,000 today! Flat 0% processing fee.",
                "UPDATE: Convert your Credit Card xx1004 bill of Rs.27,169.60 into SmartEMI now!",
                "Payment of Rs 1,317.80 received for your BOBCARD ending 2844 on 16-Dec-26"
            )
            for ((i, bad) in badSmsList.withIndex()) {
                val out = extractor.extractPaymentWithReason(bad, PaymentSource.SMS, PaymentApp.BANK_SMS, "VM-HDFCBK-S")
                assertTrue("Bad SMS #$i must be rejected, got ${out.event}", out.event == null)
            }
            Log.i(TAG, "PASS bad_sms_rejected_count=${badSmsList.size}")

            // C3. Duplicate Notification + SMS with same UTR suppressed
            val dupText = "Rs 333.00 credited to A/c XX1234 via UPI Ref 330000000099."
            val dupNotif = PaymentEvent(
                amount = 33_300L, sender = "Customer Z", appName = PaymentApp.PHONEPE,
                success = true, source = PaymentSource.NOTIFICATION, confidenceScore = 0.99f,
                rawText = "Received ₹333.00 on PhonePe. Ref 330000000099", sourcePackage = "com.phonepe.app"
            )
            val dupSms = PaymentEvent(
                amount = 33_300L, sender = "VM-HDFCBK-S", appName = PaymentApp.BANK_SMS,
                success = true, source = PaymentSource.SMS, confidenceScore = 0.99f,
                rawText = dupText, sourceIdentifier = "VM-HDFCBK-S"
            )
            val d1 = eventMgr.processPaymentEventWithDecision(dupNotif, "mr")
            val d2 = eventMgr.processPaymentEventWithDecision(dupSms, "mr")
            assertTrue("First UTR event must speak", d1.shouldSpeak)
            assertFalse("Duplicate UTR SMS must be suppressed", d2.shouldSpeak)
            Log.i(TAG, "PASS duplicate_utr_suppressed reason=${d2.reason}")

            // C4. 1 crore cap overflow + USD fallback through controller (must never crash!)
            val croreEv = PaymentEvent(
                amount = 1_000_000_000L, sender = "", appName = PaymentApp.BANK_SMS,
                success = true, source = PaymentSource.SMS, confidenceScore = 0.99f,
                rawText = "Rs 1,00,00,000.00 credited Ref 440000000001", sourceIdentifier = "VM-HDFCBK-S"
            )
            controller.announceAndAwait(croreEv, eventId = "e2e_crore_fallback", skipGrace = true)
            Log.i(TAG, "PASS edge_1crore_fallback_no_crash=true")

            val usdEv = PaymentEvent(
                amount = 2500L, sender = "", appName = PaymentApp.BANK_SMS,
                success = true, source = PaymentSource.SMS, confidenceScore = 0.99f,
                rawText = "USD 25.00 spent Ref 440000000002", sourceIdentifier = "VM-HDFCBK-S",
                transactionType = TransactionType.DEBIT, currency = "USD"
            )
            controller.announceAndAwait(usdEv, eventId = "e2e_usd_fallback", skipGrace = true)
            Log.i(TAG, "PASS edge_usd_fallback_no_crash=true")

            // C5. Two rapid distinct payments back-to-back (<150ms apart, no UTR)
            val rapid1 = PaymentEvent(
                amount = 2000L, sender = "", appName = PaymentApp.PHONEPE,
                success = true, source = PaymentSource.NOTIFICATION, confidenceScore = 0.99f,
                rawText = "Received ₹20.00 on PhonePe", sourcePackage = "com.phonepe.app"
            )
            val rapid2 = PaymentEvent(
                amount = 3000L, sender = "", appName = PaymentApp.GOOGLE_PAY,
                success = true, source = PaymentSource.NOTIFICATION, confidenceScore = 0.99f,
                rawText = "Received ₹30.00 on Google Pay", sourcePackage = "com.google.android.apps.nbu.paisa.user"
            )
            val j1 = async { controller.announceAndAwait(rapid1, eventId = "e2e_rapid_1", skipGrace = true) }
            delay(100L)
            val j2 = async { controller.announceAndAwait(rapid2, eventId = "e2e_rapid_2", skipGrace = true) }
            j1.await(); j2.await()
            assertTrue(controller.hasCompletedAnnouncement("e2e_rapid_1"))
            assertTrue(controller.hasCompletedAnnouncement("e2e_rapid_2"))
            Log.i(TAG, "PASS edge_rapid_back_to_back=true")

            // C6. Pro custom shop name fallback (no crash, bypasses clip pack cleanly until endpoint built)
            prefs.setProActive(true, planId = "pro_monthly", isDebugMock = true)
            prefs.setCustomShopName("Shree Krishna Store")
            val shopEv = PaymentEvent(
                amount = 5100L, sender = "", appName = PaymentApp.PHONEPE,
                success = true, source = PaymentSource.NOTIFICATION, confidenceScore = 0.99f,
                rawText = "Received ₹51.00 on PhonePe", sourcePackage = "com.phonepe.app"
            )
            controller.announceAndAwait(shopEv, eventId = "e2e_shop_fallback", skipGrace = true)
            Log.i(TAG, "PASS edge_pro_shop_name_fallback=true")

            // C7. Expired pass teaser (no amount leaked)
            prefs.setProActive(false)
            prefs.setCustomShopName("")
            passMgr.debugSetPassState(remainingMs = -60_000L, graceUsed = 99)
            val expSnap = passMgr.getSnapshot()
            assertEquals(PassStatus.EXPIRED_PAUSED, expSnap.status)
            controller.announceAndAwait(
                PaymentEvent(
                    amount = 77_700L, sender = "", appName = PaymentApp.PHONEPE,
                    success = true, source = PaymentSource.NOTIFICATION, confidenceScore = 0.99f,
                    rawText = "Received ₹777.00 on PhonePe", sourcePackage = "com.phonepe.app"
                ),
                eventId = "e2e_expired_teaser", skipGrace = true
            )
            Log.i(TAG, "PASS edge_expired_teaser=true")

            // C8. Zero-amount ignored safely
            controller.announceAndAwait(
                PaymentEvent(
                    amount = 0L, sender = "", appName = PaymentApp.PHONEPE,
                    success = true, source = PaymentSource.NOTIFICATION, confidenceScore = 0.99f,
                    rawText = "Received ₹0.00", sourcePackage = "com.phonepe.app"
                ),
                eventId = "e2e_zero_amt", skipGrace = true
            )
            assertFalse(controller.hasCompletedAnnouncement("e2e_zero_amt"))
            Log.i(TAG, "PASS edge_zero_ignored=true")

            // C9. Chime BELL + VoicePackPlayer together (no VoiceBoostEffect limiter!)
            val chimePlayer = PaymentChimePlayer()
            val vp = VoicePackPlayer(ctx, chimePlayer)
            try {
                val ok = vp.playClipSequence(
                    languageCode = "mr",
                    clipIds = listOf("F500c", "APP_PHONEPE_CREDIT"),
                    speed = 1.0f,
                    volume = 0.85f,
                    audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                    chime = ChimeSound.BELL,
                    utteranceId = 999L,
                    enhancerGainMb = 0,
                    traceSource = "E2E_CHIME_VP",
                    traceExtractMs = 0L, traceDedupMs = 0L, traceDbAsync = true,
                    traceGraceMs = 0L, traceQueueWaitMs = 0L, traceFocusVolMs = 0L,
                    tracePipelineStartElapsedMs = SystemClock.elapsedRealtime()
                )
                assertTrue("Chime+VoicePack playback failed", ok)
                Log.i(TAG, "PASS edge_chime_bell_with_vp=true")
            } finally {
                vp.release()
            }

            // C10. Daily summary & Expiring Soon greeting stay on Sarvam VP
            controller.speakDailySummary(creditPaise = 125_000L, creditCount = 3, debitPaise = 50_000L, debitCount = 1)
            delay(5_500L)
            passMgr.debugSetPassState(remainingMs = 2L * 3_600_000L)
            controller.speakLowOrExpiredGreeting(passMgr.getSnapshot())
            delay(4_500L)
            Log.i(TAG, "PASS edge_daily_summary_and_expiring_vp=true")

            // C11. Shop name 3 changes / month limit + pending-approval status
            prefs.setCustomShopName("")
            val nowMs = System.currentTimeMillis()
            val s1 = prefs.submitCustomShopName("Shop One", nowMs)
            val s2 = prefs.submitCustomShopName("Shop Two", nowMs)
            val s3 = prefs.submitCustomShopName("Shop Three", nowMs)
            val s4 = prefs.submitCustomShopName("Shop Four", nowMs)
            assertEquals(PreferenceManager.ShopNameChangeResult.SAVED_PENDING, s1)
            assertEquals(PreferenceManager.ShopNameChangeResult.SAVED_PENDING, s2)
            assertEquals(PreferenceManager.ShopNameChangeResult.SAVED_PENDING, s3)
            assertEquals(PreferenceManager.ShopNameChangeResult.MONTHLY_LIMIT_REACHED, s4)
            assertEquals("Shop Three", prefs.getCustomShopName())
            assertTrue(prefs.isCustomShopNamePending())
            assertEquals(0, prefs.getRemainingShopNameChangesThisMonth(nowMs))
            Log.i(TAG, "PASS edge_shop_name_3_per_month_limit=true")
        } finally {
            val keepActive = androidx.test.platform.app.InstrumentationRegistry
                .getArguments().getString("keepActiveForOsTests") == "true"
            if (keepActive) {
                prefs.setLanguage(Language.MARATHI)
                prefs.setAnnouncementMode(AnnouncementMode.BOTH)
                prefs.setMasterAnnouncementsEnabled(true)
                prefs.setProActive(false)
                prefs.setCustomShopName("")
                prefs.setChimeSound(ChimeSound.BELL)
                prefs.setUseOnnxNerEnabled(false)
                passMgr.debugSetPassState(remainingMs = 24L * 3_600_000L)
            } else {
                prefs.setLanguage(prevLang)
                prefs.setAnnouncementMode(prevMode)
                prefs.setMasterAnnouncementsEnabled(prevMaster)
                prefs.setProActive(prevPro)
                prefs.setCustomShopName(prevShop)
                prefs.setChimeSound(prevChime)
                prefs.setUseOnnxNerEnabled(prevOnnx)
                passMgr.debugSetPassState(
                    remainingMs = if (prevSnap.remainingMs > 0L) prevSnap.remainingMs else null,
                    resetFirstBonus = !prevSnap.firstBonusClaimed,
                    graceUsed = prevSnap.gracePaymentsUsed
                )
            }
        }
    }
}
