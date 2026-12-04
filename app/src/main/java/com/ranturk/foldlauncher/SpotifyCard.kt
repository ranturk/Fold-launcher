package com.ranturk.foldlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Small Spotify controller for the tray: album art, song, and previous / play-pause / next. */
class SpotifyCard(ctx: Context) : LinearLayout(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val sessions = ctx.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(ctx, BadgeService::class.java)
    var controller: MediaController? = null
        private set
    private var allowed = true

    /** Set by the tray: open the big player instead of the Spotify app. */
    var onExpand: (() -> Unit)? = null

    private val art = ImageView(ctx)
    private val title = TextView(ctx)
    private val subtitle = TextView(ctx)
    private val playPause = ImageView(ctx)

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
        background = rounded(0x1FFFFFFF, dp(18).toFloat())
        setPadding(dp(8), dp(8), dp(6), dp(8))
        isClickable = true
        setOnClickListener {
            if (!allowed) connect()
            val expand = onExpand
            if (allowed && expand != null) expand() else openPlayer()
        }

        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = rounded(0xFF1DB954.toInt(), dp(10).toFloat())
        art.clipToOutline = true
        addView(art, LayoutParams(dp(40), dp(40)))

        val texts = LinearLayout(ctx).apply {
            orientation = VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
        }
        title.textSize = 13f
        title.setTextColor(Color.WHITE)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        subtitle.textSize = 11f
        subtitle.setTextColor(0x99FFFFFF.toInt())
        subtitle.maxLines = 1
        subtitle.ellipsize = TextUtils.TruncateAt.END
        texts.addView(title)
        texts.addView(subtitle)
        addView(texts, LayoutParams(0, WRAP, 1f))

        addView(button(R.drawable.ic_prev) { controller?.transportControls?.skipToPrevious() })
        playPause.setOnClickListener { togglePlay() }
        style(playPause, R.drawable.ic_play)
        addView(playPause, LayoutParams(dp(34), dp(34)))
        addView(button(R.drawable.ic_next) { controller?.transportControls?.skipToNext() })
        render()
    }

    private fun style(v: ImageView, icon: Int) {
        v.setImageResource(icon)
        v.imageTintList = ColorStateList.valueOf(Color.WHITE)
        v.setPadding(dp(6), dp(6), dp(6), dp(6))
    }

    private fun button(icon: Int, onClick: () -> Unit) = ImageView(context).apply {
        style(this, icon)
        setOnClickListener { onClick() }
        layoutParams = LayoutParams(dp(34), dp(34))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        connect()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && (!allowed || controller == null)) connect()
    }

    /** (Re)connect to media sessions; works as soon as notification access is turned on. */
    private fun connect() {
        try {
            sessions?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        try {
            sessions?.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, main)
            allowed = true
            pick(sessions?.getActiveSessions(listenerComponent))
        } catch (e: Exception) {
            allowed = false
            render()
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

    /** Prefer Spotify; otherwise whatever is playing. */
    private fun pick(list: List<MediaController>?) {
        // Whatever is playing right now (Spotify, YouTube, Audible...), else Spotify, else anything.
        val chosen = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull { it.packageName == SPOTIFY }
            ?: list?.firstOrNull()
        if (chosen?.sessionToken == controller?.sessionToken) {
            render()
            return
        }
        controller?.unregisterCallback(callback)
        controller = chosen
        chosen?.registerCallback(callback, main)
        render()
    }

    private fun isPlaying() = controller?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun togglePlay() {
        val c = controller
        when {
            c == null -> openPlayer()
            isPlaying() -> c.transportControls.pause()
            else -> c.transportControls.play()
        }
    }

    private fun openPlayer() {
        if (!allowed) connect()
        if (!allowed) {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        val pkg = controller?.packageName ?: SPOTIFY
        context.packageManager.getLaunchIntentForPackage(pkg)?.let { open(it) }
    }

    private fun open(i: Intent) {
        try {
            context.startActivity(i)
        } catch (_: Exception) {
        }
    }

    private fun render() {
        val c = controller
        val md = c?.metadata
        if (!allowed) {
            title.text = "Spotify"
            subtitle.text = "Tap to allow media controls"
        } else if (c == null || md == null) {
            title.text = "Spotify"
            subtitle.text = "Not playing"
        } else {
            title.text = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown song"
            subtitle.text = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        }
        val bmp: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        art.setImageBitmap(bmp)
        playPause.setImageResource(if (isPlaying()) R.drawable.ic_pause else R.drawable.ic_play)
    }

    companion object {
        private const val SPOTIFY = "com.spotify.music"
    }
}
