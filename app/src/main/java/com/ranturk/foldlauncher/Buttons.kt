package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/** A one-tap round button (circle when square, capsule when stretched) that glows when on. */
open class ToggleBubble(ctx: Context, private val icon: Drawable?, private val onColor: Int, private val offColor: Int) : View(ctx) {
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var on = false
        set(v) {
            if (field == v) return
            field = v
            ValueAnimator.ofFloat(mix, if (v) 1f else 0f).apply {
                duration = 260
                addUpdateListener { mix = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    private var mix = 0f
    var onTap: () -> Unit = {}

    private fun blend(a: Int, b: Int, t: Float) = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    override fun onDraw(c: Canvas) {
        val i = dp(3).toFloat()
        val r = min(width, height) / 2f - i
        p.color = blend(offColor, onColor, mix)
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        val s = (min(width, height) * 0.42f).toInt()
        icon?.let {
            it.setTint(blend(0xFFB8BEC8.toInt(), Color.WHITE, mix))
            it.setBounds((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2)
            it.draw(c)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                if (e.eventTime - e.downTime < 400) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    onTap()
                }
            }
        }
        return true
    }
}

/** Flashlight on/off. */
class FlashlightButton(ctx: Context) : ToggleBubble(ctx, ctx.getDrawable(R.drawable.ic_flash)?.mutate(), 0xFFF2B33D.toInt(), 0xFF2A2D33.toInt()) {
    private val cam = ctx.getSystemService(CameraManager::class.java)
    private val camId = try {
        cam?.cameraIdList?.firstOrNull { cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    } catch (e: Exception) {
        null
    }
    private val cb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id == camId) on = enabled
        }
    }

    init {
        onTap = {
            try {
                camId?.let { cam?.setTorchMode(it, !on) }
            } catch (_: Exception) {
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        cam?.registerTorchCallback(cb, Handler(Looper.getMainLooper()))
    }

    override fun onDetachedFromWindow() {
        cam?.unregisterTorchCallback(cb)
        super.onDetachedFromWindow()
    }
}

/**
 * Square email card for one mail app (Outlook by default): the newest unread emails take turns,
 * gently sliding and fading every few seconds; unread count in the bottom right.
 */
class MailCard(
    ctx: Context, private val repo: AppRepository, private val pkg: String,
    private val style: String? = null, private val account: String? = null, private val label: String? = null,
) : FrameLayout(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val pages = arrayOf(page(), page())
    private var front = 0
    private var idx = 0
    private val count = TextView(ctx)
    private val appKey = repo.apps.keys.firstOrNull { it.startsWith("$pkg/") }
    private val base = vividColor(appKey?.let { repo.icon(it) })
    /** Fixed looks: Gmail red / personal green with black text. */
    private val fixedBg: Int? = when (style) { "red" -> 0xFFE5534B.toInt(); "green" -> 0xFF5DBB63.toInt(); else -> null }
    private val listener: () -> Unit = { main.post { show(false) } }
    private val cycle = object : Runnable {
        override fun run() {
            if (mails().size > 1) { idx = (idx + 1) % mails().size; show(true) }
            main.postDelayed(this, 6000)
        }
    }

    private fun mails() = MailStore.mails.filter { it.pkg == pkg && (account.isNullOrBlank() || it.account.contains(account, true)) }.take(5)

    private fun page() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(0))
    }

    init {
        val soft = Color.rgb(
            (Color.red(base) + (255 - Color.red(base)) * 0.62f).toInt(),
            (Color.green(base) + (255 - Color.green(base)) * 0.62f).toInt(),
            (Color.blue(base) + (255 - Color.blue(base)) * 0.62f).toInt(),
        )
        background = InsetDrawable(GradientDrawable().apply { setColor(fixedBg ?: soft); cornerRadius = dp(28).toFloat() }, dp(3))
        clipToOutline = true
        pages.forEach { addView(it, LayoutParams(-1, -1)) }
        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val ic = ImageView(ctx).apply {
            val mono = appKey?.let { repo.mono(it) }
            setImageDrawable(mono ?: appKey?.let { repo.icon(it) })
            if (mono != null) { setColorFilter(darker(0.4f)); setPadding(dp(5), dp(5), dp(5), dp(5)) }
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
        }
        bottom.addView(ic, LinearLayout.LayoutParams(dp(30), dp(30)))
        bottom.addView(TextView(ctx).apply {
            text = label ?: appKey?.let { repo.label(it) } ?: "Mail"; textSize = 13f; setTextColor(darker(0.4f))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        count.textSize = 13f
        count.typeface = android.graphics.Typeface.DEFAULT_BOLD
        count.gravity = Gravity.CENTER
        count.setTextColor(Color.WHITE)
        count.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(darker(0.55f)) }
        bottom.addView(count, LinearLayout.LayoutParams(dp(32), dp(32)))
        addView(bottom, LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(14)) })
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            val m = mails().getOrNull(idx)
            if (m == null) appKey?.let { repo.launch(it, this) } else openMail(m)
        }
        isLongClickable = true
        show(false)
    }

    /** Tap an email: read it, reply right here, or open it in the app. */
    private fun openMail(m: MailStore.Mail) {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(18), dp(22), dp(4)) }
        col.addView(TextView(context).apply {
            text = m.sender; textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        })
        col.addView(TextView(context).apply {
            text = m.subject; textSize = 14.5f; setTextColor(0xCCFFFFFF.toInt()); setPadding(0, dp(6), 0, dp(10))
            maxLines = 8; ellipsize = TextUtils.TruncateAt.END
        })
        val input = android.widget.EditText(context).apply {
            hint = "Write a reply…"
            minLines = 2
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
            background = GradientDrawable().apply { setColor(0x22FFFFFF); cornerRadius = dp(16).toFloat() }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val canReply = m.reply != null
        if (canReply) col.addView(input)
        val d = android.app.AlertDialog.Builder(context)
            .setView(col)
            .setNegativeButton("Open in ${appKey?.let { repo.label(it) } ?: "app"}") { _, _ ->
                if (m.intent == null || !sendPending(context, m.intent)) appKey?.let { repo.launch(it, this) }
            }
            .apply {
                if (canReply) setPositiveButton("Send") { _, _ ->
                    val text = input.text.toString().trim()
                    if (text.isNotEmpty()) sendReply(m.reply!!, text)
                }
            }
            .create()
        d.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(0xF21B1D22.toInt()); cornerRadius = dp(26).toFloat() })
        d.show()
    }

    private fun sendReply(a: android.app.Notification.Action, text: String) {
        try {
            val inputs = a.remoteInputs ?: return
            val intent = android.content.Intent()
            val b = android.os.Bundle().apply { putCharSequence(inputs[0].resultKey, text) }
            android.app.RemoteInput.addResultsToIntent(inputs, intent, b)
            a.actionIntent.send(context, 0, intent)
            android.widget.Toast.makeText(context, "Reply sent", android.widget.Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(context, "Couldn't send the reply", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun darker(f: Float): Int = if (fixedBg != null) {
        if (f < 0.5f) 0xFF111111.toInt() else 0xFF1A1A1A.toInt()
    } else Color.rgb((Color.red(base) * f).toInt(), (Color.green(base) * f).toInt(), (Color.blue(base) * f).toInt())

    private fun fill(v: LinearLayout, m: MailStore.Mail?) {
        v.removeAllViews()
        val ink = darker(0.4f)
        v.addView(TextView(context).apply {
            text = m?.sender ?: "All caught up"
            textSize = 16f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(ink)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        v.addView(TextView(context).apply {
            text = m?.subject ?: "No new email"
            textSize = 13.5f; setTextColor((ink and 0x00FFFFFF) or 0xCC000000.toInt())
            maxLines = 4; ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.1f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        if (m != null) v.addView(TextView(context).apply {
            text = android.text.format.DateUtils.getRelativeTimeSpanString(m.time, System.currentTimeMillis(), 60_000)
            textSize = 11.5f; setTextColor((ink and 0x00FFFFFF) or 0x88000000.toInt())
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
    }

    private fun show(animate: Boolean) {
        val list = mails()
        if (idx >= list.size) idx = 0
        val n = appKey?.let { Badges.countFor(listOf(it)) }?.takeIf { it > 0 } ?: list.size
        count.visibility = if (n > 0) VISIBLE else GONE
        count.text = if (n > 99) "99+" else "$n"
        val m = list.getOrNull(idx)
        if (!animate) {
            fill(pages[front], m)
            pages[front].alpha = 1f; pages[front].translationY = 0f
            pages[1 - front].alpha = 0f
            return
        }
        val out = pages[front]
        front = 1 - front
        val inn = pages[front]
        fill(inn, m)
        val ease = PathInterpolator(0.2f, 0f, 0f, 1f)
        inn.alpha = 0f; inn.translationY = dp(14).toFloat()
        inn.animate().alpha(1f).translationY(0f).setDuration(700).setInterpolator(ease).start()
        out.animate().alpha(0f).translationY(-dp(14).toFloat()).setDuration(600).setInterpolator(ease).start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MailStore.addListener(listener)
        Badges.addListener(listener)
        main.postDelayed(cycle, 6000)
        show(false)
    }

    override fun onDetachedFromWindow() {
        MailStore.removeListener(listener)
        Badges.removeListener(listener)
        main.removeCallbacks(cycle)
        super.onDetachedFromWindow()
    }
}

/** Round alarm shortcut: shows the next alarm time; tap opens the Clock app's alarm list. */
class AlarmButton(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = ctx.getDrawable(R.drawable.ic_alarm)?.mutate()
    private val receiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: android.content.Intent?) = invalidate()
    }
    private val tick = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 60_000) }
    }

    override fun onDraw(c: Canvas) {
        val next = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock
        val on = next != null
        val i = dp(3).toFloat()
        val r = min(width, height) / 2f - i
        p.color = if (on) 0xFF5B4BD6.toInt() else 0xFF2A2D33.toInt()
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        val m = min(width, height)
        val tall = height > width * 1.3f
        val s = (m * if (tall) 0.38f else 0.32f).toInt()
        val cx = width / 2
        val iconCy = if (on) (if (tall) height * 0.38f else height * 0.36f).toInt() else height / 2
        icon?.setTint(if (on) Color.WHITE else 0xFFB8BEC8.toInt())
        icon?.setBounds(cx - s / 2, iconCy - s / 2, cx + s / 2, iconCy + s / 2)
        icon?.draw(c)
        if (next != null) {
            val h24 = android.text.format.DateFormat.is24HourFormat(context)
            val t = android.text.format.DateFormat.format(if (h24) "H:mm" else "h:mm", next.triggerTime).toString()
            p.color = Color.WHITE
            p.textAlign = Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.DEFAULT_BOLD
            p.textSize = m * 0.2f
            while (p.measureText(t) > width * 0.8f) p.textSize *= 0.92f
            val y = iconCy + s / 2f + p.textSize * 1.15f
            c.drawText(t, cx.toFloat(), y, p)
            if (!h24) {
                p.typeface = android.graphics.Typeface.DEFAULT
                p.textSize *= 0.55f
                p.color = 0xCCFFFFFF.toInt()
                c.drawText(android.text.format.DateFormat.format("a", next.triggerTime).toString(), cx.toFloat(), y + p.textSize * 1.3f, p)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                if (e.eventTime - e.downTime < 400) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    openAlarms()
                }
            }
        }
        return true
    }

    private fun openAlarms() {
        val show = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.showIntent
        if (show != null && sendPending(context, show)) return
        val pm = context.packageManager
        val intents = listOf(
            android.content.Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS),
            pm.getLaunchIntentForPackage("com.sec.android.app.clockpackage"),
            pm.getLaunchIntentForPackage("com.google.android.deskclock"),
        )
        for (i in intents) {
            if (i == null) continue
            try {
                context.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.registerReceiver(receiver, android.content.IntentFilter(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED))
        post(tick)
    }

    override fun onDetachedFromWindow() {
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}

/** Fire another app's PendingIntent from the launcher, allowed to open its screen (Android 14+ needs this). */
fun sendPending(c: Context, pi: android.app.PendingIntent): Boolean = try {
    if (android.os.Build.VERSION.SDK_INT >= 34) {
        val o = android.app.ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        pi.send(c, 0, null, null, null, null, o.toBundle())
    } else {
        pi.send()
    }
    true
} catch (e: Exception) {
    false
}

/** A round button for any app, or one of its shortcuts (e.g. "Optimize now"), in the app's colour. */
class ShortcutButton(ctx: Context, private val repo: AppRepository, private val key: String, private val shortcutId: String?) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val color = vividColor(repo.icon(key))
    private val mono = repo.mono(key)
    private val icon = repo.icon(key)

    override fun onDraw(c: Canvas) {
        val i = dp(3).toFloat()
        val r = min(width, height) / 2f - i
        p.color = color
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        val m = min(width, height)
        val s = (m * if (mono != null) 0.9f else 0.55f).toInt()
        val d = mono ?: icon ?: return
        d.setBounds((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2)
        d.draw(c)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                if (e.eventTime - e.downTime < 400) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    val sc = shortcutId?.let { id -> repo.shortcuts(key).firstOrNull { it.id == id } }
                    if (sc != null) repo.startShortcut(sc) else repo.launch(key, this)
                }
            }
        }
        return true
    }
}

/** Designs for folder cards: two-colour gradients plus a frosted glass look. */
object CardDesigns {
    val names = listOf("Ocean", "Sunset", "Forest", "Royal", "Rose", "Midnight", "Gold", "Glass")
    fun colors(name: String): IntArray = when (name) {
        "Sunset" -> intArrayOf(0xFFFF7E5F.toInt(), 0xFFFEB47B.toInt())
        "Forest" -> intArrayOf(0xFF134E5E.toInt(), 0xFF71B280.toInt())
        "Royal" -> intArrayOf(0xFF4B3CC4.toInt(), 0xFF8E7CF0.toInt())
        "Rose" -> intArrayOf(0xFFE96443.toInt(), 0xFF904E95.toInt())
        "Midnight" -> intArrayOf(0xFF1F2124.toInt(), 0xFF3F4246.toInt())
        "Gold" -> intArrayOf(0xFFB8860B.toInt(), 0xFFF2C14E.toInt())
        "Glass" -> intArrayOf(0x4DFFFFFF, 0x26FFFFFF)
        else -> intArrayOf(0xFF2B5876.toInt(), 0xFF4E4376.toInt())
    }
    val symbols = listOf(
        "💰" to "Finance", "💬" to "Social", "💳" to "Payments", "🛒" to "Shopping", "🎮" to "Games",
        "🏠" to "Home", "✈️" to "Travel", "🎵" to "Music", "🛠️" to "Tools", "📷" to "Photos",
        "📚" to "Reading", "🍔" to "Food", "❤️" to "Health", "💼" to "Work", "⭐" to "Favorites",
    )
}

/**
 * A folder shown as a designed card: big symbol, the folder's name, and its apps' icons along the
 * bottom. Tap opens the folder. Style is stored as "card|<symbol>|<design>".
 */
class FolderCard(ctx: Context, repo: AppRepository, title: String, apps: List<String>, style: String) : FrameLayout(ctx) {
    init {
        val parts = style.split('|')
        val symbol = parts.getOrNull(1) ?: "⭐"
        val cols = CardDesigns.colors(parts.getOrNull(2) ?: "Ocean")
        background = InsetDrawable(GradientDrawable(GradientDrawable.Orientation.TL_BR, cols).apply {
            cornerRadius = dp(28).toFloat()
            if (parts.getOrNull(2) == "Glass") setStroke(dp(1), 0x40FFFFFF)
        }, dp(3))
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(16), dp(14)) }
        val sym = TextView(ctx).apply { text = symbol; textSize = 30f }
        col.addView(sym)
        col.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))
        col.addView(TextView(ctx).apply {
            text = title; textSize = 17f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0x40000000)
        })
        val icons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        apps.take(5).forEachIndexed { i, k ->
            icons.addView(ImageView(ctx).apply { setImageDrawable(repo.icon(k)) },
                LinearLayout.LayoutParams(dp(24), dp(24)).apply { if (i > 0) marginStart = -dp(4) })
        }
        if (apps.size > 5) icons.addView(TextView(ctx).apply {
            text = "+${apps.size - 5}"; textSize = 12f; setTextColor(0xDDFFFFFF.toInt())
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        col.addView(icons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        addView(col, LayoutParams(-1, -1))
        // Scale the symbol with the card.
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val s = (minOf(width, height) * 0.2f / resources.displayMetrics.scaledDensity).coerceIn(20f, 56f)
            if (kotlin.math.abs(sym.textSize / resources.displayMetrics.scaledDensity - s) > 1f) sym.post { sym.textSize = s }
        }
        isClickable = true
        isLongClickable = true
    }
}

/** An app as a pure logo tile: the app's own icon art filling a rounded card. Tap opens the app. */
class LogoTile(ctx: Context, private val repo: AppRepository, private val key: String) : View(ctx) {
    private val adaptive: android.graphics.drawable.AdaptiveIconDrawable? = repo.adaptive(key)
    private val icon = repo.icon(key)
    private val bgColor = vividColor(icon)
    private val path = android.graphics.Path()

    override fun onDraw(c: Canvas) {
        val i = dp(3).toFloat()
        val w = width.toFloat(); val h = height.toFloat()
        path.reset()
        path.addRoundRect(i, i, w - i, h - i, dp(28).toFloat(), dp(28).toFloat(), android.graphics.Path.Direction.CW)
        c.save()
        c.clipPath(path)
        val a = adaptive
        if (a != null) {
            // Adaptive layers are drawn 1.5× so the artwork (not the padding) fills the tile.
            val side = (maxOf(w, h) * 1.5f).toInt()
            val l = ((w - side) / 2).toInt(); val t = ((h - side) / 2).toInt()
            a.background?.let { it.setBounds(l, t, l + side, t + side); it.draw(c) }
            val fs = (minOf(w, h) * 1.5f).toInt()
            val fl = ((w - fs) / 2).toInt(); val ft = ((h - fs) / 2).toInt()
            a.foreground?.let { it.setBounds(fl, ft, fl + fs, ft + fs); it.draw(c) }
        } else {
            c.drawColor(bgColor)
            val s = (minOf(w, h) * 0.62f).toInt()
            icon?.setBounds(((w - s) / 2).toInt(), ((h - s) / 2).toInt(), ((w + s) / 2).toInt(), ((h + s) / 2).toInt())
            icon?.draw(c)
        }
        c.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                if (e.eventTime - e.downTime < 400) repo.launch(key, this)
            }
        }
        return true
    }
}
