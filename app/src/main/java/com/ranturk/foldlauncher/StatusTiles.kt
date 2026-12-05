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

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val i = 3 * d
        val r = tileRadius(this, w, h)
        val on = active()
        val cols = if (on) colors() else intArrayOf(0xFF3A3E46.toInt(), 0xFF2A2D33.toInt())
        p.shader = LinearGradient(0f, 0f, w, h, cols[0], cols[1], Shader.TileMode.CLAMP)
        c.drawRoundRect(i, i, w - i, h - i, r, r, p)
        p.shader = null
        drawGloss(c, this, i, w, h, r)
        val pad = 14 * d
        val ib = min(h * 0.48f, 40 * d)
        val cy = h / 2f
        p.color = if (on) 0x33FFFFFF else 0x1FFFFFFF
        c.drawCircle(pad + ib / 2, cy, ib / 2, p)
        val s = (ib * 0.55f).toInt()
        icon?.setTint(if (on) Color.WHITE else 0xFF9AA2AE.toInt())
        icon?.setBounds((pad + (ib - s) / 2).toInt(), (cy - s / 2).toInt(), (pad + (ib + s) / 2).toInt(), (cy + s / 2).toInt())
        icon?.draw(c)
        val tx = pad + ib + 12 * d
        val maxW = w - tx - pad
        p.textAlign = Paint.Align.LEFT
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = min(15 * d, h * 0.2f)
        p.color = if (on) Color.WHITE else 0xFFB8BEC8.toInt()
        c.drawText(title, tx, cy - 3 * d, p)
        p.typeface = Typeface.DEFAULT; p.textSize = min(13 * d, h * 0.17f)
        p.color = if (on) 0xE6FFFFFF.toInt() else 0x99B8BEC8.toInt()
        var t = status()
        while (t.length > 3 && p.measureText(t) > maxW) t = t.dropLast(2) + "…"
        c.drawText(t, tx, cy + p.textSize + 1 * d, p)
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

    private val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
            val info = caps.transportInfo as? WifiInfo
            val name = info?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != WifiManager.UNKNOWN_SSID.trim('<', '>') && !it.contains("unknown ssid") }
            main.post { connected = true; ssid = name; invalidate() }
        }
        override fun onLost(n: Network) { main.post { connected = false; ssid = null; invalidate() } }
    }

    override fun active() = connected
    override fun colors() = intArrayOf(0xFF34C77B.toInt(), 0xFF178A52.toInt())
    override fun status() = when {
        connected -> ssid ?: if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) "Connected (allow location for name)" else "Connected"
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
