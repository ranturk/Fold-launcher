package com.ranturk.foldlauncher

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.text.format.DateFormat
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date
import kotlin.random.Random

/**
 * StandBy-style night-stand clock with three faces you swipe between:
 *  0 big bold digital time with date, weather and alarm beside it,
 *  1 analog clock next to this month's calendar,
 *  2 flip clock.
 * Swipe up for Home Assistant lights. Tap = brightness, long-press = colour, double-tap or back = close.
 * Everything is sized from the screen so nothing gets cropped. Drifts a little to protect the screen.
 */
class BedsideClockActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var face: StandByFace
    private lateinit var status: TextView
    private lateinit var apps: LinearLayout
    private lateinit var dots: LinearLayout
    private lateinit var haPanel: LinearLayout
    private var levelIdx = 1
    private val levels = floatArrayOf(0.01f, 0.06f, 0.2f)

    private val tick = object : Runnable {
        override fun run() {
            face.invalidate()
            val delay = if (face.mode == 1) 1000L else 1000L * (60 - (System.currentTimeMillis() / 1000 % 60)).coerceAtLeast(1)
            if (System.currentTimeMillis() / 60000 % 1 == 0L) drift()
            main.postDelayed(this, delay)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i != null) updateBattery(i)
        }
    }

    private val badgeListener: () -> Unit = { updateApps() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        window.setDecorFitsSystemWindows(false)
        window.attributes = window.attributes.apply { screenBrightness = levels[levelIdx] }
        val sp = Prefs.sp(this)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        face = StandByFace(this).apply {
            mode = sp.getInt("clock_face", 0)
            colorIdx = sp.getInt("clock_color", 0)
            weather = readWeather()
        }
        root.addView(face, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        status = TextView(this).apply {
            textSize = 13f
            setTextColor(SOFT)
            compoundDrawablePadding = dp(6)
        }
        root.addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(28), 0, 0, dp(20))
        })
        apps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        root.addView(apps, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(28), dp(20))
        })
        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        root.addView(dots, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(12), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(22)
        })
        updateDots()

        haPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF2121418.toInt()); cornerRadius = dp(28).toFloat()
            }
            visibility = android.view.View.GONE
        }
        root.addView(haPanel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(24), 0, dp(24), dp(24))
        })

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (haPanel.visibility == android.view.View.VISIBLE) { hideHa(); return true }
                levelIdx = (levelIdx + 1) % levels.size
                window.attributes = window.attributes.apply { screenBrightness = levels[levelIdx] }
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                finish()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                face.colorIdx = (face.colorIdx + 1) % StandByFace.COLORS.size
                Prefs.sp(this@BedsideClockActivity).edit().putInt("clock_color", face.colorIdx).apply()
                face.invalidate()
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vy) > kotlin.math.abs(vx)) {
                    if (vy < 0) showHa() else hideHa()
                } else {
                    face.mode = (face.mode + (if (vx < 0) 1 else 2)) % 3
                    Prefs.sp(this@BedsideClockActivity).edit().putInt("clock_face", face.mode).apply()
                    face.alpha = 0f
                    face.animate().alpha(1f).setDuration(350).start()
                    face.invalidate()
                    updateDots()
                    main.removeCallbacks(tick)
                    main.post(tick)
                }
                return true
            }
        })
        root.setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
        setContentView(root)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume() {
        super.onResume()
        main.post(tick)
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { updateBattery(it) }
        Badges.addListener(badgeListener)
        updateApps()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        Badges.removeListener(badgeListener)
        super.onPause()
    }

    private fun drift() {
        face.translationX = Random.nextInt(-dp(8), dp(8)).toFloat()
        face.translationY = Random.nextInt(-dp(8), dp(8)).toFloat()
    }

    private fun updateDots() {
        dots.removeAllViews()
        for (i in 0 until 3) dots.addView(android.view.View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (i == face.mode) 0x99FFFFFF.toInt() else 0x33FFFFFF); cornerRadius = dp(4).toFloat()
            }
        }, LinearLayout.LayoutParams(if (i == face.mode) dp(16) else dp(6), dp(6)).apply { marginStart = dp(3); marginEnd = dp(3) })
    }

    /** Current temperature cached by the Weather & clock widget. */
    private fun readWeather(): String? = try {
        val o = org.json.JSONObject(Prefs.sp(this).getString("weather_json", null) ?: "")
        "${Math.round(o.getJSONObject("current").optDouble("temperature_2m"))}°"
    } catch (e: Exception) {
        null
    }

    private fun updateBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val icon = if (charging) getDrawable(R.drawable.ic_bolt)?.mutate()?.apply { setTint(StandByFace.COLORS[face.colorIdx]); setBounds(0, 0, dp(14), dp(14)) } else null
        status.setCompoundDrawables(icon, null, null, null)
        status.text = if (st == BatteryManager.BATTERY_STATUS_FULL) "$pct% · charged" else if (charging) "$pct% · charging" else "$pct%"
    }

    private fun updateApps() {
        apps.removeAllViews()
        Badges.activePackages().take(6).forEach { pkg ->
            val d = try {
                packageManager.getApplicationIcon(pkg)
            } catch (e: Exception) {
                null
            } ?: return@forEach
            apps.addView(ImageView(this).apply {
                setImageDrawable(d)
                alpha = 0.7f
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
        }
    }

    /** Swipe up: your Home Assistant lights and switches as big tap-to-toggle tiles. */
    private fun showHa() {
        haPanel.visibility = android.view.View.VISIBLE
        haPanel.translationY = dp(400).toFloat()
        haPanel.animate().translationY(0f).setDuration(320).start()
        haPanel.removeAllViews()
        haPanel.addView(TextView(this).apply {
            text = "Loading Home Assistant…"; setTextColor(SOFT); textSize = 15f
        })
        Thread {
            val body = HomeAssistant.get(this, "/api/states")
            val items = try {
                val arr = org.json.JSONArray(body ?: "[]")
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .filter { it.optString("entity_id").substringBefore('.') in setOf("light", "switch", "fan") }
                    .map { Triple(it.optString("entity_id"), it.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: it.optString("entity_id"), it.optString("state") == "on") }
                    .sortedBy { it.second.lowercase() }.take(12)
            } catch (e: Exception) { emptyList() }
            main.post { fillHa(items, body != null) }
        }.start()
    }

    private fun fillHa(items: List<Triple<String, String, Boolean>>, ok: Boolean) {
        haPanel.removeAllViews()
        if (!ok || items.isEmpty()) {
            haPanel.addView(TextView(this).apply {
                text = if (!ok) "Set your Home Assistant address and token in launcher settings" else "No lights found"
                setTextColor(SOFT); textSize = 15f
            })
            return
        }
        var row: LinearLayout? = null
        items.forEachIndexed { i, (id, name, on) ->
            if (i % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                haPanel.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(72)).apply { topMargin = if (i == 0) 0 else dp(10) })
            }
            var state = on
            val tile = TextView(this).apply {
                text = name
                textSize = 14f
                maxLines = 2
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(12), 0)
                fun paint() {
                    setTextColor(if (state) 0xFF1A1400.toInt() else SOFT)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (state) 0xFFFFD27A.toInt() else 0xFF22252B.toInt()); cornerRadius = dp(22).toFloat()
                    }
                }
                paint()
                setOnClickListener {
                    state = !state
                    paint()
                    Thread { HomeAssistant.service(this@BedsideClockActivity, id.substringBefore('.'), "toggle", id) }.start()
                }
            }
            row?.addView(tile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { if (i % 3 != 0) marginStart = dp(10) })
        }
    }

    private fun hideHa() {
        if (haPanel.visibility != android.view.View.VISIBLE) return
        haPanel.animate().translationY(dp(400).toFloat()).setDuration(260).withEndAction { haPanel.visibility = android.view.View.GONE }.start()
    }

    companion object {
        private const val SOFT = 0x99CFE3F0.toInt()
    }
}

/** Draws the three StandBy faces, each sized to fit the screen. */
class StandByFace(ctx: Context) : android.view.View(ctx) {
    var mode = 0
    var colorIdx = 0
    var weather: String? = null
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val heavy = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    override fun onDraw(c: android.graphics.Canvas) {
        when (mode) {
            1 -> drawAnalog(c)
            2 -> drawFlip(c)
            else -> drawDigital(c)
        }
    }

    private val accent get() = COLORS[colorIdx]
    private fun h24() = DateFormat.is24HourFormat(context)

    private fun fitText(text: String, maxW: Float, maxH: Float, tf: Typeface): Float {
        p.typeface = tf
        p.textSize = 100f
        val w = p.measureText(text)
        val fm = p.fontMetrics
        val h = fm.descent - fm.ascent
        return minOf(100f * maxW / w, 100f * maxH / h)
    }

    /** Big bold digits, with day, weather and alarm in a small column on the right. */
    private fun drawDigital(c: android.graphics.Canvas) {
        val now = Date()
        val t = DateFormat.format(if (h24()) "HH:mm" else "h:mm", now).toString()
        val side = width * 0.18f
        val areaW = width * 0.88f - side
        val size = fitText(t, areaW, height * 0.62f, condensed)
        p.typeface = condensed; p.textSize = size; p.color = accent
        p.textAlign = android.graphics.Paint.Align.LEFT
        p.letterSpacing = -0.03f
        val tw = p.measureText(t)
        val total = tw + dp(28) + side
        val x0 = (width - total) / 2f
        val cy = height / 2f
        val base = cy - (p.descent() + p.ascent()) / 2f
        c.drawText(t, x0, base, p)
        p.letterSpacing = 0f
        val sx = x0 + tw + dp(28)
        p.typeface = medium
        p.textSize = size * 0.11f
        p.color = 0xFFE7EAF0.toInt()
        val day = DateFormat.format("EEE d", now).toString().uppercase()
        val top = base + p.ascent() * 0f - size * 0.62f
        c.drawText(day, sx, base - size * 0.6f, p)
        weather?.let { c.drawText(it, sx, base - size * 0.6f + p.textSize * 1.25f, p) }
        if (!h24()) {
            p.color = 0x99E7EAF0.toInt()
            c.drawText(DateFormat.format("a", now).toString(), sx, base - size * 0.6f + p.textSize * 2.5f, p)
        }
        val next = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock
        if (next != null && next.triggerTime - System.currentTimeMillis() < 24 * 3600_000L) {
            p.color = accent
            c.drawText("⏰ " + DateFormat.format(if (h24()) "HH:mm" else "h:mm a", next.triggerTime), sx, base, p)
        }
        if (top < 0) Unit
    }

    /** Analog clock on the left, this month's calendar on the right. */
    private fun drawAnalog(c: android.graphics.Canvas) {
        val cal = java.util.Calendar.getInstance()
        val half = width / 2f
        val r = minOf(half * 0.78f, height * 0.40f)
        val cx = half / 2f + dp(8)
        val cy = height / 2f
        p.style = android.graphics.Paint.Style.FILL
        p.color = 0xFF16181C.toInt()
        c.drawCircle(cx, cy, r, p)
        // ticks and numbers
        p.textAlign = android.graphics.Paint.Align.CENTER
        for (i in 0 until 60) {
            val a = Math.toRadians(i * 6.0 - 90)
            val outer = r * 0.96f
            val inner = if (i % 5 == 0) r * 0.86f else r * 0.91f
            p.color = if (i % 5 == 0) 0xFFE7EAF0.toInt() else 0x66E7EAF0
            p.strokeWidth = if (i % 5 == 0) dp(2).toFloat() else dp(1).toFloat()
            c.drawLine(cx + (inner * Math.cos(a)).toFloat(), cy + (inner * Math.sin(a)).toFloat(), cx + (outer * Math.cos(a)).toFloat(), cy + (outer * Math.sin(a)).toFloat(), p)
        }
        p.typeface = medium
        p.textSize = r * 0.16f
        p.color = 0xFFE7EAF0.toInt()
        for (n in 1..12) {
            val a = Math.toRadians(n * 30.0 - 90)
            val rr = r * 0.70f
            c.drawText("$n", cx + (rr * Math.cos(a)).toFloat(), cy + (rr * Math.sin(a)).toFloat() - (p.descent() + p.ascent()) / 2f, p)
        }
        val h = cal.get(java.util.Calendar.HOUR) + cal.get(java.util.Calendar.MINUTE) / 60f
        val m = cal.get(java.util.Calendar.MINUTE) + cal.get(java.util.Calendar.SECOND) / 60f
        val s = cal.get(java.util.Calendar.SECOND)
        fun hand(angleDeg: Double, len: Float, w: Float, color: Int) {
            val a = Math.toRadians(angleDeg - 90)
            p.color = color; p.strokeWidth = w; p.strokeCap = android.graphics.Paint.Cap.ROUND
            c.drawLine(cx, cy, cx + (len * Math.cos(a)).toFloat(), cy + (len * Math.sin(a)).toFloat(), p)
        }
        hand(h * 30.0, r * 0.48f, dp(6).toFloat(), 0xFFF2F4F7.toInt())
        hand(m * 6.0, r * 0.74f, dp(4).toFloat(), 0xFFF2F4F7.toInt())
        hand(s * 6.0, r * 0.82f, dp(2).toFloat(), 0xFFFF8A3D.toInt())
        p.color = 0xFFFF8A3D.toInt(); c.drawCircle(cx, cy, dp(5).toFloat(), p)

        // calendar
        val left = half + dp(12)
        val colW = (half - dp(40)) / 7f
        val rowH = minOf(colW * 0.9f, height * 0.09f)
        val month = DateFormat.format("MMMM", cal).toString().uppercase()
        p.textAlign = android.graphics.Paint.Align.LEFT
        p.typeface = medium
        p.textSize = rowH * 0.5f
        p.color = 0xFFFF5A4E.toInt()
        val calTop = cy - rowH * 4f
        c.drawText(month, left + colW * 0.2f, calTop, p)
        p.textAlign = android.graphics.Paint.Align.CENTER
        p.textSize = rowH * 0.42f
        val first = (cal.clone() as java.util.Calendar).apply { set(java.util.Calendar.DAY_OF_MONTH, 1) }
        val startCol = (first.get(java.util.Calendar.DAY_OF_WEEK) - 1)
        val days = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        val today = cal.get(java.util.Calendar.DAY_OF_MONTH)
        "SMTWTFS".forEachIndexed { i, ch ->
            p.color = 0x99E7EAF0.toInt()
            c.drawText(ch.toString(), left + colW * (i + 0.5f), calTop + rowH, p)
        }
        for (d in 1..days) {
            val idx = startCol + d - 1
            val x = left + colW * (idx % 7 + 0.5f)
            val y = calTop + rowH * (2 + idx / 7)
            if (d == today) {
                p.color = 0xFFFF5A4E.toInt()
                c.drawCircle(x, y + (p.ascent() + p.descent()) / 2f, rowH * 0.42f, p)
                p.color = Color.WHITE
            } else {
                p.color = if (idx % 7 == 0 || idx % 7 == 6) 0x99E7EAF0.toInt() else 0xFFE7EAF0.toInt()
            }
            c.drawText("$d", x, y, p)
        }
    }

    /** Two dark flip cards with the hour and minutes. */
    private fun drawFlip(c: android.graphics.Canvas) {
        val now = Date()
        val hh = DateFormat.format(if (h24()) "HH" else "hh", now).toString()
        val mm = DateFormat.format("mm", now).toString()
        val gap = width * 0.025f
        val cardW = minOf((width * 0.86f - gap) / 2f, height * 0.62f * 1.05f)
        val cardH = minOf(height * 0.62f, cardW * 0.95f)
        val x0 = (width - (cardW * 2 + gap)) / 2f
        val y0 = (height - cardH) / 2f
        val rad = cardW * 0.08f
        for ((i, txt) in listOf(hh, mm).withIndex()) {
            val l = x0 + i * (cardW + gap)
            p.style = android.graphics.Paint.Style.FILL
            p.color = 0xFF1C1E22.toInt()
            c.drawRoundRect(l, y0, l + cardW, y0 + cardH, rad, rad, p)
            p.color = 0xFF24272C.toInt()
            c.drawRoundRect(l, y0, l + cardW, y0 + cardH / 2f, rad, rad, p)
            c.drawRect(l, y0 + cardH / 2f - rad, l + cardW, y0 + cardH / 2f, p)
            val size = fitText(txt, cardW * 0.82f, cardH * 0.9f, light)
            p.typeface = light; p.textSize = size; p.color = 0xFFE9ECF1.toInt()
            p.textAlign = android.graphics.Paint.Align.CENTER
            c.drawText(txt, l + cardW / 2f, y0 + cardH / 2f - (p.descent() + p.ascent()) / 2f, p)
            p.color = Color.BLACK
            p.strokeWidth = dp(3).toFloat()
            c.drawLine(l, y0 + cardH / 2f, l + cardW, y0 + cardH / 2f, p)
        }
        if (!h24()) {
            p.textAlign = android.graphics.Paint.Align.LEFT
            p.typeface = medium; p.textSize = cardH * 0.07f; p.color = 0x99E7EAF0.toInt()
            c.drawText(DateFormat.format("a", now).toString(), x0 + dp(10), y0 + cardH - dp(10), p)
        }
    }

    companion object {
        /** Green like the reference, then blue, amber, pink, white and a dim red for night. */
        val COLORS = intArrayOf(0xFF8CCB8A.toInt(), 0xFF7FB2FF.toInt(), 0xFFFFC46B.toInt(), 0xFFFF8FB8.toInt(), 0xFFE9ECF1.toInt(), 0xFFB5463C.toInt())
    }
}

/** Quick Settings tile that opens the bedside clock. */
class ClockTile : TileService() {
    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        val i = Intent(this, BedsideClockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                startActivityAndCollapse(i)
            }
        } catch (_: Exception) {
        }
    }
}
