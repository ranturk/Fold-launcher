package com.ranturk.foldlauncher

import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Home-screen card that appears by itself while music or an audiobook is playing (Spotify, Audible, …)
 * and disappears when that app is closed. Tap it for the full player.
 */
class NowPlayingCard(
    ctx: Context,
    private val onShowChanged: (Boolean) -> Unit,
    private val onOpen: (() -> MediaController?) -> Unit,
    private val persistent: Boolean = false,
) : LinearLayout(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val sessions = ctx.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(ctx, BadgeService::class.java)
    var controller: MediaController? = null
        private set
    private var shown = false

    private val art = ImageView(ctx)
    private val title = TextView(ctx)
    private val subtitle = TextView(ctx)
    private val play = ImageView(ctx)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }
    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = render()
        override fun onMetadataChanged(metadata: MediaMetadata?) = render()
        override fun onSessionDestroyed() {
            controller = null
            render()
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            setColor(0xCC10141A.toInt())
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1), 0x26FFFFFF)
        }
        elevation = dp(8).toFloat()
        setPadding(dp(8), dp(8), dp(8), dp(8))
        isClickable = true
        setOnClickListener { onOpen { controller } }
        visibility = if (persistent) VISIBLE else GONE

        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = rounded(0x33FFFFFF, dp(14).toFloat())
        art.clipToOutline = true
        addView(art, LayoutParams(dp(48), dp(48)))
        val texts = LinearLayout(ctx).apply {
            orientation = VERTICAL
            setPadding(dp(12), 0, dp(6), 0)
        }
        title.textSize = 14f
        title.setTextColor(Color.WHITE)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        subtitle.textSize = 12f
        subtitle.setTextColor(0x99FFFFFF.toInt())
        subtitle.maxLines = 1
        subtitle.ellipsize = TextUtils.TruncateAt.END
        texts.addView(title)
        texts.addView(subtitle)
        addView(texts, LayoutParams(0, WRAP, 1f))
        addView(button(R.drawable.ic_prev) { controller?.transportControls?.skipToPrevious() })
        play.setImageResource(R.drawable.ic_play)
        play.imageTintList = ColorStateList.valueOf(0xFF0E1116.toInt())
        play.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        play.setPadding(dp(9), dp(9), dp(9), dp(9))
        play.setOnClickListener {
            val c = controller ?: run { onOpen { null }; return@setOnClickListener }
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
        }
        addView(play, LayoutParams(dp(40), dp(40)).apply { marginStart = dp(4); marginEnd = dp(4) })
        addView(button(R.drawable.ic_next) { controller?.transportControls?.skipToNext() })
    }

    private fun button(icon: Int, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        setOnClickListener { onClick() }
        layoutParams = LayoutParams(dp(38), dp(38))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        connect()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Bigger tile, bigger album art.
        val size = (h - paddingTop - paddingBottom).coerceIn(dp(40), minOf(dp(140), w / 3))
        if (art.layoutParams.width != size) post {
            art.layoutParams = art.layoutParams.apply { width = size; height = size }
        }
    }

    override fun onDetachedFromWindow() {
        try {
            sessions?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        controller?.unregisterCallback(callback)
        controller = null
        super.onDetachedFromWindow()
    }

    fun connect() {
        try {
            sessions?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        try {
            sessions?.addOnActiveSessionsChangedListener(sessionsListener, component, main)
            pick(sessions?.getActiveSessions(component))
        } catch (_: Exception) {
        }
    }

    private fun alive(c: MediaController): Boolean {
        val st = c.playbackState?.state ?: return false
        return st != PlaybackState.STATE_NONE && st != PlaybackState.STATE_STOPPED && st != PlaybackState.STATE_ERROR
    }

    private fun pick(list: List<MediaController>?) {
        val chosen = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull { alive(it) }
        if (chosen?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = chosen
            chosen?.registerCallback(callback, main)
        }
        render()
    }

    /** Set by the launcher: only on the home pages, never over the big player or other screens. */
    var allowed = true
        set(v) {
            if (field == v) return
            field = v
            render()
        }
    private var lastPlaying = 0L
    private val recheck = Runnable { render() }

    private fun render() {
        val c = controller
        val md = c?.metadata
        val isPlaying = c?.playbackState?.state == PlaybackState.STATE_PLAYING
        if (isPlaying) lastPlaying = System.currentTimeMillis()
        // Paused music stays for 2 minutes (so you can resume), then the card goes away.
        val recent = isPlaying || System.currentTimeMillis() - lastPlaying < 120_000
        removeCallbacks(recheck)
        if (!isPlaying && recent) postDelayed(recheck, 121_000)
        val show = c != null && md != null && alive(c) && (persistent || recent)
        if (persistent && !show) {
            title.text = "Nothing playing"
            subtitle.text = "Tap to open your music"
            art.setImageDrawable(null)
            play.setImageResource(R.drawable.ic_play)
        }
        if (show) {
            title.text = md!!.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
            subtitle.text = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
            art.setImageBitmap(
                md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            )
            val playing = c!!.playbackState?.state == PlaybackState.STATE_PLAYING
            play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        }
        if (persistent) return
        val vis = show && allowed
        if (vis != shown) {
            shown = vis
            visibility = if (vis) VISIBLE else GONE
            onShowChanged(vis)
        }
    }
}
