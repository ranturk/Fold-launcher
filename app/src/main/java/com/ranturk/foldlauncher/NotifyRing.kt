package com.ranturk.foldlauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/**
 * A calm wave of light that flows around a widget's rounded outline while it has a notification,
 * like liquid glass catching light, and keeps going until the notification is cleared.
 * [check] says whether there's something new; it's re-read whenever notifications change.
 */
class NotifyRing(ctx: Context, private val radiusDp: Float, private val insetDp: Float, private val check: () -> Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val seg = Path()
    private val pm = PathMeasure()
    private var len = 0f
    private var active = false
    private var fade = 0f                       // eases the ring in and out
    private var last = 0L
    private val listener: () -> Unit = { post { recheck() } }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        outlineProvider = null                  // no shadow, even though it sits above the card
        elevation = ctx.resources.displayMetrics.density * 10
    }

    fun recheck() {
        val now = try { check() } catch (_: Exception) { false }
        if (now != active) { active = now; kick() }
    }

    private fun kick() { if (last == 0L && isAttachedToWindow) { last = SystemClock.uptimeMillis(); postOnAnimation(frame) } }

    private val frame = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) { last = 0L; return }
            val now = SystemClock.uptimeMillis()
            val dt = ((now - last) / 1000f).coerceIn(0f, 0.05f)
            last = now
            fade = (fade + (if (active) dt else -dt) * 2.5f).coerceIn(0f, 1f)
            invalidate()
            if (active || fade > 0f) {
                // About 30 frames a second is plenty for a slow wave and easy on the battery.
                if (isShown) postDelayed({ postOnAnimation(this) }, 16) else postDelayed(this, 1000)
            } else last = 0L
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Badges.addListener(listener)
        MailStore.addListener(listener)
        post { recheck(); if (active) kick() }
    }

    override fun onDetachedFromWindow() {
        Badges.removeListener(listener)
        MailStore.removeListener(listener)
        last = 0L
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val d = resources.displayMetrics.density
        val i = insetDp * d + 1.2f * d
        val r = (radiusDp * d - 1.2f * d).coerceAtLeast(0f)
        path.reset()
        path.addRoundRect(RectF(i, i, w - i, h - i), r, r, Path.Direction.CW)
        pm.setPath(path, true)
        len = pm.length
    }

    override fun onDraw(c: Canvas) {
        if (fade <= 0f || len <= 0f) return
        val d = resources.displayMetrics.density
        val t = SystemClock.uptimeMillis() / 1000f
        // A faint full outline, then two soft crests travelling around it in opposite halves.
        p.strokeWidth = 1.2f * d
        p.color = 0xFFFFFFFF.toInt(); p.alpha = (46 * fade).toInt()
        c.drawPath(path, p)
        val speed = len / 5.5f                 // one lap every ~5.5 s
        for (k in 0 until 2) {
            val head = ((t * speed) + k * len / 2f) % len
            val tail = len * 0.28f
            val steps = 22
            for (s in 0 until steps) {
                val f = s / steps.toFloat()
                val a = head - tail * (1f - f)
                val b = head - tail * (1f - (s + 1) / steps.toFloat())
                seg.reset()
                cut(a, b)
                // Swells toward the crest, with a gentle liquid wobble in thickness.
                val wave = 1f + 0.25f * sin(t * 3.2f + f * 6f + k * 2f)
                val wgt = f * f
                glow.strokeWidth = (3.5f + 5f * wgt) * d * wave
                glow.color = 0xFFFFFFFF.toInt(); glow.alpha = (60 * wgt * fade).toInt()
                c.drawPath(seg, glow)
                p.strokeWidth = (1.2f + 1.6f * wgt) * d * wave
                p.alpha = (70 + 185 * wgt * fade).toInt().coerceAtMost((255 * fade).toInt())
                c.drawPath(seg, p)
            }
        }
    }

    /** Adds the outline between distances [a] and [b] (wrapping around the start) to [seg]. */
    private fun cut(a0: Float, b0: Float) {
        var a = a0; var b = b0
        while (a < 0) { a += len; b += len }
        if (b <= len) pm.getSegment(a, b, seg, true)
        else { pm.getSegment(a, len, seg, true); pm.getSegment(0f, b - len, seg, true) }
    }
}
