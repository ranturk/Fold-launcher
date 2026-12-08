package com.ranturk.foldlauncher

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Night-stand clock. Four faces you swipe between (flip, StandBy digital, analog + weather, LCD).
 * Battery top right, next alarm as a floating pill, notification icons bottom right. The clock stays put.
 * Swipe up: Home Assistant lights with dimmers, front door lock and thermostat.
 * Tap = brightness, long-press = colour, double-tap or back = close.
 */
class BedsideClockActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var face: StandByFace
    private lateinit var content: View
    private var stack: BedsideStack? = null
    private lateinit var battery: TextView
    private lateinit var alarmPill: TextView
    private lateinit var apps: LinearLayout
    private lateinit var dots: LinearLayout
    private lateinit var sheet: FrameLayout
    private lateinit var sheetBody: LinearLayout
    private var minutes = 0
    private var lastMotion = System.currentTimeMillis()
    private var asleep = false
    private var sensors: android.hardware.SensorManager? = null
    private val gravity = FloatArray(3)
    private val motion = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            // High-pass: ignore gravity, react to a bump or pick-up.
            var mag = 0f
            for (i in 0..2) {
                gravity[i] = 0.85f * gravity[i] + 0.15f * e.values[i]
                val d = e.values[i] - gravity[i]
                mag += d * d
            }
            if (mag > 0.6f) wake()
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }

    /** At night the clock fades to black after a couple of minutes and comes back on motion or a tap. */
    private fun night(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return Prefs.bool(this, "clock_night_fade", true) && (h >= 22 || h < 7)
    }

    private fun checkIdle() {
        if (!asleep && night() && System.currentTimeMillis() - lastMotion > 120_000) {
            asleep = true
            content.animate().alpha(0f).setDuration(1500).start()
        }
    }

    private fun wake() {
        lastMotion = System.currentTimeMillis()
        if (asleep) {
            asleep = false
            content.animate().alpha(1f).setDuration(400).start()
        }
        main.removeCallbacks(idleCheck)
        main.postDelayed(idleCheck, 121_000)
    }

    private val idleCheck = Runnable { checkIdle() }

    private var levelIdx = 1
    private val levels = floatArrayOf(0.01f, 0.06f, 0.2f)

    private val tick = object : Runnable {
        override fun run() {
            face.invalidate()
            stack?.minuteTick()
            updateAlarm()
            // Burn-in protection: every 5 minutes nudge everything a few pixels (too small to notice).
            if (++minutes % 5 == 0) {
                val d = dp(4)
                face.translationX = kotlin.random.Random.nextInt(-d, d + 1).toFloat()
                face.translationY = kotlin.random.Random.nextInt(-d, d + 1).toFloat()
            }
            checkIdle()
            main.postDelayed(this, 1000L * (60 - (System.currentTimeMillis() / 1000 % 60)).coerceAtLeast(1))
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
            mode = sp.getInt("clock_face2", 0).coerceIn(0, StandByFace.FACES - 1)
            colorIdx = sp.getInt("clock_color2_$mode", StandByFace.defaultColor(mode))
            weather = readWeather()
        }
        // StandBy layout: the clock on the left, a swipeable widget stack on the right.
        val split = sp.getBoolean("clock_split", true)
        val holder = FrameLayout(this)
        holder.addView(face, FrameLayout.LayoutParams(-1, -1))
        if (split) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(18), dp(12), dp(18)) }
            row.addView(holder, LinearLayout.LayoutParams(0, -1, 1.35f))
            val st = BedsideStack(this) { wake() }.apply { accent = StandByFace.COLORS[face.colorIdx] }
            row.addView(st, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(14) })
            stack = st
            root.addView(row, FrameLayout.LayoutParams(-1, -1))
            content = row
        } else {
            root.addView(holder, FrameLayout.LayoutParams(-1, -1))
            content = holder
        }

        battery = TextView(this).apply {
            textSize = 14f
            setTextColor(SOFT)
            compoundDrawablePadding = dp(6)
            gravity = Gravity.CENTER_VERTICAL
        }
        if (split) holder.addView(battery, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(4), 0, 0) })
        else root.addView(battery, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(22), dp(28), 0) })

        alarmPill = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFE9ECF1.toInt())
            compoundDrawablePadding = dp(8)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(9), dp(18), dp(9))
            background = GradientDrawable().apply { setColor(0x24FFFFFF); cornerRadius = dp(999).toFloat() }
            elevation = dp(4).toFloat()
        }
        root.addView(alarmPill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(28), 0, 0, dp(20)) })

        apps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        root.addView(apps, FrameLayout.LayoutParams(-2, dp(40), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(28), dp(20)) })
        if (split) apps.visibility = View.GONE   // the notifications widget covers this

        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        if (split) holder.addView(dots, FrameLayout.LayoutParams(-2, dp(12), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(14) })
        else root.addView(dots, FrameLayout.LayoutParams(-2, dp(12), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(32) })
        updateDots()

        // Home Assistant sheet
        // Swipe up from the bottom strip to close: the sheet follows the finger, then flies away or springs back.
        sheet = SwipeUpFrame(this).apply {
            inZone = { y -> y > height - dp(64) }
            onClosed = { visibility = View.GONE; translationY = 0f; alpha = 1f }
        }.apply {
            background = GradientDrawable().apply { setColor(0xF5101215.toInt()); cornerRadius = dp(28).toFloat() }
            visibility = View.GONE
            isClickable = true
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        sheetBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(18), dp(22), dp(22)) }
        scroll.addView(sheetBody)
        sheet.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(40) })
        sheet.addView(View(this).apply { background = GradientDrawable().apply { setColor(0x59FFFFFF); cornerRadius = dp(3).toFloat() } },
            FrameLayout.LayoutParams(dp(48), dp(5), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
        root.addView(sheet, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(20), dp(20), dp(20), dp(20)) })

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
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
                Prefs.sp(this@BedsideClockActivity).edit().putInt("clock_color2_${face.mode}", face.colorIdx).apply()
                face.invalidate()
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vy) > abs(vx)) {
                    if (vy < 0) showSheet()
                } else {
                    val n = StandByFace.FACES
                    face.mode = (face.mode + (if (vx < 0) 1 else n - 1)) % n
                    face.colorIdx = Prefs.sp(this@BedsideClockActivity).getInt("clock_color2_${face.mode}", StandByFace.defaultColor(face.mode))
                    Prefs.sp(this@BedsideClockActivity).edit().putInt("clock_face2", face.mode).apply()
                    face.alpha = 0f
                    face.animate().alpha(1f).setDuration(350).start()
                    face.invalidate()
                    updateDots()
                }
                return true
            }
        })
        root.setOnTouchListener { _, e ->
            if (asleep) {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) wake()
                return@setOnTouchListener true
            }
            if (e.actionMasked == MotionEvent.ACTION_DOWN) wake()
            detector.onTouchEvent(e); true
        }
        setContentView(root)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sheet.visibility == View.VISIBLE) hideSheet() else super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        main.post(tick)
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { updateBattery(it) }
        Badges.addListener(badgeListener)
        updateApps()
        stack?.refresh()
        sensors = getSystemService(android.hardware.SensorManager::class.java)
        sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)?.let {
            sensors?.registerListener(motion, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL)
        }
        wake()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        Badges.removeListener(badgeListener)
        sensors?.unregisterListener(motion)
        main.removeCallbacks(idleCheck)
        super.onPause()
    }

    private fun updateDots() {
        dots.removeAllViews()
        for (i in 0 until StandByFace.FACES) dots.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(if (i == face.mode) 0x88FFFFFF.toInt() else 0x2EFFFFFF); cornerRadius = dp(4).toFloat()
            }
        }, LinearLayout.LayoutParams(if (i == face.mode) dp(16) else dp(6), dp(6)).apply { marginStart = dp(3); marginEnd = dp(3) })
    }

    private fun readWeather(): StandByFace.Weather? = try {
        val o = JSONObject(Prefs.sp(this).getString("weather_json", null) ?: "")
        val cur = o.getJSONObject("current")
        val daily = o.optJSONObject("daily")
        StandByFace.Weather(
            cur.optDouble("temperature_2m").roundToInt(),
            cur.optInt("weather_code", -1),
            daily?.optJSONArray("temperature_2m_max")?.optDouble(0)?.takeIf { !it.isNaN() }?.roundToInt(),
            daily?.optJSONArray("temperature_2m_min")?.optDouble(0)?.takeIf { !it.isNaN() }?.roundToInt(),
        )
    } catch (e: Exception) {
        null
    }

    private fun updateAlarm() {
        val next = getSystemService(AlarmManager::class.java)?.nextAlarmClock
        if (next == null || next.triggerTime - System.currentTimeMillis() > 24 * 3600_000L) {
            alarmPill.visibility = View.GONE
            return
        }
        alarmPill.visibility = View.VISIBLE
        alarmPill.text = DateFormat.format(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", next.triggerTime)
        val icon = getDrawable(R.drawable.ic_alarm)?.mutate()?.apply { setTint(StandByFace.COLORS[face.colorIdx]); setBounds(0, 0, dp(16), dp(16)) }
        alarmPill.setCompoundDrawables(icon, null, null, null)
    }

    private fun updateBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val icon = if (charging) getDrawable(R.drawable.ic_bolt)?.mutate()?.apply { setTint(0xFF8CCB8A.toInt()); setBounds(0, 0, dp(15), dp(15)) } else null
        battery.setCompoundDrawables(icon, null, null, null)
        battery.text = when {
            st == BatteryManager.BATTERY_STATUS_FULL -> "$pct%  Charged"
            charging -> "$pct%  Charging"
            else -> "$pct%"
        }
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
                alpha = 0.75f
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(10) })
        }
    }

    // ------------------------------------------------------------------ Home Assistant sheet

    private fun showSheet() {
        sheet.animate().cancel(); sheet.alpha = 1f
        sheet.visibility = View.VISIBLE
        sheet.translationY = resources.displayMetrics.heightPixels.toFloat()
        sheet.animate().translationY(0f).setDuration(320).start()
        sheetBody.removeAllViews()
        sheetBody.addView(header())
        sheetBody.addView(label("Loading Home Assistant…"))
        Thread {
            val body = HomeAssistant.get(this, "/api/states")
            val arr = try { JSONArray(body ?: "[]") } catch (e: Exception) { JSONArray() }
            val all = (0 until arr.length()).map { arr.getJSONObject(it) }
            main.post { fillSheet(all, body != null) }
        }.start()
    }

    private fun hideSheet() {
        sheet.animate().translationY(resources.displayMetrics.heightPixels.toFloat()).setDuration(260)
            .withEndAction { sheet.visibility = View.GONE }.start()
    }

    private fun header() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = "Home"; textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(context).apply {
            text = "Close"; textSize = 15f; setTextColor(0xFFE9ECF1.toInt())
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply { setColor(0x22FFFFFF); cornerRadius = dp(999).toFloat() }
            setOnClickListener { hideSheet() }
        })
        setPadding(0, 0, 0, dp(14))
    }

    private fun label(t: String) = TextView(this).apply { text = t; setTextColor(SOFT); textSize = 15f; setPadding(0, dp(6), 0, dp(6)) }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(14))
        background = GradientDrawable().apply { setColor(0xFF1D2025.toInt()); cornerRadius = dp(22).toFloat() }
    }

    private fun name(o: JSONObject) = o.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: o.optString("entity_id")

    private fun call(domain: String, service: String, id: String, extra: JSONObject? = null) {
        Thread { HomeAssistant.service(this, domain, service, id, extra) }.start()
    }

    private fun fillSheet(all: List<JSONObject>, ok: Boolean) {
        sheetBody.removeAllViews()
        sheetBody.addView(header())
        if (!ok) {
            sheetBody.addView(label("Set your Home Assistant address and token in launcher settings (Jarvis section)."))
            return
        }
        val climate = all.firstOrNull { it.optString("entity_id").startsWith("climate.") }
        val lock = all.filter { it.optString("entity_id").startsWith("lock.") }
            .let { l -> l.firstOrNull { name(it).contains("front", true) } ?: l.firstOrNull() }
        if (climate != null || lock != null) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            climate?.let { row.addView(thermostat(it), LinearLayout.LayoutParams(0, -1, 1f)) }
            lock?.let { row.addView(lockCard(it), LinearLayout.LayoutParams(0, -1, 1f).apply { if (climate != null) marginStart = dp(12) }) }
            sheetBody.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        }
        // Whole lights only: skip "Segment 2", DreamView and similar sub-parts of a light.
        val lightObjs = all.filter { it.optString("entity_id").startsWith("light.") && it.optString("state") != "unavailable" }
            .filter { o -> val n = name(o); !Regex("(?i)segment\\s*\\d+|dreamview|music mode").containsMatchIn(n) }
        // Rooms with several bulbs act as one: master bedroom, bathroom, and any "Lamp 1 / Lamp 2" style pairs.
        fun groupName(n: String): String = when {
            Regex("(?i)master\\s*bed").containsMatchIn(n) -> "Master bedroom"
            Regex("(?i)bath").containsMatchIn(n) -> "Master bath"
            else -> n.replace(Regex("(?i)\\s*(\\d+|left|right|light\\s*\\d+|bulb\\s*\\d*)$"), "").trim().ifBlank { n }
        }
        fun dimmable(o: JSONObject): Boolean {
            val a = o.optJSONObject("attributes") ?: return false
            val modes = a.optJSONArray("supported_color_modes") ?: return a.has("brightness")
            return (0 until modes.length()).any { modes.optString(it) != "onoff" }
        }
        val lights = lightObjs.groupBy { groupName(name(it)) }.map { (g, list) ->
            val on = list.filter { it.optString("state") == "on" }
            val pct = on.maxOfOrNull { (it.optJSONObject("attributes")?.optInt("brightness", 255) ?: 255) * 100 / 255 } ?: 0
            LightEntry(g, "light", list.map { it.optString("entity_id") }, on.isNotEmpty(), pct.coerceIn(if (on.isEmpty()) 0 else 1, 100), list.all { dimmable(it) })
        } + all.filter { o ->
            o.optString("entity_id").startsWith("switch.") && Regex("(?i)kitchen|dining|dinning|living").containsMatchIn(name(o))
        }.map { LightEntry(name(it), "switch", listOf(it.optString("entity_id")), it.optString("state") == "on", 100, false) }
        val sortedLights = lights.sortedBy { it.name.lowercase() }
        // Bedtime routine: a script or scene with bed / night / sleep in its name.
        val bedtime = all.firstOrNull { o ->
            val id = o.optString("entity_id")
            (id.startsWith("script.") || id.startsWith("scene.")) && Regex("(?i)bed|night|sleep").containsMatchIn(id + " " + name(o))
        }
        bedtime?.let { o ->
            val id = o.optString("entity_id")
            sheetBody.addView(TextView(this).apply {
                text = "🌙  " + name(o)
                textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(18))
                background = GradientDrawable().apply { setColor(0xFF3B3470.toInt()); cornerRadius = dp(999).toFloat() }
                setOnClickListener {
                    call(id.substringBefore('.'), "turn_on", id)
                    text = "🌙  Goodnight"
                    main.postDelayed({ hideSheet() }, 900)
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        }
        if (lights.isEmpty()) sheetBody.addView(label("No lights found"))
        var row: LinearLayout? = null
        sortedLights.forEachIndexed { i, o ->
            if (i % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                sheetBody.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = dp(12) })
            }
            row?.addView(entryTile(o), LinearLayout.LayoutParams(0, dp(84), 1f).apply { if (i % 2 == 1) marginStart = dp(12) })
        }
    }

    class LightEntry(val name: String, val domain: String, val ids: List<String>, val on: Boolean, val pct: Int, val dimmable: Boolean)

    /** One tile for a light, a room of lights, or a switch. Dimmable ones slide; the rest just tap. */
    private fun entryTile(e: LightEntry): View = LightTile(this, e.name, e.on, if (e.on) e.pct else 0, e.dimmable) { isOn, pct ->
        for (id in e.ids) when {
            !isOn || pct == 0 -> call(e.domain, "turn_off", id)
            e.domain == "light" && e.dimmable -> call("light", "turn_on", id, JSONObject().put("brightness_pct", pct))
            else -> call(e.domain, "turn_on", id)
        }
    }

    private fun lockCard(o: JSONObject): View {
        val id = o.optString("entity_id")
        var locked = o.optString("state") == "locked"
        var armed = false
        val c = card()
        c.addView(TextView(this).apply { text = name(o); textSize = 15f; setTextColor(0xFFE9ECF1.toInt()); typeface = Typeface.DEFAULT_BOLD; maxLines = 1 })
        val state = TextView(this).apply { textSize = 26f; typeface = Typeface.DEFAULT_BOLD }
        val btn = TextView(this).apply {
            textSize = 15f; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12))
            setTextColor(Color.WHITE)
        }
        fun paint() {
            state.text = if (locked) "Locked" else "Unlocked"
            state.setTextColor(if (locked) 0xFF8CCB8A.toInt() else 0xFFFF8A65.toInt())
            btn.text = when {
                locked && armed -> "Tap again to unlock"
                locked -> "Unlock"
                else -> "Lock"
            }
            btn.background = GradientDrawable().apply { setColor(if (armed) 0xFFB5463C.toInt() else 0x2EFFFFFF); cornerRadius = dp(999).toFloat() }
        }
        btn.setOnClickListener {
            if (locked && !armed) {
                // Unlocking needs a second tap so it can't happen by accident in the dark.
                armed = true; paint()
                main.postDelayed({ armed = false; paint() }, 4000)
                return@setOnClickListener
            }
            armed = false
            locked = !locked
            paint()
            call("lock", if (locked) "lock" else "unlock", id)
        }
        c.addView(state, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        c.addView(btn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        paint()
        return c
    }

    private fun thermostat(o: JSONObject): View {
        val id = o.optString("entity_id")
        val a = o.optJSONObject("attributes") ?: JSONObject()
        val step = if (a.optDouble("target_temp_step", 0.0) > 0) a.optDouble("target_temp_step") else 1.0
        val state = o.optString("state")
        val offline = state == "unavailable" || state == "unknown"
        var target = a.optDouble("temperature", Double.NaN)
        // In Auto the thermostat has a low–high range instead of one target; − / + move both.
        var lo = a.optDouble("target_temp_low", Double.NaN)
        var hi = a.optDouble("target_temp_high", Double.NaN)
        val ranged = target.isNaN() && !lo.isNaN() && !hi.isNaN()
        val c = card()
        if (offline) c.alpha = 0.55f
        c.addView(TextView(this).apply { text = name(o); textSize = 15f; setTextColor(0xFFE9ECF1.toInt()); typeface = Typeface.DEFAULT_BOLD; maxLines = 1 })
        val cur = a.optDouble("current_temperature", Double.NaN)
        val action = a.optString("hvac_action", "").replace('_', ' ')
        c.addView(TextView(this).apply {
            text = if (offline) "Can't reach the thermostat"
                else (if (!cur.isNaN()) "Now ${cur.roundToInt()}°  ·  " else "") +
                    state.replace('_', ' ').replaceFirstChar { it.uppercase() } + (if (action.isNotBlank() && action != state) " · $action" else "")
            textSize = 13f; setTextColor(SOFT)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val value = TextView(this).apply { textSize = 30f; setTextColor(0xFFFFC46B.toInt()); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        fun fmt(v: Double) = (if (step < 1) "%.1f".format(v) else "${v.roundToInt()}")
        fun show() {
            value.text = when {
                ranged -> "${fmt(lo)}–${fmt(hi)}°"
                !target.isNaN() -> "${fmt(target)}°"
                !cur.isNaN() -> "${cur.roundToInt()}°"
                else -> "--"
            }
            value.textSize = if (ranged) 24f else 30f
        }
        fun btn(t: String, dv: Double) = TextView(this).apply {
            text = t; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(0x2EFFFFFF); shape = GradientDrawable.OVAL }
            val usable = !offline && (ranged || !target.isNaN())
            alpha = if (usable) 1f else 0.35f
            setOnClickListener {
                if (!usable) {
                    android.widget.Toast.makeText(this@BedsideClock, if (offline) "The thermostat is offline" else "Set a mode first (it's off)", android.widget.Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (ranged) { lo += dv; hi += dv } else target += dv
                show()
                it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                main.removeCallbacksAndMessages("thermo")
                val payload = if (ranged) JSONObject().put("target_temp_low", lo).put("target_temp_high", hi) else JSONObject().put("temperature", target)
                main.postAtTime({ call("climate", "set_temperature", id, payload) }, "thermo", android.os.SystemClock.uptimeMillis() + 900)
            }
        }
        row.addView(btn("−", -step), LinearLayout.LayoutParams(dp(48), dp(48)))
        row.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(btn("+", step), LinearLayout.LayoutParams(dp(48), dp(48)))
        c.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        show()
        return c
    }

    companion object {
        private const val SOFT = 0x99CFE3F0.toInt()
    }
}

/** A light as one big dimmer: grey when off, amber fill showing the brightness when on. */
class LightTile(
    ctx: Context, private val title: String, private var on: Boolean, private var pct: Int,
    private val dimmable: Boolean = true,
    private val onChange: (Boolean, Int) -> Unit,
) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var downX = 0f
    private var downY = 0f
    private var sliding = false
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop

    override fun onDraw(c: Canvas) {
        val r = dp(22).toFloat()
        p.color = 0xFF1D2025.toInt()
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        if (on && pct > 0) {
            c.save()
            c.clipRect(0f, 0f, width * (if (dimmable) pct else 100) / 100f, height.toFloat())
            p.color = 0xFFE0A146.toInt()
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            c.restore()
        }
        p.textSize = dp(16).toFloat(); p.typeface = Typeface.DEFAULT_BOLD
        p.color = if (on) 0xFF1B1405.toInt() else 0xFFB8BEC8.toInt()
        p.textAlign = Paint.Align.LEFT
        val avail = width - dp(90)
        var t = title
        while (t.length > 3 && p.measureText(t) > avail) t = t.dropLast(2) + "…"
        c.drawText(t, dp(18).toFloat(), height / 2f + dp(6), p)
        p.textAlign = Paint.Align.RIGHT; p.typeface = Typeface.DEFAULT
        p.color = if (on && pct > 85) 0xFF1B1405.toInt() else 0xFFB8BEC8.toInt()
        p.color = if (on && (pct > 85 || !dimmable)) 0xFF1B1405.toInt() else 0xFFB8BEC8.toInt()
        c.drawText(if (!on) "Off" else if (dimmable) "$pct%" else "On", width - dp(18).toFloat(), height / 2f + dp(6), p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; sliding = false; return true }
            MotionEvent.ACTION_MOVE -> {
                if (dimmable && !sliding && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)) {
                    sliding = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (sliding) {
                    pct = (e.x / width * 100).roundToInt().coerceIn(0, 100)
                    on = pct > 0
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (sliding) {
                    onChange(on, pct)
                } else if (abs(e.x - downX) < slop && abs(e.y - downY) < slop) {
                    on = !on
                    if (on && pct == 0) pct = 100
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    invalidate()
                    onChange(on, pct)
                }
            }
        }
        return true
    }
}

/**
 * The clock faces; each stays in one place and sizes itself to fit.
 *  0 Flip: a card per digit, warm digits, date underneath (the How-To Geek one)
 *  1 StandBy: big bold digits with the day and weather beside them
 *  2 Analog + weather (no ticking second hand)
 *  3 LCD: seven-segment digits with date, temperature and day underneath
 */
class StandByFace(ctx: Context) : View(ctx) {
    class Weather(val temp: Int, val code: Int, val hi: Int?, val lo: Int?)

    var mode = 0
    var colorIdx = 0
    var weather: Weather? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val heavy = Typeface.create("sans-serif-black", Typeface.NORMAL)

    private val accent get() = COLORS[colorIdx]
    private fun h24() = DateFormat.is24HourFormat(context)

    override fun onDraw(c: Canvas) {
        p.reset(); p.isAntiAlias = true
        when (mode) {
            1 -> drawStandBy(c)
            2 -> drawAnalog(c)
            3 -> drawLcd(c)
            4 -> drawPastel(c)
            5 -> drawNeon(c)
            else -> drawFlip(c)
        }
    }

    private fun centerText(c: Canvas, t: String, x: Float, cy: Float) {
        val b = Rect()
        p.getTextBounds(t, 0, t.length, b)
        c.drawText(t, x, cy - b.exactCenterY(), p)
    }

    private fun sizeFor(t: String, maxW: Float, maxH: Float, tf: Typeface): Float {
        p.typeface = tf; p.textSize = 100f
        val b = Rect()
        p.getTextBounds(t, 0, t.length, b)
        return minOf(100f * maxW / p.measureText(t), 100f * maxH / b.height().coerceAtLeast(1))
    }

    private fun condition(code: Int) = when (code) {
        0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"
        in 51..57 -> "Drizzle"; in 61..67, in 80..82 -> "Rain"; in 71..77, 85, 86 -> "Snow"; in 95..99 -> "Storms"
        else -> ""
    }

    // ---------------------------------------------------------------- flip
    private val shown = arrayOf("", "", "", "")
    private val prev = arrayOf("", "", "", "")
    private val flipT = floatArrayOf(1f, 1f, 1f, 1f)

    private fun drawFlip(c: Canvas) {
        val now = Date()
        val h = DateFormat.format(if (h24()) "HH" else "h", now).toString()
        val digits = (h + DateFormat.format("mm", now)).padStart(4, ' ')
        for (i in 0..3) {
            val d = digits[i].toString()
            if (d != shown[i]) {
                if (shown[i].isNotEmpty() && shown[i] != " ") {
                    prev[i] = shown[i]
                    val idx = i
                    android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 900
                        interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                        addUpdateListener { flipT[idx] = it.animatedValue as Float; invalidate() }
                        start()
                    }
                }
                shown[i] = d
            }
        }
        val gap = width * 0.012f
        val colonW = width * 0.045f
        val cardW = minOf((width * 0.74f - colonW - gap * 2) / 4f, height * 0.42f * 0.8f)
        val cardH = cardW * 1.28f
        val total = cardW * 4 + gap * 2 + colonW
        var x = (width - total) / 2f
        val top = height * 0.42f - cardH / 2f
        for (i in 0..3) {
            if (i == 2) {
                p.color = accent
                val cx = x + colonW / 2f
                c.drawCircle(cx, top + cardH * 0.38f, cardW * 0.065f, p)
                c.drawCircle(cx, top + cardH * 0.62f, cardW * 0.065f, p)
                x += colonW
            }
            if (shown[i] != " ") flipCard(c, i, x, top, cardW, cardH)
            x += cardW + if (i == 0 || i == 2) gap else 0f
        }
        // Date in spaced capitals under the cards.
        p.typeface = medium; p.textSize = cardH * 0.085f; p.letterSpacing = 0.25f
        p.color = 0xCCE9DCC8.toInt(); p.textAlign = Paint.Align.LEFT
        c.drawText(DateFormat.format("EEEE d MMMM", now).toString().uppercase(), (width - total) / 2f + dp(4), top + cardH + cardH * 0.22f, p)
        p.letterSpacing = 0f
        if (!h24()) {
            p.textSize = cardH * 0.07f; p.textAlign = Paint.Align.RIGHT; p.color = 0x99E9DCC8.toInt()
            c.drawText(DateFormat.format("a", now).toString(), (width + total) / 2f - dp(4), top + cardH + cardH * 0.22f, p)
        }
    }

    private fun flipCard(c: Canvas, i: Int, l: Float, t: Float, w: Float, h: Float) {
        val mid = t + h / 2f
        val rad = w * 0.10f
        val size = sizeFor("8", w * 0.9f, h * 0.66f, heavy)
        fun half(text: String, topHalf: Boolean) {
            c.save()
            c.clipRect(l, if (topHalf) t else mid, l + w, if (topHalf) mid else t + h)
            p.style = Paint.Style.FILL
            p.color = if (topHalf) 0xFF17171A.toInt() else 0xFF121215.toInt()
            c.drawRoundRect(l, t, l + w, t + h, rad, rad, p)
            p.typeface = heavy; p.textSize = size; p.textAlign = Paint.Align.CENTER; p.color = accent
            centerText(c, text, l + w / 2f, mid)
            c.restore()
        }
        val f = flipT[i]
        val old = prev[i]
        val new = shown[i]
        if (f >= 1f || old.isEmpty()) {
            half(new, true); half(new, false)
        } else {
            half(new, true); half(old, false)
            c.save()
            if (f < 0.5f) {
                c.scale(1f, 1f - f * 2f, 0f, mid); half(old, true)
            } else {
                c.scale(1f, f * 2f - 1f, 0f, mid); half(new, false)
            }
            c.restore()
        }
        p.color = Color.BLACK
        p.strokeWidth = maxOf(2f, h * 0.01f)
        c.drawLine(l, mid, l + w, mid, p)
    }

    // ---------------------------------------------------------------- StandBy digital
    private fun drawStandBy(c: Canvas) {
        val now = Date()
        val t = DateFormat.format(if (h24()) "HH:mm" else "h:mm", now).toString()
        val side = width * 0.16f
        p.letterSpacing = -0.03f
        p.textSize = sizeFor(t, width * 0.72f - side, height * 0.46f, bold)
        p.typeface = bold; p.color = accent; p.textAlign = Paint.Align.LEFT
        val tw = p.measureText(t)
        val total = tw + dp(26) + side
        val x0 = (width - total) / 2f
        val b = Rect(); p.getTextBounds(t, 0, t.length, b)
        val cy = height * 0.42f
        val base = cy - b.exactCenterY()
        c.drawText(t, x0, base, p)
        p.letterSpacing = 0f
        val sx = x0 + tw + dp(26)
        val small = b.height() * 0.15f
        p.typeface = medium; p.textSize = small; p.color = 0xFFE7EAF0.toInt()
        var y = base - b.height() + small
        c.drawText(DateFormat.format("EEE d", now).toString().uppercase(), sx, y, p)
        weather?.let { y += small * 1.35f; c.drawText("${it.temp}°", sx, y, p) }
        if (!h24()) { p.color = 0x99E7EAF0.toInt(); c.drawText(DateFormat.format("a", now).toString(), sx, base, p) }
    }

    // ---------------------------------------------------------------- analog + weather
    private fun drawAnalog(c: Canvas) {
        val cal = Calendar.getInstance()
        val r = minOf(width * 0.2f, height * 0.33f)
        val cx = width * 0.32f
        val cy = height * 0.42f
        p.style = Paint.Style.FILL; p.color = 0xFF141518.toInt()
        c.drawCircle(cx, cy, r, p)
        for (i in 0 until 60) {
            val a = Math.toRadians(i * 6.0 - 90)
            val outer = r * 0.95f
            val inner = if (i % 5 == 0) r * 0.85f else r * 0.90f
            p.color = if (i % 5 == 0) 0xFFE7EAF0.toInt() else 0x55E7EAF0
            p.strokeWidth = if (i % 5 == 0) dp(2).toFloat() else dp(1).toFloat()
            c.drawLine(cx + (inner * cos(a)).toFloat(), cy + (inner * sin(a)).toFloat(), cx + (outer * cos(a)).toFloat(), cy + (outer * sin(a)).toFloat(), p)
        }
        p.typeface = medium; p.textSize = r * 0.15f; p.color = 0xFFE7EAF0.toInt(); p.textAlign = Paint.Align.CENTER
        for (n in 1..12) {
            val a = Math.toRadians(n * 30.0 - 90)
            centerText(c, "$n", cx + (r * 0.70f * cos(a)).toFloat(), cy + (r * 0.70f * sin(a)).toFloat())
        }
        val h = cal.get(Calendar.HOUR) + cal.get(Calendar.MINUTE) / 60f
        val m = cal.get(Calendar.MINUTE).toFloat()
        fun hand(deg: Double, len: Float, w: Float, col: Int) {
            val a = Math.toRadians(deg - 90)
            p.color = col; p.strokeWidth = w; p.strokeCap = Paint.Cap.ROUND
            c.drawLine(cx, cy, cx + (len * cos(a)).toFloat(), cy + (len * sin(a)).toFloat(), p)
        }
        hand(h * 30.0, r * 0.48f, dp(6).toFloat(), 0xFFF2F4F7.toInt())
        hand(m * 6.0, r * 0.74f, dp(4).toFloat(), 0xFFF2F4F7.toInt())
        p.color = accent; c.drawCircle(cx, cy, dp(5).toFloat(), p)

        val x = width * 0.58f
        p.textAlign = Paint.Align.LEFT
        val w = weather
        if (w != null) {
            p.typeface = medium; p.textSize = r * 0.16f; p.color = 0xCCE7EAF0.toInt()
            c.drawText(DateFormat.format("EEEE, MMM d", cal).toString(), x, cy - r * 0.55f, p)
            p.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); p.textSize = r * 0.85f; p.color = 0xFFF2F4F7.toInt()
            c.drawText("${w.temp}°", x - r * 0.04f, cy + r * 0.25f, p)
            p.typeface = medium; p.textSize = r * 0.15f; p.color = accent
            c.drawText(condition(w.code), x, cy + r * 0.52f, p)
            if (w.hi != null && w.lo != null) {
                p.color = 0x99E7EAF0.toInt()
                c.drawText("H:${w.hi}°  L:${w.lo}°", x, cy + r * 0.75f, p)
            }
        } else {
            p.typeface = medium; p.textSize = r * 0.3f; p.color = accent
            c.drawText(DateFormat.format("EEE", cal).toString(), x, cy - r * 0.1f, p)
            p.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); p.textSize = r * 0.7f; p.color = 0xFFF2F4F7.toInt()
            c.drawText(DateFormat.format("d", cal).toString(), x, cy + r * 0.55f, p)
        }
    }

    // ---------------------------------------------------------------- LCD (seven-segment)
    private val segs = mapOf(
        '0' to "abcdef", '1' to "bc", '2' to "abged", '3' to "abgcd", '4' to "fgbc",
        '5' to "afgcd", '6' to "afgedc", '7' to "abc", '8' to "abcdefg", '9' to "abcdfg",
    )

    private fun segDigit(c: Canvas, ch: Char, x: Float, y: Float, w: Float, h: Float, on: Int, off: Int) {
        val t = w * 0.17f
        val half = h / 2f
        fun seg(name: Char, x1: Float, y1: Float, x2: Float, y2: Float) {
            p.color = if (segs[ch]?.contains(name) == true) on else off
            val path = Path()
            if (y1 == y2) { // horizontal
                path.moveTo(x1 + t * 0.5f, y1); path.lineTo(x1 + t, y1 - t / 2); path.lineTo(x2 - t, y1 - t / 2)
                path.lineTo(x2 - t * 0.5f, y1); path.lineTo(x2 - t, y1 + t / 2); path.lineTo(x1 + t, y1 + t / 2)
            } else {
                path.moveTo(x1, y1 + t * 0.5f); path.lineTo(x1 + t / 2, y1 + t); path.lineTo(x1 + t / 2, y2 - t)
                path.lineTo(x1, y2 - t * 0.5f); path.lineTo(x1 - t / 2, y2 - t); path.lineTo(x1 - t / 2, y1 + t)
            }
            path.close()
            c.drawPath(path, p)
        }
        val l = x + t / 2; val r = x + w - t / 2
        seg('a', l, y, r, y)
        seg('g', l, y + half, r, y + half)
        seg('d', l, y + h, r, y + h)
        seg('f', l, y, l, y + half)
        seg('b', r, y, r, y + half)
        seg('e', l, y + half, l, y + h)
        seg('c', r, y + half, r, y + h)
    }

    private fun drawLcd(c: Canvas) {
        val now = Date()
        val digits = (DateFormat.format(if (h24()) "HH" else "h", now).toString() + DateFormat.format("mm", now)).padStart(4, ' ')
        val dh = minOf(height * 0.36f, width * 0.15f)
        val dw = dh * 0.52f
        val gap = dw * 0.28f
        val colon = dw * 0.45f
        val total = dw * 4 + gap * 3 + colon
        val x0 = (width - total) / 2f
        val y0 = height * 0.40f - dh / 2f
        val on = accent
        val off = (accent and 0x00FFFFFF) or 0x12000000
        c.save()
        c.skew(-0.08f, 0f)
        c.translate(dh * 0.04f + (height * 0.40f) * 0.08f, 0f)
        var x = x0
        for (i in 0..3) {
            if (i == 2) {
                p.color = on
                c.drawCircle(x + colon / 2f, y0 + dh * 0.3f, dw * 0.08f, p)
                c.drawCircle(x + colon / 2f, y0 + dh * 0.7f, dw * 0.08f, p)
                x += colon
            }
            if (digits[i] != ' ') segDigit(c, digits[i], x, y0, dw, dh, on, off) else segDigit(c, '8', x, y0, dw, dh, off, off)
            x += dw + gap
        }
        c.restore()
        if (!h24()) {
            p.typeface = bold; p.textSize = dh * 0.12f; p.color = on; p.textAlign = Paint.Align.RIGHT
            c.drawText(DateFormat.format("a", now).toString().uppercase(), x0 - dw * 0.15f, y0 + dh * 0.2f, p)
        }
        // Bottom row: month.date, temperature, day.
        val rowY = y0 + dh + dh * 0.32f
        p.typeface = Typeface.create("monospace", Typeface.BOLD); p.textSize = dh * 0.18f; p.color = on
        p.textAlign = Paint.Align.LEFT
        c.drawText(DateFormat.format("M.d", now).toString(), x0, rowY, p)
        p.textAlign = Paint.Align.CENTER
        weather?.let { c.drawText("${it.temp}°", x0 + total / 2f, rowY, p) }
        p.textAlign = Paint.Align.RIGHT
        c.drawText(DateFormat.format("EEE", now).toString().uppercase(), x0 + total, rowY, p)
        p.typeface = medium; p.textSize = dh * 0.07f; p.color = (accent and 0x00FFFFFF) or 0x99000000.toInt()
        p.textAlign = Paint.Align.LEFT
        c.drawText("MONTH  DATE", x0, rowY - dh * 0.21f, p)
        p.textAlign = Paint.Align.RIGHT
        c.drawText("DAY", x0 + total, rowY - dh * 0.21f, p)
    }

    // ---------------------------------------------------------------- chunky pastel
    private val round = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val pastels = intArrayOf(0xFFF7CFD3.toInt(), 0xFFDCC2E8.toInt(), 0xFFFBF4AE.toInt(), 0xFFC5EBD6.toInt())

    private fun drawPastel(c: Canvas) {
        val now = Date()
        val digits = DateFormat.format(if (h24()) "HH" else "h", now).toString() + DateFormat.format("mm", now)
        val stacked = height > width * 0.82f
        val lines = if (stacked) listOf(digits.dropLast(2), digits.takeLast(2)) else listOf(digits)
        val maxW = width * 0.84f; val maxH = height * (if (stacked) 0.36f else 0.5f)
        val size = sizeFor(if (stacked) "88" else "88:88", maxW, maxH, round)
        p.typeface = round; p.textSize = size; p.textAlign = Paint.Align.LEFT
        p.strokeJoin = Paint.Join.ROUND; p.strokeWidth = size * 0.07f; p.style = Paint.Style.FILL_AND_STROKE
        val b = Rect(); p.getTextBounds("8", 0, 1, b)
        val lineH = b.height() * 1.18f
        var ci = 0
        lines.forEachIndexed { li, line ->
            val colonW = if (!stacked) size * 0.36f else 0f
            val widths = line.map { p.measureText(it.toString()) * 0.92f }
            val total = widths.sum() + colonW
            var x = (width - total) / 2f
            val base = height * 0.44f - (lines.size - 1) * lineH / 2 + li * lineH - b.exactCenterY()
            line.forEachIndexed { i, ch ->
                if (!stacked && i == line.length - 2) {
                    // Colon: two soft grey pearls.
                    val cx = x + colonW / 2; val r = size * 0.075f
                    p.style = Paint.Style.FILL
                    for (yy in floatArrayOf(base - b.height() * 0.68f, base - b.height() * 0.28f)) {
                        p.shader = android.graphics.RadialGradient(cx - r * 0.3f, yy - r * 0.4f, r * 1.4f, 0xFFF2F2F2.toInt(), 0xFF8E8E8E.toInt(), android.graphics.Shader.TileMode.CLAMP)
                        c.drawCircle(cx, yy, r, p)
                    }
                    p.shader = null; p.style = Paint.Style.FILL_AND_STROKE
                    x += colonW
                }
                val col = pastels[ci++ % pastels.size]
                p.color = col; p.setShadowLayer(size * 0.06f, 0f, 0f, (col and 0x00FFFFFF) or 0x66000000)
                c.drawText(ch.toString(), x, base, p)
                p.clearShadowLayer()
                x += widths[i]
            }
        }
        p.style = Paint.Style.FILL
        if (!h24()) { p.typeface = medium; p.textSize = size * 0.11f; p.color = 0x99FFFFFF.toInt(); p.textAlign = Paint.Align.CENTER
            c.drawText(DateFormat.format("a", now).toString(), width / 2f, height * 0.9f, p) }
    }

    // ---------------------------------------------------------------- neon glow
    private fun drawNeon(c: Canvas) {
        val now = Date()
        val h = DateFormat.format(if (h24()) "HH" else "h", now).toString(); val m = DateFormat.format("mm", now).toString()
        val glow = if (colorIdx == 0) 0xFFFFB24A.toInt() else accent
        // Dark brick wall.
        p.style = Paint.Style.FILL
        val bw = width / 9f; val bh = bw * 0.42f
        var row = 0; var y = 0f
        while (y < height) {
            var x = if (row % 2 == 0) 0f else -bw / 2
            while (x < width) {
                p.color = if ((row + (x / bw).toInt()) % 3 == 0) 0xFF141012.toInt() else 0xFF100D0F.toInt()
                c.drawRoundRect(x + 2, y + 2, x + bw - 2, y + bh - 2, bh * 0.25f, bh * 0.25f, p)
                x += bw
            }
            y += bh; row++
        }
        // Warm haze behind the digits.
        p.shader = android.graphics.RadialGradient(width / 2f, height * 0.45f, maxOf(width, height) * 0.5f, (glow and 0x00FFFFFF) or 0x30000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p); p.shader = null
        val stacked = height > width * 0.82f
        val lines = if (stacked) listOf(h, m) else listOf("$h:$m")
        val size = sizeFor(if (stacked) "88" else "88:88", width * 0.8f, height * (if (stacked) 0.36f else 0.48f), medium)
        p.typeface = Typeface.create("sans-serif", Typeface.BOLD); p.textSize = size; p.textAlign = Paint.Align.CENTER
        val b = Rect(); p.getTextBounds("8", 0, 1, b); val lineH = b.height() * 1.25f
        lines.forEachIndexed { li, t ->
            val base = height * 0.45f - (lines.size - 1) * lineH / 2 + li * lineH - b.exactCenterY()
            p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
            // Outer glow, tube, then the hot white core.
            p.strokeWidth = size * 0.07f; p.color = glow; p.setShadowLayer(size * 0.16f, 0f, 0f, glow)
            c.drawText(t, width / 2f, base, p); p.clearShadowLayer()
            p.strokeWidth = size * 0.022f; p.color = 0xFFFFF4E0.toInt()
            c.drawText(t, width / 2f, base, p)
        }
        p.style = Paint.Style.FILL
    }

    companion object {
        const val FACES = 6
        fun defaultColor(mode: Int) = when (mode) { 1 -> 1; 3 -> 2; else -> 0 }
        /** Warm amber (flip default), StandBy green, cool white, blue, pink, dim red for night. */
        val COLORS = intArrayOf(0xFFFFE3B8.toInt(), 0xFF8CCB8A.toInt(), 0xFFE9ECF1.toInt(), 0xFF7FB2FF.toInt(), 0xFFFF8FB8.toInt(), 0xFFB5463C.toInt())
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
