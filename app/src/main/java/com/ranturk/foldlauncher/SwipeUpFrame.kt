package com.ranturk.foldlauncher

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * A frame that closes by swiping up from its bottom strip. It looks at the touch before any child
 * does, so a list inside can't grab the swipe first: an upward drag that starts in the strip always
 * belongs to the sheet, which follows the finger and then flies away or springs back.
 */
open class SwipeUpFrame(ctx: Context) : FrameLayout(ctx) {
    /** Whether a touch starting at [y] (in this frame's coordinates) may close the sheet. */
    var inZone: (Float) -> Boolean = { y -> y > height - ctx.dp(80) }
    /** The view that moves with the finger (defaults to this frame). */
    var mover: () -> View = { this }
    /** Called after the fly-away animation ends. */
    var onClosed: () -> Unit = {}

    private var startX = 0f
    private var startY = -1f
    private var base = 0f
    private var owning = false
    private var vt: VelocityTracker? = null

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val d = resources.displayMetrics.density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                owning = false
                startX = e.x
                startY = if (inZone(e.y)) e.y else -1f
                vt?.recycle(); vt = VelocityTracker.obtain()
            }
        }
        vt?.addMovement(e)
        if (!owning && e.actionMasked == MotionEvent.ACTION_MOVE && startY >= 0f) {
            val up = startY - e.y
            if (up > 10 * d && up > abs(e.x - startX)) {
                owning = true
                base = e.y
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                performHapticFeedback(android.view.HapticFeedbackConstants.GESTURE_START)
            }
        }
        if (!owning) return super.dispatchTouchEvent(e)
        val m = mover()
        val dy = (e.y - base).coerceAtMost(0f)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                m.animate().cancel()
                m.translationY = dy
                m.alpha = 1f + dy / (height * 1.4f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                owning = false
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle(); vt = null
                if (e.actionMasked == MotionEvent.ACTION_UP && (-dy > 110 * d || (vy < -900 * d && -dy > 24 * d))) {
                    m.animate().translationY(-height.toFloat()).alpha(0f).setDuration(240)
                        .setInterpolator(PathInterpolator(0.4f, 0f, 1f, 1f))
                        .withEndAction { onClosed() }.start()
                } else {
                    m.animate().translationY(0f).alpha(1f).setDuration(340).setInterpolator(OvershootInterpolator(1.2f)).start()
                }
            }
        }
        return true
    }
}
