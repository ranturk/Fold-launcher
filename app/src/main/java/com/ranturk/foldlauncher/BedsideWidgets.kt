package com.ranturk.foldlauncher

import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Calendar
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The right half of the bedside clock, like StandBy: a stack of widget cards you swipe up and down
 * through. Dots show where you are; the pencil lets you choose and order the widgets.
 */
class BedsideStack(ctx: Context, private val onWake: () -> Unit) : View(ctx) {
    companion object {
        val ALL = listOf("events" to "Next events", "battery" to "Battery", "weather" to "Weather", "notifications" to "Notifications",
            "stopwatch" to "Stopwatch", "alarm" to "Next alarm", "music" to "Now playing", "timer" to "Timer")
        /** Widgets added after people already picked theirs: switched on once for everyone. */
        private val ADDED_LATER = listOf("alarm", "music", "timer")
        const val PREF = "bedside_widgets"
        fun chosen(c: Context): List<String> {
            val sp = Prefs.sp(c)
            val raw = sp.getString(PREF, null) ?: return ALL.map { it.first }
            var list = raw.split(",").filter { k -> ALL.any { it.first == k } }
            if (!sp.getBoolean("bedside_added_v80", false)) {
                list = list + ADDED_LATER.filter { it !in list }
                sp.edit().putString(PREF, list.joinToString(",")).putBoolean("bedside_added_v80", true).apply()
            }
            return list
        }
    }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var keys = chosen(ctx)
    private var index = Prefs.sp(ctx).getInt("bedside_index", 0)
    private var pos = index.toFloat(); private var posV = 0f
    private var dragging = false; private var downY = 0f; private var downX = 0f; private var downPos = 0f
    private var last = 0L
    private val d = resources.displayMetrics.density
    private val pencil = RectF()
    var accent = 0xFFFFE3B8.toInt()

    // Data the cards draw from.
    private class Ev(val title: String, val begin: Long, val allDay: Boolean, val color: Int)
    private var events: List<Ev> = emptyList()
    private var battPct = 0; private var charging = false; private var watts = 0f; private var tempF = 0
    private var swStart = 0L; private var swAccum = 0L; private var swRunning = false
    private val swButtons = arrayOf(RectF(), RectF())
    // Timer: counts down from what you set with the buttons; buzzes when it's done.
    private var tmEnd = 0L; private var tmLeft = 0L; private var tmRunning = false; private var tmSet = 5 * 60_000L
    private val tmButtons = arrayOf(RectF(), RectF(), RectF())
    private val musicButtons = arrayOf(RectF(), RectF(), RectF())
    private var mc: android.media.session.MediaController? = null
    private var art: android.graphics.Bitmap? = null

    private val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun refresh() {
        keys = chosen(context)
        if (index >= keys.size) index = 0
        pos = index.toFloat()
        loadEvents(); readBattery(); pickMusic()
        invalidate()
    }

    private val mcCallback = object : android.media.session.MediaController.Callback() {
        override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) { invalidate() }
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) { art = metadata?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART) ?: metadata?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART); invalidate() }
        override fun onSessionDestroyed() { mc = null; art = null; invalidate() }
    }

    private fun pickMusic() {
        val list = try {
            context.getSystemService(android.media.session.MediaSessionManager::class.java)
                ?.getActiveSessions(android.content.ComponentName(context, BadgeService::class.java))
        } catch (_: Exception) { null } ?: return
        val best = list.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (best?.sessionToken == mc?.sessionToken) return
        mc?.unregisterCallback(mcCallback)
        mc = best
        best?.registerCallback(mcCallback, main)
        art = best?.metadata?.let { it.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART) ?: it.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART) }
    }

    override fun onDetachedFromWindow() { mc?.unregisterCallback(mcCallback); mc = null; super.onDetachedFromWindow() }

    fun minuteTick() { readBattery(); pickMusic(); invalidate() }

    private fun loadEvents() {
        val app = context.applicationContext
        thread {
            val now = System.currentTimeMillis()
            val out = ArrayList<Ev>()
            try {
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                    ContentUris.appendId(it, now - 12 * 3600_000L); ContentUris.appendId(it, now + 3 * 24 * 3600_000L)
                }.build()
                val proj = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR)
                app.contentResolver.query(uri, proj, "${CalendarContract.Instances.VISIBLE}=1", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                    while (c.moveToNext() && out.size < 4) {
                        if (c.getLong(2) < now) continue
                        out.add(Ev(c.getString(0) ?: "(No title)", c.getLong(1), c.getInt(3) == 1, c.getInt(4)))
                    }
                }
            } catch (_: Exception) {}
            main.post { events = out; invalidate() }
        }
    }

    private fun readBattery() {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        battPct = if (lvl >= 0 && sc > 0) lvl * 100 / sc else 0
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        tempF = (i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f * 9 / 5 + 32).roundToInt()
        val mv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val ua = context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        // Samsung reports microamps or milliamps depending on model; treat small values as mA.
        val amps = if (abs(ua) > 20_000) abs(ua) / 1_000_000f else abs(ua) / 1_000f
        watts = if (charging) amps * mv / 1000f else 0f
    }

    // ------------------------------------------------------------------ touch: swipe between cards, tap inside one
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { onWake(); downY = e.y; downX = e.x; downPos = pos; dragging = false; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.y - downY) > slop && abs(e.y - downY) > abs(e.x - downX)) dragging = true
                if (dragging && keys.size > 1) {
                    var np = downPos - (e.y - downY) / cardH()
                    if (np < 0) np *= 0.35f; if (np > keys.size - 1) np = (keys.size - 1) + (np - (keys.size - 1)) * 0.35f
                    pos = np; invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val moved = downPos - pos
                    index = when { moved > 0.18f -> index - 1; moved < -0.18f -> index + 1; else -> index }.coerceIn(0, (keys.size - 1).coerceAtLeast(0))
                    Prefs.sp(context).edit().putInt("bedside_index", index).apply()
                    animateTo()
                } else tap(e.x, e.y)
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> { dragging = false; animateTo() }
        }
        return true
    }

    private fun animateTo() {
        if (last == 0L) { last = System.nanoTime(); postOnAnimation(frame) }
    }

    private val frame = object : Runnable {
        override fun run() {
            val now = System.nanoTime(); val dt = ((now - last) / 1e9f).coerceIn(0.001f, 0.03f); last = now
            posV += (200f * (index - pos) - 24f * posV) * dt; pos += posV * dt
            invalidate()
            if (abs(index - pos) > 0.001f || abs(posV) > 0.01f || swRunning) postOnAnimation(this) else { pos = index.toFloat(); last = 0L }
        }
    }

    private fun cardH() = height * 0.86f

    private fun tap(x: Float, y: Float) {
        if (pencil.contains(x, y)) { editor(); return }
        val key = keys.getOrNull(index) ?: return
        performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        when (key) {
            "stopwatch" -> {
                if (swButtons[0].contains(x, y)) { swRunning = false; swAccum = 0L; swStart = 0L }
                else {
                    if (swRunning) { swAccum += SystemClock.elapsedRealtime() - swStart; swRunning = false }
                    else { swStart = SystemClock.elapsedRealtime(); swRunning = true; animateTo() }
                }
                invalidate()
            }
            "events" -> try {
                context.startActivity(Intent(Intent.ACTION_VIEW).setData(android.net.Uri.parse("content://com.android.calendar/time")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
            "notifications" -> latestNotes().firstOrNull()?.let { (_, n) -> n.content?.let { sendPending(context, it) } }
            "battery" -> try { context.startActivity(Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            "alarm" -> try {
                val next = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock
                val pi = next?.showIntent
                if (pi == null || !sendPending(context, pi)) context.startActivity(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
            "music" -> {
                pickMusic()
                val t = mc?.transportControls
                when {
                    t == null -> {}
                    musicButtons[0].contains(x, y) -> t.skipToPrevious()
                    musicButtons[1].contains(x, y) -> if (mc?.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) t.pause() else t.play()
                    musicButtons[2].contains(x, y) -> t.skipToNext()
                    else -> mc?.sessionActivity?.let { sendPending(context, it) }
                }
                main.postDelayed({ invalidate() }, 300)
            }
            "timer" -> {
                when {
                    tmButtons[0].contains(x, y) -> { tmRunning = false; tmLeft = 0L; tmEnd = 0L }
                    tmButtons[2].contains(x, y) -> {
                        // +1 minute (to the running timer, or to the starting time).
                        if (tmRunning) tmEnd += 60_000L else if (tmLeft > 0) tmLeft += 60_000L else tmSet = (tmSet + 60_000L).coerceAtMost(180 * 60_000L)
                    }
                    else -> when {
                        tmRunning -> { tmLeft = (tmEnd - SystemClock.elapsedRealtime()).coerceAtLeast(0L); tmRunning = false }
                        else -> { tmEnd = SystemClock.elapsedRealtime() + (if (tmLeft > 0) tmLeft else tmSet); tmLeft = 0L; tmRunning = true; timerTick() }
                    }
                }
                invalidate()
            }
        }
    }

    private fun timerTick() {
        main.removeCallbacks(timerRun); main.post(timerRun)
    }

    private val timerRun = object : Runnable {
        override fun run() {
            if (!tmRunning) return
            if (SystemClock.elapsedRealtime() >= tmEnd) {
                tmRunning = false; tmLeft = 0L
                onWake()
                try {
                    val vib = context.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                    vib?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 400, 250, 400, 250, 700), -1))
                } catch (_: Exception) {}
                try { android.media.RingtoneManager.getRingtone(context, android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM))?.play() } catch (_: Exception) {}
                invalidate(); return
            }
            invalidate()
            main.postDelayed(this, 250)
        }
    }

    private fun latestNotes() = NotifStore.byPkg.flatMap { (pkg, l) -> l.map { pkg to it } }.sortedByDescending { it.second.time }.take(3)

    /** Choose which widgets show and in what order. */
    private fun editor() {
        val order = (keys + ALL.map { it.first }.filter { it !in keys }).toMutableList()
        val on = keys.toMutableSet()
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(4)) }
        fun build() {
            list.removeAllViews()
            order.forEachIndexed { i, k ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
                row.addView(android.widget.CheckBox(context).apply {
                    text = ALL.first { it.first == k }.second; textSize = 16f; isChecked = k in on
                    setOnCheckedChangeListener { _, c -> if (c) on.add(k) else on.remove(k) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                fun arrow(t: String, enabled: Boolean, f: () -> Unit) = TextView(context).apply {
                    text = t; textSize = 18f; gravity = Gravity.CENTER; alpha = if (enabled) 1f else 0.25f
                    setPadding(dp(14), dp(6), dp(14), dp(6)); if (enabled) setOnClickListener { f(); build() }
                }
                row.addView(arrow("▲", i > 0) { order.add(i - 1, order.removeAt(i)) })
                row.addView(arrow("▼", i < order.size - 1) { order.add(i + 1, order.removeAt(i)) })
                list.addView(row)
            }
        }
        build()
        AlertDialog.Builder(context).setTitle("Bedside widgets").setView(list)
            .setPositiveButton("Done") { _, _ ->
                val chosen = order.filter { it in on }
                Prefs.sp(context).edit().putString(PREF, chosen.joinToString(",")).putInt("bedside_index", 0).apply()
                index = 0; refresh()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ drawing
    override fun onDraw(c: Canvas) {
        p.reset(); p.isAntiAlias = true
        val h = cardH(); val w = width - 34 * d
        val top0 = (height - h) / 2
        if (keys.isEmpty()) {
            p.color = 0x80FFFFFF.toInt(); p.textSize = 15 * d; p.textAlign = Paint.Align.CENTER
            c.drawText("Tap the pencil to add widgets", width / 2f, height / 2f, p)
        }
        keys.forEachIndexed { i, k ->
            val off = (i - pos)
            if (abs(off) > 1.2f) return@forEachIndexed
            val r = RectF(0f, top0 + off * (h + 14 * d), w, top0 + off * (h + 14 * d) + h)
            val scale = 1f - abs(off) * 0.06f
            c.save()
            c.scale(scale, scale, r.centerX(), r.centerY())
            p.alpha = 255
            // Card body: deep black with a faint edge, like StandBy.
            p.shader = null; p.style = Paint.Style.FILL; p.color = 0xFF0B0C0F.toInt()
            c.drawRoundRect(r, 30 * d, 30 * d, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = 0x1FFFFFFF
            c.drawRoundRect(r, 30 * d, 30 * d, p); p.style = Paint.Style.FILL
            c.save(); c.clipRect(r)
            when (k) {
                "events" -> drawEvents(c, r)
                "battery" -> drawBattery(c, r)
                "weather" -> drawWeather(c, r)
                "notifications" -> drawNotes(c, r)
                "stopwatch" -> drawStopwatch(c, r)
                "alarm" -> drawAlarm(c, r)
                "music" -> drawMusic(c, r)
                "timer" -> drawTimer(c, r)
            }
            c.restore(); c.restore()
        }
        // Dots on the right edge.
        if (keys.size > 1) {
            val dx = width - 12 * d; val total = keys.size * 14 * d
            keys.indices.forEach { i ->
                p.color = if (i == index) 0xCCFFFFFF.toInt() else 0x40FFFFFF
                c.drawCircle(dx, height / 2f - total / 2 + i * 14 * d + 7 * d, if (i == index) 4 * d else 3 * d, p)
            }
        }
        // Pencil (edit) under the dots.
        val ps = 34 * d
        pencil.set(width - ps - 2 * d, height - ps - 6 * d, width - 2 * d, height - 6 * d)
        p.color = 0x26FFFFFF; c.drawOval(pencil, p)
        p.color = 0xCCFFFFFF.toInt(); p.strokeWidth = 2 * d; p.strokeCap = Paint.Cap.ROUND
        val pc = pencil.centerX(); val pcy = pencil.centerY(); val l = 7 * d
        c.drawLine(pc - l * 0.7f, pcy + l * 0.7f, pc + l * 0.7f, pcy - l * 0.7f, p)
        p.strokeCap = Paint.Cap.BUTT
    }

    private fun text(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface = medium, align: Paint.Align = Paint.Align.LEFT, maxW: Float = 0f) {
        p.shader = null; p.typeface = tf; p.textSize = size; p.color = color; p.textAlign = align
        val s = if (maxW > 0) TextUtils.ellipsize(t, android.text.TextPaint(p), maxW, TextUtils.TruncateAt.END).toString() else t
        c.drawText(s, x, y, p)
    }

    private fun drawEvents(c: Canvas, r: RectF) {
        val pad = 24 * d; var y = r.top + pad + 18 * d
        text(c, DateFormat.format("EEE, MMM d", System.currentTimeMillis()).toString().uppercase(), r.left + pad, y, 19 * d, Color.WHITE, bold)
        y += 22 * d
        if (events.isEmpty()) { text(c, "Nothing coming up", r.left + pad, y + 28 * d, 18 * d, 0x99FFFFFF.toInt()); return }
        val today = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        for (e in events) {
            if (y + 70 * d > r.bottom) break
            y += 22 * d
            p.color = e.color or 0xFF000000.toInt()
            c.drawRoundRect(r.left + pad, y, r.left + pad + 5 * d, y + 52 * d, 3 * d, 3 * d, p)
            text(c, e.title, r.left + pad + 20 * d, y + 22 * d, 20 * d, Color.WHITE, bold, maxW = r.width() - pad * 2 - 20 * d)
            val cal = Calendar.getInstance().apply { timeInMillis = e.begin }
            val day = when (cal.get(Calendar.DAY_OF_YEAR) - today) { 0 -> ""; 1 -> "Tomorrow · "; else -> DateFormat.format("EEE", e.begin).toString() + " · " }
            val time = if (e.allDay) "All day" else DateFormat.format(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", e.begin).toString()
            text(c, day + time, r.left + pad + 20 * d, y + 46 * d, 16 * d, 0xA6FFFFFF.toInt())
            y += 56 * d
        }
    }

    private fun drawBattery(c: Canvas, r: RectF) {
        val cx = r.centerX(); val cy = r.centerY() + 6 * d
        val rad = minOf(r.width(), r.height()) * 0.38f
        val arc = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 14 * d
        p.color = 0xFF1E2024.toInt(); c.drawArc(arc, 135f, 270f, false, p)
        val green = if (battPct <= 15 && !charging) 0xFFFF6B5B.toInt() else 0xFF6CFF6C.toInt()
        p.color = green; c.drawArc(arc, 135f, 270f * battPct / 100f, false, p)
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
        if (charging) text(c, "⚡", cx, cy - rad * 0.38f, 22 * d, green, align = Paint.Align.CENTER)
        text(c, "$battPct%", cx, cy + 14 * d, rad * 0.42f, green, bold, Paint.Align.CENTER)
        val info = buildList { if (charging && watts > 0.5f) add("${watts.roundToInt()} W"); add("$tempF°F") }.joinToString("    ")
        text(c, info, cx, cy + rad * 0.48f, 16 * d, 0xB3FFFFFF.toInt(), align = Paint.Align.CENTER)
    }

    private fun drawWeather(c: Canvas, r: RectF) {
        val pad = 24 * d
        val o = try { JSONObject(Prefs.sp(context).getString("weather_json", null) ?: "") } catch (_: Exception) { null }
        val cur = o?.optJSONObject("current"); val daily = o?.optJSONObject("daily")
        // Warm glow in the corner, like the reference.
        p.shader = android.graphics.RadialGradient(r.left, r.top, r.width() * 0.9f, 0x5C8A6A1E, 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(r, p); p.shader = null
        if (cur == null) { text(c, "Weather not loaded yet", r.left + pad, r.centerY(), 18 * d, 0x99FFFFFF.toInt()); return }
        val temp = cur.optDouble("temperature_2m").roundToInt()
        text(c, "Now", r.left + pad, r.top + pad + 18 * d, 19 * d, Color.WHITE, bold)
        text(c, "$temp°", r.left + pad - 4 * d, r.top + pad + 18 * d + r.height() * 0.32f, r.height() * 0.32f, 0xFFE6E8EC.toInt(), bold)
        val code = cur.optInt("weather_code", -1)
        val cond = when (code) { 0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"; in 51..57 -> "Drizzle"; in 61..67, in 80..82 -> "Rain"; in 71..77, 85, 86 -> "Snow"; in 95..99 -> "Storms"; else -> "" }
        text(c, cond, r.left + pad, r.bottom - pad - 34 * d, 22 * d, 0xFFD5D8DE.toInt(), bold)
        val hi = daily?.optJSONArray("temperature_2m_max")?.optDouble(0)
        val lo = daily?.optJSONArray("temperature_2m_min")?.optDouble(0)
        if (hi != null && lo != null && !hi.isNaN() && !lo.isNaN()) text(c, "↑ ${hi.roundToInt()}°    ↓ ${lo.roundToInt()}°", r.left + pad, r.bottom - pad, 19 * d, 0xCCFFFFFF.toInt())
    }

    private fun drawNotes(c: Canvas, r: RectF) {
        val pad = 16 * d
        val notes = latestNotes()
        if (notes.isEmpty()) { text(c, "No notifications", r.centerX(), r.centerY(), 18 * d, 0x99FFFFFF.toInt(), align = Paint.Align.CENTER); return }
        val rowH = (r.height() - pad * 2 - 10 * d * 2) / 3
        notes.forEachIndexed { i, (pkg, n) ->
            val top = r.top + pad + i * (rowH + 10 * d)
            val rr = RectF(r.left + pad, top, r.right - pad, top + rowH)
            val icon = try { context.packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
            p.shader = LinearGradient(rr.left, 0f, rr.right, 0f, 0x33FFFFFF, 0x05FFFFFF, Shader.TileMode.CLAMP)
            c.drawRoundRect(rr, 22 * d, 22 * d, p); p.shader = null
            val s = (rowH * 0.42f).coerceAtMost(48 * d)
            icon?.setBounds((rr.left + 14 * d).toInt(), (rr.centerY() - s / 2).toInt(), (rr.left + 14 * d + s).toInt(), (rr.centerY() + s / 2).toInt()); icon?.draw(c)
            val tx = rr.left + 26 * d + s; val tw = rr.right - tx - 12 * d
            val m = (System.currentTimeMillis() - n.time) / 60_000
            val ago = when { m < 1 -> "now"; m < 60 -> "$m minutes ago"; m < 1440 -> "${m / 60} hours ago"; else -> "${m / 1440} days ago" }
            text(c, ago, tx, rr.centerY() - 14 * d, 13 * d, 0x99FFFFFF.toInt(), maxW = tw)
            text(c, n.title, tx, rr.centerY() + 6 * d, 18 * d, Color.WHITE, bold, maxW = tw)
            text(c, n.text, tx, rr.centerY() + 26 * d, 15 * d, 0xCCFFFFFF.toInt(), maxW = tw)
        }
    }

    private fun drawStopwatch(c: Canvas, r: RectF) {
        val ms = swAccum + if (swRunning) SystemClock.elapsedRealtime() - swStart else 0L
        // Tick marks around the edge; the ones up to the current second glow.
        val cx = r.centerX(); val cy = r.centerY()
        val sec = (ms / 1000 % 60).toInt()
        p.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 60) {
            val a = Math.toRadians(i * 6.0 - 90)
            val long = i % 5 == 0
            val r1 = minOf(r.width(), r.height()) * 0.47f; val r2 = r1 - (if (long) 16 else 9) * d
            p.strokeWidth = (if (long) 3f else 2f) * d
            p.color = if (i <= sec && ms > 0) 0xFFB9D6FF.toInt() else 0x40FFFFFF
            c.drawLine(cx + (cos(a) * r1).toFloat(), cy + (sin(a) * r1).toFloat(), cx + (cos(a) * r2).toFloat(), cy + (sin(a) * r2).toFloat(), p)
        }
        p.strokeCap = Paint.Cap.BUTT
        val mm = ms / 60_000; val ss = ms / 1000 % 60; val cs = ms / 10 % 100
        p.typeface = bold; p.textSize = r.width() * 0.17f
        val big = String.format("%02d:%02d", mm, ss)
        val mw = p.measureText(big); p.textSize = r.width() * 0.08f; val sw = p.measureText(String.format(".%02d", cs))
        val x0 = cx - (mw + sw) / 2
        text(c, big, x0, cy - 4 * d, r.width() * 0.17f, Color.WHITE, bold)
        text(c, String.format(".%02d", cs), x0 + mw, cy - 4 * d, r.width() * 0.08f, 0x99FFFFFF.toInt(), bold)
        // Two buttons: reset and start/pause.
        val bs = r.width() * 0.17f; val by = cy + r.height() * 0.13f
        swButtons[0].set(cx - bs * 1.25f, by, cx - bs * 0.25f, by + bs)
        swButtons[1].set(cx + bs * 0.25f, by, cx + bs * 1.25f, by + bs)
        p.color = 0xFF3D3A5C.toInt(); c.drawRoundRect(swButtons[0], bs * 0.3f, bs * 0.3f, p)
        p.color = if (swRunning) 0xFF55493A.toInt() else 0xFF2F5C45.toInt(); c.drawRoundRect(swButtons[1], bs * 0.3f, bs * 0.3f, p)
        text(c, "↺", swButtons[0].centerX(), swButtons[0].centerY() + bs * 0.16f, bs * 0.45f, Color.WHITE, bold, Paint.Align.CENTER)
        if (swRunning) {
            p.color = Color.WHITE
            val b = swButtons[1]; val bw = bs * 0.1f
            c.drawRoundRect(b.centerX() - bw * 2, b.centerY() - bs * 0.2f, b.centerX() - bw, b.centerY() + bs * 0.2f, bw / 2, bw / 2, p)
            c.drawRoundRect(b.centerX() + bw, b.centerY() - bs * 0.2f, b.centerX() + bw * 2, b.centerY() + bs * 0.2f, bw / 2, bw / 2, p)
        } else {
            val b = swButtons[1]; val path = android.graphics.Path()
            path.moveTo(b.centerX() - bs * 0.12f, b.centerY() - bs * 0.2f); path.lineTo(b.centerX() + bs * 0.2f, b.centerY()); path.lineTo(b.centerX() - bs * 0.12f, b.centerY() + bs * 0.2f); path.close()
            p.color = Color.WHITE; c.drawPath(path, p)
        }
    }

    private fun drawAlarm(c: Canvas, r: RectF) {
        val pad = 24 * d
        val next = try { context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock } catch (_: Exception) { null }
        // Soft violet glow from the bottom, like night turning to morning.
        p.shader = android.graphics.RadialGradient(r.centerX(), r.bottom, r.width() * 0.9f, 0x4D7A5CFF, 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(r, p); p.shader = null
        text(c, "Alarm", r.left + pad, r.top + pad + 18 * d, 19 * d, Color.WHITE, bold)
        if (next == null) { text(c, "No alarm set", r.left + pad, r.centerY() + 10 * d, 24 * d, 0x99FFFFFF.toInt(), bold); return }
        val t = next.triggerTime
        val f = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm"
        text(c, DateFormat.format(f, t).toString(), r.left + pad - 3 * d, r.centerY() + r.height() * 0.12f, r.height() * 0.3f, 0xFFE6E8EC.toInt(), bold)
        if (!DateFormat.is24HourFormat(context)) {
            p.textSize = r.height() * 0.3f; p.typeface = bold
            val w = p.measureText(DateFormat.format(f, t).toString())
            text(c, DateFormat.format("a", t).toString(), r.left + pad + w + 4 * d, r.centerY() + r.height() * 0.12f, 20 * d, 0xB3FFFFFF.toInt(), bold)
        }
        val mins = ((t - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)
        val inText = if (mins >= 60) "in ${mins / 60} h ${mins % 60} min" else "in $mins min"
        val day = DateFormat.format("EEEE", t).toString()
        text(c, "$day · $inText", r.left + pad, r.bottom - pad, 17 * d, 0xB3FFFFFF.toInt(), maxW = r.width() - pad * 2)
    }

    private fun drawMusic(c: Canvas, r: RectF) {
        val pad = 22 * d
        val md = mc?.metadata
        val title = md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
        if (mc == null || title == null) {
            text(c, "Nothing playing", r.centerX(), r.centerY(), 18 * d, 0x99FFFFFF.toInt(), align = Paint.Align.CENTER)
            musicButtons.forEach { it.setEmpty() }; return
        }
        val artist = md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val playing = mc?.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
        // Album art fills the top, fading into the card.
        val artH = r.height() * 0.5f
        art?.let { b ->
            c.save(); c.clipRect(r.left, r.top, r.right, r.top + artH)
            val sc = maxOf(r.width() / b.width, artH / b.height)
            val dw = b.width * sc; val dh = b.height * sc
            p.alpha = 255
            c.drawBitmap(b, null, RectF(r.centerX() - dw / 2, r.top + artH / 2 - dh / 2, r.centerX() + dw / 2, r.top + artH / 2 + dh / 2), p)
            c.restore()
            p.shader = LinearGradient(0f, r.top + artH * 0.35f, 0f, r.top + artH, 0x000B0C0F, 0xFF0B0C0F.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(r.left, r.top, r.right, r.top + artH, p); p.shader = null
        }
        val ty = r.top + artH + 8 * d
        text(c, title, r.left + pad, ty, 21 * d, Color.WHITE, bold, maxW = r.width() - pad * 2)
        text(c, artist, r.left + pad, ty + 24 * d, 16 * d, 0xA6FFFFFF.toInt(), maxW = r.width() - pad * 2)
        val bs = minOf(r.width() * 0.2f, (r.bottom - ty - 40 * d) * 0.9f).coerceAtLeast(30 * d)
        val by = r.bottom - pad - bs
        for (i in 0..2) {
            val cx = r.centerX() + (i - 1) * bs * 1.35f
            musicButtons[i].set(cx - bs / 2, by, cx + bs / 2, by + bs)
        }
        p.color = 0x26FFFFFF; c.drawOval(musicButtons[1], p)
        p.color = Color.WHITE
        fun tri(cx: Float, cy: Float, s: Float, dir: Float) {
            val path = android.graphics.Path()
            path.moveTo(cx - s * 0.5f * dir, cy - s * 0.55f); path.lineTo(cx + s * 0.5f * dir, cy); path.lineTo(cx - s * 0.5f * dir, cy + s * 0.55f); path.close()
            c.drawPath(path, p)
        }
        val s1 = bs * 0.28f
        musicButtons[0].let { b -> tri(b.centerX() + s1 * 0.3f, b.centerY(), s1, -1f); c.drawRect(b.centerX() - s1 * 0.75f, b.centerY() - s1 * 0.55f, b.centerX() - s1 * 0.55f, b.centerY() + s1 * 0.55f, p) }
        musicButtons[2].let { b -> tri(b.centerX() - s1 * 0.3f, b.centerY(), s1, 1f); c.drawRect(b.centerX() + s1 * 0.55f, b.centerY() - s1 * 0.55f, b.centerX() + s1 * 0.75f, b.centerY() + s1 * 0.55f, p) }
        musicButtons[1].let { b ->
            if (playing) {
                val bw = bs * 0.09f
                c.drawRoundRect(b.centerX() - bw * 2, b.centerY() - bs * 0.18f, b.centerX() - bw * 0.6f, b.centerY() + bs * 0.18f, bw / 2, bw / 2, p)
                c.drawRoundRect(b.centerX() + bw * 0.6f, b.centerY() - bs * 0.18f, b.centerX() + bw * 2, b.centerY() + bs * 0.18f, bw / 2, bw / 2, p)
            } else tri(b.centerX() + bs * 0.04f, b.centerY(), bs * 0.34f, 1f)
        }
    }

    private fun drawTimer(c: Canvas, r: RectF) {
        val left = when {
            tmRunning -> (tmEnd - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            tmLeft > 0 -> tmLeft
            else -> tmSet
        }
        val total = if (tmRunning || tmLeft > 0) maxOf(left, tmSet) else tmSet
        val cx = r.centerX(); val cy = r.centerY() - r.height() * 0.06f
        val rad = minOf(r.width(), r.height()) * 0.36f
        val arc = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 10 * d
        p.color = 0xFF1E2024.toInt(); c.drawCircle(cx, cy, rad, p)
        p.color = 0xFFFFB35C.toInt(); c.drawArc(arc, -90f, 360f * (left.toFloat() / total.coerceAtLeast(1L)), false, p)
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
        val sec = (left + 999) / 1000
        val label = if (sec >= 3600) String.format("%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60) else String.format("%d:%02d", sec / 60, sec % 60)
        text(c, label, cx, cy + rad * 0.16f, rad * 0.46f, Color.WHITE, bold, Paint.Align.CENTER)
        text(c, if (tmRunning) "Timer" else if (tmLeft > 0) "Paused" else "Set with +1", cx, cy + rad * 0.5f, 14 * d, 0x99FFFFFF.toInt(), align = Paint.Align.CENTER)
        // Reset · start/pause · +1 min
        val bs = r.width() * 0.15f; val by = r.bottom - 18 * d - bs
        for (i in 0..2) { val bx = cx + (i - 1) * bs * 1.4f; tmButtons[i].set(bx - bs / 2, by, bx + bs / 2, by + bs) }
        p.color = 0xFF3D3A5C.toInt(); c.drawRoundRect(tmButtons[0], bs * 0.3f, bs * 0.3f, p)
        p.color = if (tmRunning) 0xFF55493A.toInt() else 0xFF2F5C45.toInt(); c.drawRoundRect(tmButtons[1], bs * 0.3f, bs * 0.3f, p)
        p.color = 0xFF3A4A5C.toInt(); c.drawRoundRect(tmButtons[2], bs * 0.3f, bs * 0.3f, p)
        text(c, "↺", tmButtons[0].centerX(), tmButtons[0].centerY() + bs * 0.16f, bs * 0.45f, Color.WHITE, bold, Paint.Align.CENTER)
        text(c, if (tmRunning) "❚❚" else "▶", tmButtons[1].centerX(), tmButtons[1].centerY() + bs * 0.14f, bs * 0.36f, Color.WHITE, bold, Paint.Align.CENTER)
        text(c, "+1", tmButtons[2].centerX(), tmButtons[2].centerY() + bs * 0.14f, bs * 0.38f, Color.WHITE, bold, Paint.Align.CENTER)
    }
}
