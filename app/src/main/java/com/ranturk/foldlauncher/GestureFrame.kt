package com.ranturk.foldlauncher

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Root view of the home screen. Catches vertical swipes: up opens the drawer, down opens notifications. */
class GestureFrame(ctx: Context) : FrameLayout(ctx) {
    interface Callback {
        fun canIntercept(): Boolean
        fun onOutsideTap(y: Float): Boolean
        fun onSwipeDown()
        fun onDragStart()
        fun onDrag(dy: Float)
        fun onDragEnd(vy: Float)
        fun isItemDragging(): Boolean
        fun onDebug(msg: String) {}
        /** A view that should receive the rest of the current touch (edit mode taking over a long-press). */
        fun handoff(): View? = null
        /** Two fingers swiped up or down anywhere. */
        fun onPinch(out: Boolean) {}
        fun onTwoFingerTap() {}
        fun onItemDrag(action: Int, x: Float, y: Float)
        fun onQuickTap(x: Float, y: Float)
    }

    private var tapX = 0f
    private var tapY = 0f
    private var tapTime = 0L
    private var tapMoved = false

    /** Last touch position, used to start an item drag from wherever the finger is. */
    var lastX = 0f
        private set
    var lastY = 0f
        private set

    private var stolen = false

    // Backup long-press: if an icon or widget missed its own long-press, fire it from here.
    private var lpX = 0f
    private var lpY = 0f
    private val lpRun = Runnable {
        if (callback?.isItemDragging() == true || mode != NONE) return@Runnable
        val v = findLongClickable(this, lpX, lpY)
        callback?.onDebug(if (v == null) "Long-press: nothing found under finger" else "Long-press: backup fired on ${v.javaClass.simpleName}")
        v?.performLongClick()
    }

    private fun findLongClickable(g: android.view.ViewGroup, x: Float, y: Float): View? {
        for (i in g.childCount - 1 downTo 0) {
            val c = g.getChildAt(i)
            if (c.visibility != View.VISIBLE || c.alpha < 0.05f) continue
            val r = android.graphics.Rect()
            if (!c.getGlobalVisibleRect(r)) continue
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            if (!r.contains((x + loc[0]).toInt(), (y + loc[1]).toInt())) continue
            if (c is android.view.ViewGroup && c !is android.appwidget.AppWidgetHostView) {
                findLongClickable(c, x, y)?.let { return it }
            }
            if (c.isLongClickable && c.isEnabled) return c
            // Not this layer (e.g. a see-through overlay): keep looking underneath.
        }
        return null
    }

    private var twoActive = false
    private var twoY = 0f

    /** Distance between the first two fingers. */
    private fun span(ev: MotionEvent): Float {
        if (ev.pointerCount < 2) return 0f
        return kotlin.math.hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastX = ev.x
        lastY = ev.y
        // Two-finger swipe (clear the screen / bring widgets back).
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { multi = false; swallow = false; twoTap = false }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multi = true
                abortSwipe()
                if (ev.pointerCount == 2) {
                    twoActive = true; twoY = span(ev)
                    // A second finger means this is ours (two-finger tap or pinch): take the touch
                    // away from the widget underneath before it can register a press.
                    if (callback?.isItemDragging() != true && callback?.handoff() == null) {
                        twoTap = ev.eventTime - ev.downTime < 260
                        twoTapAt = ev.eventTime
                        twoSpan0 = twoY
                        if (!swallow) {
                            removeCallbacks(lpRun)
                            val cancel = MotionEvent.obtain(ev)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            cancelling = true
                            super.dispatchTouchEvent(cancel)
                            cancelling = false
                            cancel.recycle()
                            swallow = true
                        }
                    }
                } else twoTap = false
            }
            MotionEvent.ACTION_POINTER_UP -> if (twoTap) {
                twoTap = false
                val d = resources.displayMetrics.density
                if (ev.eventTime - twoTapAt < 320 && abs(span(ev) - twoSpan0) < 28 * d) {
                    twoActive = false
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    callback?.onTwoFingerTap()
                }
            }
            MotionEvent.ACTION_MOVE -> if (twoActive && ev.pointerCount >= 2) {
                // Pinch: fingers spreading apart (out) or coming together (in).
                val dy = span(ev) - twoY
                if (twoY > 0f && kotlin.math.abs(dy) > resources.displayMetrics.density * 70) {
                    twoActive = false
                    removeCallbacks(lpRun)
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    cancelling = true
                    super.dispatchTouchEvent(cancel)
                    cancelling = false
                    cancel.recycle()
                    abortSwipe()
                    callback?.onPinch(dy > 0)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> twoActive = false
        }
        if (swallow) {
            if (twoTap && ev.actionMasked == MotionEvent.ACTION_MOVE && ev.pointerCount >= 2 &&
                abs(span(ev) - twoSpan0) > 28 * resources.displayMetrics.density) twoTap = false
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) { swallow = false; twoTap = false }
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lpX = ev.x; lpY = ev.y
                removeCallbacks(lpRun)
                postDelayed(lpRun, ViewConfiguration.getLongPressTimeout() + 120L)
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - lpX) > slop || abs(ev.y - lpY) > slop) removeCallbacks(lpRun)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> removeCallbacks(lpRun)
        }
        val cb = callback
        val h = cb?.handoff()
        if (h != null && ev.actionMasked != MotionEvent.ACTION_DOWN) {
            if (!stolen) {
                val cancel = MotionEvent.obtain(ev)
                cancel.action = MotionEvent.ACTION_CANCEL
                cancelling = true
                super.dispatchTouchEvent(cancel)
                cancelling = false
                cancel.recycle()
                stolen = true
            }
            h.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) stolen = false
            return true
        }
        if (cb != null && cb.isItemDragging()) {
            if (!stolen) {
                // Cancel whatever was handling the touch (an icon, the page scroller), then own the gesture.
                val cancel = MotionEvent.obtain(ev)
                cancel.action = MotionEvent.ACTION_CANCEL
                // This cancel is only for the views underneath; it must not end the drag itself.
                cancelling = true
                super.dispatchTouchEvent(cancel)
                cancelling = false
                cancel.recycle()
                stolen = true
            }
            cb.onItemDrag(ev.actionMasked, ev.x, ev.y)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) stolen = false
            return true
        }
        stolen = false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapX = ev.x; tapY = ev.y; tapTime = ev.eventTime; tapMoved = false
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - tapX) > slop || abs(ev.y - tapY) > slop) tapMoved = true
            MotionEvent.ACTION_UP -> if (!tapMoved && ev.eventTime - tapTime < 350) callback?.onQuickTap(tapX, tapY)
        }
        return super.dispatchTouchEvent(ev)
    }

    var callback: Callback? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop * 2
    private var downX = 0f
    private var downY = 0f
    private var mode = NONE
    private var vt: VelocityTracker? = null

    private var cancelling = false
    private var swallow = false
    private var twoTap = false
    private var twoTapAt = 0L
    private var twoSpan0 = 0f
    /** Set once a second finger lands; single-finger swipes (drawer / notifications) stay off until all fingers lift. */
    private var multi = false

    private fun abortSwipe() {
        // A drawer pull that had already started snaps back closed.
        if (mode == DRAG) callback?.onDragEnd(resources.displayMetrics.density * 3000f)
        if (mode != CONSUMED) mode = NONE
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (cancelling) return false
        if (callback?.isItemDragging() == true) {
            callback?.onItemDrag(ev.actionMasked, ev.x, ev.y)
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; mode = NONE
                vt?.recycle()
                vt = VelocityTracker.obtain()
                vt?.addMovement(ev)
                if (callback?.onOutsideTap(ev.y) == true) {
                    mode = CONSUMED
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                if (mode == NONE) detect(ev)
            }
        }
        return mode != NONE
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (cancelling) return true
        if (callback?.isItemDragging() == true) {
            callback?.onItemDrag(ev.actionMasked, ev.x, ev.y)
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                if (mode == NONE) detect(ev)
                if (mode == DRAG && !multi) callback?.onDrag(ev.y - downY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == DRAG) {
                    vt?.addMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    callback?.onDragEnd(vt?.yVelocity ?: 0f)
                }
                mode = NONE
            }
        }
        return true
    }

    private fun detect(ev: MotionEvent) {
        val cb = callback ?: return
        if (multi || ev.pointerCount > 1) return
        if (!cb.canIntercept()) return
        val dx = ev.x - downX
        val dy = ev.y - downY
        if (abs(dy) > slop && abs(dy) > abs(dx) * 1.3f) {
            if (dy < 0) {
                mode = DRAG
                downY = ev.y
                cb.onDragStart()
            } else {
                mode = CONSUMED
                cb.onSwipeDown()
            }
        }
    }

    companion object {
        private const val NONE = 0
        private const val DRAG = 1
        private const val CONSUMED = 2
    }
}
