package com.ranturk.foldlauncher

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import android.view.MotionEvent
import android.view.View
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

/** Shared look for the small status tiles: rounded gradient, icon in a soft circle, title and status. */
abstract class StatusTile(ctx: Context, private val iconRes: Int, private val title: String) : View(ctx) {
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = ctx.getDrawable(iconRes)?.mutate()
    protected val main = Handler(Looper.getMainLooper())

    abstract fun active(): Boolean
    abstract fun status(): String
    abstract fun colors(): IntArray
    abstract fun tap()

    /** Something small for the top-right corner: signal bars (0-4) for Wi‑Fi, a device count for Bluetooth. */
    open fun bars(): Int = -1
    open fun corner(): String? = null

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val i = 3 * d
        val r = tileRadius(this, w, h)
        val on = active()
        val rect = RectF(i, i, w - i, h - i)
        if (on) {
            // Rich colour with a soft light falling from the top-left corner.
            val cols = colors()
            p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, cols[0], cols[1], Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, r, r, p)
            p.shader = android.graphics.RadialGradient(rect.left + rect.width() * 0.2f, rect.top, rect.width() * 1.1f,
                0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, r, r, p)
        } else {
            // Frosted glass, like the rest of the home screen.
            p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, 0x40FFFFFF, 0x26FFFFFF, Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, r, r, p)
        }
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d
        p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, 0x59FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect.left + 0.5f * d, rect.top + 0.5f * d, rect.right - 0.5f * d, rect.bottom - 0.5f * d, r, r, p)
        p.shader = null; p.style = Paint.Style.FILL
        if (h > w * 1.15f) drawTall(c, w, h, d, on) else drawWide(c, w, h, d, on)
    }

    /** Lets a tile draw something around its icon (Wi‑Fi's radar ripple). */
    protected open fun drawBehindIcon(c: Canvas, cx: Float, cy: Float, ib: Float) {}

    private fun drawIcon(c: Canvas, cx: Float, cy: Float, ib: Float, on: Boolean) {
        val d = resources.displayMetrics.density
        drawBehindIcon(c, cx, cy, ib)
        if (on) {
            p.setShadowLayer(8 * d, 0f, 3 * d, 0x33000000)
            p.color = Color.WHITE
        } else p.color = 0x2EFFFFFF
        c.drawCircle(cx, cy, ib / 2, p)
        p.clearShadowLayer()
        val s = (ib * 0.5f).toInt()
        icon?.setTint(if (on) colors()[1] else Color.WHITE)
        icon?.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
        icon?.draw(c)
    }

    private fun drawCorner(c: Canvas, right: Float, top: Float, d: Float, on: Boolean) {
        val b = bars()
        if (b >= 0 && on) {
            val bw = 3.5f * d; val gap = 2.5f * d; val maxH = 14 * d
            for (k in 0 until 4) {
                val x = right - (4 - k) * (bw + gap) + gap
                val bh = maxH * (k + 1) / 4f
                p.color = if (k < b) Color.WHITE else 0x4DFFFFFF
                c.drawRoundRect(x, top + maxH - bh, x + bw, top + maxH, bw / 2, bw / 2, p)
            }
            return
        }
        val t = corner() ?: return
        p.textSize = 12 * d; p.typeface = Typeface.DEFAULT_BOLD
        val cw = maxOf(22 * d, p.measureText(t) + 14 * d)
        p.color = 0x33FFFFFF
        c.drawRoundRect(right - cw, top - 2 * d, right, top + 20 * d, 11 * d, 11 * d, p)
        p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER
        c.drawText(t, right - cw / 2, top + 9 * d - (p.descent() + p.ascent()) / 2, p)
    }

    /** Splits [text] into at most [max] lines that fit [width], ending with … if cut. */
    private fun wrap(text: String, width: Float, max: Int): List<String> {
        val out = ArrayList<String>()
        var rest = text
        while (rest.isNotEmpty() && out.size < max) {
            var n = p.breakText(rest, true, width, null).coerceAtLeast(1)
            if (n < rest.length) {
                val sp = rest.lastIndexOf(' ', n).let { if (it <= 0) rest.lastIndexOf(',', n) else it }
                if (sp > 0) n = sp + 1
            }
            var line = rest.substring(0, n).trim()
            rest = rest.substring(n).trimStart()
            if (out.size == max - 1 && rest.isNotEmpty()) {
                while (line.length > 1 && p.measureText("$line…") > width) line = line.dropLast(1)
                line = "$line…"; rest = ""
            }
            out += line
        }
        return out
    }

    /** Tall tile: icon up top, title and status (wrapping) along the bottom. */
    private fun drawTall(c: Canvas, w: Float, h: Float, d: Float, on: Boolean) {
        val pad = (w * 0.12f).coerceIn(12 * d, 18 * d)
        val ib = (w * 0.38f).coerceIn(34 * d, 48 * d)
        drawIcon(c, pad + ib / 2, pad + ib / 2, ib, on)
        drawCorner(c, w - pad, pad + ib / 2 - 7 * d, d, on)
        val tw = w - pad * 2
        p.textAlign = Paint.Align.LEFT
        val statusSize = (w * 0.105f).coerceIn(11.5f * d, 13.5f * d)
        p.typeface = Typeface.DEFAULT; p.textSize = statusSize
        val lines = wrap(status(), tw, 2)
        val lineH = statusSize * 1.28f
        var y = h - pad - (lines.size - 1) * lineH
        val statusTop = y
        p.color = if (on) 0xD9FFFFFF.toInt() else 0xA6FFFFFF.toInt()
        lines.forEach { c.drawText(it, pad, y, p); y += lineH }
        p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); p.textSize = (w * 0.13f).coerceIn(14 * d, 17 * d)
        p.color = Color.WHITE
        var t = title
        while (t.length > 2 && p.measureText(t) > tw) t = t.dropLast(1)
        c.drawText(t, pad, statusTop - lineH - 1 * d, p)
        p.typeface = Typeface.DEFAULT
    }

    /** Wide tile: icon on the left, title and status beside it. */
    private fun drawWide(c: Canvas, w: Float, h: Float, d: Float, on: Boolean) {
        val pad = 14 * d
        val ib = min(h * 0.5f, 42 * d)
        val cy = h / 2f
        drawIcon(c, pad + ib / 2, cy, ib, on)
        drawCorner(c, w - pad, pad, d, on)
        val tx = pad + ib + 12 * d
        val maxW = w - tx - pad - (if (bars() >= 0 || corner() != null) 26 * d else 0f)
        p.textAlign = Paint.Align.LEFT
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = min(16 * d, h * 0.2f)
        p.color = Color.WHITE
        c.drawText(title, tx, cy - 3 * d, p)
        p.typeface = Typeface.DEFAULT; p.textSize = min(13 * d, h * 0.17f)
        p.color = if (on) 0xD9FFFFFF.toInt() else 0xA6FFFFFF.toInt()
        c.drawText(wrap(status(), maxW, 1).firstOrNull() ?: "", tx, cy + p.textSize + 1 * d, p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                if (e.eventTime - e.downTime < 400) tap()
            }
        }
        return true
    }

    protected fun open(i: Intent) = try { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
}

/** Wi‑Fi: green with the network name when connected, grey when not. Tap opens the Wi‑Fi panel. */
class WifiTile(ctx: Context) : StatusTile(ctx, R.drawable.ic_wifi, "Wi‑Fi") {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
    private var connected = false
    private var ssid: String? = null
    private var bars = 4
    override fun bars() = if (connected) bars.coerceIn(0, 4) else -1

    private val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
            val info = caps.transportInfo as? WifiInfo
            val name = info?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != WifiManager.UNKNOWN_SSID.trim('<', '>') && !it.contains("unknown ssid") }
            val level = try { wm?.calculateSignalLevel(info?.rssi ?: -100) ?: 0 } catch (e: Exception) { 0 }
            val maxL = try { wm?.maxSignalLevel ?: 4 } catch (e: Exception) { 4 }
            main.post { connected = true; ssid = name; bars = if (info == null) 4 else (level * 4 + maxL / 2) / maxL.coerceAtLeast(1); invalidate() }
        }
        override fun onLost(n: Network) { main.post { connected = false; ssid = null; invalidate() } }
    }

    override fun active() = connected || try {
        cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (e: Exception) { false }
    override fun colors() = intArrayOf(0xFF34C77B.toInt(), 0xFF178A52.toInt())
    override fun status() = when {
        active() -> ssid ?: if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) "Connected · allow location to see the name" else "Connected"
        wm?.isWifiEnabled == false -> "Off"
        nearby.isNotEmpty() -> nearby.joinToString(" · ")
        else -> "Looking for networks…"
    }
    override fun corner() = if (!active() && nearby.isNotEmpty()) "${nearby.size}" else null

    // ---- Not connected: nearby networks and a soft radar ripple around the icon.
    private var nearby = listOf<String>()
    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { readScan() }
    }

    @Suppress("MissingPermission")
    private fun readScan() {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val list = try { wm?.scanResults.orEmpty() } catch (e: Exception) { emptyList() }
        val names = list.sortedByDescending { it.level }
            .mapNotNull { r -> (if (android.os.Build.VERSION.SDK_INT >= 33) r.wifiSsid?.toString() else @Suppress("DEPRECATION") r.SSID)
                ?.trim('"')?.takeIf { it.isNotBlank() && !it.startsWith("<") } }
            .distinct().take(4)
        main.post { if (names != nearby) { nearby = names; invalidate() } }
    }

    private val radar = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            // Only animate while you can see it; otherwise check back now and then.
            if (onScreen() && !active() && wm?.isWifiEnabled != false) { invalidate(); main.postDelayed(this, 33) } else main.postDelayed(this, 1500)
        }
    }

    private var lastScan = 0L
    private val rescan = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (onScreen() && !active() && wm?.isWifiEnabled != false && System.currentTimeMillis() - lastScan > 30_000) {
                lastScan = System.currentTimeMillis()
                @Suppress("DEPRECATION") try { wm?.startScan() } catch (_: Exception) {}
                readScan()
            }
            main.postDelayed(this, 15_000)
        }
    }

    override fun drawBehindIcon(c: Canvas, cx: Float, cy: Float, ib: Float) {
        if (active() || wm?.isWifiEnabled == false) return
        val t = (android.os.SystemClock.uptimeMillis() % 2400L) / 2400f
        for (k in 0 until 2) {
            val f = (t + k * 0.5f) % 1f
            val rad = ib / 2 * (1f + f * 0.9f)
            p.style = Paint.Style.STROKE; p.strokeWidth = resources.displayMetrics.density * 1.5f
            p.color = Color.WHITE; p.alpha = (110 * (1f - f)).toInt()
            c.drawCircle(cx, cy, rad, p)
        }
        p.style = Paint.Style.FILL; p.alpha = 255
    }
    override fun tap() = open(Intent(Settings.Panel.ACTION_WIFI))

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            cm?.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
        } catch (_: Exception) {
        }
        try { context.registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)) } catch (_: Exception) {}
        readScan()
        main.post(radar); main.post(rescan)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(radar); main.removeCallbacks(rescan)
        try { context.unregisterReceiver(scanReceiver) } catch (_: Exception) {}
        try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        super.onDetachedFromWindow()
    }
}

/** Bluetooth: blue with the connected devices' names, grey when nothing is connected. Tap opens Bluetooth settings. */
/**
 * Samsung's Auto Blocker. Android doesn't let other apps switch it, so the tile jumps straight to its
 * settings page (found on the phone itself, so it survives One UI updates), and shows on/off when the
 * phone exposes that state.
 */
class AutoBlockerTile(ctx: Context) : StatusTile(ctx, R.drawable.ic_lock, "Auto Blocker") {
    private var state: Boolean? = null

    private fun readState(): Boolean? {
        val cr = context.contentResolver
        for (key in listOf("auto_blocker_enabled", "auto_blocker", "maximum_protection_enabled")) {
            try { Settings.Secure.getString(cr, key)?.toIntOrNull()?.let { return it != 0 } } catch (_: Exception) {}
            try { Settings.Global.getString(cr, key)?.toIntOrNull()?.let { return it != 0 } } catch (_: Exception) {}
        }
        return null
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); state = readState(); invalidate() }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) { state = readState(); invalidate() } }

    override fun active() = state == true
    override fun status() = when (state) { true -> "On · tap to change"; false -> "Off · tap to change"; null -> "Tap to switch on or off" }
    override fun colors() = intArrayOf(0xFF3FBF8F.toInt(), 0xFF1E7F63.toInt())

    override fun tap() {
        val pm = context.packageManager
        // Look for Samsung's own Auto Blocker screen on this phone.
        val target = listOf("com.android.settings", "com.samsung.android.sm.devicesecurity", "com.samsung.android.lool", "com.samsung.android.securitysettings")
            .firstNotNullOfOrNull { pkg ->
                try {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities
                        ?.filter { it.exported && (it.name.contains("AutoBlocker", true) || it.name.contains("auto_blocker", true)) }
                        ?.minByOrNull { it.name.length }
                        ?.let { Intent().setClassName(pkg, it.name) }
                } catch (_: Exception) { null }
            }
        val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS)
        for (i in listOfNotNull(target, fallback)) {
            try { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
    }
}

class BluetoothTile(ctx: Context) : StatusTile(ctx, R.drawable.ic_bluetooth, "Bluetooth") {
    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var devices = listOf<String>()
    private val proxies = HashMap<Int, BluetoothProfile>()

    private fun allowed() = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { main.postDelayed({ refresh() }, 700) }
    }

    @Suppress("MissingPermission")
    private fun refresh() {
        if (!allowed() || adapter == null || !adapter.isEnabled) { devices = emptyList(); invalidate(); return }
        val names = LinkedHashSet<String>()
        proxies.values.forEach { pr -> try { pr.connectedDevices.forEach { names += it.alias ?: it.name ?: "Device" } } catch (_: Exception) {} }
        // Watches and other devices that aren't audio: ask each paired device directly.
        try {
            adapter.bondedDevices?.forEach { dev ->
                val on = try { dev.javaClass.getMethod("isConnected").invoke(dev) as? Boolean } catch (e: Exception) { null }
                if (on == true) names += dev.alias ?: dev.name ?: "Device"
            }
        } catch (_: Exception) {
        }
        devices = names.toList()
        invalidate()
    }

    override fun active() = devices.isNotEmpty()
    override fun corner() = if (devices.size > 1) "${devices.size}" else null
    override fun colors() = intArrayOf(0xFF4C9BFF.toInt(), 0xFF1F5FD6.toInt())
    override fun status() = when {
        !allowed() -> "Tap to allow"
        adapter?.isEnabled != true -> "Off"
        devices.isEmpty() -> "Not connected"
        else -> devices.joinToString(", ")
    }
    override fun tap() {
        if (!allowed()) { (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 77); return }
        open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        })
        if (allowed() && adapter != null) {
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { proxies[profile] = proxy; refresh() }
                override fun onServiceDisconnected(profile: Int) { proxies.remove(profile) }
            }
            listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, 22 /* LE audio */).forEach {
                try { adapter.getProfileProxy(context, listener, it) } catch (_: Exception) {}
            }
        }
        refresh()
    }

    override fun onDetachedFromWindow() {
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        proxies.forEach { (k, v) -> try { adapter?.closeProfileProxy(k, v) } catch (_: Exception) {} }
        proxies.clear()
        super.onDetachedFromWindow()
    }
}

/** Two soft white cards with the hour and minutes, weather range and date. Tap opens the Clock app. */
class FlipClockCard(ctx: Context, private val onTap: () -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val tick = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 1000L * (60 - (System.currentTimeMillis() / 1000 % 60)).coerceAtLeast(1)) }
    }

    private fun range(): String? = try {
        val o = org.json.JSONObject(Prefs.sp(context).getString("weather_json", null) ?: "")
        val d = o.getJSONObject("daily")
        "${Math.round(d.getJSONArray("temperature_2m_min").getDouble(0))} ~ ${Math.round(d.getJSONArray("temperature_2m_max").getDouble(0))}°"
    } catch (e: Exception) { null }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val gap = 10 * d
        val cw = (w - gap - 6 * d) / 2f
        val now = Calendar.getInstance()
        val h24 = DateFormat.is24HourFormat(context)
        val hh = DateFormat.format(if (h24) "HH" else "hh", now).toString()
        val mm = DateFormat.format("mm", now).toString()
        val tops = listOf(range() ?: "", DateFormat.format("EEEE, MMM d", now).toString())
        val labels = listOf("HOUR", "MIN")
        listOf(hh, mm).forEachIndexed { i, digits ->
            val l = 3 * d + i * (cw + gap)
            val rect = RectF(l, 3 * d, l + cw, h - 3 * d)
            val r = min(26 * d, cw * 0.18f)
            p.color = 0xF2EEF0F6.toInt()
            c.drawRoundRect(rect, r, r, p)
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT; p.textSize = min(13 * d, rect.height() * 0.09f); p.color = 0xFF2A2D33.toInt()
            c.drawText(tops[i], rect.centerX(), rect.top + rect.height() * 0.14f, p)
            p.typeface = bold; p.color = 0xFF1E2024.toInt()
            p.textSize = min(cw * 0.62f, rect.height() * 0.55f)
            c.drawText(digits, rect.centerX(), rect.centerY() - (p.descent() + p.ascent()) / 2 + rect.height() * 0.02f, p)
            p.typeface = Typeface.DEFAULT_BOLD; p.textSize = min(12 * d, rect.height() * 0.08f); p.color = 0xFF9AA0AA.toInt()
            c.drawText(labels[i], rect.centerX(), rect.bottom - rect.height() * 0.08f, p)
            if (i == 1 && !h24) {
                p.color = 0xFF2A2D33.toInt(); p.textAlign = Paint.Align.RIGHT
                c.drawText(DateFormat.format("a", now).toString().uppercase(), rect.right - 14 * d, rect.bottom - rect.height() * 0.08f, p)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> { animate().scaleX(1f).scaleY(1f).setDuration(160).start(); if (e.eventTime - e.downTime < 400) onTap() }
        }
        return true
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
}

/** A leather desk calendar: red header, big day number, this month's grid. Tap opens the Calendar app. */
class DeskCalendarCard(ctx: Context, private val onTap: () -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create("sans-serif-black", Typeface.NORMAL)

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val cal = Calendar.getInstance()
        // Leather frame with stitching
        val outer = RectF(3 * d, 3 * d, w - 3 * d, h - 3 * d)
        val r = min(30 * d, h * 0.16f)
        p.shader = LinearGradient(0f, 0f, 0f, h, 0xFF6B4A35.toInt(), 0xFF4A3223.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(outer, r, r, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.color = 0x66D8B48A
        p.pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f)
        val st = RectF(outer.left + 7 * d, outer.top + 7 * d, outer.right - 7 * d, outer.bottom - 7 * d)
        c.drawRoundRect(st, r - 6 * d, r - 6 * d, p)
        p.pathEffect = null; p.style = Paint.Style.FILL
        // Page
        val page = RectF(outer.left + 16 * d, outer.top + 20 * d, outer.right - 16 * d, outer.bottom - 16 * d)
        val pr = 14 * d
        p.color = 0xFFFBF3EA.toInt()
        c.drawRoundRect(page, pr, pr, p)
        val headH = page.height() * 0.24f
        c.save(); c.clipRect(page.left, page.top, page.right, page.top + headH)
        p.shader = LinearGradient(0f, page.top, 0f, page.top + headH, 0xFFE5534B.toInt(), 0xFFC63A31.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(page, pr, pr, p); p.shader = null
        c.restore()
        // Rings
        p.color = 0xFF8D9196.toInt()
        for (fx in listOf(0.18f, 0.82f)) {
            val x = page.left + page.width() * fx
            c.drawRoundRect(x - 4 * d, page.top - 12 * d, x + 4 * d, page.top + 14 * d, 4 * d, 4 * d, p)
        }
        // Header text
        p.color = Color.WHITE; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.LEFT
        p.textSize = min(15 * d, headH * 0.42f)
        val leftW = page.width() * 0.34f
        c.drawText(DateFormat.format("MMM, yyyy", cal).toString(), page.left + 14 * d, page.top + headH * 0.68f, p)
        val gridL = page.left + leftW
        val colW = (page.right - 10 * d - gridL) / 7f
        p.textAlign = Paint.Align.CENTER; p.textSize = min(11 * d, headH * 0.32f)
        "SMTWTFS".forEachIndexed { i, ch ->
            p.color = if (i == 0 || i == 6) 0xB3FFFFFF.toInt() else Color.WHITE
            c.drawText(ch.toString(), gridL + colW * (i + 0.5f), page.top + headH * 0.68f, p)
        }
        // Big day
        p.color = 0xFF2A2D33.toInt(); p.typeface = bold
        p.textSize = min(leftW * 0.6f, (page.height() - headH) * 0.62f)
        c.drawText(cal.get(Calendar.DAY_OF_MONTH).toString(), page.left + leftW / 2, page.top + headH + (page.height() - headH) / 2 - (p.descent() + p.ascent()) / 2, p)
        // Month grid
        val first = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        val start = first.get(Calendar.DAY_OF_WEEK) - 1
        val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val today = cal.get(Calendar.DAY_OF_MONTH)
        val rows = (start + days + 6) / 7
        val rowH = (page.height() - headH - 10 * d) / rows
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = min(12 * d, rowH * 0.55f)
        for (dd in 1..days) {
            val idx = start + dd - 1
            val x = gridL + colW * (idx % 7 + 0.5f)
            val y = page.top + headH + 6 * d + rowH * (idx / 7 + 0.5f)
            val ty = y - (p.descent() + p.ascent()) / 2
            if (dd == today) {
                p.color = 0xFFD9443B.toInt(); c.drawCircle(x, y, min(rowH, colW) * 0.46f, p)
                p.color = Color.WHITE
            } else p.color = if (idx % 7 == 0 || idx % 7 == 6) 0x998A6A55.toInt() else 0xFF7A5A45.toInt()
            c.drawText(dd.toString(), x, ty, p)
        }
        p.typeface = Typeface.DEFAULT
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            MotionEvent.ACTION_UP -> { animate().scaleX(1f).scaleY(1f).setDuration(160).start(); if (e.eventTime - e.downTime < 400) onTap() }
        }
        return true
    }
}

/**
 * The calm home you get after pinching out: barely-there glass cards with a big clock, the date and
 * weather, a small month calendar with what's up next, and the apps that have notifications.
 */
class CleanFace(
    ctx: Context, private val repo: AppRepository,
    private val onClock: () -> Unit, private val onCalendar: () -> Unit,
    private val onDouble: () -> Unit,
) : View(ctx) {
    private var pendingTap: Runnable? = null
    private var lastUp = 0L
    /** Opens the glass sliders; set by the launcher. */
    var onGlassSettings: (() -> Unit)? = null
    private val gearIcon by lazy { context.getDrawable(R.drawable.ic_settings)?.mutate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thin = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val cards = ArrayList<Pair<RectF, String>>()
    private val appHits = ArrayList<Pair<RectF, String>>()
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            if (System.currentTimeMillis() - loadedAt > 5 * 60_000) { loadEvents(); fetchWeather() }
            postDelayed(this, 1000L * (60 - (System.currentTimeMillis() / 1000 % 60)).coerceAtLeast(1))
        }
    }
    private val badgeListener: () -> Unit = { post { invalidate() } }

    private class Ev(val title: String, val begin: Long, val allDay: Boolean, val color: Int)
    private var events = listOf<Ev>()
    private var loadedAt = 0L

    private fun calAllowed() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun loadEvents() {
        loadedAt = System.currentTimeMillis()
        if (!calAllowed()) return
        val app = context.applicationContext
        Thread {
            val now = System.currentTimeMillis()
            val list = ArrayList<Ev>()
            try {
                val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                    android.content.ContentUris.appendId(it, now - 6 * 3600_000L)
                    android.content.ContentUris.appendId(it, now + 7 * 86_400_000L)
                }.build()
                app.contentResolver.query(uri, arrayOf("title", "begin", "end", "allDay", "displayColor"), "visible=1", null, "begin ASC")?.use { c ->
                    while (c.moveToNext() && list.size < 3) {
                        val end = c.getLong(2); val allDay = c.getInt(3) == 1
                        if (end < now) continue
                        list += Ev(c.getString(0) ?: "Event", c.getLong(1), allDay, c.getInt(4) or 0xFF000000.toInt())
                    }
                }
            } catch (_: Exception) {
            }
            post { events = list; invalidate() }
        }.start()
    }

    private data class Wx(val temp: Int, val text: String, val hi: Int, val lo: Int, val icon: Int)

    private fun weather(): Wx? = try {
        val o = org.json.JSONObject(Prefs.sp(context).getString("weather_json", null) ?: "")
        val dd = o.getJSONObject("daily")
        val cur = o.optJSONObject("current")
        val code = cur?.optInt("weather_code", -1) ?: -1
        val day = (cur?.optInt("is_day", 1) ?: 1) == 1
        val hi = Math.round(dd.getJSONArray("temperature_2m_max").optDouble(0)).toInt()
        val lo = Math.round(dd.getJSONArray("temperature_2m_min").optDouble(0)).toInt()
        Wx(cur?.optDouble("temperature_2m")?.takeIf { !it.isNaN() }?.let { Math.round(it).toInt() } ?: hi,
            when (code) {
                0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"; in 51..57 -> "Drizzle"
                in 61..67 -> "Rain"; in 71..77 -> "Snow"; in 80..82 -> "Showers"; 85, 86 -> "Snow showers"; in 95..99 -> "Thunderstorms"; else -> ""
            }, hi, lo,
            when (code) {
                0, 1 -> if (day) R.drawable.ic_sun else R.drawable.ic_moon
                in 51..67, in 80..82 -> R.drawable.ic_rain
                in 71..77, 85, 86 -> R.drawable.ic_snow
                in 95..99 -> R.drawable.ic_flash
                else -> R.drawable.ic_cloud
            })
    } catch (e: Exception) { null }

    /** Refreshes the shared weather if it's missing or more than half an hour old. */
    private fun fetchWeather() {
        val sp = Prefs.sp(context)
        val fresh = System.currentTimeMillis() - sp.getLong("weather_time", 0) < 30 * 60_000
        val hasCurrent = try { org.json.JSONObject(sp.getString("weather_json", null) ?: "").has("current") } catch (e: Exception) { false }
        if (fresh && hasCurrent) return
        var lat = sp.getFloat("weather_lat", Float.NaN); var lon = sp.getFloat("weather_lon", Float.NaN)
        // No saved spot yet: use the phone's last known location.
        val allowed = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (allowed) try {
            val lm = context.getSystemService(android.location.LocationManager::class.java)
            @Suppress("MissingPermission")
            val loc = listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.PASSIVE_PROVIDER, android.location.LocationManager.GPS_PROVIDER)
                .mapNotNull { pr -> try { lm?.getLastKnownLocation(pr) } catch (e: Exception) { null } }.maxByOrNull { it.time }
            if (loc != null) {
                lat = loc.latitude.toFloat(); lon = loc.longitude.toFloat()
                sp.edit().putFloat("weather_lat", lat).putFloat("weather_lon", lon).apply()
            }
        } catch (_: Exception) {
        }
        if (lat.isNaN() || lon.isNaN()) { needsLocation = !allowed; post { invalidate() }; return }
        needsLocation = false
        val unit = if (java.util.Locale.getDefault().country in setOf("US", "LR", "MM")) "fahrenheit" else "celsius"
        Thread {
            try {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min" +
                    "&temperature_unit=$unit&timezone=auto&forecast_days=1"
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 10000; conn.readTimeout = 10000
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                org.json.JSONObject(body)
                sp.edit().putString("weather_json", body).putLong("weather_time", System.currentTimeMillis()).apply()
                post { requestLayout(); invalidate() }
            } catch (_: Exception) {
            }
        }.start()
    }

    private var needsLocation = false

    /** Glass darkness from Settings (0 light smoke … 100 nearly black); 50 is the original look. */
    private fun glassTopAlpha(): Int {
        val g = Prefs.sp(context).getInt("clean_glass", 50).coerceIn(0, 100)
        return if (g <= 50) 8 + g * 63 / 50 else 71 + (g - 50) * 164 / 50
    }

    private fun glass(c: Canvas, r: RectF, d: Float) {
        val rr = 30 * d
        p.clearShadowLayer()
        val ta = glassTopAlpha(); val ba = min(255, ta + 21)
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, (ta shl 24) or 0x101420, (ba shl 24) or 0x0C0F18, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rr, rr, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = 0x38FFFFFF
        c.drawRoundRect(r, rr, rr, p)
        p.style = Paint.Style.FILL
    }

    private fun shadow(d: Float) = p.setShadowLayer(10 * d, 0f, 2 * d, 0x40000000)

    private fun caps(c: Canvas, t: String, x: Float, y: Float, d: Float) {
        p.typeface = medium; p.textSize = 11.5f * d; p.letterSpacing = 0.12f; p.color = 0xB3FFFFFF.toInt(); p.textAlign = Paint.Align.LEFT
        c.drawText(t, x, y, p)
        p.letterSpacing = 0f
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        cards.clear(); appHits.clear()
        val now = Calendar.getInstance()
        val wx = weather()
        val cw = min(w - 32 * d, 560 * d)
        val left = (w - cw) / 2
        val gap = 12 * d

        // ---- Clock, date, weather
        val timeSize = min(cw * 0.3f, 120 * d)
        val clockH = timeSize * 1.15f + 34 * d + 70 * d + 36 * d
        val clock = RectF(left, 0f, left + cw, clockH)
        glass(c, clock, d); cards += clock to "clock"
        shadow(d)
        val cx = clock.centerX()
        p.textAlign = Paint.Align.CENTER; p.color = Color.WHITE; p.typeface = thin; p.textSize = timeSize
        val tTop = clock.top + 22 * d
        c.drawText(DateFormat.format(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", now).toString(), cx, tTop - p.ascent() * 0.86f, p)
        val dateY = tTop + timeSize * 1.02f + 10 * d
        p.typeface = light; p.textSize = 19 * d; p.color = 0xE6FFFFFF.toInt()
        c.drawText(DateFormat.format("EEEE, MMMM d", now).toString(), cx, dateY, p)
        if (wx != null) {
            val y = dateY + 22 * d
            p.clearShadowLayer(); p.color = 0x24FFFFFF
            c.drawRect(cx - cw * 0.3f, y, cx + cw * 0.3f, y + 1 * d, p)
            shadow(d)
            val rowY = y + 38 * d
            val tempTxt = "${wx.temp}°"
            p.typeface = light; p.textSize = 34 * d
            val tempW = p.measureText(tempTxt)
            p.textSize = 15 * d
            val sub = listOf(wx.text, "H ${wx.hi}°  L ${wx.lo}°").filter { it.isNotBlank() }
            val subW = sub.maxOf { p.measureText(it) }
            val ic = 30 * d
            var x = cx - (ic + 12 * d + tempW + 16 * d + subW) / 2
            context.getDrawable(wx.icon)?.mutate()?.let {
                it.setTint(Color.WHITE)
                it.setBounds(x.toInt(), (rowY - ic / 2).toInt(), (x + ic).toInt(), (rowY + ic / 2).toInt())
                it.draw(c)
            }
            x += ic + 12 * d
            p.textAlign = Paint.Align.LEFT; p.color = Color.WHITE; p.textSize = 34 * d
            c.drawText(tempTxt, x, rowY - (p.descent() + p.ascent()) / 2, p)
            x += tempW + 16 * d
            p.textSize = 15 * d; p.color = 0xCCFFFFFF.toInt()
            if (sub.size == 1) c.drawText(sub[0], x, rowY - (p.descent() + p.ascent()) / 2, p)
            else sub.forEachIndexed { i, s -> c.drawText(s, x, rowY - 4 * d + i * 20 * d, p) }
        } else {
            val y = dateY + 22 * d
            p.clearShadowLayer(); p.color = 0x24FFFFFF
            c.drawRect(cx - cw * 0.3f, y, cx + cw * 0.3f, y + 1 * d, p)
            shadow(d)
            p.typeface = light; p.textSize = 16 * d; p.color = 0xCCFFFFFF.toInt(); p.textAlign = Paint.Align.CENTER
            c.drawText(if (needsLocation) "Tap to show the weather" else "Loading weather…", cx, y + 38 * d - (p.descent() + p.ascent()) / 2, p)
            cards += RectF(clock.left, y, clock.right, clock.bottom) to "weather"
        }
        var y = clock.bottom + gap

        // ---- Month and up next
        val rowH = 186 * d
        if (y + rowH <= h) {
            val half = (cw - gap) / 2
            val mon = RectF(left, y, left + half, y + rowH)
            val next = RectF(left + half + gap, y, left + cw, y + rowH)
            glass(c, mon, d); glass(c, next, d)
            cards += mon to "calendar"; cards += next to "calendar"
            val pad = 16 * d
            // Month
            caps(c, DateFormat.format("MMMM", now).toString().uppercase(), mon.left + pad, mon.top + pad + 10 * d, d)
            val gl = mon.left + pad * 0.6f; val gw = mon.width() - pad * 1.2f
            val colW = gw / 7
            val first = (now.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
            val start = first.get(Calendar.DAY_OF_WEEK) - 1
            val days = now.getActualMaximum(Calendar.DAY_OF_MONTH)
            val today = now.get(Calendar.DAY_OF_MONTH)
            val weeks = (start + days + 6) / 7
            val gridTop = mon.top + pad + 26 * d
            val cellH = (mon.bottom - pad * 0.7f - gridTop) / (weeks + 1)
            p.textAlign = Paint.Align.CENTER; p.typeface = medium; p.textSize = min(10.5f * d, cellH * 0.55f)
            p.color = 0x80FFFFFF.toInt()
            "SMTWTFS".forEachIndexed { i, ch -> c.drawText(ch.toString(), gl + colW * (i + 0.5f), gridTop + cellH * 0.5f - (p.descent() + p.ascent()) / 2, p) }
            p.typeface = Typeface.DEFAULT; p.textSize = min(11.5f * d, cellH * 0.58f)
            for (dd in 1..days) {
                val idx = start + dd - 1
                val dx = gl + colW * (idx % 7 + 0.5f)
                val dy = gridTop + cellH * (idx / 7 + 1.5f)
                if (dd == today) {
                    p.color = Color.WHITE; c.drawCircle(dx, dy, min(colW, cellH) * 0.48f, p)
                    p.color = 0xFF1E2024.toInt(); p.typeface = Typeface.DEFAULT_BOLD
                } else { p.color = if (dd < today) 0x66FFFFFF else 0xE6FFFFFF.toInt(); p.typeface = Typeface.DEFAULT }
                c.drawText("$dd", dx, dy - (p.descent() + p.ascent()) / 2, p)
            }
            // Up next
            caps(c, "UP NEXT", next.left + pad, next.top + pad + 10 * d, d)
            var ey = next.top + pad + 30 * d
            val tw = next.width() - pad * 2 - 12 * d
            if (!calAllowed() || events.isEmpty()) {
                p.typeface = light; p.textSize = 15 * d; p.color = 0xCCFFFFFF.toInt(); p.textAlign = Paint.Align.LEFT
                c.drawText(if (!calAllowed()) "Tap to show events" else "Nothing scheduled", next.left + pad, ey + 18 * d, p)
            } else events.forEach { ev ->
                if (ey + 40 * d > next.bottom - pad * 0.5f) return@forEach
                p.color = ev.color
                c.drawRoundRect(next.left + pad, ey, next.left + pad + 4 * d, ey + 38 * d, 2 * d, 2 * d, p)
                p.textAlign = Paint.Align.LEFT; p.typeface = medium; p.textSize = 14.5f * d; p.color = Color.WHITE
                var t = ev.title
                while (t.length > 2 && p.measureText(t) > tw) t = t.dropLast(2) + "…"
                c.drawText(t, next.left + pad + 12 * d, ey + 15 * d, p)
                val evCal = Calendar.getInstance().apply { timeInMillis = ev.begin }
                val sameDay = evCal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) && evCal.get(Calendar.YEAR) == now.get(Calendar.YEAR)
                val dayTxt = if (sameDay) "Today" else DateFormat.format("EEE", evCal).toString()
                val whenTxt = if (ev.allDay) "$dayTxt · All day" else "$dayTxt · " + DateFormat.getTimeFormat(context).format(evCal.time)
                p.typeface = light; p.textSize = 12.5f * d; p.color = 0xB3FFFFFF.toInt()
                c.drawText(whenTxt, next.left + pad + 12 * d, ey + 33 * d, p)
                ey += 48 * d
            }
            y = mon.bottom + gap
        }

        // ---- Apps with notifications
        val icon = 42 * d
        val nh = icon + 58 * d
        if (y + nh <= h) {
            val box = RectF(left, y, left + cw, y + nh)
            notifBox.set(box)
            glass(c, box, d)
            y = box.bottom + gap
            gooDrawn = false
            if (preview != null && open > 0f) {
                // The whole panel turns to the same liquid as the card above it.
                p.clearShadowLayer()
                if (!drawLiquidBody(c, d)) {
                    p.color = LIQUID; p.alpha = (0xE6 * open.coerceIn(0f, 1f)).toInt()
                    c.drawRoundRect(box, 30 * d, 30 * d, p); p.alpha = 255
                }
            }
            val pad = 16 * d
            val pkgs = Badges.activePackages().mapNotNull { pkg -> repo.apps.keys.firstOrNull { it.startsWith("$pkg/") } }
            caps(c, "NOTIFICATIONS", box.left + pad, box.top + pad + 10 * d, d)
            if (pkgs.isEmpty()) {
                p.typeface = light; p.textSize = 15 * d; p.color = 0xCCFFFFFF.toInt(); p.textAlign = Paint.Align.LEFT
                c.drawText("You're all caught up", box.left + pad, box.top + pad + 46 * d, p)
            } else {
                val ig = 14 * d
                val fit = ((cw - pad * 2 + ig) / (icon + ig)).toInt().coerceAtLeast(1)
                pkgs.take(fit).forEachIndexed { i, k ->
                    val x = box.left + pad + i * (icon + ig)
                    val top = box.top + pad + 24 * d
                    // The app being previewed lifts up slightly.
                    val lift = if (k == target) 0.14f * open.coerceIn(0f, 1f) else 0f
                    val g = icon * lift / 2
                    repo.icon(k)?.let { it.setBounds((x - g).toInt(), (top - g * 1.6f).toInt(), (x + icon + g).toInt(), (top + icon + g * 0.4f).toInt()); it.draw(c) }
                    BadgeArt.draw(c, context, x + icon + 4 * d + g, top - 4 * d - g * 1.6f, 17 * d, Badges.countFor(listOf(k)))
                    appHits += RectF(x, top, x + icon, top + icon) to k
                }
            }
        }
        p.clearShadowLayer()
        // ---- Frosted gear, bottom-left: opens just the glass settings.
        val gs = 46 * d
        if (onGlassSettings != null && y + gs <= h) {
            val g = RectF(left, y, left + gs, y + gs)
            drawFrostedGear(c, g, d)
            cards += RectF(g.left - 8 * d, g.top - 8 * d, g.right + 8 * d, g.bottom + 8 * d) to "glass"
        }
        if (gooDrawn) drawPreviewContent(c, d) else drawPreview(c, d)
    }

    private fun drawFrostedGear(c: Canvas, g: RectF, d: Float) {
        val r = g.width() / 2
        val ta = glassTopAlpha()
        p.shader = LinearGradient(0f, g.top, 0f, g.bottom, (min(255, ta + 10) shl 24) or 0x161A26, (min(255, ta + 30) shl 24) or 0x0C0F18, Shader.TileMode.CLAMP)
        c.drawCircle(g.centerX(), g.centerY(), r, p)
        // Milky sheen across the top half, like frosted glass catching light.
        p.shader = LinearGradient(0f, g.top, 0f, g.centerY(), 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(g.centerX(), g.centerY(), r, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = 0x4DFFFFFF
        c.drawCircle(g.centerX(), g.centerY(), r - 0.5f * d, p)
        p.style = Paint.Style.FILL
        val ic = r * 0.95f
        gearIcon?.let {
            it.setTint(0xE6FFFFFF.toInt())
            it.setBounds((g.centerX() - ic / 2).toInt(), (g.centerY() - ic / 2).toInt(), (g.centerX() + ic / 2).toInt(), (g.centerY() + ic / 2).toInt())
            it.draw(c)
        }
    }

    // ---------------------------------------------------------------- Notification preview
    // Pressing an app turns the notifications panel into liquid: a card wells up out of the panel
    // through a soft neck that follows your finger on a spring, stretching and bulging as you slide.
    private val LIQUID = 0xFF1A1C24.toInt()
    private val notifBox = RectF()
    private var preview: String? = null          // app whose notifications are showing
    private var target: String? = null           // app under the finger
    private var prevKey: String? = null          // the one fading out
    private var fadeT = 1f
    private var open = 0f                        // 0 = all inside the panel, 1 = fully welled up
    private var pressedApp: String? = null
    private var downX = 0f; private var downY = 0f
    private val showPreviewRunnable = Runnable { pressedApp?.let { openPreview(it) } }

    // Spring state (px, px/s). Everything is physics, so the liquid never moves on a fixed timeline.
    private var openV = 0f; private var openTarget = 0f
    private val CHAIN = 7                                  // drops forming the neck, panel (0) to card (last)
    private val chainX = FloatArray(CHAIN); private val chainV = FloatArray(CHAIN)
    private var neckX = 0f; private var neckV = 0f; private var fingerX = 0f
    private var cardL = 0f; private var cardLV = 0f; private var cardR = 0f; private var cardRV = 0f
    private var edgesReady = false
    private var cardH = 0f; private var cardHV = 0f
    private var ripple = 0f
    // Glass wobble: the card's top/bottom edges, its sides, and the panel's top edge all ring like struck glass.
    private val cardTop = JellyEdge(17); private val cardBot = JellyEdge(17); private val panelTop = JellyEdge(17)
    private var sideL = 0f; private var sideLV = 0f; private var sideR = 0f; private var sideRV = 0f
    private var overCard = false; private var overX = 0f; private var overY = 0f
    private var armT = 0f                                  // 0..1 glow while the finger rests on the card
    private val noteHits = ArrayList<Pair<RectF, NotifStore.Note>>()
    // Swiping a single notification sideways on the card dismisses just that one.
    private val dismissedKeys = HashSet<String>()
    private var swipeNote: NotifStore.Note? = null
    private var swipeX0 = 0f
    private var swipeDx = 0f
    private var dismissedThisTouch = false
    private fun liveNotes(k: String) = NotifStore.byPkg[k.substringBefore('/')].orEmpty().filter { it.key !in dismissedKeys }

    private var swipeLift = 0f
    // Recent finger positions, to spot a quick upward flick.
    private val flickT = LongArray(8); private val flickY = FloatArray(8); private val flickRow = arrayOfNulls<NotifStore.Note>(8)
    private var flickN = 0
    // After a dismissal the rows below glide up into the gap.
    private var reflowFrom = -1
    private var reflowH = 0f
    private var reflowT = 0f
    private var reflowAnim: android.animation.ValueAnimator? = null

    /**
     * Resting a finger on a notification picks it (it lights up softly). A quick flick upward from there
     * sends that one away; so does a long swipe sideways. Slow movement only changes which row is
     * picked, so with several notifications you can choose exactly which one goes.
     */
    private fun trackSwipe(x: Float, y: Float) {
        val d = resources.displayMetrics.density
        val now = android.os.SystemClock.uptimeMillis()
        val onRow = if (y >= cardBox.top) noteHits.firstOrNull { it.first.contains(x, y) }?.second else null
        if (onRow != null && onRow !== swipeNote) { swipeNote = onRow; swipeX0 = x; swipeDx = 0f }
        val i = flickN % 8
        flickT[i] = now; flickY[i] = y; flickRow[i] = onRow ?: swipeNote; flickN++
        // Flick: moved up more than 36dp within the last 160ms.
        var from = -1
        for (k in 1..minOf(7, flickN - 1)) {
            val j = (flickN - 1 - k) % 8
            if (now - flickT[j] > 160) break
            from = j
        }
        if (from >= 0 && flickY[from] - y > 36 * d) {
            val row = flickRow[from]
            if (row != null && row.key !in dismissedKeys) {
                flickN = 0
                dismissNote(row); return
            }
        }
        if (onRow != null) {
            val raw = x - swipeX0
            swipeDx = raw * 0.6f
            if (kotlin.math.abs(raw) > 190 * d) { dismissNote(onRow); return }
        } else swipeDx *= 0.8f
        invalidate()
    }

    private fun dismissNote(row: NotifStore.Note) {
        val idx = noteHits.indexOfFirst { it.second === row }
        val h = noteHits.getOrNull(idx)?.first?.height() ?: 0f
        dismissedKeys += row.key
        BadgeService.dismiss(row.key)
        dismissedThisTouch = true
        swipeNote = null; swipeDx = 0f; swipeLift = 0f
        if (idx >= 0 && h > 0f) {
            reflowFrom = idx; reflowH = h
            reflowAnim?.cancel()
            reflowAnim = android.animation.ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 380; interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { reflowT = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        kickJelly(0.7f)
        invalidate()
    }

    /**
     * A drop touching water: a dip right where the neck meets each surface, which then travels outward
     * along the edge as a ripple (the edge springs pass it from point to point) and rings down.
     */
    private fun kickJelly(strength: Float) {
        val d = resources.displayMetrics.density
        val v = 850 * d * strength
        val w = (cardR - cardL).coerceAtLeast(1f)
        val pw = notifBox.width().coerceAtLeast(1f)
        fun bump(x: Float, c: Float, s: Float) = kotlin.math.exp(-((x - c) / s).let { it * it })
        val neck = chainX[CHAIN - 1]
        cardBot.kick { i -> -v * bump(cardL + w * i / (cardBot.n - 1f), neck, 34 * d) }
        panelTop.kick { i -> -v * 0.8f * bump(notifBox.left + pw * i / (panelTop.n - 1f), chainX[0], 34 * d) }
        // The far surface of the card answers faintly, a beat behind, through the body.
        cardTop.kick { i -> v * 0.25f * bump(cardL + w * i / (cardTop.n - 1f), neck, 60 * d) }
    }

    /** Opens the notification under the finger (or the newest one) the way the shade would. */
    private fun openNotification(x: Float, y: Float) {
        val k = preview ?: return
        val note = noteHits.firstOrNull { it.first.contains(x, y) }?.second
            ?: liveNotes(k).firstOrNull()
        performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        val pi = note?.content
        if (pi == null || !sendPending(context, pi)) repo.launch(k, this)
    }
    private var lastFrame = 0L
    private var liqT = 0f
    private val frame = object : Runnable {
        override fun run() {
            if (preview == null) return
            val now = System.nanoTime()
            val dt = ((now - lastFrame) / 1e9f).coerceIn(0.001f, 0.025f)
            lastFrame = now
            // Opening wells up with a soft wobble; closing drains back quickly without bouncing.
            val (ko, zo) = if (openTarget > 0f) 115f to 0.5f else 230f to 1f
            openV += (ko * (openTarget - open) - 2f * zo * kotlin.math.sqrt(ko) * openV) * dt
            open += openV * dt
            if (openTarget == 0f && open < 0.012f && kotlin.math.abs(openV) < 0.4f) {
                open = 0f; openV = 0f; preview = null; target = null; prevKey = null; edgesReady = false; invalidate(); return
            }
            // The neck is a chain of drops: the bottom one chases the finger, each one above chases the one below,
            // so the stream bends and trails behind a slide and then settles upright.
            for (i in 0 until CHAIN) {
                val goal = if (i == 0) fingerX else chainX[i - 1]
                val k = if (i == 0) 340f else 170f
                val damp = if (i == 0) 32f else 11f
                chainV[i] += (k * (goal - chainX[i]) - damp * chainV[i]) * dt
                chainX[i] += chainV[i] * dt
            }
            neckX = chainX[CHAIN - 1]; neckV = chainV[CHAIN - 1]
            // Card edges on their own springs: the card leans, sloshes and stretches as the neck pulls it.
            val (tl, tr) = cardTargets()
            if (!edgesReady) { cardL = tl; cardR = tr; cardLV = 0f; cardRV = 0f; edgesReady = true }
            cardLV += (150f * (tl - cardL) - 13f * cardLV) * dt; cardL += cardLV * dt
            cardRV += (150f * (tr - cardR) - 13f * cardRV) * dt; cardR += cardRV * dt
            val tH = preview?.let { notesHeight(it) } ?: cardH
            cardHV += (140f * (tH - cardH) - 16f * cardHV) * dt; cardH += cardHV * dt
            ripple *= (1f - 5f * dt).coerceAtLeast(0f)
            armT += ((if (overCard) 1f else 0f) - armT) * (1f - kotlin.math.exp(-12f * dt))
            // Glass edges, in small sub-steps so the stiff springs stay stable.
            run {
                val d = resources.displayMetrics.density
                val fade = open.coerceIn(0f, 1f)
                val w = (cardR - cardL).coerceAtLeast(1f)
                val pw = notifBox.width().coerceAtLeast(1f)
                val neckTop = chainX[CHAIN - 1]
                val neckSpeed = kotlin.math.abs(chainV[CHAIN - 1])
                fun bump(pos: Float, center: Float, width: Float) = kotlin.math.exp(-((pos - center) / width).let { it * it })
                val kE = 260f; val tE = 2400f; val dE = 5f
                liqT += dt
                // A slow travelling swell so the glass is never quite still, like water's surface.
                fun idle(i: Int, n: Int, phase: Float) =
                    kE * 5 * d * fade * kotlin.math.sin((i / (n - 1f)) * 7.5f - liqT * 3.4f + phase)
                val sub = 6; val sdt = dt / sub
                repeat(sub) {
                    // The neck tugs the card's underside down into a dimple and pulls the panel's top up toward it.
                    cardBot.step(sdt, kE, tE, dE) { i ->
                        val x = cardL + w * i / (cardBot.n - 1f)
                        kE * (14 * d + (neckSpeed * 0.008f).coerceAtMost(10 * d)) * fade * bump(x, neckTop, 40 * d) + idle(i, cardBot.n, 0f)
                    }
                    panelTop.step(sdt, kE, tE, dE) { i ->
                        val x = notifBox.left + pw * i / (panelTop.n - 1f)
                        kE * (12 * d + (kotlin.math.abs(chainV[0]) * 0.007f).coerceAtMost(9 * d)) * fade * bump(x, chainX[0], 40 * d) + idle(i, panelTop.n, 2.1f) * 0.8f
                    }
                    // Resting a finger on the card swells it gently toward the finger.
                    cardTop.step(sdt, kE, tE, dE) { i -> kE * 3 * d * armT * bump(cardL + w * i / (cardTop.n - 1f), fingerX, 120 * d) + idle(i, cardTop.n, 1.0f) }
                }
                val tl = (-cardLV * 0.03f).coerceIn(-14 * d, 14 * d) + 3 * d * armT + 3 * d * fade * kotlin.math.sin(liqT * 2.3f)
                val tr = (cardRV * 0.03f).coerceIn(-14 * d, 14 * d) + 3 * d * armT + 3 * d * fade * kotlin.math.sin(liqT * 2.0f + 1.7f)
                sideLV += (300f * (tl - sideL) - 9f * sideLV) * dt; sideL += sideLV * dt
                sideRV += (300f * (tr - sideR) - 9f * sideRV) * dt; sideR += sideRV * dt
            }
            invalidate()
            val moving = chainV.any { kotlin.math.abs(it) > 2f } || kotlin.math.abs(fingerX - chainX[0]) > 0.5f ||
                kotlin.math.abs(cardHV) > 2f || kotlin.math.abs(cardLV) > 2f || kotlin.math.abs(cardRV) > 2f ||
                ripple > 0.01f || kotlin.math.abs(openTarget - open) > 0.002f || kotlin.math.abs(openV) > 0.02f ||
                cardTop.vel.any { kotlin.math.abs(it) > 3f } || cardBot.vel.any { kotlin.math.abs(it) > 3f } || panelTop.vel.any { kotlin.math.abs(it) > 3f } ||
                kotlin.math.abs(sideLV) > 2f || kotlin.math.abs(sideRV) > 2f || kotlin.math.abs((if (overCard) 1f else 0f) - armT) > 0.01f
            // Launcher went away (app opened, screen off): drop the bubble without animating.
            if (!onScreen()) { open = 0f; openV = 0f; openTarget = 0f; preview = null; target = null; prevKey = null; edgesReady = false; sticky = false; return }
            if (moving) postOnAnimation(this) else postOnAnimationDelayed(this, 50)
        }
    }

    /** Where the card's edges want to be: grown out of the neck, leaning toward where the neck is being pulled. */
    private fun cardTargets(): Pair<Float, Float> {
        val d = resources.displayMetrics.density
        val o = open.coerceAtLeast(0f)
        val spread = (o * 1.2f - 0.08f).coerceIn(0f, 1f)
        val top = chainX[CHAIN - 1]
        val lean = ((top - fingerX) * 0.3f).coerceIn(-18 * d, 18 * d)
        val stretch = (kotlin.math.abs(chainV[CHAIN - 1]) * 0.012f).coerceAtMost(14 * d)
        val half0 = 30 * d
        // The full card never leaves the panel's footprint by more than the slosh, so it can't run off screen.
        val fullL = notifBox.left + lean - stretch; val fullR = notifBox.right + lean + stretch
        return (top - half0 + (fullL - (top - half0)) * spread) to (top + half0 + (fullR - (top + half0)) * spread)
    }

    private fun iconRect(k: String) = appHits.firstOrNull { it.second == k }?.first

    /** Height the card needs for this app's notifications. */
    private fun notesHeight(k: String): Float {
        val d = resources.displayMetrics.density
        val pad = 18 * d
        val tw = min(width - 32 * d, 560 * d) - pad * 2
        val notes = liveNotes(k)
        var hgt = pad + 26 * d + 14 * d
        if (notes.isEmpty()) hgt += 30 * d
        p.textSize = 14 * d; p.typeface = light
        notes.take(3).forEach { n -> hgt += 34 * d + wrapText(n.text, tw, if (notes.size == 1) 4 else 2).size * 19 * d + 12 * d }
        return (hgt + pad * 0.4f).coerceIn(110 * d, 320 * d)
    }

    private fun openPreview(k: String) {
        val r = iconRect(k) ?: return
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        if (preview == null) {
            cardTop.reset(); cardBot.reset(); panelTop.reset(); contactKicked = false; sideL = 0f; sideLV = 0f; sideR = 0f; sideRV = 0f; armT = 0f; overCard = false
            val sx = r.centerX().coerceIn(notifBox.left + 44 * resources.displayMetrics.density, notifBox.right - 44 * resources.displayMetrics.density)
            chainX.fill(sx); chainV.fill(0f); neckX = sx; neckV = 0f
            cardH = notesHeight(k) * 0.7f; cardHV = 0f; edgesReady = false; open = 0f; openV = 0f
        }
        fingerX = r.centerX().coerceIn(notifBox.left + 44 * resources.displayMetrics.density, notifBox.right - 44 * resources.displayMetrics.density)
        preview = k; target = k; prevKey = null; fadeT = 1f
        openTarget = 1f
        lastFrame = System.nanoTime(); removeCallbacks(frame); postOnAnimation(frame)
    }

    /** Finger moved along the row: the neck chases it; crossing onto another app swaps the content. */
    private fun followFinger(x: Float) {
        if (preview == null) return
        val first = appHits.firstOrNull()?.first ?: return
        val last = appHits.last().first
        fingerX = x.coerceIn(first.left, last.right).coerceIn(notifBox.left + 44 * resources.displayMetrics.density, notifBox.right - 44 * resources.displayMetrics.density)
        val k = nearestApp(x) ?: return
        if (k == target) return
        target = k
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        ripple = 1f
        kickJelly(0.6f)
        prevKey = preview; preview = k
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260; interpolator = android.view.animation.DecelerateInterpolator(1.4f)
            addUpdateListener { fadeT = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** The bubble stays up after a tap (or a hold without sliding) until you tap away. */
    private var sticky = false
        set(v) { field = v; removeCallbacks(stickyClose); if (v) postDelayed(stickyClose, 15_000) }
    private var stickyOnCard = false
    /** A bubble left up on its own closes after a while, so its animation doesn't run forever. */
    private val stickyClose = Runnable { if (sticky) closePreview() }

    /** Closes the notification bubble if it's up (back button, leaving home). */
    fun dismissPreview(): Boolean { if (preview == null) return false; closePreview(); return true }

    private fun closePreview() {
        sticky = false
        if (preview == null) return
        openTarget = 0f
        lastFrame = System.nanoTime(); removeCallbacks(frame); postOnAnimation(frame)
    }

    // ---------------------------------------------------------------- The liquid itself
    // Card, neck drops and panel are drawn as plain white shapes into their own layer, blurred, then
    // re-sharpened with a steep alpha curve. Wherever shapes come close their blur overlaps and they
    // melt into one smooth body (a "metaball"), so every join is a real fillet, never a corner.
    // Lit like a water drop: an opaque, lighter body with a soft shadow beneath, a bright rim
    // just inside the edge (brightest on top, where the light hits), and a couple of specular glints.
    private val shapesNode = android.graphics.RenderNode("liquid-shapes")
    private var bodyNode: android.graphics.RenderNode? = null      // solid white body (the mask)
    private var innerNode: android.graphics.RenderNode? = null     // the body shrunk a few px (cut out to leave a rim)
    private var shadowNode: android.graphics.RenderNode? = null    // soft black shadow of the body
    private var gooDensity = 0f
    private var gooDrawn = false
    private val gooPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardBox = RectF()
    private val PREVIEW_GAP_DP = 54f
    private val DROP_TOP = 0xFF566074.toInt()      // lighter slate-blue, like water catching sky
    private val DROP_BOTTOM = 0xFF363D4C.toInt()
    private var contactKicked = false
    /** The view that paints the wallpaper; blurred behind the liquid for a frosted look. */
    var backdrop: View? = null
    private var frostNode: android.graphics.RenderNode? = null
    private val locB = IntArray(2); private val locM = IntArray(2)

    /** Fills the current layer (masked by the body, via SRC_IN in [layerPaint]) with the blurred backdrop. */
    private fun drawFrost(c: Canvas, bounds: RectF, top: Int, bottom: Int, d: Float): Boolean {
        val bd = backdrop ?: return false
        if (bd.width == 0 || !bd.isAttachedToWindow) return false
        val fn = frostNode ?: android.graphics.RenderNode("liquid-frost").apply {
            val sat = android.graphics.ColorMatrix().apply { setSaturation(1.4f) }
            setRenderEffect(android.graphics.RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(sat),
                android.graphics.RenderEffect.createBlurEffect(34 * d, 34 * d, Shader.TileMode.CLAMP)))
        }.also { frostNode = it }
        bd.getLocationInWindow(locB); getLocationInWindow(locM)
        fn.setPosition(0, top, width, bottom)
        val r = fn.beginRecording()
        r.translate((locB[0] - locM[0]).toFloat(), (locB[1] - locM[1] - top).toFloat())
        bd.draw(r)
        fn.endRecording()
        val l = c.saveLayer(bounds, layerPaint)
        c.drawRenderNode(fn)
        c.restoreToCount(l)
        return true
    }

    private fun threshold(cut: Float, white: Boolean = true): android.graphics.ColorMatrixColorFilter {
        val k = 26f
        val v = if (white) 255f else 0f
        return android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
            0f, 0f, 0f, 0f, v, 0f, 0f, 0f, 0f, v, 0f, 0f, 0f, 0f, v,
            0f, 0f, 0f, k, 255f * 0.5f - 255f * cut * k)))
    }

    private fun ensureGoo(d: Float) {
        if (bodyNode != null && gooDensity == d) return
        val blur = android.graphics.RenderEffect.createBlurEffect(13 * d, 13 * d, Shader.TileMode.DECAL)
        bodyNode = android.graphics.RenderNode("liquid-body").apply {
            setRenderEffect(android.graphics.RenderEffect.createColorFilterEffect(threshold(0.5f), blur))
        }
        innerNode = android.graphics.RenderNode("liquid-inner").apply {
            setRenderEffect(android.graphics.RenderEffect.createColorFilterEffect(threshold(0.66f),
                android.graphics.RenderEffect.createBlurEffect(13 * d, 13 * d, Shader.TileMode.DECAL)))
        }
        // Shadow = the body, blurred again and turned into translucent black.
        val black = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.3f, 0f)))
        val bodyFx = android.graphics.RenderEffect.createColorFilterEffect(threshold(0.5f),
            android.graphics.RenderEffect.createBlurEffect(13 * d, 13 * d, Shader.TileMode.DECAL))
        shadowNode = android.graphics.RenderNode("liquid-shadow").apply {
            setRenderEffect(android.graphics.RenderEffect.createColorFilterEffect(black,
                android.graphics.RenderEffect.createBlurEffect(16 * d, 16 * d, bodyFx, Shader.TileMode.DECAL)))
        }
        gooDensity = d
    }

    /** Works out the card's rectangle for this frame into [cardBox]. */
    private fun layoutCard(d: Float) {
        val fade = open.coerceIn(0f, 1f)
        val bottom = notifBox.top - PREVIEW_GAP_DP * d * fade
        val l = if (edgesReady) cardL else cardTargets().first
        val r = if (edgesReady) cardR else cardTargets().second
        cardBox.set(l, bottom - cardH * open.coerceAtLeast(0f), r, bottom)
    }

    /**
     * Draws the dimmed backdrop and the liquid body (panel + neck + card) under the panel's icons.
     * Returns false when the canvas can't run the effect, so the older path drawing is used instead.
     */
    private fun drawLiquidBody(c: Canvas, d: Float): Boolean {
        if (preview == null || open <= 0.001f || notifBox.isEmpty || !c.isHardwareAccelerated) return false
        val fade = open.coerceIn(0f, 1f)
        layoutCard(d)
        val box = cardBox
        // The drop lands: once the card has welled up, a ripple runs out from where the neck meets it.
        if (open > 0.85f && !contactKicked) { contactKicked = true; kickJelly(0.9f) }
        // Dim everything above so the card reads clearly over the calendar.
        p.shader = null; p.color = Color.BLACK; p.alpha = (120 * fade).toInt()
        c.drawRect(0f, 0f, width.toFloat(), notifBox.top, p); p.alpha = 255

        ensureGoo(d)
        val pad = 44 * d
        val top = (min(box.top, notifBox.top) - pad).toInt()
        val bottom = (notifBox.bottom + pad).toInt()
        val hgt = bottom - top
        // 1) The raw shapes, in a node of their own (local coordinates).
        shapesNode.setPosition(0, 0, width, hgt)
        val rc = shapesNode.beginRecording()
        rc.translate(0f, -top.toFloat())
        val g = gooPaint
        rc.drawPath(jellyRect(notifBox, 30 * d, panelTop, null, 0f, 0f), g)
        val rr = min(28 * d, box.height() / 2)
        if (box.height() > 2 * rr + 2f) rc.drawPath(jellyRect(box, rr, cardTop, cardBot, sideL, sideR), g)
        else if (box.height() > 1f) rc.drawRoundRect(box, rr, rr, g)
        // The neck: drops from the panel up to the card, thick at both ends and pinched in the middle.
        // Fast slides and app switches swell them, like a stream bulging.
        val profile = floatArrayOf(28f, 19f, 13f, 10f, 13f, 19f, 28f)
        val yBot = notifBox.top + 4 * d
        val yTop = box.bottom - 4 * d
        for (i in 0 until CHAIN) {
            val t = i / (CHAIN - 1f)
            val y = yBot + (yTop - yBot) * t
            val mid = 1f - kotlin.math.abs(t - 0.5f) * 2f
            val swell = (kotlin.math.abs(chainV[i]) * 0.008f).coerceAtMost(10 * d) + ripple * 9 * d * (0.4f + mid)
            val r = (profile[i] * d + swell) * (0.55f + 0.45f * fade)
            rc.drawCircle(chainX[i].coerceIn(notifBox.left + 40 * d, notifBox.right - 40 * d), y, r, g)
        }
        shapesNode.endRecording()
        // 2) Wrap the shapes in each effect.
        for (n in listOf(bodyNode!!, innerNode!!, shadowNode!!)) {
            n.setPosition(0, top, width, bottom)
            n.beginRecording().drawRenderNode(shapesNode); n.endRecording()
        }
        val bounds = RectF(0f, top.toFloat(), width.toFloat(), bottom.toFloat())
        val alpha = (255 * fade).toInt()
        // Shadow, dropped a little below.
        c.save(); c.translate(0f, 8 * d); shadowNode!!.alpha = fade; c.drawRenderNode(shadowNode!!); c.restore()
        // Body: the white mask filled with a top-lit gradient. Fully opaque once open.
        val layer = c.saveLayerAlpha(bounds, alpha)
        c.drawRenderNode(bodyNode!!)
        val bodyTop = min(box.top, notifBox.top)
        layerPaint.reset(); layerPaint.isAntiAlias = true
        layerPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        if (drawFrost(c, bounds, top, bottom, d)) {
            // Frosted glass: the wallpaper behind, heavily blurred, with a faint smoky tint for legible
            // text and a milky sheen that's brighter toward the top.
            layerPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)
            // Preview frost from Settings: 0 = clear glass, 100 = milky; 50 is the original look.
            val f = Prefs.sp(context).getInt("preview_frost", 50).coerceIn(0, 100)
            fun lerp(a: Int, mid: Int, b: Int) = if (f <= 50) a + (mid - a) * f / 50 else mid + (b - mid) * (f - 50) / 50
            layerPaint.shader = null; layerPaint.color = (lerp(20, 46, 80) shl 24) or 0x0C0F18
            c.drawRect(bounds, layerPaint)
            layerPaint.shader = LinearGradient(0f, bodyTop, 0f, notifBox.bottom, (lerp(12, 61, 160) shl 24) or 0xFFFFFF, (lerp(0, 18, 80) shl 24) or 0xFFFFFF, Shader.TileMode.CLAMP)
            c.drawRect(bounds, layerPaint)
        } else {
            layerPaint.shader = LinearGradient(0f, bodyTop, 0f, notifBox.bottom, DROP_TOP, DROP_BOTTOM, Shader.TileMode.CLAMP)
            c.drawRect(bounds, layerPaint)
        }
        // Rim: body minus the shrunk body leaves a thin edge ring, lit bright on top and faint below.
        val rim = c.saveLayer(bounds, null)
        c.drawRenderNode(bodyNode!!)
        layerPaint.shader = null
        layerPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
        // DST_OUT through a layer: draw the inner shape into its own layer with the cut-out mode.
        val cut = c.saveLayer(bounds, layerPaint)
        c.drawRenderNode(innerNode!!)
        c.restoreToCount(cut)
        layerPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        layerPaint.shader = LinearGradient(0f, bodyTop, 0f, notifBox.bottom,
            intArrayOf(0xCCFFFFFF.toInt(), 0x40FFFFFF, 0x1AFFFFFF, 0x59FFFFFF), floatArrayOf(0f, 0.3f, 0.75f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(bounds, layerPaint)
        c.restoreToCount(rim)
        // Specular glints: a soft sheen across the card's upper part and a bright pinpoint near its top-left,
        // plus a glint riding the neck, like the highlights on a falling drop.
        layerPaint.reset(); layerPaint.isAntiAlias = true
        layerPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)
        if (box.height() > 30 * d) {
            layerPaint.shader = LinearGradient(0f, box.top, 0f, box.top + box.height() * 0.45f, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawRect(box.left, box.top, box.right, box.top + box.height() * 0.45f, layerPaint)
            val gx = box.left + 30 * d + sideL; val gy = box.top + 14 * d - (cardTop.off.firstOrNull() ?: 0f)
            layerPaint.shader = android.graphics.RadialGradient(gx, gy, 26 * d, 0x99FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.save(); c.scale(2.2f, 0.55f, gx, gy); c.drawCircle(gx, gy, 26 * d, layerPaint); c.restore()
        }
        val nx = chainX[CHAIN / 2] - 6 * d; val ny = (yBot + yTop) / 2
        layerPaint.shader = android.graphics.RadialGradient(nx, ny, 10 * d, 0x8CFFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(nx, ny, 10 * d, layerPaint)
        layerPaint.shader = null; layerPaint.xfermode = null
        c.restoreToCount(layer)
        // While armed, the card lights up softly under the finger: "let go to open".
        if (armT > 0.01f && box.height() > 30 * d) {
            c.save()
            c.clipPath(android.graphics.Path().apply { addRoundRect(box, rr, rr, android.graphics.Path.Direction.CW) })
            p.shader = android.graphics.RadialGradient(overX.coerceIn(box.left, box.right), overY.coerceIn(box.top, box.bottom), box.width() * 0.6f,
                0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            p.alpha = (255 * armT * fade).toInt()
            c.drawRect(box, p)
            p.shader = null; p.alpha = 255
            c.restore()
        }
        gooDrawn = true
        return true
    }

    /** The card's text, drawn last, riding along with the card as it sloshes. */
    private fun drawPreviewContent(c: Canvas, d: Float) {
        val k = preview ?: return
        val o = open
        val textA = ((o - 0.6f) / 0.35f).coerceIn(0f, 1f)
        if (textA <= 0f) return
        // The words sit on a steady card of their own: the glass body sloshes and ripples underneath,
        // but the text never moves with it, so it stays easy to read.
        val box = cardBox
        val steadyH = notesHeight(k)
        val steadyBottom = notifBox.top - PREVIEW_GAP_DP * d
        val steady = RectF(notifBox.left, steadyBottom - steadyH, notifBox.right, steadyBottom)
        c.save()
        // Only clip while the card is still growing, so text never shows outside the glass.
        if (box.height() < steady.height() - 2 * d) c.clipRect(steady.left, max(box.top, steady.top), steady.right, steady.bottom)
        val content = RectF(steady.left, steady.top, steady.right, steady.top + steadyH)
        prevKey?.let { pk -> if (fadeT < 1f) { c.save(); c.translate(0f, -10 * d * fadeT); drawNotes(c, pk, content, 0f, textA * (1 - fadeT), d); c.restore() } }
        noteHits.clear()
        c.save(); c.translate(0f, 10 * d * (1 - fadeT)); drawNotes(c, k, content, 0f, textA * (if (prevKey != null) fadeT else 1f), d, record = true); c.restore()
        c.restore()
    }

    /** Opens (or closes) the preview on the first app with notifications, so glass settings can be seen live. */
    fun peekPreview(on: Boolean) {
        if (on) { if (preview == null) appHits.firstOrNull()?.second?.let { openPreview(it) } else invalidate() }
        else if (preview != null) closePreview()
    }

    /** The app whose icon is nearest the finger along the row. */
    private fun nearestApp(x: Float) = appHits.minByOrNull { kotlin.math.abs(it.first.centerX() - x) }?.second

    private fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60_000
        return when { m < 1 -> "now"; m < 60 -> "${m}m"; m < 1440 -> "${m / 60}h"; else -> "${m / 1440}d" }
    }

    /** Draws one app's notifications into [box], shifted by [dx] and faded by [alpha]. */
    private fun drawNotes(c: Canvas, k: String, box: RectF, dx: Float, alpha: Float, d: Float, record: Boolean = false) {
        if (alpha <= 0f) return
        val a = (alpha * 255).toInt()
        val pad = 18 * d
        val pkg = k.substringBefore('/')
        val notes = liveNotes(k)
        c.save(); c.clipRect(box); c.translate(dx, 0f)
        val ic = 26 * d
        repo.icon(k)?.let { it.alpha = a; it.setBounds((box.left + pad).toInt(), (box.top + pad).toInt(), (box.left + pad + ic).toInt(), (box.top + pad + ic).toInt()); it.draw(c); it.alpha = 255 }
        p.textAlign = Paint.Align.LEFT; p.typeface = medium; p.textSize = 14 * d
        p.color = Color.WHITE; p.alpha = a
        val label = repo.apps[k]?.label ?: ""
        c.drawText(label, box.left + pad + ic + 10 * d, box.top + pad + ic / 2 - (p.descent() + p.ascent()) / 2, p)
        val n = notes.size
        if (n > 1) {
            p.typeface = light; p.textSize = 12.5f * d; p.color = 0xB3FFFFFF.toInt(); p.alpha = (a * 0.7f).toInt(); p.textAlign = Paint.Align.RIGHT
            c.drawText("$n notifications", box.right - pad, box.top + pad + ic / 2 - (p.descent() + p.ascent()) / 2, p)
        }
        var y = box.top + pad + ic + 14 * d
        val tw = box.width() - pad * 2
        if (notes.isEmpty()) {
            p.textAlign = Paint.Align.LEFT; p.typeface = light; p.textSize = 15 * d; p.color = Color.WHITE; p.alpha = (a * 0.8f).toInt()
            c.drawText("Open the app to see what's new", box.left + pad, y + 16 * d, p)
        }
        notes.take(3).forEachIndexed { i, note ->
            if (y + 40 * d > box.bottom - pad * 0.6f) return@forEachIndexed
            val sliding = record && note === swipeNote && (swipeDx != 0f || swipeLift != 0f)
            val rowA = a
            val shift = if (record && reflowFrom >= 0 && i >= reflowFrom) reflowH * reflowT else 0f
            if (sliding || shift != 0f) {
                c.save(); c.translate(if (sliding) swipeDx else 0f, (if (sliding) swipeLift else 0f) + shift)
            }
            if (record && note === swipeNote && overCard) {
                // The picked row glows softly.
                p.color = 0x1FFFFFFF
                c.drawRoundRect(box.left + pad * 0.4f, y - 9 * d, box.right - pad * 0.4f, y + 36 * d, 12 * d, 12 * d, p)
            }
            val a = if (sliding) (rowA * (1f - (kotlin.math.abs(swipeDx) + kotlin.math.abs(swipeLift)) / (160 * d)).coerceIn(0.2f, 1f)).toInt() else rowA
            if (i > 0) { p.color = Color.WHITE; p.alpha = (a * 0.12f).toInt(); c.drawRect(box.left + pad, y - 7 * d, box.right - pad, y - 6 * d, p) }
            p.textAlign = Paint.Align.LEFT; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 15 * d; p.color = Color.WHITE; p.alpha = a
            var t = note.title.ifBlank { label }
            val timeW = run { p.textSize = 12 * d; val w = p.measureText(ago(note.time)); p.textSize = 15 * d; w }
            while (t.length > 2 && p.measureText(t) > tw - timeW - 10 * d) t = t.dropLast(2) + "…"
            c.drawText(t, box.left + pad, y + 14 * d, p)
            p.typeface = light; p.textSize = 12 * d; p.alpha = (a * 0.6f).toInt(); p.textAlign = Paint.Align.RIGHT
            c.drawText(ago(note.time), box.right - pad, y + 14 * d, p)
            p.textAlign = Paint.Align.LEFT; p.textSize = 14 * d; p.alpha = (a * 0.85f).toInt()
            val lines = wrapText(note.text, tw, if (notes.size == 1) 4 else 2)
            lines.forEachIndexed { li, l -> c.drawText(l, box.left + pad, y + 34 * d + li * 19 * d, p) }
            val rowEnd = y + 34 * d + lines.size * 19 * d + 12 * d
            if (sliding || shift != 0f) c.restore()
            if (record) noteHits += RectF(box.left, y - 7 * d, box.right, rowEnd - 5 * d) to note
            y = rowEnd
        }
        c.restore()
        p.alpha = 255
    }

    private fun wrapText(text: String, width: Float, max: Int): List<String> {
        val out = ArrayList<String>()
        var rest = text.replace('\n', ' ').trim()
        while (rest.isNotEmpty() && out.size < max) {
            var n = p.breakText(rest, true, width, null).coerceAtLeast(1)
            if (n < rest.length) { val sp = rest.lastIndexOf(' ', n); if (sp > 0) n = sp + 1 }
            var line = rest.substring(0, n).trim(); rest = rest.substring(n).trimStart()
            if (out.size == max - 1 && rest.isNotEmpty()) { while (line.length > 1 && p.measureText("$line…") > width) line = line.dropLast(1); line += "…"; rest = "" }
            out += line
        }
        return out
    }

    /** Called at the end of onDraw: the liquid card welling up out of the notifications panel. */
    private fun drawPreview(c: Canvas, d: Float) {
        val k = preview ?: return
        val o = open
        if (o <= 0.001f || notifBox.isEmpty) return
        val fade = o.coerceIn(0f, 1f)
        val boxTop = notifBox.top
        val gap = 24 * d
        val cw = notifBox.width()
        val v = neckV
        // Card: rises out of the neck, spreads sideways, lags and leans a little behind fast slides.
        val lag = (-v * 0.018f).coerceIn(-14 * d, 14 * d)
        val stretch = (kotlin.math.abs(v) * 0.00004f).coerceAtMost(0.04f)
        val spread = (o * 1.25f - 0.1f).coerceIn(0f, 1.05f)
        val neckW0 = 56 * d
        val fullL = notifBox.left + lag - cw * stretch / 2; val fullR = notifBox.right + lag + cw * stretch / 2
        val left = neckX - neckW0 / 2 + (fullL - (neckX - neckW0 / 2)) * spread
        val right = neckX + neckW0 / 2 + (fullR - (neckX + neckW0 / 2)) * spread
        val bottom = boxTop - gap * fade
        val top = bottom - cardH * o
        val box = RectF(left, top, right, bottom)
        val rr = min(28 * d, box.height() / 2)
        // Dim what's behind.
        p.shader = null; p.color = Color.BLACK; p.alpha = (80 * fade).toInt()
        c.drawRect(0f, 0f, width.toFloat(), boxTop - 4 * d, p)
        // Neck: flares into both the card and the panel. Wider when moving fast or just after crossing to a new app.
        val bulge = (kotlin.math.abs(v) * 0.012f).coerceAtMost(26 * d) + ripple * 16 * d
        val topW = 40 * d + bulge          // half-width where it meets the card
        val botW = 46 * d + bulge * 0.6f   // half-width where it meets the panel
        val waist = 16 * d + bulge * 0.35f
        val tx = neckX + lag * 0.6f        // top of the neck trails the finger
        val bx = neckX
        val my = (bottom + boxTop) / 2
        val neck = android.graphics.Path().apply {
            moveTo(tx - topW, bottom - rr * 0.6f)
            cubicTo(tx - topW * 0.55f, bottom, (tx + bx) / 2 - waist, my - gap * 0.2f, (tx + bx) / 2 - waist, my)
            cubicTo((tx + bx) / 2 - waist, my + gap * 0.2f, bx - botW * 0.55f, boxTop, bx - botW, boxTop + 18 * d)
            lineTo(bx + botW, boxTop + 18 * d)
            cubicTo(bx + botW * 0.55f, boxTop, (tx + bx) / 2 + waist, my + gap * 0.2f, (tx + bx) / 2 + waist, my)
            cubicTo((tx + bx) / 2 + waist, my - gap * 0.2f, tx + topW * 0.55f, bottom, tx + topW, bottom - rr * 0.6f)
            close()
        }
        p.color = LIQUID; p.alpha = (0xE6 * fade).toInt()
        // Card and neck in one pass so they read as a single body.
        val body = android.graphics.Path().apply {
            addRoundRect(box, rr, rr, android.graphics.Path.Direction.CW)
            op(neck, android.graphics.Path.Op.UNION)
        }
        p.setShadowLayer(22 * d, 0f, 8 * d, (0x55 * fade).toInt() shl 24)
        c.drawPath(body, p)
        p.clearShadowLayer()
        // Thin highlight along the top, like light on a liquid surface.
        c.save(); c.clipPath(body)
        p.shader = LinearGradient(0f, box.top, 0f, box.top + 40 * d, 0x22FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        p.alpha = (255 * fade).toInt()
        c.drawRect(box.left, box.top, box.right, box.top + 40 * d, p)
        p.shader = null; p.alpha = 255
        // Content fades in once there's room, laid out at full size so it never squashes.
        val textA = ((o - 0.65f) / 0.35f).coerceIn(0f, 1f)
        if (textA > 0f) {
            val content = RectF(notifBox.left + lag, box.top, notifBox.right + lag, box.top + cardH)
            prevKey?.let { pk -> if (fadeT < 1f) { c.save(); c.translate(0f, -10 * d * fadeT); drawNotes(c, pk, content, 0f, textA * (1 - fadeT), d); c.restore() } }
            c.save(); c.translate(0f, 10 * d * (1 - fadeT)); drawNotes(c, k, content, 0f, textA * (if (prevKey != null) fadeT else 1f), d); c.restore()
        }
        c.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val app = appHits.firstOrNull { it.first.contains(e.x, e.y) }?.second
        val card = cards.lastOrNull { it.first.contains(e.x, e.y) }?.second
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (sticky && preview != null) {
                    // The card is staying up on its own: this touch works on it.
                    removeCallbacks(stickyClose); postDelayed(stickyClose, 15_000)
                    downX = e.x; downY = e.y
                    val d = resources.displayMetrics.density
                    stickyOnCard = e.x > cardBox.left - 8 * d && e.x < cardBox.right + 8 * d && e.y > cardBox.top - 8 * d && e.y < notifBox.top
                    if (stickyOnCard) { overCard = true; dismissedThisTouch = false; flickN = 0; trackSwipe(e.x, e.y) }
                    return true
                }
                if (app == null && card == null) return false
                pressedApp = app; downX = e.x; downY = e.y
                if (app != null) postDelayed(showPreviewRunnable, 220)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (sticky && preview != null) { if (stickyOnCard) trackSwipe(e.x, e.y); return true }
                val pa = pressedApp ?: return true
                val slop = 10 * resources.displayMetrics.density
                if (preview == null && kotlin.math.hypot(e.x - downX, e.y - downY) > slop) {
                    removeCallbacks(showPreviewRunnable); openPreview(pa)
                }
                if (preview != null) {
                    // Sliding up onto the card arms it: let go there to open the notification.
                    val over = open > 0.6f && e.y < notifBox.top - 6 * resources.displayMetrics.density &&
                        e.x > cardBox.left - 20 * resources.displayMetrics.density && e.x < cardBox.right + 20 * resources.displayMetrics.density &&
                        e.y > cardBox.top - 170 * resources.displayMetrics.density
                    if (over != overCard) {
                        overCard = over
                        performHapticFeedback(if (over) android.view.HapticFeedbackConstants.GESTURE_START else android.view.HapticFeedbackConstants.CLOCK_TICK)
                        kickJelly(if (over) 1f else 0.5f)
                    }
                    overX = e.x; overY = e.y
                    if (over) trackSwipe(e.x, e.y) else if (swipeNote != null) { swipeNote = null; swipeDx = 0f; swipeLift = 0f; invalidate() }
                    if (!over && e.y > notifBox.top - 40 * resources.displayMetrics.density) followFinger(e.x)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(showPreviewRunnable); pressedApp = null; overCard = false; swipeNote = null; swipeDx = 0f; dismissedThisTouch = false; closePreview(); return true }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(showPreviewRunnable)
                pressedApp = null
                if (sticky && preview != null) {
                    val slop = 12 * resources.displayMetrics.density
                    val tap = kotlin.math.hypot(e.x - downX, e.y - downY) < slop
                    when {
                        stickyOnCard && dismissedThisTouch -> {
                            // Dismissed one: stay up for the rest, close after the last.
                            if (preview?.let { liveNotes(it).isEmpty() } != false) closePreview()
                        }
                        stickyOnCard && tap -> { openNotification(e.x, e.y); closePreview() }
                        stickyOnCard -> {}
                        tap && app != null && app != preview && liveNotes(app).isNotEmpty() -> {
                            // Tapped another app with notifications: the bubble moves over to it.
                            followFinger(e.x)
                        }
                        app != null && tap && app == preview -> { repo.launch(app, this); closePreview() }
                        else -> closePreview()
                    }
                    overCard = false; swipeNote = null; swipeDx = 0f; swipeLift = 0f; dismissedThisTouch = false; stickyOnCard = false
                    invalidate()
                    return true
                }
                if (preview != null) {
                    // Held and let go without sliding anywhere: the bubble stays up on its own.
                    if (!overCard && !dismissedThisTouch && kotlin.math.hypot(e.x - downX, e.y - downY) < 24 * resources.displayMetrics.density) {
                        sticky = true; invalidate(); return true
                    }
                    // After dismissing one, letting go just closes the card instead of opening another.
                    if (overCard && !dismissedThisTouch) {
                        // Let go above the card (but short of dismissing): open the row you lifted.
                        val lifted = swipeNote
                        if (e.y < cardBox.top && lifted != null) noteHits.firstOrNull { it.second === lifted }?.first?.let { r -> openNotification(r.centerX(), r.centerY()) }
                        else openNotification(e.x, e.y)
                    }
                    overCard = false; swipeNote = null; swipeDx = 0f; swipeLift = 0f; dismissedThisTouch = false
                    closePreview(); return true
                }
            }
        }
        if (e.actionMasked == MotionEvent.ACTION_UP && card == "glass" && e.eventTime - e.downTime < 400) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            onGlassSettings?.invoke()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 400) {
            // Double tap anywhere brings the widgets back; a single tap waits a beat before acting.
            if (pendingTap != null && e.eventTime - lastUp < 320) {
                removeCallbacks(pendingTap); pendingTap = null
                onDouble()
                return true
            }
            lastUp = e.eventTime
            val r = Runnable {
                pendingTap = null
                performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                when {
                    // An app with notifications: the bubble pops up and stays until you tap away.
                    app != null && liveNotes(app).isNotEmpty() -> { openPreview(app); sticky = true }
                    app != null -> repo.launch(app, this)
                    card == "weather" -> if (needsLocation) (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 79) else fetchWeather()
                    card == "clock" -> onClock()
                    card == "calendar" -> if (!calAllowed()) (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 78) else onCalendar()
                }
            }
            pendingTap = r
            postDelayed(r, 320)
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick); Badges.addListener(badgeListener)
        loadEvents(); fetchWeather()
    }

    override fun onDetachedFromWindow() { removeCallbacks(tick); Badges.removeListener(badgeListener); super.onDetachedFromWindow() }

    /** After a permission is granted. */
    fun reload() { loadEvents(); fetchWeather(); invalidate() }
}

/**
 * A springy edge: a row of points that each spring back to rest and pull on their neighbours,
 * so a poke travels along the edge as a wave and rings down like a struck sheet of glass.
 * Offsets are in px; positive means outward from the shape.
 */
internal class JellyEdge(val n: Int) {
    val off = FloatArray(n); val vel = FloatArray(n)
    fun step(dt: Float, k: Float, tension: Float, damp: Float, force: (Int) -> Float) {
        for (i in 0 until n) {
            val l = if (i > 0) off[i - 1] else 0f
            val r = if (i < n - 1) off[i + 1] else 0f
            val a = -k * off[i] + tension * (l + r - 2 * off[i]) - damp * vel[i] + force(i)
            vel[i] += a * dt
        }
        for (i in 0 until n) off[i] += vel[i] * dt
    }
    fun kick(v: (Int) -> Float) { for (i in 0 until n) vel[i] += v(i) }
    fun reset() { off.fill(0f); vel.fill(0f) }
    fun active() = off.any { kotlin.math.abs(it) > 0.3f } || vel.any { kotlin.math.abs(it) > 3f }
}

/**
 * A rounded rectangle whose four edges ripple. [top]/[bottom] move each edge's points up/down (outward
 * positive), [left]/[right] bulge each side. Edges are drawn as smooth curves through the midpoints.
 */
internal fun jellyRect(r: RectF, rr: Float, top: JellyEdge?, bottom: JellyEdge?, left: Float, right: Float): android.graphics.Path {
    val p = android.graphics.Path()
    fun xs(e: JellyEdge, i: Int) = r.left + rr + (r.width() - 2 * rr) * i / (e.n - 1f)
    val tOff = { i: Int -> top?.off?.get(i) ?: 0f }
    val bOff = { i: Int -> bottom?.off?.get(i) ?: 0f }
    val tn = top?.n ?: 2; val bn = bottom?.n ?: 2
    fun tx(i: Int) = if (top != null) xs(top, i) else r.left + rr + (r.width() - 2 * rr) * i / (tn - 1f)
    fun bx(i: Int) = if (bottom != null) xs(bottom, i) else r.left + rr + (r.width() - 2 * rr) * i / (bn - 1f)
    // Top edge, left to right.
    p.moveTo(r.left, r.top + rr)
    p.quadTo(r.left, r.top - tOff(0), tx(0), r.top - tOff(0))
    for (i in 0 until tn - 1) {
        val mx = (tx(i) + tx(i + 1)) / 2; val my = r.top - (tOff(i) + tOff(i + 1)) / 2
        p.quadTo(tx(i), r.top - tOff(i), mx, my)
    }
    p.quadTo(tx(tn - 1), r.top - tOff(tn - 1), tx(tn - 1), r.top - tOff(tn - 1))
    p.quadTo(r.right, r.top - tOff(tn - 1), r.right, r.top + rr)
    // Right side bulge.
    p.quadTo(r.right + right * 2, r.centerY(), r.right, r.bottom - rr)
    // Bottom edge, right to left.
    p.quadTo(r.right, r.bottom + bOff(bn - 1), bx(bn - 1), r.bottom + bOff(bn - 1))
    for (i in bn - 1 downTo 1) {
        val mx = (bx(i) + bx(i - 1)) / 2; val my = r.bottom + (bOff(i) + bOff(i - 1)) / 2
        p.quadTo(bx(i), r.bottom + bOff(i), mx, my)
    }
    p.quadTo(bx(0), r.bottom + bOff(0), bx(0), r.bottom + bOff(0))
    p.quadTo(r.left, r.bottom + bOff(0), r.left, r.bottom - rr)
    // Left side bulge.
    p.quadTo(r.left - left * 2, r.centerY(), r.left, r.top + rr)
    p.close()
    return p
}

/** A small frosted-glass gear button (bottom-right of the clean screen) that opens the glass settings. */
class GlassGear(ctx: Context, private val onTap: () -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = ctx.getDrawable(R.drawable.ic_settings)?.mutate()

    init {
        isClickable = true
        contentDescription = "Glass settings"
        setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK); onTap() }
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        animate().scaleX(if (pressed) 0.9f else 1f).scaleY(if (pressed) 0.9f else 1f).setDuration(if (pressed) 90 else 220).start()
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val r = min(width, height) / 2f - 2 * d
        val cx = width / 2f; val cy = height / 2f
        val g = Prefs.sp(context).getInt("clean_glass", 50).coerceIn(0, 100)
        val ta = if (g <= 50) 8 + g * 63 / 50 else 71 + (g - 50) * 164 / 50
        p.setShadowLayer(10 * d, 0f, 3 * d, 0x40000000)
        p.shader = LinearGradient(0f, cy - r, 0f, cy + r, (min(255, ta + 10) shl 24) or 0x161A26, (min(255, ta + 30) shl 24) or 0x0C0F18, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.clearShadowLayer()
        // Milky sheen across the top half, like frosted glass catching light.
        p.shader = LinearGradient(0f, cy - r, 0f, cy, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = 0x4DFFFFFF
        c.drawCircle(cx, cy, r - 0.5f * d, p)
        p.style = Paint.Style.FILL
        val ic = r * 0.95f
        icon?.let {
            it.setTint(0xE6FFFFFF.toInt())
            it.setBounds((cx - ic / 2).toInt(), (cy - ic / 2).toInt(), (cx + ic / 2).toInt(), (cy + ic / 2).toInt())
            it.draw(c)
        }
    }
}
