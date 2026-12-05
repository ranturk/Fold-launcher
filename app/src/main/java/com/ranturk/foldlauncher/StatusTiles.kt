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
        val cols = if (on) colors() else intArrayOf(0xFF3A3E46.toInt(), 0xFF24272D.toInt())
        p.shader = LinearGradient(0f, 0f, w * 0.4f, h, cols[0], cols[1], Shader.TileMode.CLAMP)
        c.drawRoundRect(i, i, w - i, h - i, r, r, p)
        p.shader = null
        drawGloss(c, this, i, w, h, r)
        // Hairline edge so it reads as glass against any wallpaper.
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = if (on) 0x40FFFFFF else 0x24FFFFFF
        c.drawRoundRect(i + 0.5f * d, i + 0.5f * d, w - i - 0.5f * d, h - i - 0.5f * d, r, r, p)
        p.style = Paint.Style.FILL
        if (h > w * 1.15f) drawTall(c, w, h, d, on) else drawWide(c, w, h, d, on)
    }

    private fun drawIcon(c: Canvas, cx: Float, cy: Float, ib: Float, on: Boolean) {
        p.color = if (on) Color.WHITE else 0x1FFFFFFF
        if (on) p.setShadowLayer(6f * resources.displayMetrics.density, 0f, 2f * resources.displayMetrics.density, 0x33000000)
        c.drawCircle(cx, cy, ib / 2, p)
        p.clearShadowLayer()
        val s = (ib * 0.52f).toInt()
        icon?.setTint(if (on) colors()[1] else 0xFF9AA2AE.toInt())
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
        val pad = min(16 * d, w * 0.13f)
        val ib = min(w * 0.42f, 46 * d)
        drawIcon(c, pad + ib / 2, pad + ib / 2, ib, on)
        drawCorner(c, w - pad, pad + 4 * d, d, on)
        val tw = w - pad * 2
        p.textAlign = Paint.Align.LEFT
        p.typeface = Typeface.DEFAULT; p.textSize = min(13 * d, w * 0.11f)
        val lines = wrap(status(), tw, 3)
        val lineH = p.textSize * 1.25f
        var y = h - pad - (lines.size - 1) * lineH
        val statusTop = y
        p.color = if (on) 0xE6FFFFFF.toInt() else 0x99B8BEC8.toInt()
        lines.forEach { c.drawText(it, pad, y, p); y += lineH }
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = min(17 * d, w * 0.15f)
        p.color = if (on) Color.WHITE else 0xFFB8BEC8.toInt()
        var t = title
        while (t.length > 2 && p.measureText(t) > tw) t = t.dropLast(1)
        c.drawText(t, pad, statusTop - lineH - 2 * d, p)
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
        p.color = if (on) Color.WHITE else 0xFFB8BEC8.toInt()
        c.drawText(title, tx, cy - 3 * d, p)
        p.typeface = Typeface.DEFAULT; p.textSize = min(13 * d, h * 0.17f)
        p.color = if (on) 0xE6FFFFFF.toInt() else 0x99B8BEC8.toInt()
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

    override fun active() = connected
    override fun colors() = intArrayOf(0xFF34C77B.toInt(), 0xFF178A52.toInt())
    override fun status() = when {
        connected -> ssid ?: if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) "Connected · allow location to see the name" else "Connected"
        wm?.isWifiEnabled == false -> "Off"
        else -> "Not connected"
    }
    override fun tap() = open(Intent(Settings.Panel.ACTION_WIFI))

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            cm?.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
        } catch (_: Exception) {
        }
    }

    override fun onDetachedFromWindow() {
        try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        super.onDetachedFromWindow()
    }
}

/** Bluetooth: blue with the connected devices' names, grey when nothing is connected. Tap opens Bluetooth settings. */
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
 * The calm home you get after pinching out: a nearly see-through glass card with a big clock,
 * the date and the current weather. Uses the weather the launcher already downloaded.
 */
class CleanFace(ctx: Context, private val onClock: () -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thin = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val card = RectF()
    private val tick = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 1000L * (60 - (System.currentTimeMillis() / 1000 % 60)).coerceAtLeast(1)) }
    }

    private data class Wx(val temp: Int, val text: String, val hi: Int, val lo: Int, val icon: Int)

    private fun weather(): Wx? = try {
        val o = org.json.JSONObject(Prefs.sp(context).getString("weather_json", null) ?: "")
        val cur = o.getJSONObject("current"); val dd = o.getJSONObject("daily")
        val code = cur.optInt("weather_code"); val day = cur.optInt("is_day", 1) == 1
        Wx(Math.round(cur.optDouble("temperature_2m")).toInt(),
            when (code) {
                0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"; in 51..57 -> "Drizzle"
                in 61..67 -> "Rain"; in 71..77 -> "Snow"; in 80..82 -> "Showers"; 85, 86 -> "Snow showers"; in 95..99 -> "Thunderstorms"; else -> ""
            },
            Math.round(dd.getJSONArray("temperature_2m_max").optDouble(0)).toInt(),
            Math.round(dd.getJSONArray("temperature_2m_min").optDouble(0)).toInt(),
            when (code) {
                0, 1 -> if (day) R.drawable.ic_sun else R.drawable.ic_moon
                in 51..67, in 80..82 -> R.drawable.ic_rain
                in 71..77, 85, 86 -> R.drawable.ic_snow
                in 95..99 -> R.drawable.ic_flash
                else -> R.drawable.ic_cloud
            })
    } catch (e: Exception) { null }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val now = Calendar.getInstance()
        val wx = weather()
        val cw = min(w - 32 * d, 560 * d)
        val left = (w - cw) / 2
        val timeSize = min(cw * 0.3f, 120 * d)
        val cardH = timeSize * 1.15f + 34 * d + (if (wx != null) 70 * d else 0f) + 36 * d
        card.set(left, 0f, left + cw, cardH.coerceAtMost(h))
        val r = 34 * d
        // Barely-there glass.
        p.color = 0x14FFFFFF
        c.drawRoundRect(card, r, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = 0x2EFFFFFF
        c.drawRoundRect(card, r, r, p)
        p.style = Paint.Style.FILL
        p.setShadowLayer(10 * d, 0f, 2 * d, 0x40000000)
        val cx = card.centerX()
        // Time
        p.textAlign = Paint.Align.CENTER; p.color = Color.WHITE; p.typeface = thin; p.textSize = timeSize
        val h24 = DateFormat.is24HourFormat(context)
        val tTop = card.top + 22 * d
        c.drawText(DateFormat.format(if (h24) "HH:mm" else "h:mm", now).toString(), cx, tTop - p.ascent() * 0.86f, p)
        val dateY = tTop + timeSize * 1.02f + 10 * d
        // Date
        p.typeface = light; p.textSize = 19 * d; p.color = 0xE6FFFFFF.toInt()
        c.drawText(DateFormat.format("EEEE, MMMM d", now).toString(), cx, dateY, p)
        // Weather
        if (wx != null) {
            val y = dateY + 22 * d
            p.clearShadowLayer()
            p.color = 0x24FFFFFF
            c.drawRect(cx - cw * 0.3f, y, cx + cw * 0.3f, y + 1 * d, p)
            p.setShadowLayer(10 * d, 0f, 2 * d, 0x40000000)
            val rowY = y + 38 * d
            val tempTxt = "${wx.temp}°"
            p.typeface = light; p.textSize = 34 * d
            val tempW = p.measureText(tempTxt)
            p.textSize = 15 * d
            val sub = listOf(wx.text, "H ${wx.hi}°  L ${wx.lo}°").filter { it.isNotBlank() }
            val subW = sub.maxOf { p.measureText(it) }
            val ic = 30 * d
            val total = ic + 12 * d + tempW + 16 * d + subW
            var x = cx - total / 2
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
            sub.forEachIndexed { i, s -> c.drawText(s, x, rowY - 4 * d + i * 20 * d - (if (sub.size == 1) -8 * d else 0f), p) }
        }
        p.clearShadowLayer()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!card.contains(e.x, e.y)) return false
        if (e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 400) onClock()
        return true
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
}
