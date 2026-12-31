package com.pp.payspeak.ui.components

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.ui.PlayerView
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import com.pp.payspeak.services.PaymentAnnouncerController
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

private const val ONBOARDING_VIDEO_CACHE_VER = "v4"

/**
 * Bulletproof 5:4 Onboarding Video Card (Media3 ExoPlayer + TextureView + Responsive Fallback Stage).
 *
 * Reliability guarantees:
 * - Uses `TextureView` (`view_onboarding_player.xml`) so video clips smoothly inside rounded
 *   `MaterialCardView` corners and never blacks out inside `ViewPager2`.
 * - Tracks `onIsPlayingChanged`, `onPlayWhenReadyChanged`, and `onPlaybackStateChanged` so the
 *   Play/Pause icon and buffering spinner NEVER desync (even after AudioFocus loss from voice help).
 * - Preserves `activeLangCode` & `savedPositionMs` across `ViewPager2` detach/reattach and handles
 *   `startForLanguage` invoked before window attach via `onAttachedToWindow()`.
 * - Vertical `LinearLayout` bottom overlay guarantees captions, progress bar, timer, and play/mute
 *   controls never overlap even at 1.3x–1.5x accessibility font sizes.
 * - Single-stream playback avoids redundant parallel MP4 downloads over mobile data.
 */
@OptIn(UnstableApi::class)
class OnboardingVideoCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : MaterialCardView(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val playerView: PlayerView
    private val bufferingSpinner: ProgressBar
    private val fallbackStage: FrameLayout
    private val rippleOuter: View
    private val rippleInner: View
    private val phoneAlertPill: LinearLayout
    private val tvStageAmount: TextView
    private val tvStageBadge: TextView
    private val stageWave: AcousticWaveView
    private val tvCaption: TextView
    private val tvTimer: TextView
    private val progressBar: ProgressBar
    private val btnPlayPause: ImageButton
    private val btnMute: ImageButton

    private var exoPlayer: ExoPlayer? = null
    private var stageAnimatorSet: AnimatorSet? = null
    private var fallbackCaptions: List<String> = emptyList()
    private var fallbackIndex = 0
    private var isPlayingFallback = false
    private var isMuted = false
    private var userPaused = false
    private var isLifecyclePaused = false
    private var isInitializingPlayer = false
    private var hasRenderedVideoFrame = false
    private var hasVideoError = false
    private var activeLangCode: String? = null
    private var savedPositionMs: Long = 0L
    private var lastProgressPct: Int = -1
    private var lastTimerSec: Int = -1
    private var onSpeakNarration: (() -> Unit)? = null
    private val initGeneration = AtomicLong(0L)

    companion object {
        private val cacheStatExecutor = Executors.newSingleThreadExecutor()
    }

    private val demoAmounts = listOf("+₹500", "+₹1,250", "+₹280", "+₹2,400")
    private val demoApps = listOf("PhonePe", "Google Pay", "Paytm", "BHIM UPI")

    private val mainHandler = Handler(Looper.getMainLooper())
    private val exoProgressTicker = object : Runnable {
        override fun run() {
            val exo = exoPlayer ?: return
            if (!hasRenderedVideoFrame) return
            val dur = exo.duration
            val pos = exo.currentPosition
            if (dur > 0L) {
                savedPositionMs = pos
                val pct = ((pos * 100L) / dur).toInt().coerceIn(0, 100)
                if (pct != lastProgressPct) {
                    lastProgressPct = pct
                    progressBar.progress = pct
                }
                val durSec = ((dur + 500L) / 1000L).toInt().coerceAtLeast(1)
                val posSec = (pos / 1000L).toInt().coerceIn(0, durSec)
                if (posSec != lastTimerSec) {
                    lastTimerSec = posSec
                    tvTimer.text = String.format(Locale.US, "%d:%02d / %d:%02d", posSec / 60, posSec % 60, durSec / 60, durSec % 60)
                }
            }
            if (exo.isPlaying) {
                mainHandler.postDelayed(this, 500L)
            }
        }
    }

    private val fallbackTicker = object : Runnable {
        override fun run() {
            if (!isPlayingFallback || fallbackCaptions.isEmpty() || !isAttachedToWindow) return
            fallbackIndex = (fallbackIndex + 1) % fallbackCaptions.size
            val nextCaption = fallbackCaptions[fallbackIndex]
            animateStageBeat(fallbackIndex)
            tvCaption.animate().cancel()
            tvCaption.animate().alpha(0f).setDuration(150).withEndAction {
                if (!isAttachedToWindow) return@withEndAction
                tvCaption.text = nextCaption
                tvCaption.animate().alpha(1f).setDuration(220).start()
            }.start()
            val progressPct = ((fallbackIndex + 1) * 100) / fallbackCaptions.size
            progressBar.progress = progressPct
            val sec = ((fallbackIndex + 1) * 6).coerceAtMost(24)
            tvTimer.text = String.format(Locale.US, "0:%02d / 0:24", sec)
            mainHandler.postDelayed(this, 4500L)
        }
    }

    init {
        radius = 18f * density
        cardElevation = 0f
        strokeWidth = (1 * density).toInt()
        strokeColor = ContextCompat.getColor(context, R.color.md_theme_outlineVariant)
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.ps_navy_start))

        val root = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        // 1. Media3 TextureView Player (always VISIBLE so TextureView attaches immediately; alpha fades in on frame 1)
        playerView = LayoutInflater.from(context).inflate(R.layout.view_onboarding_player, root, false) as PlayerView
        playerView.alpha = 0f
        playerView.setOnClickListener { togglePlayPause() }
        root.addView(playerView)

        // 2. Responsive Native Animated Product Stage (shown while buffering or offline)
        fallbackStage = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    ContextCompat.getColor(context, R.color.ps_navy_start),
                    ContextCompat.getColor(context, R.color.ps_navy_end),
                    ContextCompat.getColor(context, R.color.ps_video_stage_deep)
                )
            )
            setPadding(0, 0, 0, (118 * density).toInt())
            setOnClickListener { togglePlayPause() }
        }

        rippleOuter = View(context).apply {
            layoutParams = FrameLayout.LayoutParams((176 * density).toInt(), (176 * density).toInt(), Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke((2 * density).toInt(), ContextCompat.getColor(context, R.color.ps_video_ripple_outer_stroke))
                setColor(ContextCompat.getColor(context, R.color.ps_video_ripple_outer_fill))
            }
        }
        fallbackStage.addView(rippleOuter)

        rippleInner = View(context).apply {
            layoutParams = FrameLayout.LayoutParams((120 * density).toInt(), (120 * density).toInt(), Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke((2 * density).toInt(), ContextCompat.getColor(context, R.color.ps_video_ripple_inner_stroke))
                setColor(ContextCompat.getColor(context, R.color.ps_video_ripple_inner_fill))
            }
        }
        fallbackStage.addView(rippleInner)

        phoneAlertPill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((20 * density).toInt(), (14 * density).toInt(), (20 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 22f * density
                setColor(ContextCompat.getColor(context, R.color.ps_video_pill_bg))
                setStroke((1.5f * density).toInt(), ContextCompat.getColor(context, R.color.ps_video_pill_stroke))
            }
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        badgeRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_soundwave_brand)
            contentDescription = null
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_on_navy_accent))
            layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            }
        })
        tvStageBadge = TextView(context).apply {
            text = demoApps[0]
            textSize = 12f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
            setTextColor(ContextCompat.getColor(context, R.color.ps_on_navy_accent))
        }
        badgeRow.addView(tvStageBadge)
        phoneAlertPill.addView(badgeRow)

        tvStageAmount = TextView(context).apply {
            text = demoAmounts[0]
            textSize = 30f
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_extrabold)
            setTextColor(Color.WHITE)
            setPadding(0, (4 * density).toInt(), 0, (6 * density).toInt())
        }
        phoneAlertPill.addView(tvStageAmount)

        stageWave = AcousticWaveView(context).apply {
            layoutParams = LinearLayout.LayoutParams((68 * density).toInt(), (24 * density).toInt())
            setBarColor(ContextCompat.getColor(context, R.color.ps_on_navy_accent))
        }
        phoneAlertPill.addView(stageWave)
        fallbackStage.addView(phoneAlertPill)
        root.addView(fallbackStage)

        // Centered lightweight buffering spinner shown ONLY while buffering active video
        bufferingSpinner = ProgressBar(context).apply {
            layoutParams = FrameLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt(), Gravity.CENTER)
            indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
            visibility = View.GONE
        }
        root.addView(bufferingSpinner)

        // 3. Bottom Scrim + Vertical Non-Overlapping Overlay Stack (Caption -> Progress/Timer -> Controls)
        val bottomOverlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            setPadding((14 * density).toInt(), (26 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, ContextCompat.getColor(context, R.color.ps_video_scrim_end))
            )
        }

        // Captions (shown only in fallback stage; rendered MP4 already has crisp subtitles)
        tvCaption = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_bold)
            setShadowLayer(6f, 0f, 2f, ContextCompat.getColor(context, R.color.ps_video_caption_shadow))
        }
        bottomOverlay.addView(tvCaption)

        // Progress bar + timer on one horizontal flex row (zero overlap at any font scale!)
        val progressRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(0, (4 * density).toInt(), 1f).apply {
                marginEnd = (10 * density).toInt()
            }
            max = 100
            progress = 0
            progressTintList = ContextCompat.getColorStateList(context, R.color.md_theme_secondary)
            progressBackgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_video_progress_track))
        }
        progressRow.addView(progressBar)

        tvTimer = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT
            )
            text = "0:00 / 0:24"
            textSize = 11f
            maxLines = 1
            setTextColor(ContextCompat.getColor(context, R.color.ps_on_navy_secondary))
            typeface = ResourcesCompat.getFont(context, R.font.anek_latin_semibold)
        }
        progressRow.addView(tvTimer)
        bottomOverlay.addView(progressRow)

        // Circular Play/Pause & Mute controls row
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            )
        }
        val circleBg = {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(context, R.color.ps_video_control_bg))
            }
        }
        btnPlayPause = ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            background = circleBg()
            contentDescription = context.getString(R.string.onboarding_play_pause_cd)
            setImageResource(R.drawable.ic_pause)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_soundbox_on_face))
            setOnClickListener { togglePlayPause() }
        }
        controlsRow.addView(btnPlayPause)

        controlsRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        btnMute = ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            background = circleBg()
            contentDescription = context.getString(R.string.onboarding_mute_cd)
            setImageResource(R.drawable.ic_volume_up)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_soundbox_on_face))
            setOnClickListener { toggleMute() }
        }
        controlsRow.addView(btnMute)
        bottomOverlay.addView(controlsRow)

        root.addView(bottomOverlay)
        addView(root)
    }

    fun startForLanguage(
        langCode: String,
        captions: List<String>,
        onSpeakFallback: () -> Unit
    ) {
        activeLangCode = langCode.lowercase(Locale.US)
        fallbackCaptions = captions
        onSpeakNarration = onSpeakFallback
        fallbackIndex = 0
        savedPositionMs = 0L
        userPaused = false
        isLifecyclePaused = false
        hasVideoError = false
        tvCaption.text = captions.firstOrNull().orEmpty()

        initializePlayer(startAtMs = 0L, autoPlay = true)
    }

    /** Restores playback seamlessly when returning to Step 1 in ViewPager2 or resuming Activity. */
    fun resumePlaybackIfNotUserPaused() {
        activeLangCode ?: return
        isLifecyclePaused = false
        if (userPaused) {
            btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
            return
        }
        if (isInitializingPlayer) return
        val exo = exoPlayer
        if (exo == null || hasVideoError) {
            initializePlayer(startAtMs = savedPositionMs, autoPlay = true)
        } else {
            if (exo.playbackState == Player.STATE_IDLE) {
                exo.prepare()
            } else if (exo.playbackState == Player.STATE_ENDED) {
                exo.seekTo(0L)
            }
            exo.playWhenReady = true
            exo.play()
        }
    }

    private fun remoteVideoUrl(langCode: String): String =
        "${BuildConfig.VIDEO_CDN_BASE_URL.trimEnd('/')}/onboarding_${langCode}.mp4?v=$ONBOARDING_VIDEO_CACHE_VER"

    private fun initializePlayer(startAtMs: Long, autoPlay: Boolean) {
        val lang = activeLangCode ?: return
        releasePlayerInternal(clearLang = false)
        val gen = initGeneration.incrementAndGet()
        isInitializingPlayer = true
        hasRenderedVideoFrame = false
        hasVideoError = false
        lastProgressPct = -1
        lastTimerSec = -1
        playerView.animate().cancel()
        playerView.alpha = 0f
        fallbackStage.visibility = View.VISIBLE
        tvCaption.visibility = View.VISIBLE
        startFallbackMode(autoSpeak = false)

        val localFile = File(File(context.cacheDir, "onboarding_videos"), "onboarding_${lang}_$ONBOARDING_VIDEO_CACHE_VER.mp4")
        cacheStatExecutor.execute {
            val useLocal = localFile.isFile && localFile.length() > 50_000L
            val resolvedItem = if (useLocal) {
                MediaItem.fromUri(Uri.fromFile(localFile))
            } else {
                MediaItem.fromUri(remoteVideoUrl(lang))
            }
            mainHandler.post {
                if (gen != initGeneration.get() || activeLangCode != lang || isLifecyclePaused || !isAttachedToWindow) {
                    isInitializingPlayer = false
                    return@post
                }
                attachAndPreparePlayer(gen, resolvedItem, localFile, startAtMs, autoPlay)
            }
        }
    }

    private fun attachAndPreparePlayer(
        gen: Long,
        mediaItem: MediaItem,
        localFile: File,
        startAtMs: Long,
        autoPlay: Boolean
    ) {
        isInitializingPlayer = false
        if (gen != initGeneration.get() || isLifecyclePaused || !isAttachedToWindow) return

        // Defensively release any pre-existing player before allocating a fresh hardware decoder
        exoPlayer?.let { prev ->
            playerView.player = null
            runCatching { prev.release() }
            exoPlayer = null
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val player = try {
            // 1) VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF stops ExoPlayer from voting 30 Hz ExactOrMultiple
            //    onto the Activity window layer, which caused 60↔120 Hz LTPO OLED gamma/brightness
            //    strobing on Android 15–17 (dvrrWindowFrameRateHint=true).
            // 2) SafeVideoRenderersFactory disables Media3 1.5.1 detached-surface mode (upstream
            //    androidx/media#2059 flickering bug on Android 15+ / OPPO / OnePlus / Xiaomi).
            ExoPlayer.Builder(context, SafeVideoRenderersFactory(context))
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
                .build()
        } catch (t: Throwable) {
            if (t is VirtualMachineError && t !is OutOfMemoryError) throw t
            hasVideoError = true
            hasRenderedVideoFrame = false
            bufferingSpinner.visibility = View.GONE
            playerView.animate().cancel()
            playerView.alpha = 0f
            fallbackStage.visibility = View.VISIBLE
            tvCaption.visibility = View.VISIBLE
            startFallbackMode(autoSpeak = false)
            return
        }

        exoPlayer = player
        playerView.player = player
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.volume = if (isMuted) 0f else 1f
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasRenderedVideoFrame = true
                hasVideoError = false
                stopFallbackTicker()
                tvCaption.visibility = View.GONE
                bufferingSpinner.visibility = View.GONE
                playerView.animate().cancel()
                playerView.animate()
                    .alpha(1f)
                    .setDuration(180L)
                    .withEndAction {
                        if (hasRenderedVideoFrame && isAttachedToWindow) {
                            fallbackStage.visibility = View.GONE
                        }
                    }
                    .start()
                syncPlayButtonAndTicker(player)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncPlayButtonAndTicker(player)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                syncPlayButtonAndTicker(player)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                bufferingSpinner.visibility =
                    if (hasRenderedVideoFrame && playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                syncPlayButtonAndTicker(player)
            }

            override fun onPlayerError(error: PlaybackException) {
                hasVideoError = true
                hasRenderedVideoFrame = false
                bufferingSpinner.visibility = View.GONE
                mainHandler.removeCallbacks(exoProgressTicker)
                playerView.animate().cancel()
                playerView.alpha = 0f
                fallbackStage.visibility = View.VISIBLE
                tvCaption.visibility = View.VISIBLE
                // Delete potentially corrupted cached file off the UI thread so next retry fetches clean copy
                cacheStatExecutor.execute { runCatching { if (localFile.isFile) localFile.delete() } }
                startFallbackMode(autoSpeak = false)
            }
        })

        try {
            player.setMediaItem(mediaItem)
            if (startAtMs > 0L) {
                player.seekTo(startAtMs)
            }
            player.playWhenReady = autoPlay && !userPaused
            player.prepare()
        } catch (t: Throwable) {
            if (t is VirtualMachineError && t !is OutOfMemoryError) throw t
            playerView.player = null
            runCatching { player.release() }
            exoPlayer = null
            hasVideoError = true
            hasRenderedVideoFrame = false
            bufferingSpinner.visibility = View.GONE
            playerView.alpha = 0f
            fallbackStage.visibility = View.VISIBLE
            tvCaption.visibility = View.VISIBLE
            startFallbackMode(autoSpeak = false)
        }
    }

    private fun syncPlayButtonAndTicker(player: ExoPlayer) {
        if (!hasRenderedVideoFrame) return
        val activelyPlayingOrLoading = player.isPlaying ||
            (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
        btnPlayPause.setImageResource(if (activelyPlayingOrLoading) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        mainHandler.removeCallbacks(exoProgressTicker)
        if (player.isPlaying) {
            mainHandler.post(exoProgressTicker)
        }
    }

    private fun animateStageBeat(index: Int) {
        tvStageAmount.text = demoAmounts[index % demoAmounts.size]
        tvStageBadge.text = demoApps[index % demoApps.size]
        if (!MotionExtensions.isMotionEnabled()) return
        phoneAlertPill.translationY = -14f * density
        phoneAlertPill.alpha = 0.65f
        phoneAlertPill.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(380L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    private fun togglePlayPause() {
        // Stop any active PaySpeak voice help so AudioFocus never conflicts with video playback
        PaymentAnnouncerController.getInstance(context).stopPreviews()

        val exo = exoPlayer
        if (exo == null || hasVideoError) {
            // If offline fallback animation is currently playing, honor Pause instead of retry-looping!
            if (isPlayingFallback && !userPaused) {
                pausePlayback()
            } else {
                userPaused = false
                isLifecyclePaused = false
                initializePlayer(startAtMs = savedPositionMs, autoPlay = true)
            }
            return
        }

        if (hasRenderedVideoFrame) {
            val shouldPause = exo.isPlaying || (exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING)
            if (shouldPause) {
                userPaused = true
                savedPositionMs = exo.currentPosition
                exo.playWhenReady = false
                exo.pause()
                mainHandler.removeCallbacks(exoProgressTicker)
                btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
            } else {
                userPaused = false
                isLifecyclePaused = false
                if (exo.playbackState == Player.STATE_IDLE) {
                    exo.prepare()
                } else if (exo.playbackState == Player.STATE_ENDED) {
                    exo.seekTo(0L)
                }
                exo.playWhenReady = true
                exo.play()
                btnPlayPause.setImageResource(R.drawable.ic_pause)
                mainHandler.removeCallbacks(exoProgressTicker)
                mainHandler.post(exoProgressTicker)
            }
        } else {
            // Still buffering first frame or offline fallback
            if (isPlayingFallback && !userPaused) {
                pausePlayback()
            } else {
                userPaused = false
                isLifecyclePaused = false
                if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
                exo.playWhenReady = true
                exo.play()
                startFallbackMode(autoSpeak = false)
            }
        }
    }

    private fun toggleMute() {
        isMuted = !isMuted
        exoPlayer?.volume = if (isMuted) 0f else 1f
        btnMute.setImageResource(if (isMuted) R.drawable.ic_volume_off else R.drawable.ic_volume_up)
        btnMute.alpha = if (isMuted) 0.72f else 1.0f
        if (isMuted) {
            PaymentAnnouncerController.getInstance(context).stopPreviews()
        } else if (!hasRenderedVideoFrame) {
            onSpeakNarration?.invoke()
        }
    }

    private fun startFallbackMode(autoSpeak: Boolean) {
        isPlayingFallback = true
        btnPlayPause.setImageResource(R.drawable.ic_pause)
        stageWave.startAnimating(intense = true)
        if (MotionExtensions.isMotionEnabled() && stageAnimatorSet == null) {
            val outerAnim = ObjectAnimator.ofPropertyValuesHolder(
                rippleOuter,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.86f, 1.24f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.86f, 1.24f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.85f, 0.08f)
            ).apply {
                duration = 1900L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
            }
            val innerAnim = ObjectAnimator.ofPropertyValuesHolder(
                rippleInner,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.92f, 1.18f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.92f, 1.18f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.9f, 0.25f)
            ).apply {
                duration = 1500L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
            }
            stageAnimatorSet = AnimatorSet().apply {
                playTogether(outerAnim as Animator, innerAnim as Animator)
                start()
            }
        }
        mainHandler.removeCallbacks(fallbackTicker)
        mainHandler.postDelayed(fallbackTicker, 4200L)
        if (autoSpeak && !isMuted) onSpeakNarration?.invoke()
    }

    private fun stopFallbackTicker() {
        isPlayingFallback = false
        mainHandler.removeCallbacks(fallbackTicker)
        tvCaption.animate().cancel()
        phoneAlertPill.animate().cancel()
        stageWave.setIdle()
        stageAnimatorSet?.cancel()
        stageAnimatorSet = null
    }

    /** Soft pause triggered by Fragment lifecycle or Listen button (does NOT permanently lock userPaused). */
    fun pausePlaybackForLifecycle() {
        pauseInternal(fromLifecycle = true)
    }

    fun pausePlayback() {
        userPaused = true
        pauseInternal(fromLifecycle = false)
    }

    private fun pauseInternal(fromLifecycle: Boolean) {
        if (fromLifecycle) {
            isLifecyclePaused = true
        }
        isInitializingPlayer = false
        initGeneration.incrementAndGet()
        exoPlayer?.let { exo ->
            savedPositionMs = exo.currentPosition
            exo.playWhenReady = false
            exo.pause()
        }
        mainHandler.removeCallbacks(exoProgressTicker)
        stopFallbackTicker()
        btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
    }

    private fun releasePlayerInternal(clearLang: Boolean) {
        initGeneration.incrementAndGet()
        isInitializingPlayer = false
        lastProgressPct = -1
        lastTimerSec = -1
        mainHandler.removeCallbacks(exoProgressTicker)
        stopFallbackTicker()
        playerView.animate().cancel()
        bufferingSpinner.visibility = View.GONE
        exoPlayer?.let { exo ->
            savedPositionMs = exo.currentPosition.coerceAtLeast(savedPositionMs)
            playerView.player = null
            exo.release()
        }
        exoPlayer = null
        if (clearLang) {
            activeLangCode = null
        }
    }

    private class SafeVideoRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>
        ) {
            out.add(
                object : MediaCodecVideoRenderer(
                    context,
                    codecAdapterFactory,
                    mediaCodecSelector,
                    allowedVideoJoiningTimeMs,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
                ) {
                    override fun shouldUseDetachedSurface(codecInfo: MediaCodecInfo): Boolean = false
                }
            )
        }
    }

    fun releasePlayer() {
        releasePlayerInternal(clearLang = true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Recover if startForLanguage() ran before window attach completed
        if (activeLangCode != null && exoPlayer == null && !isInitializingPlayer && !userPaused && !isLifecyclePaused) {
            initializePlayer(startAtMs = savedPositionMs, autoPlay = true)
        }
    }

    override fun onDetachedFromWindow() {
        // Save position & release hardware decoder cleanly without erasing activeLangCode so ViewPager2
        // re-attachment immediately recovers playback!
        releasePlayerInternal(clearLang = false)
        super.onDetachedFromWindow()
    }
}
