package com.ranturk.foldlauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.min

/** A grid that places children by cell position and size, and can show a drop highlight. */
class CellLayout(ctx: Context, var cols: Int, var rows: Int) : ViewGroup(ctx) {

    class LP(var cx: Int, var cy: Int, var sw: Int, var sh: Int) : ViewGroup.LayoutParams(0, 0)

    interface Listener {
        fun onEmptyTap(cx: Int, cy: Int) {}
        fun onEmptyLongPress(cx: Int, cy: Int) {}
        fun onDoubleTap() {}
        /** Held still on an item. Return true if handled. */
        fun onChildLongPress(child: View): Boolean = false
    }

    var listener: Listener? = null
    private var cw = 0
    private var ch = 0

    val cellW get() = cw
    val cellH get() = ch
    val originX get() = (width - cw * cols) / 2

    private var hl: Rect? = null
    private var hlMode = HL_CELL
    private val hlStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ctx.dp(2).toFloat()
        color = 0xCC5EEBFF.toInt()
    }
    private val hlFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2E5EEBFF }
    private val tmp = RectF()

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

    init {
        setWillNotDraw(false)
    }

    fun addCell(v: View, cx: Int, cy: Int, sw: Int, sh: Int) = addView(v, LP(cx, cy, sw, sh))

    fun setHighlight(cx: Int, cy: Int, w: Int, h: Int, mode: Int) {
        val r = Rect(cx, cy, cx + w, cy + h)
        if (r == hl && mode == hlMode) return
        hl = r
        hlMode = mode
        invalidate()
    }

    fun clearHighlight() {
        if (hl != null) {
            hl = null
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val r = hl ?: return
        val ox = originX.toFloat()
        val pad = dp(4).toFloat()
        val l = ox + r.left * cw
        val t = (r.top * ch).toFloat()
        val rr = ox + r.right * cw
        val b = (r.bottom * ch).toFloat()
        when (hlMode) {
            HL_FOLDER -> {
                val rad = min(cw, ch) * 0.42f
                canvas.drawCircle((l + rr) / 2f, t + ch * 0.4f, rad, hlFill)
                canvas.drawCircle((l + rr) / 2f, t + ch * 0.4f, rad, hlStroke)
            }
            HL_INSERT -> {
                tmp.set(l - dp(2), t + pad * 2, l + dp(2), b - pad * 2)
                canvas.drawRoundRect(tmp, dp(2).toFloat(), dp(2).toFloat(), hlStroke)
            }
            else -> {
                tmp.set(l + pad, t + pad, rr - pad, b - pad)
                canvas.drawRoundRect(tmp, dp(16).toFloat(), dp(16).toFloat(), hlFill)
                canvas.drawRoundRect(tmp, dp(16).toFloat(), dp(16).toFloat(), hlStroke)
            }
        }
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LP
    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LP(0, 0, 1, 1)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // A fixed width (the canvas strip) wins even inside a sideways scroller.
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED && (layoutParams?.width ?: 0) > 0) layoutParams.width
        else MeasureSpec.getSize(widthMeasureSpec)
        cw = if (cols > 0) w / cols else 0
        // Inside a scroll view there is no fixed height: use square cells and grow to fit every row.
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cw * rows else MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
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
        val ox = originX
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as LP
            val x = ox + lp.cx * cw
            val y = lp.cy * ch
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }

    private var lpChild: View? = null
    private var lpX = 0f
    private var lpY = 0f
    private val lpSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private val lpRun = Runnable {
        val c = lpChild ?: return@Runnable
        lpChild = null
        if (listener?.onChildLongPress(c) == true) performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lpX = ev.x; lpY = ev.y
                lpChild = (childCount - 1 downTo 0).map { getChildAt(it) }.firstOrNull { c ->
                    c.visibility == View.VISIBLE && ev.x >= c.left && ev.x < c.right && ev.y >= c.top && ev.y < c.bottom
                }
                removeCallbacks(lpRun)
                if (lpChild != null) postDelayed(lpRun, android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(ev.x - lpX) > lpSlop || kotlin.math.abs(ev.y - lpY) > lpSlop) {
                removeCallbacks(lpRun); lpChild = null
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(lpRun); lpChild = null
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (listener == null) return false
        detector.onTouchEvent(event)
        return true
    }

    private fun cellX(x: Float) = if (cw > 0) ((x - originX) / cw).toInt().coerceIn(0, cols - 1) else 0
    private fun cellY(y: Float) = if (ch > 0) (y / ch).toInt().coerceIn(0, rows - 1) else 0

    companion object {
        const val HL_CELL = 0
        const val HL_FOLDER = 1
        const val HL_INSERT = 2
    }
}
