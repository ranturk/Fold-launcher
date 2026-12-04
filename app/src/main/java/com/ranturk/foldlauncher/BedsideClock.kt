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
        time = TextView(this).apply {
            textSize = 120f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setTextColor(CLOCK)
            includeFontPadding = false
            letterSpacing = -0.02f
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
