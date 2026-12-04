package com.ranturk.foldlauncher

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A live app card in the MUR / Gmail style: a soft card tinted with the app's colour, the latest
 * notification's sender and text on top, the app's icon and name at the bottom, and an unread count.
 * When the app has nothing new it shows a quiet "No new notifications" in the same layout.
 * If the notification has a button (e.g. a VPN's Disconnect), it appears as a small pill.
 */
class LiveBubble(
    ctx: Context, private val repo: AppRepository, private val key: String,
    private val byStatus: Boolean,
) : FrameLayout(ctx) {
    private val pkg = key.substringBefore("/")
    private val appColor = vividColor(repo.icon(key))
    private val title = TextView(ctx)
    private val text = TextView(ctx)
    private val appName = TextView(ctx)
    private val count = TextView(ctx)
    private val action = TextView(ctx)
    private val glyph = ImageView(ctx)
    private val listener = { update() }

    init {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(14)) }
        title.textSize = 16f
        title.typeface = Typeface.DEFAULT_BOLD
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        text.textSize = 13.5f
        text.maxLines = 3
        text.ellipsize = TextUtils.TruncateAt.END
        text.setLineSpacing(0f, 1.1f)
        col.addView(title)
        col.addView(text, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) })
        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val mono = repo.mono(key)
        glyph.setImageDrawable(mono?.mutate() ?: repo.icon(key))
        if (mono != null) glyph.setPadding(dp(6), dp(6), dp(6), dp(6))
        bottom.addView(glyph, LinearLayout.LayoutParams(dp(32), dp(32)))
        appName.textSize = 14f
        appName.text = repo.label(key)
        appName.maxLines = 1
        bottom.addView(appName, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        action.textSize = 12.5f
        action.typeface = Typeface.DEFAULT_BOLD
        action.setPadding(dp(12), dp(6), dp(12), dp(6))
        action.maxLines = 1
        bottom.addView(action, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        count.textSize = 13f
        count.typeface = Typeface.DEFAULT_BOLD
        count.gravity = Gravity.CENTER
        count.setTextColor(Color.WHITE)
        bottom.addView(count, LinearLayout.LayoutParams(dp(30), dp(30)))
        col.addView(bottom, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        addView(col, LayoutParams(-1, -1))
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

    /** Mix a colour toward white for the soft card background. */
    private fun soft(c: Int, amount: Float): Int {
        fun ch(v: Int) = (v + (255 - v) * amount).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
    }

    private fun darker(c: Int, f: Float) = Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())

    private fun update() {
        val l = LiveStore.live[pkg]
        val on = l != null
        var base = appColor
        if (on && byStatus) {
            val hue = ((l!!.title + l.text).lowercase().hashCode().toLong() and 0xffffffffL) % 360L
            base = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.6f, 0.78f))
        }
        val bg = if (on) soft(base, 0.55f) else soft(base, 0.82f)
        val ink = darker(base, 0.45f)
        background = InsetDrawable(GradientDrawable().apply { setColor(bg); cornerRadius = dp(28).toFloat() }, dp(3))
        title.setTextColor(ink)
        text.setTextColor((ink and 0x00FFFFFF) or 0xCC000000.toInt())
        appName.setTextColor(ink)
        glyph.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(soft(base, 0.3f)) }
        if (repo.mono(key) != null) glyph.setColorFilter(darker(base, 0.35f))
        title.text = if (on) l!!.title.ifBlank { repo.label(key) } else repo.label(key)
        text.text = if (on) l!!.text else "No new notifications"
        val n = Badges.countFor(listOf(key))
        count.visibility = if (n > 0) VISIBLE else GONE
        count.text = if (n > 99) "99+" else "$n"
        count.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(darker(base, 0.6f)) }
        val a = l?.actions?.firstOrNull()
        action.visibility = if (a != null) VISIBLE else GONE
        if (a != null) {
            action.text = a.first
            action.setTextColor(ink)
            action.background = GradientDrawable().apply { setColor(soft(base, 0.3f)); cornerRadius = dp(999).toFloat() }
            action.setOnClickListener { send(a.second) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LiveStore.add(listener)
        Badges.addListener(listener)
        update()
    }

    override fun onDetachedFromWindow() {
        LiveStore.remove(listener)
        Badges.removeListener(listener)
        super.onDetachedFromWindow()
    }
}
