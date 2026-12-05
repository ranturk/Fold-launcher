package com.ranturk.foldlauncher

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min

/**
 * One consistent, polished look for every menu, list and prompt in the launcher:
 * dark frosted panels, soft rounded corners, an icon per action, chevrons for actions that open
 * more choices, and red for destructive ones.
 */
object Ui {
    const val PANEL = 0xF2181B21.toInt()
    const val STROKE = 0x1AFFFFFF
    const val TEXT = 0xFFF2F4F7.toInt()
    const val MUTED = 0x8CD5DBE5.toInt()
    const val DANGER = 0xFFFF6B6B.toInt()
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun panel(ctx: Context, radius: Int = 24) = GradientDrawable().apply {
        setColor(PANEL); cornerRadius = ctx.dp(radius).toFloat(); setStroke(ctx.dp(1), STROKE)
    }

    private fun isDanger(label: String) = Regex("^(remove|uninstall|delete)", RegexOption.IGNORE_CASE).containsMatchIn(label)

    /** Picks a matching icon from the action's wording. */
    fun iconFor(label: String): Int? {
        val l = label.lowercase()
        return when {
            isDanger(label) -> R.drawable.ic_delete
            "edit layout" in l || "move" in l || "resize" in l -> R.drawable.ic_move
            "rename" in l -> R.drawable.ic_edit
            "style" in l || "colour" in l || "color" in l || "design" in l || "wallpaper" in l || "look" in l -> R.drawable.ic_palette
            "settings" in l -> R.drawable.ic_settings
            "control" in l -> R.drawable.ic_power
            "time" in l -> R.drawable.ic_clock
            "app info" in l || "info" == l -> R.drawable.ic_info
            "hide" in l || "hidden" in l || "clear screen" in l -> R.drawable.ic_hide
            "show widgets" in l -> R.drawable.ic_widgets
            "folder" in l -> R.drawable.ic_folder
            "widget" in l -> R.drawable.ic_widgets
            "label" in l || "section" in l -> R.drawable.ic_label
            "account" in l || "email" in l || "mail" in l -> R.drawable.ic_mail
            "open" in l || "web" in l -> R.drawable.ic_open
            "home assistant" in l || "home" in l -> R.drawable.ic_home
            "light" in l && "flash" !in l -> R.drawable.ic_bulb
            "flash" in l -> R.drawable.ic_flash
            "alarm" in l -> R.drawable.ic_alarm
            "bright" in l -> R.drawable.ic_sun
            "volume" in l -> R.drawable.ic_volume
            "vpn" in l || "lock" in l -> R.drawable.ic_lock
            "media" in l || "player" in l -> R.drawable.ic_play
            "jarvis" in l -> R.drawable.ic_bolt
            "weather" in l -> R.drawable.ic_cloud
            "calendar" in l -> R.drawable.ic_event
            "inbox" in l -> R.drawable.ic_mail
            "page" in l || "app" in l -> R.drawable.ic_apps
            "add" in l -> R.drawable.ic_add
            else -> null
        }
    }

    /** One menu row: icon, label, and a chevron when the action opens more choices ("…"). */
    fun row(ctx: Context, label: String, onClick: () -> Unit): View {
        val more = label.endsWith("…")
        val text = label.removeSuffix("…").trim()
        val danger = isDanger(label)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(14), ctx.dp(11), ctx.dp(14), ctx.dp(11))
            minimumHeight = ctx.dp(50)
            background = RippleDrawable(ColorStateList.valueOf(0x24FFFFFF), null,
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = ctx.dp(16).toFloat() })
            isClickable = true
            setOnClickListener { onClick() }
        }
        val icon = iconFor(label)
        row.addView(ImageView(ctx).apply {
            if (icon != null) setImageResource(icon)
            setColorFilter(if (danger) DANGER else TEXT)
            alpha = if (icon != null) 0.9f else 0f
            setPadding(ctx.dp(7), ctx.dp(7), ctx.dp(7), ctx.dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(if (danger) 0x26FF6B6B else 0x14FFFFFF)
            }
        }, LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(34)))
        row.addView(TextView(ctx).apply {
            this.text = text
            textSize = 15.5f
            setTextColor(if (danger) DANGER else TEXT)
            maxLines = 2
            setPadding(ctx.dp(14), 0, ctx.dp(8), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (more) row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron); setColorFilter(MUTED)
        }, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)))
        return row
    }

    fun header(ctx: Context, title: String, small: Boolean = false) = TextView(ctx).apply {
        text = if (small) title.uppercase() else title
        if (small) {
            textSize = 12f; letterSpacing = 0.1f; setTextColor(MUTED); typeface = Typeface.DEFAULT_BOLD
            setPadding(ctx.dp(18), ctx.dp(8), ctx.dp(18), ctx.dp(6))
        } else {
            textSize = 19f; setTextColor(TEXT); typeface = Typeface.DEFAULT_BOLD
            setPadding(ctx.dp(18), ctx.dp(6), ctx.dp(18), ctx.dp(12))
        }
        maxLines = 1
    }

    private fun dialog(ctx: Context): Pair<Dialog, FrameLayout> {
        val d = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(ColorDrawable(0x80000000.toInt()))
        val root = FrameLayout(ctx).apply { setOnClickListener { d.dismiss() } }
        d.setContentView(root)
        return d to root
    }

    /** A list of choices as a floating card near the bottom of the screen. */
    fun sheet(ctx: Context, title: String?, options: List<Pair<String, () -> Unit>>) {
        if (options.isEmpty()) return
        val (d, root) = dialog(ctx)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(16), ctx.dp(8), ctx.dp(10))
            background = panel(ctx, 30)
            isClickable = true
        }
        if (title != null) card.addView(header(ctx, title))
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        options.forEach { (label, action) -> list.addView(row(ctx, label) { d.dismiss(); action() }) }
        card.addView(ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(list) },
            LinearLayout.LayoutParams(-1, -2, 1f))
        card.addView(TextView(ctx).apply {
            text = "Cancel"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(MUTED); gravity = Gravity.CENTER
            setPadding(0, ctx.dp(14), 0, ctx.dp(8))
            setOnClickListener { d.dismiss() }
        })
        val w = min(ctx.resources.displayMetrics.widthPixels - ctx.dp(24), ctx.dp(460))
        root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = ctx.dp(20); topMargin = ctx.dp(60)
        })
        card.translationY = ctx.dp(80).toFloat(); card.alpha = 0f
        d.show()
        card.animate().translationY(0f).alpha(1f).setDuration(280).setInterpolator(ease).start()
    }

    /** A text prompt in the same style. */
    fun prompt(ctx: Context, title: String, hint: String, initial: String, action: String, message: String? = null, onSave: (String) -> Unit) {
        val (d, root) = dialog(ctx)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(22), ctx.dp(20), ctx.dp(22), ctx.dp(16))
            background = panel(ctx, 28)
            isClickable = true
        }
        card.addView(TextView(ctx).apply { text = title; textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(TEXT) })
        if (message != null) card.addView(TextView(ctx).apply {
            text = message; textSize = 13.5f; setTextColor(MUTED); setPadding(0, ctx.dp(6), 0, 0); setLineSpacing(0f, 1.15f)
        })
        val input = EditText(ctx).apply {
            setText(initial); this.hint = hint; textSize = 16f; setTextColor(TEXT); setHintTextColor(0x66FFFFFF)
            setSingleLine(); setSelectAllOnFocus(true)
            background = GradientDrawable().apply { setColor(0x1AFFFFFF); cornerRadius = ctx.dp(16).toFloat() }
            setPadding(ctx.dp(16), ctx.dp(13), ctx.dp(16), ctx.dp(13))
        }
        card.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(16) })
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, primary: Boolean, f: () -> Unit) = TextView(ctx).apply {
            text = t; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(if (primary) 0xFF111111.toInt() else TEXT)
            background = GradientDrawable().apply { setColor(if (primary) Color.WHITE else 0x1FFFFFFF); cornerRadius = ctx.dp(999).toFloat() }
            setPadding(0, ctx.dp(13), 0, ctx.dp(13))
            setOnClickListener { f() }
        }
        buttons.addView(btn("Cancel", false) { d.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(btn(action, true) { d.dismiss(); onSave(input.text.toString()) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ctx.dp(10) })
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(18) })
        val w = min(ctx.resources.displayMetrics.widthPixels - ctx.dp(32), ctx.dp(440))
        root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        card.scaleX = 0.94f; card.scaleY = 0.94f; card.alpha = 0f
        d.show()
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(240).setInterpolator(ease).start()
        input.requestFocus()
        input.postDelayed({
            ctx.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
    }
}
