package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.sin

/**
 * A liquid volume blob that flows out of the screen edge beside the volume buttons and fills up as
 * the volume rises: solid dark glass with a light grey liquid. It sits on top of everything through the
 * accessibility service and never takes touches. LockService changes the volume itself (without the
 * system slider) except during calls.
 */
object VolumeNudge {
    private var view: PillView? = null
    private var wm: WindowManager? = null
    private val main = Handler(Looper.getMainLooper())
    private val hide = Runnable { view?.leave() }

    /** Refreshes the fill to [stream]'s current level, if the blob is showing. */
    fun update(svc: AccessibilityService, stream: Int) { view?.setLevel(level(svc, stream)) }

    /** [stream] is the one we just changed ourselves (-1: the system is changing it, so guess). */
    fun show(svc: AccessibilityService, up: Boolean, stream: Int = -1) {
        val v = view ?: attach(svc) ?: return
        v.nudge(up)
        if (stream >= 0) v.setLevel(level(svc, stream))
        else {
            // The system changes the volume right after the press; read it a moment later.
            main.postDelayed({ v.setLevel(level(svc)) }, 40)
            main.postDelayed({ v.setLevel(level(svc)) }, 180)
        }
        main.removeCallbacks(hide)
        main.postDelayed(hide, 1700)
    }

    fun remove() {
        main.removeCallbacks(hide)
        val v = view ?: return
        try { wm?.removeView(v) } catch (_: Exception) {}
        view = null
    }

    private fun level(c: Context, forced: Int = -1): Float {
        val am = c.getSystemService(AudioManager::class.java) ?: return 0f
        val stream = if (forced >= 0) forced else when {
            am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION -> AudioManager.STREAM_VOICE_CALL
            am.isMusicActive -> AudioManager.STREAM_MUSIC
            else -> AudioManager.STREAM_RING
        }
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        return am.getStreamVolume(stream).toFloat() / max
    }

    private fun attach(svc: AccessibilityService): PillView? {
        val manager = svc.getSystemService(WindowManager::class.java) ?: return null
        val d = svc.resources.displayMetrics.density
        val v = PillView(svc) { remove() }
        val lp = WindowManager.LayoutParams(
            (90 * d).toInt(), (330 * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.END or Gravity.TOP
            // The Fold's volume buttons sit on the right edge, a little above the middle.
            y = (svc.resources.displayMetrics.heightPixels * 0.22f - 35 * d).toInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        return try {
            manager.addView(v, lp); wm = manager; view = v; v.setLevel(level(svc), instant = true); v
        } catch (_: Exception) { null }
    }

    /**
     * A liquid blob that grows out of the right screen edge, as if the edge itself bulged. Where it
     * meets the edge it flares like a meniscus; its outer side wobbles on every press and leans toward
     * the direction you pressed, and a fill rises inside it to the volume level.
     */
    private class PillView(ctx: Context, private val gone: () -> Unit) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val icon = ctx.getDrawable(R.drawable.ic_volume)?.mutate()
        private val iconOff = ctx.getDrawable(R.drawable.ic_volume_off)?.mutate()
        // Springs: grow out (0 inside the edge … 1 out), lean toward the pressed end, wobble of the
        // outer side, fill level and the slosh of its surface.
        private var show = 0f; private var showV = 0f; private var showT = 1f
        private var lean = 0f; private var leanV = 0f
        private var wob = 0f; private var wobV = 0f
        private var level = 0f; private var levelV = 0f; private var target = 0f
        private var slosh = 0f; private var sloshV = 0f
        private var t = 0f
        private var last = 0L
        private val path = Path()
        private val fill = Path()

        fun nudge(up: Boolean) {
            showT = 1f
            leanV += (if (up) 1 else -1) * 9f
            wobV += 26f
            sloshV += (if (up) 1 else -1) * 9f
            start()
        }

        fun setLevel(v: Float, instant: Boolean = false) {
            target = v.coerceIn(0f, 1f)
            if (instant) { level = target; levelV = 0f }
            start()
        }

        fun leave() { showT = 0f; start() }

        private fun start() { if (last == 0L) { last = System.nanoTime(); postOnAnimation(frame) } }

        private val frame = object : Runnable {
            override fun run() {
                val now = System.nanoTime()
                val dt = ((now - last) / 1e9f).coerceIn(0.001f, 0.03f)
                last = now; t += dt
                // Wells out of the edge with a jelly overshoot; melts back without one.
                val (k, z) = if (showT > 0f) 170f to 0.42f else 200f to 1f
                showV += (k * (showT - show) - 2 * z * kotlin.math.sqrt(k) * showV) * dt; show += showV * dt
                leanV += (-150f * lean - 7f * leanV) * dt; lean += leanV * dt
                wobV += (-260f * wob - 6f * wobV) * dt; wob += wobV * dt
                levelV += (180f * (target - level) - 20f * levelV) * dt; level += levelV * dt
                sloshV += (-140f * slosh - 5f * sloshV) * dt; slosh += sloshV * dt
                invalidate()
                val moving = abs(showT - show) > 0.002f || abs(showV) > 0.01f || abs(lean) > 0.005f || abs(leanV) > 0.02f ||
                    abs(wob) > 0.005f || abs(wobV) > 0.02f || abs(target - level) > 0.002f || abs(slosh) > 0.01f || abs(sloshV) > 0.05f
                if (showT == 0f && show < 0.01f && abs(showV) < 0.05f) { last = 0L; gone(); return }
                // Keep a gentle idle ripple going while it's out.
                if (moving || showT > 0f) postOnAnimation(this) else last = 0L
            }
        }

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val s = show.coerceAtLeast(0f)
            if (s < 0.003f) return
            val edge = width.toFloat()
            val out = 44 * d * s                                   // how far it bulges from the edge
            val bodyH = 200 * d * (0.55f + 0.45f * s.coerceAtMost(1.2f))
            val flare = 30 * d * s.coerceAtMost(1f)                // the meniscus where it joins the edge
            val cy = height / 2f
            val top = cy - bodyH / 2; val bot = cy + bodyH / 2
            val r = (out * 0.9f).coerceAtMost(bodyH / 2)
            // Outer side: wobbles after each press and leans toward the end you pressed.
            val n = 18
            fun sideX(u: Float): Float {
                val bell = sin(u * Math.PI.toFloat())
                val ripple = sin(u * 9.4f - t * 13f) * wob * 3.2f * d + sin(u * 5.1f + t * 2.4f) * 0.9f * d * s
                val tilt = lean * 7 * d * (0.5f - u) * 2f * bell
                return edge - out - bell * (ripple + tilt + wob * 2.4f * d)
            }
            path.reset()
            path.moveTo(edge, top - flare)
            // Concave flare out of the edge into the rounded top.
            path.cubicTo(edge, top - flare * 0.25f, sideX(0f) + r * 0.2f, top, sideX(0f), top + r * 0.6f)
            for (i in 1..n) {
                val u = i / n.toFloat()
                val y = top + r * 0.6f + (bodyH - r * 1.2f) * u
                path.lineTo(sideX(u), y)
            }
            path.cubicTo(sideX(1f) + r * 0.2f, bot, edge, bot + flare * 0.25f, edge, bot + flare)
            path.close()

            // Soft shadow, then smoky frosted glass.
            p.shader = null; p.color = 0x40000000; p.setShadowLayer(16 * d, -3 * d, 4 * d, 0x55000000)
            c.drawPath(path, p); p.clearShadowLayer()
            // Fully opaque from here (the shadow pass left the paint at 25%, which made it see-through).
            p.color = 0xFF000000.toInt()
            p.shader = LinearGradient(edge - out, 0f, edge, 0f, 0xFF262931.toInt(), 0xFF15171C.toInt(), Shader.TileMode.CLAMP)
            c.drawPath(path, p)
            // Liquid fill rising to the volume level, sloshing as it moves.
            c.save(); c.clipPath(path)
            val span = (bot + flare * 0.5f) - (top + r * 0.3f)
            val surface = bot + flare * 0.5f - span * level.coerceIn(0f, 1f)
            fill.reset(); fill.moveTo(edge - out - 20 * d, height.toFloat())
            val steps = 14
            for (i in 0..steps) {
                val f = i / steps.toFloat()
                val x = edge - out - 20 * d + (out + 20 * d) * f
                val y = surface + sin(f * 3.14f * 1.4f + t * 5f) * (1.6f * d + abs(slosh) * 1.3f * d) + slosh * d * (f - 0.5f) * 2
                fill.lineTo(x, y)
            }
            fill.lineTo(edge, height.toFloat()); fill.close()
            // One solid light grey, like the keyboard behind it.
            p.shader = null; p.color = 0xFFE2E5E9.toInt()
            c.drawPath(fill, p)
            // Glassy sheen down the outer side.
            p.shader = LinearGradient(edge - out, 0f, edge - out * 0.45f, 0f, 0x26FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawPath(path, p)
            p.shader = null
            c.restore()
            // Rim light.
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.color = 0x2EFFFFFF
            c.drawPath(path, p); p.style = Paint.Style.FILL
            // Speaker icon near the bottom, dark when the liquid covers it.
            if (s > 0.6f) (if (target <= 0.001f) iconOff else icon)?.let {
                val sz = (18 * d).toInt()
                val ix = (edge - out / 2 - sz / 2f - 2 * d).toInt(); val iy = (bot - 12 * d - sz).toInt()
                it.setBounds(ix, iy, ix + sz, iy + sz)
                it.alpha = (255 * ((s - 0.6f) / 0.4f).coerceIn(0f, 1f)).toInt()
                it.setTint(if (surface < iy + sz / 2) 0xFF1C202B.toInt() else 0xFFFFFFFF.toInt())
                it.draw(c)
            }
        }
    }
}
