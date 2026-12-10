package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Makes a widget wiggle while it has a notification, as if it's trying to squirm out of the screen:
 * a quick shake and twist with a little swell, then a pause, again and again until the notification is
 * cleared. It's an invisible helper that sits inside the widget; [check] says whether there's
 * something new (re-read whenever notifications change) and [target] is the view that wiggles.
 */
class NotifyRing(ctx: Context, private val check: () -> Boolean, private val target: () -> View?) : View(ctx) {
    private var active = false
    private var anim: ValueAnimator? = null
    private val listener: () -> Unit = { post { recheck() } }
    private var round = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(true)
    }

    fun recheck() {
        val now = try { check() } catch (_: Exception) { false }
        if (now == active) return
        active = now
        removeCallbacks(next)
        if (active) postDelayed(next, 500) else stop()
    }

    private val next = Runnable { wiggle() }

    private fun calm(v: View) = v.isShown && v.alpha > 0.1f && (v.parent as? View)?.alpha?.let { it > 0.9f } != false &&
        (v.parent as? View)?.visibility == VISIBLE

    private fun wiggle() {
        if (!active || !isAttachedToWindow) return
        val v = target()
        // Skip while it's hidden, flying out to the clean screen, or the launcher isn't on screen.
        if (v == null || !calm(v) || !hasWindowFocus()) { postDelayed(next, 1500); return }
        val d = resources.displayMetrics.density
        val dir = if (round++ % 2 == 0) 1f else -1f
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 720
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                val fade = (1f - t) * (1f - t)
                v.rotation = dir * sin(t * PI.toFloat() * 7f) * 3.2f * fade
                v.translationX = dir * sin(t * PI.toFloat() * 9f + 0.6f) * 3.5f * d * fade
                v.translationY = -sin(t * PI.toFloat()) * 2f * d
                val s = 1f + 0.045f * sin((t * 1.6f).coerceAtMost(1f) * PI.toFloat()) * (1f - t * 0.5f)
                v.scaleX = s; v.scaleY = s
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { reset(v) }
            })
            start()
        }
        // Rest a moment, then go again (a little longer between wiggles after the first few).
        postDelayed(next, if (round < 4) 2600L else 4200L)
    }

    private fun reset(v: View) { v.rotation = 0f; v.translationX = 0f; v.translationY = 0f; v.scaleX = 1f; v.scaleY = 1f }

    private fun stop() {
        anim?.cancel(); anim = null
        round = 0
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        NotifStore.addListener(listener)
        MailStore.addListener(listener)
        post { recheck() }
    }

    override fun onDetachedFromWindow() {
        NotifStore.removeListener(listener)
        MailStore.removeListener(listener)
        removeCallbacks(next)
        stop()
        active = false
        super.onDetachedFromWindow()
    }
}
