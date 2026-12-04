package com.ranturk.foldlauncher

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A rounded "live" bubble for any app: shows what the app is currently reporting in its notification
 * (a VPN's connection and location, a timer, a delivery...), turns bright while the app has something
 * to show and grey when it doesn't, and puts the notification's first button (e.g. Disconnect) on the right.
 */
class LiveBubble(
    ctx: Context, private val repo: AppRepository, private val key: String,
    private val byStatus: Boolean,
) : LinearLayout(ctx) {
    private val pkg = key.substringBefore("/")
    private val icon = ImageView(ctx)
    private val title = TextView(ctx)
    private val text = TextView(ctx)
    private val action = TextView(ctx)
    private val appColor = vividColor(repo.icon(key))
    private val listener = { update() }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(6), dp(12), dp(6))
        val mono = repo.mono(key)
        icon.setImageDrawable(mono ?: repo.icon(key))
        if (mono != null) {
            icon.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33000000) }
            icon.setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        addView(icon, LayoutParams(dp(40), dp(40)))
        val col = LinearLayout(ctx).apply { orientation = VERTICAL }
        for (t in listOf(title, text)) {
            t.setTextColor(Color.WHITE)
            t.maxLines = 1
            t.ellipsize = TextUtils.TruncateAt.END
        }
        title.textSize = 15f
        title.typeface = android.graphics.Typeface.DEFAULT_BOLD
        text.textSize = 12.5f
        text.alpha = 0.85f
        col.addView(title)
        col.addView(text)
        addView(col, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
        action.setTextColor(Color.WHITE)
        action.textSize = 13f
        action.typeface = android.graphics.Typeface.DEFAULT_BOLD
        action.maxLines = 1
        action.setPadding(dp(14), dp(8), dp(14), dp(8))
        action.background = rounded(0x40FFFFFF, dp(999).toFloat())
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        isClickable = true
        isLongClickable = true
        setOnClickListener {
            val l = LiveStore.live[pkg]
            if (l?.content != null) send(l.content) else repo.launch(key, this)
        }
        update()
    }

    private fun send(pi: android.app.PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(context, 0, null, null, null, null, o.toBundle())
            } else {
                pi.send()
            }
        } catch (e: Exception) {
            repo.launch(key, this)
        }
    }

    private fun update() {
        val l = LiveStore.live[pkg]
        val on = l != null
        val color = when {
            !on -> 0x8C3A4250.toInt()
            byStatus -> statusColor(l!!.title + " " + l.text)
            l!!.color != 0 && Color.alpha(l.color) > 0 -> vivid(l.color)
            else -> appColor
        }
        background = InsetDrawable(rounded(color, dp(999).toFloat()), dp(3))
        title.text = if (on) l!!.title.ifBlank { repo.label(key) } else repo.label(key)
        text.text = if (on) l!!.text else "Off · tap to open"
        val a = l?.actions?.firstOrNull()
        action.visibility = if (a != null) VISIBLE else GONE
        if (a != null) {
            action.text = a.first
            action.setOnClickListener { send(a.second) }
        }
    }

    /** A distinct colour for each status (e.g. each VPN location gets its own colour). */
    private fun statusColor(s: String): Int {
        val hue = ((s.lowercase().hashCode().toLong() and 0xffffffffL) % 360L).toFloat()
        return Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.78f))
    }

    private fun vivid(c: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.85f)
        return Color.HSVToColor(hsv)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LiveStore.add(listener)
        update()
    }

    override fun onDetachedFromWindow() {
        LiveStore.remove(listener)
        super.onDetachedFromWindow()
    }
}
