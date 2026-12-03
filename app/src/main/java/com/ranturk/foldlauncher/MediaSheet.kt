package com.ranturk.foldlauncher

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.min

/** Full-screen now-playing view over a blurred copy of the wallpaper. */
class MediaSheet(
    ctx: Context,
    private val provider: () -> MediaController?,
    wallpaper: Bitmap?,
    private val onClose: () -> Unit,
) : FrameLayout(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var userSeeking = false

    private val content = LinearLayout(ctx)
    private val art = ImageView(ctx)
    private val title = TextView(ctx)
    private val artist = TextView(ctx)
    private val seek = SeekBar(ctx)
    private val pos = TextView(ctx)
    private val dur = TextView(ctx)
    private val play = ImageView(ctx)
    private val custom = LinearLayout(ctx)
    private val queueHeader = TextView(ctx)
    private val queue = LinearLayout(ctx)

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = render()
        override fun onMetadataChanged(metadata: MediaMetadata?) = render()
        override fun onQueueChanged(q: MutableList<MediaSession.QueueItem>?) = renderQueue()
        override fun onSessionDestroyed() {
            attach(null)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (controller == null) provider()?.let { attach(it) }
            updatePosition()
            main.postDelayed(this, 500)
        }
    }

    init {
        isClickable = true
        setBackgroundColor(0xFF0E1116.toInt())

        val bg = BackgroundView(ctx, 0)
        bg.setBitmap(wallpaper)
        bg.setRenderEffect(RenderEffect.createBlurEffect(110f, 110f, Shader.TileMode.CLAMP))
        addView(bg, LayoutParams(MATCH, MATCH))
        addView(View(ctx).apply { setBackgroundColor(0x99000000.toInt()) }, LayoutParams(MATCH, MATCH))

        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        content.orientation = LinearLayout.VERTICAL
        content.gravity = Gravity.CENTER_HORIZONTAL
        content.setPadding(dp(24), dp(16), dp(24), dp(24))
        scroll.addView(content)
        addView(scroll, LayoutParams(MATCH, MATCH))

        // Top bar
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(ctx).apply {
            text = "Now playing"
            textSize = 14f
            letterSpacing = 0.05f
            setTextColor(0xB3FFFFFF.toInt())
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        top.addView(icon(R.drawable.ic_close, 40) { onClose() })
        content.addView(top, LinearLayout.LayoutParams(MATCH, WRAP))

        // Album art
        val size = min((resources.displayMetrics.widthPixels * 0.78f).toInt(), dp(340))
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = rounded(0x33FFFFFF, dp(22).toFloat())
        art.clipToOutline = true
        art.elevation = dp(12).toFloat()
        content.addView(art, LinearLayout.LayoutParams(size, size).apply { topMargin = dp(20) })

        title.textSize = 22f
        title.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER
        title.maxLines = 2
        title.ellipsize = TextUtils.TruncateAt.END
        content.addView(title, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(24) })
        artist.textSize = 15f
        artist.setTextColor(0xB3FFFFFF.toInt())
        artist.gravity = Gravity.CENTER
        artist.maxLines = 1
        artist.ellipsize = TextUtils.TruncateAt.END
        content.addView(artist, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })

        // Seek bar
        seek.progressTintList = ColorStateList.valueOf(Color.WHITE)
        seek.thumbTintList = ColorStateList.valueOf(Color.WHITE)
        seek.progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) pos.text = fmt(progress.toLong())
            }
            override fun onStartTrackingTouch(s: SeekBar?) {
                userSeeking = true
            }
            override fun onStopTrackingTouch(s: SeekBar?) {
                userSeeking = false
                controller?.transportControls?.seekTo(seek.progress.toLong())
            }
        })
        content.addView(seek, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(20) })
        val times = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), 0, dp(14), 0) }
        pos.textSize = 12f
        pos.setTextColor(0x99FFFFFF.toInt())
        dur.textSize = 12f
        dur.setTextColor(0x99FFFFFF.toInt())
        dur.gravity = Gravity.END
        times.addView(pos, LinearLayout.LayoutParams(0, WRAP, 1f))
        times.addView(dur, LinearLayout.LayoutParams(0, WRAP, 1f))
        content.addView(times, LinearLayout.LayoutParams(MATCH, WRAP))

        // Controls
        val controls = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        controls.addView(icon(R.drawable.ic_prev, 56) { controller?.transportControls?.skipToPrevious() })
        play.setImageResource(R.drawable.ic_play)
        play.imageTintList = ColorStateList.valueOf(0xFF0E1116.toInt())
        play.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        play.setPadding(dp(18), dp(18), dp(18), dp(18))
        play.setOnClickListener { togglePlay() }
        controls.addView(play, LinearLayout.LayoutParams(dp(76), dp(76)).apply {
            marginStart = dp(28)
            marginEnd = dp(28)
        })
        controls.addView(icon(R.drawable.ic_next, 56) { controller?.transportControls?.skipToNext() })
        content.addView(controls, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        custom.orientation = LinearLayout.HORIZONTAL
        custom.gravity = Gravity.CENTER
        content.addView(custom, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        // Up next
        queueHeader.text = "Up next"
        queueHeader.textSize = 15f
        queueHeader.typeface = Typeface.DEFAULT_BOLD
        queueHeader.setTextColor(Color.WHITE)
        content.addView(queueHeader, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(24) })
        queue.orientation = LinearLayout.VERTICAL
        content.addView(queue, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        content.addView(TextView(ctx).apply {
            text = "Open Spotify"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(0x26FFFFFF, dp(22).toFloat())
            setPadding(dp(24), dp(12), dp(24), dp(12))
            setOnClickListener { openApp() }
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(24) })
    }

    fun applyInsets(top: Int, bottom: Int) {
        content.setPadding(dp(24), top + dp(12), dp(24), bottom + dp(24))
    }

    private fun icon(res: Int, sizeDp: Int, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        val p = dp(sizeDp) / 5
        setPadding(p, p, p, p)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun attach(c: MediaController?) {
        controller?.unregisterCallback(callback)
        controller = c
        c?.registerCallback(callback, main)
        render()
        renderQueue()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attach(provider())
        main.post(ticker)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(ticker)
        controller?.unregisterCallback(callback)
        super.onDetachedFromWindow()
    }

    private fun isPlaying() = controller?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun togglePlay() {
        val c = controller
        if (c == null) {
            // Nothing connected yet: ask the last music app (usually Spotify) to resume.
            val am = context.getSystemService(AudioManager::class.java)
            am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            return
        }
        if (isPlaying()) c.transportControls.pause() else c.transportControls.play()
    }

    private fun openApp() {
        val pkg = controller?.packageName ?: "com.spotify.music"
        context.packageManager.getLaunchIntentForPackage(pkg)?.let {
            try {
                context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
        onClose()
    }

    private fun render() {
        val c = controller
        val md = c?.metadata
        if (md == null) {
            title.text = "Nothing playing"
            artist.text = "Press play to resume your music"
            art.setImageDrawable(null)
            seek.max = 1
            seek.progress = 0
            pos.text = ""
            dur.text = ""
        } else {
            title.text = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown song"
            artist.text = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
            art.setImageBitmap(
                md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            )
            val d = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
            seek.max = if (d > 0) d.toInt() else 1
            dur.text = if (d > 0) fmt(d) else ""
        }
        play.setImageResource(if (isPlaying()) R.drawable.ic_pause else R.drawable.ic_play)
        renderCustom()
        updatePosition()
    }

    /** Spotify's own extra buttons (like, shuffle, repeat…), using its icons. */
    private fun renderCustom() {
        custom.removeAllViews()
        val c = controller ?: return
        val actions = c.playbackState?.customActions ?: return
        val res = try {
            context.packageManager.getResourcesForApplication(c.packageName)
        } catch (e: Exception) {
            return
        }
        actions.take(5).forEach { a ->
            val d = try {
                res.getDrawable(a.icon, null)
            } catch (e: Exception) {
                null
            } ?: return@forEach
            custom.addView(ImageView(context).apply {
                setImageDrawable(d)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                contentDescription = a.name
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setOnClickListener { c.transportControls.sendCustomAction(a, null) }
            }, LinearLayout.LayoutParams(dp(46), dp(46)))
        }
    }

    private fun renderQueue() {
        queue.removeAllViews()
        val c = controller
        val items = c?.queue?.take(25).orEmpty()
        queueHeader.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        items.forEach { q ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                setOnClickListener { c?.transportControls?.skipToQueueItem(q.queueId) }
            }
            row.addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(0x26FFFFFF, dp(8).toFloat())
                clipToOutline = true
                setImageBitmap(q.description.iconBitmap)
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            texts.addView(TextView(context).apply {
                text = q.description.title ?: ""
                textSize = 14f
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            texts.addView(TextView(context).apply {
                text = q.description.subtitle ?: ""
                textSize = 12f
                setTextColor(0x99FFFFFF.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            queue.addView(row)
        }
    }

    private fun updatePosition() {
        val s = controller?.playbackState ?: return
        var p = s.position
        if (s.state == PlaybackState.STATE_PLAYING) {
            p += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        p = p.coerceIn(0L, seek.max.toLong())
        if (!userSeeking) {
            seek.progress = p.toInt()
            pos.text = fmt(p)
        }
    }

    private fun fmt(ms: Long): String {
        val t = ms / 1000
        return "%d:%02d".format(t / 60, t % 60)
    }
}
