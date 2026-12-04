package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Black, touch-blocking cover that keeps the phone awake, so a video or song in the app underneath
 * keeps playing. Double-tap to remove. Uses the accessibility service if it's on, otherwise
 * "Display over other apps".
 */
object Blackout {
    private var view: View? = null
    private var wm: WindowManager? = null

    fun isShowing() = view != null

    fun show(c: Context): Boolean {
        if (view != null) return true
        val svc = LockService.instance
        val ctx: Context
        val type: Int
        if (svc != null) {
            ctx = svc
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else if (Settings.canDrawOverlays(c)) {
            ctx = c.applicationContext
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            return false
        }
        val manager = ctx.getSystemService(WindowManager::class.java) ?: return false
        val hint = TextView(ctx).apply {
            text = "Screen off · double-tap to wake"
            setTextColor(0x66FFFFFF)
            textSize = 13f
        }
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            addView(hint, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                hide()
                return true
            }
        })
        root.setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.OPAQUE,
        )
        lp.screenBrightness = 0.01f
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        return try {
            manager.addView(root, lp)
            view = root
            wm = manager
            Handler(Looper.getMainLooper()).postDelayed({ hint.animate().alpha(0f).setDuration(600).start() }, 2500)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun hide() {
        val v = view ?: return
        view = null
        try {
            wm?.removeView(v)
        } catch (_: Exception) {
        }
        wm = null
    }
}

/** Quick Settings tile: "Screen off, keep playing". */
class BlackoutTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let {
            it.state = if (Blackout.isShowing()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            it.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (Blackout.show(this)) {
            // Close the Quick Settings panel so the black cover is all you see.
            if (LockService.instance == null) collapseWith(Intent(this, CollapseActivity::class.java))
            return
        }
        // First time: ask for "Display over other apps".
        collapseWith(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    @Suppress("DEPRECATION")
    private fun collapseWith(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                startActivityAndCollapse(i)
            }
        } catch (_: Exception) {
        }
    }
}

/** Invisible activity used only to close the Quick Settings panel. */
class CollapseActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
