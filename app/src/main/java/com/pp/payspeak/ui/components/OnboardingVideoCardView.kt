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
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.card.MaterialCardView
import com.pp.payspeak.BuildConfig
import com.pp.payspeak.R
import java.util.Locale

/**
 * Responsive 4:5 Animated Product Walkthrough Video Card for PaySpeak Onboarding.
 *
 * - Streams the full-motion 30fps language-specific MP4 from Cloudflare R2
 *   (`BuildConfig.VIDEO_CDN_BASE_URL/onboarding_{lang}.mp4`) via Media3 ExoPlayer with
 *   proper AudioFocus cooperation (`USAGE_MEDIA` / `CONTENT_TYPE_SPEECH`).
 * - Frame 0 and offline mode display a live, responsive native Android animated PaySpeak
 *   product stage (pulsing emerald soundwaves, sliding `+₹500.00` UPI alert pill, live
 *   `AcousticWaveView`, and synced regional captions) — never a static photo or black box.
 */
@OptIn(UnstableApi::class)
class OnboardingVideoCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : MaterialCardView(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val playerView: PlayerView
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
    private var onSpeakNarration: (() -> Unit)? = null

    private val demoAmounts = listOf("+₹500", "+₹1,250", "+₹280", "+₹2,400")
    private val demoApps = listOf("PhonePe", "Google Pay", "Paytm", "BHIM UPI")

    private val mainHandler = Handler(Looper.getMainLooper())
    private val exoProgressTicker = object : Runnable {
        override fun run() {
            val exo = exoPlayer ?: return
            if (playerView.visibility != View.VISIBLE) return
            val dur = exo.duration
            val pos = exo.currentPosition
            if (dur > 0L) {
                val pct = ((pos * 100L) / dur).toInt().coerceIn(0, 100)
                progressBar.progress = pct
                val posSec = (pos / 1000L).toInt().coerceAtLeast(0)
                val durSec = (dur / 1000L).toInt().coerceAtLeast(1)
                tvTimer.text = String.format(Locale.US, "%d:%02d / %d:%02d", posSec / 60, posSec % 60, durSec / 60, durSec % 60)
            }
            mainHandler.postDelayed(this, 250L)
        }
    }
    private val fallbackTicker = object : Runnable {
        override fun run() {
            if (!isPlayingFallback || fallbackCaptions.isEmpty()) return
            fallbackIndex = (fallbackIndex + 1) % fallbackCaptions.size
            animateStageBeat(fallbackIndex)
            tvCaption.animate().alpha(0f).setDuration(150).withEndAction {
                tvCaption.text = fallbackCaptions[fallbackIndex]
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

        // 1. Media3 Video Layer (streams full-motion 30fps animated MP4 from Cloudflare R2)
        playerView = PlayerView(context).apply {
            layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(ContextCompat.getColor(context, R.color.ps_navy_start))
            visibility = View.INVISIBLE
        }
        root.addView(playerView)

        // 2. Responsive Native Animated Product Stage (Frame 0 & offline fallback — zero static photo!)
        fallbackStage = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    ContextCompat.getColor(context, R.color.ps_navy_start),
                    ContextCompat.getColor(context, R.color.ps_navy_end),
                    Color.parseColor("#0B2A24")
                )
            )
        }

        // Concentric pulsing emerald acoustic rings
        rippleOuter = View(context).apply {
            layoutParams = FrameLayout.LayoutParams((196 * density).toInt(), (196 * density).toInt(), Gravity.CENTER).apply {
                bottomMargin = (40 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke((2 * density).toInt(), Color.parseColor("#5534D399"))
                setColor(Color.parseColor("#1834D399"))
            }
        }
        fallbackStage.addView(rippleOuter)

        rippleInner = View(context).apply {
            layoutParams = FrameLayout.LayoutParams((132 * density).toInt(), (132 * density).toInt(), Gravity.CENTER).apply {
                bottomMargin = (40 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke((2 * density).toInt(), Color.parseColor("#8834D399"))
                setColor(Color.parseColor("#24059669"))
            }
        }
        fallbackStage.addView(rippleInner)

        // Animated floating PaySpeak soundbox alert card
        phoneAlertPill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((22 * density).toInt(), (18 * density).toInt(), (22 * density).toInt(), (18 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 22f * density
                setColor(Color.parseColor("#EE141E36"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#6634D399"))
            }
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                bottomMargin = (40 * density).toInt()
            }
        }

        val badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        badgeRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_soundwave_brand)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ps_on_navy_accent))
            layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            }
        })
        tvStageBadge = TextView(context).apply {
            text = demoApps[0]
            textSize = 12f
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
            setTextColor(ContextCompat.getColor(context, R.color.ps_on_navy_accent))
        }
        badgeRow.addView(tvStageBadge)
        phoneAlertPill.addView(badgeRow)

        tvStageAmount = TextView(context).apply {
            text = demoAmounts[0]
            textSize = 32f
            typeface = ResourcesCompat.getFont(context, R.font.manrope_extrabold)
            setTextColor(Color.WHITE)
            setPadding(0, (6 * density).toInt(), 0, (8 * density).toInt())
        }
        phoneAlertPill.addView(tvStageAmount)

        stageWave = AcousticWaveView(context).apply {
            layoutParams = LinearLayout.LayoutParams((68 * density).toInt(), (26 * density).toInt())
        }
        phoneAlertPill.addView(stageWave)
        fallbackStage.addView(phoneAlertPill)
        root.addView(fallbackStage)

        // 3. Bottom Contrast Scrim
        val scrim = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                (170 * density).toInt(),
                Gravity.BOTTOM
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, Color.parseColor("#D90B132B"))
            )
        }
        root.addView(scrim)

        // 4. Large readable merchant captions (shown in native animated fallback)
        tvCaption = TextView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                setMargins((16 * density).toInt(), 0, (16 * density).toInt(), (74 * density).toInt())
            }
            gravity = Gravity.CENTER
            textSize = 15f
            setTextColor(Color.WHITE)
            typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
            setShadowLayer(6f, 0f, 2f, Color.parseColor("#99000000"))
        }
        root.addView(tvCaption)

        // 5. Emerald progress bar + timer
        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                (4 * density).toInt(),
                Gravity.BOTTOM
            ).apply {
                setMargins((16 * density).toInt(), 0, (88 * density).toInt(), (56 * density).toInt())
            }
            max = 100
            progress = 25
            progressTintList = ContextCompat.getColorStateList(context, R.color.ps_emerald_end)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
        }
        root.addView(progressBar)

        tvTimer = TextView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(0, 0, (16 * density).toInt(), (50 * density).toInt())
            }
            text = "0:06 / 0:24"
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.ps_on_navy_secondary))
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
        }
        root.addView(tvTimer)

        // 6. Accessible circular Play/Pause & Mute controls
        val circleBg = {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#880B132B"))
            }
        }
        btnPlayPause = ImageButton(context).apply {
            layoutParams = FrameLayout.LayoutParams((42 * density).toInt(), (42 * density).toInt(), Gravity.BOTTOM or Gravity.START).apply {
                setMargins((16 * density).toInt(), 0, 0, (10 * density).toInt())
            }
            background = circleBg()
            contentDescription = context.getString(R.string.onboarding_play_pause_cd)
            setImageResource(R.drawable.ic_pause)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            setOnClickListener { togglePlayPause() }
        }
        root.addView(btnPlayPause)

        btnMute = ImageButton(context).apply {
            layoutParams = FrameLayout.LayoutParams((42 * density).toInt(), (42 * density).toInt(), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, (16 * density).toInt(), (10 * density).toInt())
            }
            background = circleBg()
            contentDescription = context.getString(R.string.onboarding_mute_cd)
            setImageResource(R.drawable.ic_volume_up)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            setOnClickListener { toggleMute() }
        }
        root.addView(btnMute)

        addView(root)
    }

    fun startForLanguage(
        langCode: String,
        captions: List<String>,
        onSpeakFallback: () -> Unit
    ) {
        fallbackCaptions = captions
        onSpeakNarration = onSpeakFallback
        fallbackIndex = 0
        userPaused = false
        tvCaption.text = captions.firstOrNull().orEmpty()

        // Release any previous player first, then start responsive animated Frame-0 stage while R2 buffers
        releasePlayer()
        startFallbackMode(autoSpeak = false)

        val videoUrl = "${BuildConfig.VIDEO_CDN_BASE_URL.trimEnd('/')}/onboarding_${langCode.lowercase(Locale.US)}.mp4"
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .build()
            .also { exo ->
                exoPlayer = exo
                playerView.player = exo
                exo.repeatMode = Player.REPEAT_MODE_ONE
                exo.volume = if (isMuted) 0f else 1f
                exo.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        stopFallbackTicker()
                        fallbackStage.visibility = View.GONE
                        tvCaption.visibility = View.GONE
                        playerView.visibility = View.VISIBLE
                        if (userPaused) {
                            exo.pause()
                            btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
                            mainHandler.removeCallbacks(exoProgressTicker)
                        } else {
                            btnPlayPause.setImageResource(R.drawable.ic_pause)
                            mainHandler.removeCallbacks(exoProgressTicker)
                            mainHandler.post(exoProgressTicker)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        mainHandler.removeCallbacks(exoProgressTicker)
                        playerView.visibility = View.INVISIBLE
                        fallbackStage.visibility = View.VISIBLE
                        tvCaption.visibility = View.VISIBLE
                        startFallbackMode(autoSpeak = false)
                    }
                })
                exo.setMediaItem(MediaItem.fromUri(videoUrl))
                exo.prepare()
                exo.playWhenReady = true
            }
        player.play()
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
        val exo = exoPlayer
        if (exo != null && playerView.visibility == View.VISIBLE) {
            if (exo.isPlaying) {
                userPaused = true
                exo.pause()
                mainHandler.removeCallbacks(exoProgressTicker)
                btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
            } else {
                userPaused = false
                exo.play()
                btnPlayPause.setImageResource(R.drawable.ic_pause)
                mainHandler.removeCallbacks(exoProgressTicker)
                mainHandler.post(exoProgressTicker)
            }
        } else {
            if (isPlayingFallback) {
                pausePlayback()
            } else {
                userPaused = false
                startFallbackMode(autoSpeak = !isMuted)
            }
        }
    }

    private fun toggleMute() {
        isMuted = !isMuted
        exoPlayer?.volume = if (isMuted) 0f else 1f
        btnMute.alpha = if (isMuted) 0.55f else 1.0f
        if (!isMuted && playerView.visibility != View.VISIBLE) {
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
        if (autoSpeak) onSpeakNarration?.invoke()
    }

    private fun stopFallbackTicker() {
        isPlayingFallback = false
        mainHandler.removeCallbacks(fallbackTicker)
        stageWave.setIdle()
        stageAnimatorSet?.cancel()
        stageAnimatorSet = null
    }

    fun pausePlayback() {
        userPaused = true
        exoPlayer?.pause()
        mainHandler.removeCallbacks(exoProgressTicker)
        stopFallbackTicker()
        btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
    }

    fun releasePlayer() {
        mainHandler.removeCallbacks(exoProgressTicker)
        stopFallbackTicker()
        playerView.player = null
        exoPlayer?.release()
        exoPlayer = null
    }

    override fun onDetachedFromWindow() {
        releasePlayer()
        super.onDetachedFromWindow()
    }
}
