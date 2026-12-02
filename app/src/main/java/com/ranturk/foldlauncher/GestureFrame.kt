package com.ranturk.foldlauncher

import android.content.Context
import android.view.MotionEvent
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
        fun onItemDrag(action: Int, x: Float, y: Float)
    }

    /** Last touch position, used to start an item drag from wherever the finger is. */
    var lastX = 0f
        private set
    var lastY = 0f
        private set

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastX = ev.x
        lastY = ev.y
        return super.dispatchTouchEvent(ev)
    }

    var callback: Callback? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop * 2
    private var downX = 0f
    private var downY = 0f
    private var mode = NONE
    private var vt: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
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
        if (callback?.isItemDragging() == true) {
            callback?.onItemDrag(ev.actionMasked, ev.x, ev.y)
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                if (mode == NONE) detect(ev)
                if (mode == DRAG) callback?.onDrag(ev.y - downY)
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
