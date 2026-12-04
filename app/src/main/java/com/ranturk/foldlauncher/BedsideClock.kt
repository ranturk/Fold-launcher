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
    private lateinit var info: TextView
    private lateinit var dots: LinearLayout
    private lateinit var haPanel: LinearLayout
    private var levelIdx = 1
    private val levels = floatArrayOf(0.01f, 0.06f, 0.2f)

    private val tick = object : Runnable {
        override fun run() {
            face.invalidate()
            updateInfo()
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
            mode = sp.getInt("clock_face", 0).coerceIn(0, StandByFace.FACES - 1)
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
        // Same information on every face: date, weather and next alarm, then notification icons, bottom right.
        val corner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        info = TextView(this).apply {
            textSize = 14f
            setTextColor(0xCCE7EAF0.toInt())
            gravity = Gravity.END
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        corner.addView(info)
        apps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        corner.addView(apps, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        root.addView(corner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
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
                    val n = StandByFace.FACES
                    face.mode = (face.mode + (if (vx < 0) 1 else n - 1)) % n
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

    private fun updateInfo() {
        val now = Date()
        val h24 = DateFormat.is24HourFormat(this)
        val lines = mutableListOf(DateFormat.format("EEEE, MMMM d", now).toString() + (face.weather?.let { "  ·  $it" } ?: ""))
        val next = getSystemService(AlarmManager::class.java)?.nextAlarmClock
        if (next != null && next.triggerTime - System.currentTimeMillis() < 24 * 3600_000L) {
            lines += "Alarm " + DateFormat.format(if (h24) "HH:mm" else "h:mm a", next.triggerTime)
        }
        info.text = lines.joinToString("\n")
    }

    private fun drift() {
        face.translationX = Random.nextInt(-dp(8), dp(8)).toFloat()
        face.translationY = Random.nextInt(-dp(8), dp(8)).toFloat()
    }

    private fun updateDots() {
        dots.removeAllViews()
        for (i in 0 until StandByFace.FACES) dots.addView(android.view.View(this).apply {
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

/**
 * The clock faces. Each shows only the time (the activity adds date, alarm, weather, battery and
 * notifications around it) and sizes itself to fit, using about 80% of the screen.
 *  0 Bold   1 Flip (hours, minutes, seconds, with real flips)   2 Thin   3 Stacked   4 Two-tone
 */
class StandByFace(ctx: Context) : android.view.View(ctx) {
    var mode = 0
    var colorIdx = 0
    var weather: String? = null
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val thin = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val black = Typeface.create("sans-serif-black", Typeface.NORMAL)

    private val accent get() = COLORS[colorIdx]
    private fun h24() = DateFormat.is24HourFormat(context)
    private fun hh(now: Date) = DateFormat.format(if (h24()) "HH" else "h", now).toString()
    private fun mm(now: Date) = DateFormat.format("mm", now).toString()

    // Usable box: a bit smaller than the screen, leaving room for the info corner.
    private val boxW get() = width * 0.80f
    private val boxH get() = height * 0.56f
    private val boxCy get() = height * 0.44f

    override fun onDraw(c: android.graphics.Canvas) {
        p.letterSpacing = 0f
        p.textAlign = android.graphics.Paint.Align.CENTER
        p.style = android.graphics.Paint.Style.FILL
        when (mode) {
            1 -> drawFlip(c)
            2 -> drawSingle(c, thin, 0xFFE9ECF1.toInt(), 0.02f)
            3 -> drawStacked(c)
            4 -> drawTwoTone(c)
            else -> drawSingle(c, condensed, accent, -0.03f)
        }
    }

    private fun fit(text: String, maxW: Float, maxH: Float, tf: Typeface, spacing: Float = 0f): Float {
        p.typeface = tf
        p.letterSpacing = spacing
        p.textSize = 100f
        val w = p.measureText(text)
        val fm = p.fontMetrics
        // Digits only use cap height, not the full line.
        val h = -fm.ascent * 0.78f
        return minOf(100f * maxW / w, 100f * maxH / h)
    }

    private fun drawCentered(c: android.graphics.Canvas, t: String, cx: Float, cy: Float) {
        val bounds = android.graphics.Rect()
        p.getTextBounds(t, 0, t.length, bounds)
        c.drawText(t, cx, cy - bounds.exactCenterY(), p)
    }

    private fun drawSingle(c: android.graphics.Canvas, tf: Typeface, color: Int, spacing: Float) {
        val now = Date()
        val t = hh(now) + ":" + mm(now)
        p.textSize = fit(t, boxW, boxH, tf, spacing)
        p.typeface = tf; p.letterSpacing = spacing; p.color = color
        drawCentered(c, t, width / 2f, boxCy)
    }

    /** Hours on top of minutes, big and heavy, like StandBy's stacked style. */
    private fun drawStacked(c: android.graphics.Canvas) {
        val now = Date()
        val h = hh(now).padStart(2, '0')
        val m = mm(now)
        val size = fit("88", boxW, height * 0.36f, black, -0.04f)
        p.typeface = black; p.textSize = size; p.letterSpacing = -0.04f
        p.color = accent
        drawCentered(c, h, width / 2f, boxCy - size * 0.40f)
        p.color = 0xFFE9ECF1.toInt()
        drawCentered(c, m, width / 2f, boxCy + size * 0.40f)
    }

    /** Hours in your colour, minutes in white. */
    private fun drawTwoTone(c: android.graphics.Canvas) {
        val now = Date()
        val h = hh(now); val m = mm(now)
        val t = "$h:$m"
        p.textSize = fit(t, boxW, boxH, medium, -0.02f)
        p.typeface = medium; p.letterSpacing = -0.02f
        val wH = p.measureText("$h:")
        val wAll = p.measureText(t)
        val x0 = (width - wAll) / 2f
        val bounds = android.graphics.Rect()
        p.getTextBounds(t, 0, t.length, bounds)
        val y = boxCy - bounds.exactCenterY()
        p.textAlign = android.graphics.Paint.Align.LEFT
        p.color = accent
        c.drawText("$h:", x0, y, p)
        p.color = 0xFFE9ECF1.toInt()
        c.drawText(m, x0 + wH, y, p)
    }

    // ---- flip clock with three cards and a folding animation when a card changes
    private val shown = arrayOf("", "", "")
    private val prev = arrayOf("", "", "")
    private val flipT = floatArrayOf(1f, 1f, 1f)

    private fun startFlip(i: Int, old: String) {
        prev[i] = old
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { flipT[i] = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun drawFlip(c: android.graphics.Canvas) {
        val now = Date()
        val vals = arrayOf(DateFormat.format(if (h24()) "HH" else "hh", now).toString(), mm(now), DateFormat.format("ss", now).toString())
        for (i in 0..2) if (vals[i] != shown[i]) {
            if (shown[i].isNotEmpty()) startFlip(i, shown[i])
            shown[i] = vals[i]
        }
        val gap = width * 0.02f
        // Seconds card is smaller, sitting at the bottom right of the minutes card.
        val unitW = minOf((boxW - gap * 2) / 2.6f, boxH * 1.02f)
        val unitH = unitW * 0.98f
        val secW = unitW * 0.6f
        val total = unitW * 2 + secW + gap * 2
        val x0 = (width - total) / 2f
        val top = boxCy - unitH / 2f
        drawCard(c, 0, x0, top, unitW, unitH)
        drawCard(c, 1, x0 + unitW + gap, top, unitW, unitH)
        drawCard(c, 2, x0 + unitW * 2 + gap * 2, top + unitH - secW * 0.98f, secW, secW * 0.98f)
        if (!h24()) {
            p.textAlign = android.graphics.Paint.Align.LEFT
            p.typeface = medium; p.textSize = unitH * 0.07f; p.color = 0x99E7EAF0.toInt()
            c.drawText(DateFormat.format("a", now).toString(), x0 + unitW * 0.06f, top + unitH - unitH * 0.06f, p)
        }
    }

    private fun drawCard(c: android.graphics.Canvas, i: Int, l: Float, t: Float, w: Float, h: Float) {
        val mid = t + h / 2f
        val rad = w * 0.08f
        val size = fit("88", w * 0.80f, h * 0.70f, light)
        fun half(text: String, topHalf: Boolean) {
            c.save()
            c.clipRect(l, if (topHalf) t else mid, l + w, if (topHalf) mid else t + h)
            p.style = android.graphics.Paint.Style.FILL
            p.color = if (topHalf) 0xFF24272C.toInt() else 0xFF1C1E22.toInt()
            c.drawRoundRect(l, t, l + w, t + h, rad, rad, p)
            p.typeface = light; p.textSize = size; p.letterSpacing = 0f
            p.textAlign = android.graphics.Paint.Align.CENTER
            p.color = 0xFFE9ECF1.toInt()
            drawCentered(c, text, l + w / 2f, mid)
            c.restore()
        }
        val f = flipT[i]
        val new = shown[i]
        val old = prev[i]
        if (f >= 1f || old.isEmpty()) {
            half(new, true); half(new, false)
        } else {
            // Behind: new top half, old bottom half. In front: the flap falling.
            half(new, true); half(old, false)
            c.save()
            if (f < 0.5f) {
                c.scale(1f, 1f - f * 2f, 0f, mid)
                half(old, true)
            } else {
                c.scale(1f, f * 2f - 1f, 0f, mid)
                half(new, false)
            }
            c.restore()
        }
        p.color = Color.BLACK
        p.strokeWidth = maxOf(2f, h * 0.012f)
        c.drawLine(l, mid, l + w, mid, p)
    }

    companion object {
        const val FACES = 5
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
