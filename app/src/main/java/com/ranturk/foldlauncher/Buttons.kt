package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
        val r = tileRadius(this, width.toFloat(), height.toFloat())
        p.color = blend(offColor, onColor, mix)
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        drawGloss(c, this, i, width.toFloat(), height.toFloat(), r)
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

/** Clears the screen (everything else floats away) and brings it all back. Stays put itself. */
class CleanTile(ctx: Context) : ToggleBubble(ctx, ctx.getDrawable(R.drawable.ic_sparkle)?.mutate(), 0xFF8E7CF0.toInt(), 0xFF2A2D33.toInt())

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
    private val webUrl: String? = null,
    /** One of Outlook's own shortcuts (like the ones on its long-press menu) to open instead of the app's start screen. */
    private val shortcutId: String? = null,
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
            if (onScreen() && mails().size > 1) { idx = (idx + 1) % mails().size; show(true) }
            main.postDelayed(this, 6000)
        }
    }

    private var lastCount = -1

    private fun mails() = MailStore.mails.filter { it.pkg == pkg && (account.isNullOrBlank() || it.account.contains(account, true)) }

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
        // The app name at the bottom goes straight into the app.
        bottom.setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            openApp()
        }
        bottom.setOnLongClickListener { performLongClick() }
        if (Prefs.bool(ctx, "widget_ring", true)) addView(NotifyRing(ctx, { mails().isNotEmpty() }) { this }, LayoutParams(1, 1))
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            val m = mails().getOrNull(idx)
            if (m != null) openMail(m) else openApp()
        }
        isLongClickable = true
        show(false)
    }

    /** This card's inbox on the web (e.g. outlook.live.com for a personal account), so it never shows the other account. */
    /** Opens the app where this card is set to land: the chosen app shortcut, the web inbox, or the app. */
    private fun openApp() {
        val key = appKey
        if (shortcutId != null && key != null) {
            repo.shortcuts(key).firstOrNull { it.id == shortcutId }?.let { repo.startShortcut(it); return }
        }
        if (webUrl != null) { openWeb(); return }
        key?.let { repo.launch(it, this) }
    }

    private fun openWeb() {
        try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(webUrl))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            appKey?.let { repo.launch(it, this) }
        }
    }

    /**
     * Tap an email: a notification-style card. Slide it sideways to dismiss the email, reply inline,
     * use the app's own buttons (Archive, Delete, Mark read…), or open that exact email.
     */
    private fun openMail(m: MailStore.Mail) {
        val ctx = context
        val d = android.app.Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
        d.window?.setDimAmount(0f)
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // The pop-up is this card's own colour, with its dark ink, so it reads as the widget opening up.
        val bg = cardColor()
        val ink = darker(0.4f)
        val inkSoft = (ink and 0x00FFFFFF) or 0xB3000000.toInt()
        val inkFaint = (ink and 0x00FFFFFF) or 0x1F000000
        val scrim = View(ctx).apply { setBackgroundColor(0x73000000) }
        lateinit var close: () -> Unit
        val root = FrameLayout(ctx).apply { setOnClickListener { close() } }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(28).toFloat() }
            elevation = dp(16).toFloat()
            isClickable = true
        }
        val gone = HashSet<String>()
        var cur = m
        fun fill(m: MailStore.Mail) {
            card.removeAllViews()
            // Header: app icon, app/account, time
            val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(ImageView(ctx).apply { setImageDrawable(appKey?.let { repo.icon(it) }) }, LinearLayout.LayoutParams(dp(22), dp(22)))
            head.addView(TextView(ctx).apply {
                text = listOfNotNull(appKey?.let { repo.label(it) }, m.account.ifBlank { null }).joinToString("  ·  ")
                textSize = 12.5f; setTextColor(inkSoft); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), 0, dp(8), 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(TextView(ctx).apply {
                text = android.text.format.DateUtils.getRelativeTimeSpanString(m.time, System.currentTimeMillis(), 60_000)
                textSize = 12f; setTextColor(inkSoft)
            })
            card.addView(head)
            card.addView(TextView(ctx).apply {
                text = m.sender; textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(ink)
                setPadding(0, dp(12), 0, 0)
            })
            card.addView(TextView(ctx).apply {
                text = m.body.ifBlank { m.subject }; textSize = 14.5f; setTextColor((ink and 0x00FFFFFF) or 0xD9000000.toInt()); maxLines = 10
                ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f); setPadding(0, dp(6), 0, 0)
            })
            // Inline reply (hidden until Reply is tapped)
            val replyRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = GONE }
            val input = android.widget.EditText(ctx).apply {
                hint = "Reply to ${m.sender}"; textSize = 15f; setTextColor(ink); setHintTextColor(inkSoft)
                background = GradientDrawable().apply { setColor(inkFaint); cornerRadius = dp(999).toFloat() }
                setPadding(dp(16), dp(11), dp(16), dp(11)); maxLines = 4
            }
            replyRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            replyRow.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_send); setColorFilter(bg); setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ink) }
                setOnClickListener {
                    val t = input.text.toString().trim()
                    if (t.isNotEmpty() && m.reply != null) { sendReply(m.reply, t); close() }
                }
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) })
            card.addView(replyRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
            // Action chips: Reply, the app's own actions, Open
            val chips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            fun chip(t: String, primary: Boolean = false, f: () -> Unit) = TextView(ctx).apply {
                text = t; textSize = 13.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setTextColor(if (primary) bg else ink)
                background = GradientDrawable().apply { setColor(if (primary) ink else inkFaint); cornerRadius = dp(999).toFloat() }
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener { f() }
            }
            if (m.reply != null) chips.addView(chip("Reply") {
                replyRow.visibility = VISIBLE; input.requestFocus()
                ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(input, 0)
            })
            m.actions.filter { it.remoteInputs.isNullOrEmpty() && !it.title.isNullOrBlank() }.take(2).forEach { a ->
                chips.addView(chip(a.title.toString()) { sendPending(ctx, a.actionIntent); close() },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }
            chips.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            chips.addView(chip("Open", true) {
                close()
                // The exact email first; then this card's web inbox; then the app.
                if (m.intent == null || !sendPending(ctx, m.intent)) openApp()
            })
            card.addView(android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            card.addView(TextView(ctx).apply {
                text = "Tap to open · slide sideways to dismiss"; textSize = 11.5f; setTextColor((ink and 0x00FFFFFF) or 0x80000000.toInt()); gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
        }
        fill(m)

        // Tapping the email itself opens it (that exact email when Outlook allows, else the app).
        card.setOnClickListener {
            val m0 = cur
            close()
            if (m0.intent == null || !sendPending(ctx, m0.intent)) openApp()
        }
        // Swipe the card away to dismiss the email notification.
        var downX = 0f
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    if (kotlin.math.abs(dx) > dp(12)) { v.translationX = dx; v.alpha = 1f - kotlin.math.abs(dx) / v.width; true } else false
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - downX
                    if (kotlin.math.abs(dx) > v.width * 0.3f) {
                        val was = cur
                        if (was.key.isNotEmpty()) { gone += was.key; BadgeService.dismiss(was.key) }
                        // The next unread email flows in; the pop-up closes after the last one.
                        val next = mails().firstOrNull { it.key != was.key && it.key !in gone }
                        val out = if (dx > 0) v.width * 1.2f else -v.width * 1.2f
                        v.animate().translationX(out).alpha(0f).setDuration(200).withEndAction {
                            if (next == null) d.dismiss()
                            else {
                                cur = next; fill(next)
                                v.translationX = -out * 0.35f; v.alpha = 0f
                                v.animate().translationX(0f).alpha(1f).setDuration(320)
                                    .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
                            }
                        }.start()
                        true
                    } else {
                        v.animate().translationX(0f).alpha(1f).setDuration(200).start()
                        kotlin.math.abs(dx) > dp(12)
                    }
                }
                else -> false
            }
        }
        // Grow out of the widget: start at the widget's exact size and spot, swell to full size with a
        // soft overshoot like a drop of liquid, and shrink back into the widget when closed.
        val dm = ctx.resources.displayMetrics
        val src = IntArray(2).also { getLocationOnScreen(it) }
        val srcW = width.coerceAtLeast(1); val srcH = height.coerceAtLeast(1)
        val w = kotlin.math.max(srcW, kotlin.math.min(dm.widthPixels - dp(24), dp(480))).coerceAtMost(dm.widthPixels - dp(16))
        root.addView(card, FrameLayout.LayoutParams(w, -2))
        d.setContentView(root)
        card.visibility = INVISIBLE
        var closing = false
        fun place(): FloatArray {
            val rootLoc = IntArray(2).also { root.getLocationOnScreen(it) }
            val ch = card.height.toFloat()
            val cx = (src[0] + srcW / 2f - w / 2f).coerceIn(dp(8).toFloat(), (root.width - w - dp(8)).toFloat()) - rootLoc[0]
            val cy = (src[1] + srcH / 2f - ch / 2f).coerceIn(dp(32).toFloat(), (root.height - ch - dp(24)).coerceAtLeast(dp(32).toFloat())) - rootLoc[1]
            // Where the widget is, expressed as scale + offset of the full card.
            val sx = srcW / w.toFloat(); val sy = srcH / ch.coerceAtLeast(1f)
            val ox = src[0] - rootLoc[0] - cx - (w - srcW) / 2f
            val oy = src[1] - rootLoc[1] - cy - (ch - srcH) / 2f
            return floatArrayOf(cx, cy, sx, sy, ox, oy)
        }
        close = close@{
            if (closing) return@close
            closing = true
            if (card.width == 0) { d.dismiss(); return@close }
            val g = place()
            scrim.animate().alpha(0f).setDuration(240).start()
            card.animate().scaleX(g[2]).scaleY(g[3]).translationX(g[4]).translationY(g[5]).alpha(0.4f)
                .setDuration(260).setInterpolator(PathInterpolator(0.4f, 0f, 0.6f, 1f)).withEndAction { d.dismiss() }.start()
        }
        d.setOnKeyListener { _, code, e ->
            if (code == android.view.KeyEvent.KEYCODE_BACK && e.action == android.view.KeyEvent.ACTION_UP) { close(); true } else false
        }
        d.show()
        card.post {
            val g = place()
            (card.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = g[0].toInt(); topMargin = g[1].toInt() }
            card.requestLayout()
            card.pivotX = w / 2f; card.pivotY = card.height / 2f
            card.scaleX = g[2]; card.scaleY = g[3]; card.translationX = g[4]; card.translationY = g[5]
            card.visibility = VISIBLE
            scrim.alpha = 0f; scrim.animate().alpha(1f).setDuration(260).start()
            card.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(1.15f)).start()
        }
    }

    private fun cardColor(): Int = fixedBg ?: Color.rgb(
        (Color.red(base) + (255 - Color.red(base)) * 0.62f).toInt(),
        (Color.green(base) + (255 - Color.green(base)) * 0.62f).toInt(),
        (Color.blue(base) + (255 - Color.blue(base)) * 0.62f).toInt(),
    )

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
        if (n > lastCount && lastCount >= 0) NotifyMotion.play(this)
        lastCount = n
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
        val r = tileRadius(this, width.toFloat(), height.toFloat())
        p.color = if (on) 0xFF5B4BD6.toInt() else 0xFF2A2D33.toInt()
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        drawGloss(c, this, i, width.toFloat(), height.toFloat(), r)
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
    private val badge = TileBadge(this) { listOf(key) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); badge.attach() }
    override fun onDetachedFromWindow() { badge.detach(); super.onDetachedFromWindow() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val color = vividColor(repo.icon(key))
    private val mono = repo.mono(key)
    private val icon = repo.icon(key)

    override fun onDraw(c: Canvas) {
        val i = dp(3).toFloat()
        val r = tileRadius(this, width.toFloat(), height.toFloat())
        p.color = color
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        drawGloss(c, this, i, width.toFloat(), height.toFloat(), r)
        val m = min(width, height)
        val s = (m * if (mono != null) 0.9f else 0.55f).toInt()
        val d = mono ?: icon
        d?.setBounds((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2)
        d?.draw(c)
        badge.draw(c)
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

/** An app as a pure logo tile: the app's own icon art filling a rounded card. Tap opens the app. */
class LogoTile(ctx: Context, private val repo: AppRepository, private val key: String) : View(ctx) {
    private val badge = TileBadge(this) { listOf(key) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); badge.attach() }
    override fun onDetachedFromWindow() { badge.detach(); super.onDetachedFromWindow() }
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
        badge.draw(c)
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

/** Same corner as folder cards and other widgets, plus a soft top gloss. */
fun tileRadius(v: View, w: Float, h: Float) = min(v.resources.displayMetrics.density * 28f, min(w, h) * 0.28f)

fun drawGloss(c: Canvas, v: View, i: Float, w: Float, h: Float, r: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = android.graphics.LinearGradient(0f, i, 0f, h * 0.55f, 0x26FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP)
    c.drawRoundRect(i, i, w - i, h - i, r, r, p)
}

/**
 * Notification badge for tiles that aren't plain icons (folder cards, logo tiles, shortcut buttons):
 * a red pill with the count in the top corner, and a gentle pulse when something new arrives.
 */
class TileBadge(private val view: View, private val keys: () -> List<String>) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var count = Badges.countFor(keys())
    private var glow = 0f
    val listener: () -> Unit = {
        view.post {
            val n = Badges.countFor(keys())
            if (n > count) pulse()
            count = n
            view.invalidate()
        }
    }

    private fun pulse() {
        NotifyMotion.play(view) {
            if (NotifyMotion.mode(view.context) != "none") ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 1400
                addUpdateListener { glow = it.animatedValue as Float; view.invalidate() }
                start()
            }
        }
    }

    fun attach() { count = Badges.countFor(keys()); Badges.addListener(listener) }
    fun detach() = Badges.removeListener(listener)

    fun draw(c: Canvas) {
        val d = view.resources.displayMetrics.density
        val w = view.width.toFloat(); val h = view.height.toFloat()
        if (glow > 0f) {
            // Soft ring that fades out after a new notification.
            p.style = Paint.Style.STROKE
            p.strokeWidth = 3 * d
            p.color = Color.argb((glow * 200).toInt(), 255, 255, 255)
            val r = tileRadius(view, w, h)
            c.drawRoundRect(2 * d, 2 * d, w - 2 * d, h - 2 * d, r, r, p)
            p.style = Paint.Style.FILL
        }
        if (count <= 0 || !Badges.enabled) return
        // Tucked inside the card's rounded corner rather than hanging off the edge.
        val r = tileRadius(view, w, h)
        val inset = maxOf(9 * d, r * 0.36f)
        BadgeArt.draw(c, view.context, w - inset, inset, 20 * d, count)
    }
}

/** Fill colours for slider pills (stored in the item's style). */
object PillColors {
    val names = listOf("White", "Amber", "Sky", "Mint", "Rose", "Violet", "Coral")
    fun color(name: String?): Int = when (name) {
        "Amber" -> 0xFFF2B451.toInt(); "Sky" -> 0xFF5AB4FF.toInt(); "Mint" -> 0xFF3DD6A0.toInt()
        "Rose" -> 0xFFF78CA0.toInt(); "Violet" -> 0xFF8E7CF0.toInt(); "Coral" -> 0xFFFF7A59.toInt()
        else -> 0xFFF5F6F8.toInt()
    }
}

/**
 * Base for slider pills (brightness, volume): frosted pill, coloured fill showing the level, icon and
 * percentage. Slide along it to change; tap for the quick action. Vertical when tall, horizontal when wide.
 */
abstract class SliderPill(ctx: Context, colorName: String?) : View(ctx) {
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = PillColors.color(colorName)
    private val darkInk = Color.luminance(fill) > 0.45f
    protected var level = 0.5f
    private var downX = 0f
    private var downY = 0f
    protected var sliding = false
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private val vertical get() = height > width

    abstract fun icon(): Drawable?
    abstract fun badgeText(): String?
    abstract fun canChange(): Boolean
    abstract fun change(v: Float)
    abstract fun tap()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val i = dp(3).toFloat()
        val r = min(w, h) / 2f - i
        p.color = 0x47E8ECF2
        c.drawRoundRect(i, i, w - i, h - i, r, r, p)
        c.save()
        if (vertical) c.clipRect(i, i + (h - 2 * i) * (1 - level), w - i, h - i)
        else c.clipRect(i, i, i + (w - 2 * i) * level, h - i)
        p.color = fill
        c.drawRoundRect(i, i, w - i, h - i, r, r, p)
        c.restore()
        val m = min(w, h)
        val ink = if (darkInk) 0xFF2A2D33.toInt() else Color.WHITE
        // Icon at the bottom (vertical) or left (horizontal); it sits on the fill unless the level is very low.
        val s = (m * 0.38f).toInt()
        val icx = if (vertical) w / 2 else m / 2
        val icy = if (vertical) h - m / 2 else h / 2
        val iconOnFill = if (vertical) level > (m / h) * 0.8f else level > (m / w) * 0.8f
        icon()?.let {
            it.setTint(if (iconOnFill) ink else Color.WHITE)
            it.setBounds((icx - s / 2).toInt(), (icy - s / 2).toInt(), (icx + s / 2).toInt(), (icy + s / 2).toInt())
            it.draw(c)
        }
        // Percentage at the top (vertical) or right (horizontal).
        val pct = badgeText() ?: "${(level * 100).toInt()}%"
        p.textAlign = Paint.Align.CENTER
        p.typeface = android.graphics.Typeface.DEFAULT_BOLD
        p.textSize = min(m * 0.24f, dp(15).toFloat())
        val tx = if (vertical) w / 2 else w - m * 0.62f
        val ty = if (vertical) m * 0.55f else h / 2 - (p.descent() + p.ascent()) / 2
        val textOnFill = if (vertical) level > 1f - (m * 0.6f / h) else level > 1f - (m * 0.9f / w)
        p.color = if (textOnFill) ink else Color.WHITE
        c.drawText(pct, tx, ty, p)
        p.typeface = android.graphics.Typeface.DEFAULT
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; sliding = false; return true }
            MotionEvent.ACTION_MOVE -> {
                val d = if (vertical) kotlin.math.abs(e.y - downY) else kotlin.math.abs(e.x - downX)
                if (!sliding && d > slop) {
                    if (!canChange()) return true
                    sliding = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (sliding) {
                    level = if (vertical) (1f - e.y / height).coerceIn(0f, 1f) else (e.x / width).coerceIn(0f, 1f)
                    change(level)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> if (sliding) {
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                sliding = false
            } else if (e.eventTime - e.downTime < 400) {
                performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                tap()
                invalidate()
            }
        }
        return true
    }
}

/** Screen brightness. Tap toggles auto-brightness. Needs "Modify system settings". */
class BrightnessPill(ctx: Context, colorName: String? = null) : SliderPill(ctx, colorName) {
    private val sun = ctx.getDrawable(R.drawable.ic_sun)?.mutate()
    private var auto = readAuto()
    private val cr = ctx.contentResolver

    private fun canWrite() = android.provider.Settings.System.canWrite(context)
    private fun read(): Float = try {
        kotlin.math.sqrt(android.provider.Settings.System.getInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f).coerceIn(0f, 1f)
    } catch (e: Exception) { 0.5f }
    private fun readAuto() = try {
        android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE) ==
            android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    } catch (e: Exception) { false }

    private fun askPermission() {
        android.widget.Toast.makeText(context, "Allow Fold Launcher to change brightness", android.widget.Toast.LENGTH_SHORT).show()
        try {
            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                android.net.Uri.parse("package:" + context.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    override fun icon() = sun
    override fun badgeText() = if (auto) "AUTO" else null
    override fun canChange(): Boolean = canWrite().also { if (!it) askPermission() }
    override fun change(v: Float) {
        if (auto) {
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            auto = false
        }
        // A gentle curve gives finer control when dim.
        android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, (v * v * 254 + 1).toInt())
    }
    override fun tap() {
        if (!canWrite()) { askPermission(); return }
        auto = !auto
        android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
            if (auto) android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
    }

    private val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { if (!sliding) { level = read(); auto = readAuto(); invalidate() } }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        cr.registerContentObserver(android.provider.Settings.System.getUriFor(android.provider.Settings.System.SCREEN_BRIGHTNESS), false, observer)
        cr.registerContentObserver(android.provider.Settings.System.getUriFor(android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE), false, observer)
        level = read(); auto = readAuto()
    }

    override fun onDetachedFromWindow() {
        cr.unregisterContentObserver(observer)
        super.onDetachedFromWindow()
    }
}

/** Media volume. Tap mutes / unmutes. */
class VolumePill(ctx: Context, colorName: String? = null) : SliderPill(ctx, colorName) {
    private val am = ctx.getSystemService(android.media.AudioManager::class.java)
    private val stream = android.media.AudioManager.STREAM_MUSIC
    private val onIcon = ctx.getDrawable(R.drawable.ic_volume)?.mutate()
    private val offIcon = ctx.getDrawable(R.drawable.ic_volume_off)?.mutate()
    private fun muted() = am?.isStreamMute(stream) == true || (am?.getStreamVolume(stream) ?: 0) == 0
    private fun read(): Float {
        val max = am?.getStreamMaxVolume(stream) ?: 1
        return (am?.getStreamVolume(stream) ?: 0).toFloat() / max.coerceAtLeast(1)
    }

    override fun icon() = if (muted()) offIcon else onIcon
    override fun badgeText() = if (am?.isStreamMute(stream) == true) "MUTE" else null
    override fun canChange() = true
    override fun change(v: Float) {
        val max = am?.getStreamMaxVolume(stream) ?: return
        am.setStreamVolume(stream, (v * max).roundToIntSafe(), 0)
    }
    override fun tap() {
        am?.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_TOGGLE_MUTE, 0)
        post { level = read(); invalidate() }
    }

    private fun Float.roundToIntSafe() = kotlin.math.round(this).toInt()

    private val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { if (!sliding) { level = read(); invalidate() } }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.contentResolver.registerContentObserver(android.provider.Settings.System.CONTENT_URI, true, observer)
        level = read()
    }

    override fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(observer)
        super.onDetachedFromWindow()
    }
}

/** How a tile moves when a new notification arrives (Settings: "Notification motion"). */
object NotifyMotion {
    fun mode(c: Context) = Prefs.sp(c).getString("notify_motion", "pulse") ?: "pulse"

    /** True while the home screen is in front. Set by the activity. */
    var visible = false
    private val pending = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val extras = java.util.WeakHashMap<View, () -> Unit>()

    /** Plays the motion now if you can see it, otherwise saves it for when you come back home. */
    fun play(v: View, extra: (() -> Unit)? = null) {
        if (extra != null) extras[v] = extra
        if (!visible || !v.isShown) { pending += v; return }
        run(v)
    }

    /** Called when the home screen comes back: everything that got something new moves, one after another. */
    fun flush() {
        val list = pending.toList(); pending.clear()
        list.filter { it.isAttachedToWindow }.forEachIndexed { i, v -> v.postDelayed({ run(v) }, 380L + i * 140L) }
    }

    private fun run(v: View) {
        extras.remove(v)?.invoke()
        val d = v.resources.displayMetrics.density
        when (mode(v.context)) {
            "wiggle" -> android.animation.ObjectAnimator.ofFloat(v, "rotation", 0f, -6f, 6f, -5f, 5f, -3f, 3f, 0f).apply {
                duration = 650; start()
            }
            "bounce" -> android.animation.ObjectAnimator.ofFloat(v, "translationY", 0f, -14 * d, 0f, -6 * d, 0f).apply {
                duration = 600; interpolator = android.view.animation.DecelerateInterpolator(); start()
            }
            "pulse" -> v.animate().scaleX(1.07f).scaleY(1.07f).setDuration(170).withEndAction {
                v.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
            }.start()
            else -> {}
        }
    }
}

/** One polished badge look shared by tiles, cards and app icons. Style from the "badge_style" setting. */
object BadgeArt {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun style(c: Context) = Prefs.sp(c).getString("badge_style", "capsule") ?: "capsule"

    /**
     * Draws a badge whose top-right corner sits at (right, top). [h] is the height. Returns nothing;
     * dot style ignores the number.
     */
    fun draw(c: Canvas, ctx: Context, right: Float, top: Float, h: Float, count: Int) {
        if (count <= 0) return
        val d = ctx.resources.displayMetrics.density
        val t = if (count > 99) "99+" else "$count"
        p.reset(); p.isAntiAlias = true
        p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        when (style(ctx)) {
            "dot" -> {
                val r = h * 0.3f
                val cx = right - r; val cy = top + r
                p.setShadowLayer(3 * d, 0f, 1 * d, 0x55000000)
                p.color = 0xFFFF453A.toInt()
                c.drawCircle(cx, cy, r, p)
                p.clearShadowLayer()
            }
            "glass" -> {
                p.textSize = h * 0.56f
                val dot = h * 0.34f
                val w = dot + 5 * d + p.measureText(t) + h * 0.7f
                val rect = RectF(right - w, top, right, top + h)
                p.color = 0x8C101216.toInt()
                c.drawRoundRect(rect, h / 2, h / 2, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 0.8f * d; p.color = 0x40FFFFFF
                c.drawRoundRect(rect, h / 2, h / 2, p)
                p.style = Paint.Style.FILL
                p.color = 0xFFFF453A.toInt()
                c.drawCircle(rect.left + h * 0.35f + dot / 2, rect.centerY(), dot / 2, p)
                p.color = Color.WHITE; p.textAlign = Paint.Align.LEFT
                c.drawText(t, rect.left + h * 0.35f + dot + 5 * d, rect.centerY() - (p.descent() + p.ascent()) / 2, p)
            }
            else -> {
                p.textSize = h * 0.6f
                val w = maxOf(h, p.measureText(t) + h * 0.62f)
                val rect = RectF(right - w, top, right, top + h)
                p.setShadowLayer(4 * d, 0f, 1.5f * d, 0x4D000000)
                p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, 0xFFFF6B60.toInt(), 0xFFE8352B.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(rect, h / 2, h / 2, p)
                p.clearShadowLayer(); p.shader = null
                // Soft top highlight, like glass catching the light.
                p.color = 0x33FFFFFF
                c.drawRoundRect(rect.left + h * 0.18f, rect.top + h * 0.08f, rect.right - h * 0.18f, rect.top + h * 0.42f, h * 0.2f, h * 0.2f, p)
                p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER
                c.drawText(t, rect.centerX(), rect.centerY() - (p.descent() + p.ascent()) / 2, p)
            }
        }
    }
}
