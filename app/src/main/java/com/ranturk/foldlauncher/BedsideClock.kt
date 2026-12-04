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
 * Night-stand clock: big thin time, date, battery and charging, next alarm, and small icons for apps with
 * notifications. Black background, dim, keeps the screen on, and drifts a little to protect the screen.
 * Works sideways. Tap to change brightness, double-tap or back to close.
 */
class BedsideClockActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var time: TextView
    private lateinit var ampm: TextView
    private lateinit var date: TextView
    private lateinit var battery: TextView
    private lateinit var bolt: ImageView
    private lateinit var alarm: TextView
    private lateinit var apps: LinearLayout
    private var levelIdx = 1
    private val levels = floatArrayOf(0.01f, 0.06f, 0.2f)
    private var drift = 0

    private val tick = object : Runnable {
        override fun run() {
            updateTime()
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

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val timeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        val dm = resources.displayMetrics
        // Size the digits from the screen so "12:59" always fits, folded or open, sideways or not.
        val px = minOf(dm.widthPixels * 0.19f, dm.heightPixels * 0.36f)
        time = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(CLOCK)
            includeFontPadding = true
            maxLines = 1
            letterSpacing = 0.01f
        }
        ampm = TextView(this).apply {
            textSize = 22f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(SOFT)
            setPadding(dp(10), 0, 0, dp(22))
        }
        timeRow.addView(time)
        timeRow.addView(ampm)
        content.addView(timeRow)
        date = TextView(this).apply {
            textSize = 18f
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(SOFT)
            gravity = Gravity.CENTER
        }
        content.addView(date, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        val info = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bolt = ImageView(this).apply {
            setImageResource(R.drawable.ic_bolt)
            imageTintList = ColorStateList.valueOf(ACCENT)
        }
        info.addView(bolt, LinearLayout.LayoutParams(dp(18), dp(18)))
        battery = TextView(this).apply {
            textSize = 15f
            setTextColor(SOFT)
            setPadding(dp(4), 0, dp(18), 0)
        }
        info.addView(battery)
        alarm = TextView(this).apply {
            textSize = 15f
            setTextColor(SOFT)
            compoundDrawablePadding = dp(6)
        }
        info.addView(alarm)
        content.addView(info, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        root.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        apps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        root.addView(apps, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(28), dp(24))
        })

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
        })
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
        val swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vy) < kotlin.math.abs(vx)) return false
                if (vy < 0) showHa() else hideHa()
                return true
            }
        })
        root.setOnTouchListener { _, e -> swipe.onTouchEvent(e); detector.onTouchEvent(e); true }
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

    private lateinit var haPanel: LinearLayout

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

    private fun updateTime() {
        val now = Date()
        val h24 = DateFormat.is24HourFormat(this)
        time.text = DateFormat.format(if (h24) "HH:mm" else "h:mm", now)
        ampm.text = if (h24) "" else DateFormat.format("a", now)
        date.text = DateFormat.format("EEEE, MMMM d", now).toString().uppercase()
        val next = getSystemService(AlarmManager::class.java)?.nextAlarmClock
        if (next != null && next.triggerTime - System.currentTimeMillis() < 24 * 3600_000L) {
            alarm.text = DateFormat.format(if (h24) "HH:mm" else "h:mm a", next.triggerTime)
            val icon = getDrawable(R.drawable.ic_alarm)?.mutate()?.apply {
                setTint(SOFT)
                setBounds(0, 0, dp(16), dp(16))
            }
            alarm.setCompoundDrawables(icon, null, null, null)
        } else {
            alarm.text = ""
            alarm.setCompoundDrawables(null, null, null, null)
        }
        // Drift a few pixels every minute so nothing stays in one spot all night.
        drift++
        content.translationX = Random.nextInt(-dp(10), dp(10)).toFloat()
        content.translationY = Random.nextInt(-dp(10), dp(10)).toFloat()
    }

    private fun updateBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
        val full = status == BatteryManager.BATTERY_STATUS_FULL
        val how = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            BatteryManager.BATTERY_PLUGGED_AC, BatteryManager.BATTERY_PLUGGED_USB -> "charging"
            else -> ""
        }
        bolt.visibility = if (charging || full) ImageView.VISIBLE else ImageView.GONE
        battery.text = when {
            full && plugged != 0 -> "$pct% · charged"
            charging -> "$pct% · $how"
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
            }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(8) })
        }
    }

    companion object {
        private const val CLOCK = 0xE6EAF6FF.toInt()
        private const val SOFT = 0x99CFE3F0.toInt()
        private const val ACCENT = 0xFF5EEBFF.toInt()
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
