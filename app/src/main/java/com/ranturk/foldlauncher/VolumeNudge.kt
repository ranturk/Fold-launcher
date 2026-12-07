package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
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
 * A glassy volume pill beside the volume buttons. It slides in, nudges in the direction you pressed
 * (like the app nudge), and its liquid fill sloshes up or down to the new level. It sits on top of
 * everything through the accessibility service and never takes touches or changes what the buttons do.
 */
object VolumeNudge {
    private var view: PillView? = null
    private var wm: WindowManager? = null
    private val main = Handler(Looper.getMainLooper())
    private val hide = Runnable { view?.leave() }

    fun show(svc: AccessibilityService, up: Boolean) {
        val v = view ?: attach(svc) ?: return
        v.nudge(up)
        // The system changes the volume right after the press; read it a moment later.
        main.postDelayed({ v.setLevel(level(svc)) }, 40)
        main.postDelayed({ v.setLevel(level(svc)) }, 180)
        main.removeCallbacks(hide)
        main.postDelayed(hide, 1700)
    }

    fun remove() {
        main.removeCallbacks(hide)
        val v = view ?: return
        try { wm?.removeView(v) } catch (_: Exception) {}
        view = null
    }

    private fun level(c: Context): Float {
        val am = c.getSystemService(AudioManager::class.java) ?: return 0f
        val stream = when {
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
            (84 * d).toInt(), (260 * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.END or Gravity.TOP
            // The Fold's volume buttons sit on the right edge, a little above the middle.
            y = (svc.resources.displayMetrics.heightPixels * 0.22f).toInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        return try {
            manager.addView(v, lp); wm = manager; view = v; v.setLevel(level(svc), instant = true); v
        } catch (_: Exception) { null }
    }

    private class PillView(ctx: Context, private val gone: () -> Unit) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val icon = ctx.getDrawable(R.drawable.ic_volume)?.mutate()
        private val iconOff = ctx.getDrawable(R.drawable.ic_volume_off)?.mutate()
        // Springs: slide-in (0 hidden … 1 shown), nudge offset, squish, fill level and the slosh of its surface.
        private var show = 0f; private var showV = 0f; private var showT = 1f
        private var off = 0f; private var offV = 0f
        private var level = 0f; private var levelV = 0f; private var target = 0f
        private var slosh = 0f; private var sloshV = 0f
        private var t = 0f
        private var last = 0L
        private val path = Path()

        fun nudge(up: Boolean) {
            showT = 1f
            val d = resources.displayMetrics.density
            offV += (if (up) -1 else 1) * 520 * d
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
                // Slide in with a soft overshoot; slide out without one.
                val (k, z) = if (showT > 0f) 210f to 0.62f else 260f to 1f
                showV += (k * (showT - show) - 2 * z * kotlin.math.sqrt(k) * showV) * dt; show += showV * dt
                offV += (-320f * off - 16f * offV) * dt; off += offV * dt
                levelV += (180f * (target - level) - 20f * levelV) * dt; level += levelV * dt
                sloshV += (-140f * slosh - 5f * sloshV) * dt; slosh += sloshV * dt
                invalidate()
                val moving = abs(showT - show) > 0.002f || abs(showV) > 0.01f || abs(off) > 0.3f || abs(offV) > 2f ||
                    abs(target - level) > 0.002f || abs(slosh) > 0.01f || abs(sloshV) > 0.05f
                if (showT == 0f && show < 0.01f && abs(showV) < 0.05f) { last = 0L; gone(); return }
                if (moving) postOnAnimation(this) else last = 0L
            }
        }

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val w = 46 * d; val h = 200 * d
            val cx = width - 22 * d - w / 2 + (1f - show) * (w + 40 * d)
            val cy = height / 2f + off
            // Squish a little while nudged, like jelly.
            val squish = (abs(off) / (40 * d)).coerceAtMost(0.12f)
            val rw = w * (1 + squish * 0.6f); val rh = h * (1 - squish * 0.35f)
            val r = RectF(cx - rw / 2, cy - rh / 2, cx + rw / 2, cy + rh / 2)
            val rr = rw / 2
            p.alpha = 255
            // Soft shadow and glass body.
            p.shader = null; p.color = 0x55000000; p.setShadowLayer(14 * d, 0f, 4 * d, 0x66000000)
            c.drawRoundRect(r, rr, rr, p); p.clearShadowLayer()
            p.shader = LinearGradient(0f, r.top, 0f, r.bottom, 0xE6343A4C.toInt(), 0xE61C202B.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(r, rr, rr, p)
            // Liquid fill with a sloshing surface.
            c.save()
            path.reset(); path.addRoundRect(r, rr, rr, Path.Direction.CW); c.clipPath(path)
            val surface = r.bottom - (r.height()) * level.coerceIn(0f, 1f)
            path.reset(); path.moveTo(r.left, r.bottom)
            val steps = 16
            for (i in 0..steps) {
                val x = r.left + r.width() * i / steps
                val y = surface + sin(i / steps.toFloat() * 3.14f * 1.6f + t * 5f) * (2 * d + abs(slosh) * 1.4f * d) + slosh * d * (i / steps.toFloat() - 0.5f) * 2
                path.lineTo(x, y)
            }
            path.lineTo(r.right, r.bottom); path.close()
            p.shader = LinearGradient(0f, surface, 0f, r.bottom, 0xFFFFFFFF.toInt(), 0xFFB9C9FF.toInt(), Shader.TileMode.CLAMP)
            c.drawPath(path, p)
            p.shader = null
            c.restore()
            // Rim light.
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.color = 0x40FFFFFF
            c.drawRoundRect(r, rr, rr, p); p.style = Paint.Style.FILL
            // Speaker icon at the bottom, dark when the liquid covers it.
            val ic = if (target <= 0.001f) iconOff else icon
            ic?.let {
                val s = (20 * d).toInt()
                val ix = (cx - s / 2).toInt(); val iy = (r.bottom - 14 * d - s).toInt()
                it.setBounds(ix, iy, ix + s, iy + s)
                it.setTint(if (surface < iy + s / 2) 0xFF1C202B.toInt() else 0xFFFFFFFF.toInt())
                it.draw(c)
            }
        }
    }
}
