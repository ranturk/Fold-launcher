package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.TextView

/** Only used to lock the screen on double-tap (and as a backup way to open notifications). */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        hideBlackout()
        instance = null
        return super.onUnbind(intent)
    }

    fun lock() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    private var blackout: View? = null

    /** Black, touch-blocking cover that keeps the screen awake so media underneath keeps playing. */
    fun showBlackout() {
        if (blackout != null) return
        performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        val wm = getSystemService(WindowManager::class.java) ?: return
        val hint = TextView(this).apply {
            text = "Screen off · double-tap to wake"
            setTextColor(0x66FFFFFF)
            textSize = 13f
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(hint, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                hideBlackout()
                return true
            }
        })
        root.setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.OPAQUE,
        )
        lp.screenBrightness = 0.01f
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        try {
            wm.addView(root, lp)
            blackout = root
            Handler(Looper.getMainLooper()).postDelayed({ hint.animate().alpha(0f).setDuration(600).start() }, 2500)
        } catch (_: Exception) {
        }
    }

    fun hideBlackout() {
        val v = blackout ?: return
        blackout = null
        try {
            getSystemService(WindowManager::class.java)?.removeView(v)
        } catch (_: Exception) {
        }
    }

    companion object {
        var instance: LockService? = null
    }
}
