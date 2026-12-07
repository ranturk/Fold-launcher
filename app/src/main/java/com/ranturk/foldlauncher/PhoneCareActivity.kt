package com.ranturk.foldlauncher

import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar

/**
 * Phone care: screen time per app, apps working in the background, apps not opened in 30 days
 * (with uninstall), and a shortcut to Samsung's own battery usage screen. Android doesn't let
 * apps read per-app battery use, so screen and background time stand in for it.
 */
class PhoneCareActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private var week = false

    private class AppTime(val pkg: String, val label: String, val ms: Long)
    private class Idle(val pkg: String, val label: String, val lastUsed: Long, val bytes: Long)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF13202B.toInt()
        window.navigationBarColor = 0xFF0E1116.toInt()
        val scroll = ScrollView(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF13202B.toInt(), 0xFF0E1116.toInt(), 0xFF0E1116.toInt()))
            isFillViewport = true
        }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(40)) }
        scroll.addView(body)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun hasUsage(): Boolean {
        val ops = getSystemService(AppOpsManager::class.java) ?: return false
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }

    // ------------------------------------------------------------------ building blocks
    private fun title(t: String, sub: String? = null) {
        body.addView(TextView(this).apply { text = t; textSize = 32f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setTextColor(0xFFF2F5F8.toInt()) })
        if (sub != null) body.addView(TextView(this).apply { text = sub; textSize = 14f; setTextColor(0x99FFFFFF.toInt()); setPadding(0, dp(4), 0, dp(8)) })
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(0x14FFFFFF); cornerRadius = dp(22).toFloat(); setStroke(dp(1), 0x14FFFFFF) }
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        body.addView(c, LinearLayout.LayoutParams(MATCH, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        return c
    }

    private fun heading(c: LinearLayout, t: String, sub: String? = null) {
        c.addView(TextView(this).apply { text = t; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) })
        if (sub != null) c.addView(TextView(this).apply { text = sub; textSize = 13f; setTextColor(0x8CFFFFFF.toInt()); setPadding(0, dp(2), 0, dp(6)) })
    }

    private fun button(c: LinearLayout, t: String, primary: Boolean = true, f: () -> Unit) {
        c.addView(TextView(this).apply {
            text = t; textSize = 15f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (primary) 0xFF0E1116.toInt() else Color.WHITE)
            background = GradientDrawable().apply { setColor(if (primary) 0xFF5EEBFF.toInt() else 0x1FFFFFFF); cornerRadius = dp(14).toFloat() }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { f() }
        }, LinearLayout.LayoutParams(MATCH, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
    }

    private fun icon(pkg: String) = ImageView(this).apply {
        try { setImageDrawable(packageManager.getApplicationIcon(pkg)) } catch (_: Exception) {}
    }

    private fun label(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    private fun dur(ms: Long): String {
        val m = ms / 60_000
        return when { m < 1 -> "<1m"; m < 60 -> "${m}m"; else -> "${m / 60}h ${m % 60}m" }
    }

    /** One app row with a soft bar showing its share of the biggest value. */
    private fun timeRow(c: LinearLayout, a: AppTime, max: Long, color: Int) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
        row.addView(icon(a.pkg), LinearLayout.LayoutParams(dp(34), dp(34)))
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
        mid.addView(TextView(this).apply { text = a.label; textSize = 15f; setTextColor(Color.WHITE); maxLines = 1 })
        val track = FrameLayout(this).apply { background = GradientDrawable().apply { setColor(0x14FFFFFF); cornerRadius = dp(3).toFloat() } }
        val frac = if (max > 0) (a.ms.toFloat() / max).coerceIn(0.03f, 1f) else 0f
        track.addView(View(this).apply { background = GradientDrawable().apply { setColor(color); cornerRadius = dp(3).toFloat() } },
            FrameLayout.LayoutParams(0, MATCH))
        track.post { (track.getChildAt(0).layoutParams as FrameLayout.LayoutParams).width = (track.width * frac).toInt(); track.getChildAt(0).requestLayout() }
        mid.addView(track, LinearLayout.LayoutParams(MATCH, dp(6)).apply { topMargin = dp(6) })
        row.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply { text = dur(a.ms); textSize = 14f; setTextColor(0xCCFFFFFF.toInt()) })
        row.setOnClickListener { openAppInfo(a.pkg) }
        c.addView(row)
    }

    private fun openAppInfo(pkg: String) {
        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) } catch (_: Exception) {}
    }

    private fun openBattery() {
        val tries = listOf(Intent(Intent.ACTION_POWER_USAGE_SUMMARY), Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        for (i in tries) { try { startActivity(i); return } catch (_: Exception) {} }
    }

    // ------------------------------------------------------------------ screen
    private fun render() {
        body.removeAllViews()
        title("Phone care", "What's using your time, what runs in the background, and apps you could remove.")

        // Battery
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lvl = b?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: -1
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val bc = card()
        heading(bc, if (lvl >= 0) "Battery $lvl%" else "Battery", if (temp > 0) "Temperature ${(temp * 9 / 5 + 32).toInt()}°F" else null)
        bc.addView(TextView(this).apply {
            text = "Android doesn't let apps see how much battery each app uses. Samsung's battery screen does, and the lists below show which apps are on screen or busy in the background most."
            textSize = 13.5f; setTextColor(0xB3FFFFFF.toInt()); setPadding(0, dp(4), 0, 0)
        })
        button(bc, "Open Samsung battery usage") { openBattery() }

        if (!hasUsage()) {
            val pc = card()
            heading(pc, "One permission needed", "Screen time and unused apps need Usage access. Find Fold Launcher in the list and turn it on.")
            button(pc, "Allow usage access") {
                try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
            return
        }

        val loading = card()
        heading(loading, "Loading…")
        Thread {
            val data = gather()
            main.post { if (!isFinishing) { body.removeView(loading); show(data) } }
        }.start()
    }

    private class Data(val screen: List<AppTime>, val background: List<AppTime>, val idle: List<Idle>)

    private fun gather(): Data {
        val usm = getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val start = if (week) now - 7 * DateUtils.DAY_IN_MILLIS else Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val agg = usm?.queryAndAggregateUsageStats(start, now) ?: emptyMap()
        val me = packageName
        val launchable = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet()
        val screen = agg.values.filter { it.totalTimeInForeground > 60_000 && it.packageName != me && it.packageName in launchable }
            .sortedByDescending { it.totalTimeInForeground }.take(12)
            .map { AppTime(it.packageName, label(it.packageName), it.totalTimeInForeground) }
        val weekAgg = if (week) agg else usm?.queryAndAggregateUsageStats(now - 7 * DateUtils.DAY_IN_MILLIS, now) ?: emptyMap()
        val bg = weekAgg.values.filter { it.totalTimeForegroundServiceUsed > 10 * 60_000 && it.packageName != me }
            .sortedByDescending { it.totalTimeForegroundServiceUsed }.take(8)
            .map { AppTime(it.packageName, label(it.packageName), it.totalTimeForegroundServiceUsed) }
        // Apps you can open but haven't in 30 days (looking back 90).
        val long = usm?.queryAndAggregateUsageStats(now - 90 * DateUtils.DAY_IN_MILLIS, now) ?: emptyMap()
        val ssm = getSystemService(StorageStatsManager::class.java)
        val cutoff = now - 30 * DateUtils.DAY_IN_MILLIS
        val idle = launchable.filter { it != me }.mapNotNull { pkg ->
            val ai = try { packageManager.getApplicationInfo(pkg, 0) } catch (_: Exception) { return@mapNotNull null }
            val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0 && ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            if (system) return@mapNotNull null
            val last = long[pkg]?.lastTimeUsed ?: 0L
            if (last > cutoff) return@mapNotNull null
            val installed = try { packageManager.getPackageInfo(pkg, 0).firstInstallTime } catch (_: Exception) { 0L }
            if (installed > cutoff) return@mapNotNull null
            val bytes = try { ssm?.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle())?.let { it.appBytes + it.dataBytes } ?: 0L } catch (_: Exception) { 0L }
            Idle(pkg, label(pkg), last, bytes)
        }.sortedByDescending { it.bytes }
        return Data(screen, bg, idle)
    }

    private fun show(d: Data) {
        // Screen time
        val sc = card()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply { text = "Screen time"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun chip(t: String, on: Boolean, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 13f; setPadding(dp(12), dp(6), dp(12), dp(6))
            setTextColor(if (on) 0xFF0E1116.toInt() else 0xCCFFFFFF.toInt())
            background = GradientDrawable().apply { setColor(if (on) Color.WHITE else 0x1FFFFFFF); cornerRadius = dp(14).toFloat() }
            setOnClickListener { f() }
        }
        head.addView(chip("Today", !week) { if (week) { week = false; render() } })
        head.addView(chip("This week", week) { if (!week) { week = true; render() } }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        sc.addView(head)
        val total = d.screen.sumOf { it.ms }
        sc.addView(TextView(this).apply { text = if (d.screen.isEmpty()) "No app time yet." else "${dur(total)} across your top apps. Tap one for its settings."; textSize = 13f; setTextColor(0x8CFFFFFF.toInt()); setPadding(0, dp(4), 0, dp(4)) })
        val max = d.screen.maxOfOrNull { it.ms } ?: 0L
        d.screen.forEach { timeRow(sc, it, max, 0xFF5EEBFF.toInt()) }

        // Background
        val bgc = card()
        heading(bgc, "Busy in the background", "This week, apps that kept running while you weren't using them. These are the likeliest battery drains.")
        if (d.background.isEmpty()) bgc.addView(TextView(this).apply { text = "Nothing stands out."; textSize = 14f; setTextColor(0xB3FFFFFF.toInt()); setPadding(0, dp(6), 0, 0) })
        val bmax = d.background.maxOfOrNull { it.ms } ?: 0L
        d.background.forEach { timeRow(bgc, it, bmax, 0xFFF2B35B.toInt()) }

        // Not used
        val ic = card()
        heading(ic, "Not opened in 30 days", if (d.idle.isEmpty()) "You've used everything recently." else "${d.idle.size} apps, biggest first. Uninstall what you don't need.")
        d.idle.forEach { a ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(9)) }
            row.addView(icon(a.pkg), LinearLayout.LayoutParams(dp(34), dp(34)))
            val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
            mid.addView(TextView(this).apply { text = a.label; textSize = 15f; setTextColor(Color.WHITE); maxLines = 1 })
            val when_ = if (a.lastUsed > 0) "Last opened ${DateUtils.getRelativeTimeSpanString(a.lastUsed, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS)}" else "Not opened in 90 days"
            mid.addView(TextView(this).apply { text = if (a.bytes > 0) "$when_ · ${Formatter.formatShortFileSize(this@PhoneCareActivity, a.bytes)}" else when_; textSize = 12.5f; setTextColor(0x8CFFFFFF.toInt()) })
            row.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "Uninstall"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFFF8A80.toInt())
                background = GradientDrawable().apply { setColor(0x1FFF8A80); cornerRadius = dp(12).toFloat() }
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.pkg}"))) } catch (_: Exception) { openAppInfo(a.pkg) } }
            })
            ic.addView(row)
        }
    }
}
