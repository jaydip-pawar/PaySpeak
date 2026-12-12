package com.pp.payspeak.ui.components

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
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

/**
 * Rounded 4:5 AI Presenter Video Card for PaySpeak Onboarding.
 *
 * - Frame 0 immediately shows the bundled warm Indian presenter poster (`img_onboarding_presenter.webp`)
 *   so there is never a black screen or broken spinner.
 * - Streams the language-specific MP4 from Cloudflare R2 (`BuildConfig.VIDEO_CDN_BASE_URL/onboarding_{lang}.mp4`)
 *   via Media3 ExoPlayer when uploaded.
 * - Automatically falls back to gentle presenter motion + synced large regional captions + spoken
 *   onboarding narration if the device is offline or the MP4 is not yet uploaded to R2.
 */
@OptIn(UnstableApi::class)
class OnboardingVideoCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : MaterialCardView(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val playerView: PlayerView
    private val posterView: ImageView
    private val tvCaption: TextView
    private val tvTimer: TextView
    private val progressBar: ProgressBar
    private val btnPlayPause: ImageButton
    private val btnMute: ImageButton

    private var exoPlayer: ExoPlayer? = null
    private var kenBurnsAnim: ObjectAnimator? = null
    private var fallbackCaptions: List<String> = emptyList()
    private var fallbackIndex = 0
    private var isPlayingFallback = false
    private var isMuted = false
    private var onSpeakNarration: (() -> Unit)? = null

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
                tvTimer.text = String.format("%d:%02d / %d:%02d", posSec / 60, posSec % 60, durSec / 60, durSec % 60)
            }
            mainHandler.postDelayed(this, 250L)
        }
    }
    private val fallbackTicker = object : Runnable {
        override fun run() {
            if (!isPlayingFallback || fallbackCaptions.isEmpty()) return
            fallbackIndex = (fallbackIndex + 1) % fallbackCaptions.size
            tvCaption.animate().alpha(0f).setDuration(150).withEndAction {
                tvCaption.text = fallbackCaptions[fallbackIndex]
                tvCaption.animate().alpha(1f).setDuration(220).start()
            }.start()
            val progressPct = ((fallbackIndex + 1) * 100) / fallbackCaptions.size
            progressBar.progress = progressPct
            val sec = ((fallbackIndex + 1) * 6).coerceAtMost(24)
            tvTimer.text = String.format("0:%02d / 0:25", sec)
            mainHandler.postDelayed(this, 4500L)
        }
    }

    init {
        radius = 24f * density
        cardElevation = 4f * density
        strokeWidth = 0
        setCardBackgroundColor(Color.parseColor("#0B132B"))

        val root = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        // 1. Media3 Video Layer
        playerView = PlayerView(context).apply {
            layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            visibility = View.INVISIBLE
        }
        root.addView(playerView)

        // 2. Instant Presenter Poster Layer
        posterView = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.img_onboarding_presenter)
        }
        root.addView(posterView)

        // 3. Bottom Contrast Scrim
        val scrim = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                (170 * density).toInt(),
                Gravity.BOTTOM
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, Color.parseColor("#CC0B132B"))
            )
        }
        root.addView(scrim)

        // 4. Large readable merchant captions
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
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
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
            text = "0:06 / 0:25"
            textSize = 11f
            setTextColor(Color.parseColor("#E2E8F0"))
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
            setImageResource(R.drawable.ic_pause)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setOnClickListener { togglePlayPause() }
        }
        root.addView(btnPlayPause)

        btnMute = ImageButton(context).apply {
            layoutParams = FrameLayout.LayoutParams((42 * density).toInt(), (42 * density).toInt(), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, (16 * density).toInt(), (10 * density).toInt())
            }
            background = circleBg()
            setImageResource(R.drawable.ic_volume_up)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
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
        tvCaption.text = captions.firstOrNull().orEmpty()

        // Start gentle fallback motion immediately while ExoPlayer probes Cloudflare R2
        startFallbackMode(autoSpeak = false)

        val videoUrl = "${BuildConfig.VIDEO_CDN_BASE_URL.trimEnd('/')}/onboarding_${langCode.lowercase()}.mp4"
        releasePlayer()
        val player = ExoPlayer.Builder(context).build().also { exo ->
            exoPlayer = exo
            playerView.player = exo
            exo.repeatMode = Player.REPEAT_MODE_ONE
            exo.volume = if (isMuted) 0f else 1f
            exo.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    stopFallbackTicker()
                    posterView.visibility = View.GONE
                    tvCaption.visibility = View.GONE
                    playerView.visibility = View.VISIBLE
                    btnPlayPause.setImageResource(R.drawable.ic_pause)
                    mainHandler.removeCallbacks(exoProgressTicker)
                    mainHandler.post(exoProgressTicker)
                }

                override fun onPlayerError(error: PlaybackException) {
                    // Clean zero-error fallback to animated presenter + regional captions
                    mainHandler.removeCallbacks(exoProgressTicker)
                    playerView.visibility = View.INVISIBLE
                    posterView.visibility = View.VISIBLE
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

    private fun togglePlayPause() {
        val exo = exoPlayer
        if (exo != null && playerView.visibility == View.VISIBLE) {
            if (exo.isPlaying) {
                exo.pause()
                btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
            } else {
                exo.play()
                btnPlayPause.setImageResource(R.drawable.ic_pause)
            }
        } else {
            if (isPlayingFallback) {
                pausePlayback()
            } else {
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
        if (MotionExtensions.isMotionEnabled() && kenBurnsAnim == null) {
            kenBurnsAnim = ObjectAnimator.ofPropertyValuesHolder(
                posterView,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.06f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.06f)
            ).apply {
                duration = 9000L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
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
        kenBurnsAnim?.cancel()
        kenBurnsAnim = null
    }

    fun pausePlayback() {
        exoPlayer?.pause()
        mainHandler.removeCallbacks(exoProgressTicker)
        stopFallbackTicker()
        btnPlayPause.setImageResource(R.drawable.ic_play_arrow)
    }

    fun releasePlayer() {
        mainHandler.removeCallbacks(exoProgressTicker)
        stopFallbackTicker()
        exoPlayer?.release()
        exoPlayer = null
    }

    override fun onDetachedFromWindow() {
        releasePlayer()
        super.onDetachedFromWindow()
    }
}
