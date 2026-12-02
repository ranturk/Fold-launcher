package com.ranturk.foldlauncher

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/** A grid that places children by cell position and size. */
class CellLayout(ctx: Context, var cols: Int, var rows: Int) : ViewGroup(ctx) {

    class LP(var cx: Int, var cy: Int, var sw: Int, var sh: Int) : ViewGroup.LayoutParams(0, 0)

    interface Listener {
        fun onEmptyTap(cx: Int, cy: Int) {}
        fun onEmptyLongPress(cx: Int, cy: Int) {}
        fun onDoubleTap() {}
    }

    var listener: Listener? = null
    private var cw = 0
    private var ch = 0

    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            listener?.onEmptyTap(cellX(e.x), cellY(e.y)); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            listener?.onDoubleTap(); return true
        }
        override fun onLongPress(e: MotionEvent) {
            listener?.onEmptyLongPress(cellX(e.x), cellY(e.y))
        }
    })

    fun addCell(v: View, cx: Int, cy: Int, sw: Int, sh: Int) = addView(v, LP(cx, cy, sw, sh))

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LP
    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LP(0, 0, 1, 1)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        cw = if (cols > 0) w / cols else 0
        ch = if (rows > 0) h / rows else 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as LP
            c.measure(
                MeasureSpec.makeMeasureSpec(cw * lp.sw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch * lp.sh, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val ox = (width - cw * cols) / 2
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as LP
            val x = ox + lp.cx * cw
            val y = lp.cy * ch
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (listener == null) return false
        detector.onTouchEvent(event)
        return true
    }

    private fun cellX(x: Float) = if (cw > 0) (x / cw).toInt().coerceIn(0, cols - 1) else 0
    private fun cellY(y: Float) = if (ch > 0) (y / ch).toInt().coerceIn(0, rows - 1) else 0
}
