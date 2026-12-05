package com.ranturk.foldlauncher

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * A redesigned VPN card (made for ExpressVPN, works with most VPN apps).
 * Colourful when connected (each location gets its own colour), grey when off. Shows the location
 * from the VPN's notification. The round power button disconnects (via the app's own notification
 * button) or opens the app to connect.
 */
class VpnTile(ctx: Context, private val repo: AppRepository) : View(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var vpnOn = false
    private val key: String? = repo.apps.keys.firstOrNull { it.startsWith("com.expressvpn.vpn/") }
        ?: repo.apps.keys.firstOrNull { it.contains("expressvpn", true) && !it.contains("identity", true) && !it.contains("keys", true) }
        ?: repo.apps.keys.firstOrNull { it.substringBefore('/').contains("vpn", true) }
    private val pkg get() = key?.substringBefore('/')
    private val power = RectF()
    private val liveListener = { postInvalidate() }

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = refresh()
        override fun onLost(n: Network) = refresh()
        override fun onAvailable(n: Network) = refresh()
    }

    private fun refresh() {
        main.post {
            vpnOn = try {
                cm?.allNetworks?.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true } == true
            } catch (e: Exception) {
                false
            }
            invalidate()
        }
    }

    /** Location as the VPN app reports it, e.g. "USA - Seattle". */
    private fun location(): String {
        val l = pkg?.let { LiveStore.live[it] } ?: return ""
        val cands = listOf(l.title, l.text).map {
            it.replace(Regex("(?i)^(you are )?(connected|protected)( to| ·|:)?\\s*"), "").trim()
        }
        return cands.firstOrNull { it.isNotBlank() && !it.equals("ExpressVPN", true) && it.length < 40 } ?: ""
    }

    private fun flag(loc: String): String {
        val l = loc.lowercase()
        return when {
            l.startsWith("usa") || l.startsWith("united states") || l.startsWith("us ") -> "🇺🇸"
            l.startsWith("uk") || l.startsWith("united kingdom") -> "🇬🇧"
            l.startsWith("canada") -> "🇨🇦"
            l.startsWith("mexico") -> "🇲🇽"
            l.startsWith("japan") -> "🇯🇵"
            l.startsWith("germany") -> "🇩🇪"
            l.startsWith("france") -> "🇫🇷"
            l.startsWith("netherlands") -> "🇳🇱"
            l.startsWith("australia") -> "🇦🇺"
            loc.isBlank() -> ""
            else -> "🌐"
        }
    }

    private fun locColor(loc: String): Int {
        if (loc.isBlank()) return 0xFF2FA866.toInt()
        val hue = ((loc.lowercase().hashCode().toLong() and 0xffffffffL) % 360L).toFloat()
        return Color.HSVToColor(floatArrayOf(hue, 0.62f, 0.72f))
    }

    /** Square / tall: just ExpressVPN-style power symbol, green when connected, red when not. */
    private fun drawCompact(c: Canvas) {
        val i = dp(3).toFloat()
        val r = tileRadius(this, width.toFloat(), height.toFloat())
        p.color = if (vpnOn) 0xFF2BB673.toInt() else 0xFFDA3B3B.toInt()
        c.drawRoundRect(i, i, width - i, height - i, r, r, p)
        drawGloss(c, this, i, width.toFloat(), height.toFloat(), r)
        val cx = width / 2f
        val cy = height / 2f
        val ir = min(width, height) * 0.2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = ir * 0.28f
        p.strokeCap = Paint.Cap.ROUND
        p.color = Color.WHITE
        c.drawArc(cx - ir, cy - ir, cx + ir, cy + ir, -60f, 300f, false, p)
        c.drawLine(cx, cy - ir * 1.2f, cx, cy - ir * 0.15f, p)
        p.style = Paint.Style.FILL
        power.set(0f, 0f, width.toFloat(), height.toFloat())
    }

    override fun onDraw(c: Canvas) {
        if (width < height * 1.6f) { drawCompact(c); return }
        val w = width.toFloat()
        val h = height.toFloat()
        val r = min(dp(28).toFloat(), h / 2f)
        val inset = dp(3).toFloat()
        val loc = location()
        val base = if (vpnOn) locColor(loc) else 0xFF2A2D33.toInt()
        p.shader = if (vpnOn) LinearGradient(0f, 0f, w, h, base, darken(base, 0.55f), Shader.TileMode.CLAMP) else null
        p.color = base
        c.drawRoundRect(inset, inset, w - inset, h - inset, r, r, p)
        p.shader = null

        // Power button on the right
        val pr = min(h * 0.32f, w * 0.16f)
        val pcx = w - inset - pr - h * 0.16f
        val pcy = h / 2f
        power.set(pcx - pr * 1.3f, pcy - pr * 1.3f, pcx + pr * 1.3f, pcy + pr * 1.3f)
        if (vpnOn) {
            p.color = 0x33FFFFFF
            c.drawCircle(pcx, pcy, pr * 1.3f, p)
        }
        p.color = if (vpnOn) Color.WHITE else 0xFF3A3E46.toInt()
        c.drawCircle(pcx, pcy, pr, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = pr * 0.14f
        p.strokeCap = Paint.Cap.ROUND
        p.color = if (vpnOn) base else 0xFFB8BEC8.toInt()
        val ir = pr * 0.45f
        c.drawArc(pcx - ir, pcy - ir, pcx + ir, pcy + ir, -60f, 300f, false, p)
        c.drawLine(pcx, pcy - ir * 1.15f, pcx, pcy - ir * 0.2f, p)
        p.style = Paint.Style.FILL

        // Text on the left
        val left = inset + dp(18)
        val maxW = power.left - left - dp(8)
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = min(h * 0.14f, dp(13).toFloat())
        val pill = if (vpnOn) "Connected" else "Not connected"
        val pw = p.measureText(pill) + dp(20)
        val py = h * 0.24f
        p.color = if (vpnOn) 0x33FFFFFF else 0x1FFFFFFF
        c.drawRoundRect(left, py, left + pw, py + p.textSize + dp(12), dp(99).toFloat(), dp(99).toFloat(), p)
        p.color = if (vpnOn) Color.WHITE else 0xFFB8BEC8.toInt()
        c.drawText(pill, left + dp(10), py + p.textSize + dp(3), p)

        p.textSize = min(h * 0.22f, dp(20).toFloat())
        p.color = Color.WHITE
        var t = when {
            vpnOn && loc.isNotBlank() -> "${flag(loc)}  $loc"
            vpnOn -> "Protected"
            else -> "Tap to connect"
        }
        while (t.length > 3 && p.measureText(t) > maxW) t = t.dropLast(2) + "…"
        c.drawText(t, left, h * 0.72f, p)
    }

    private fun darken(c: Int, f: Float) = Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 400) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            val l = pkg?.let { LiveStore.live[it] }
            val disconnect = l?.actions?.firstOrNull { it.first.contains("disconnect", true) || it.first.contains("stop", true) }
            if (power.contains(e.x, e.y) && vpnOn && disconnect != null) {
                send(disconnect.second)
            } else {
                key?.let { repo.launch(it, this) }
            }
        }
        return true
    }

    private fun send(pi: android.app.PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(context, 0, null, null, null, null, o.toBundle())
            } else {
                pi.send()
            }
        } catch (e: Exception) {
            key?.let { repo.launch(it, this) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            cm?.registerNetworkCallback(android.net.NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), netCallback)
        } catch (_: Exception) {
        }
        LiveStore.add(liveListener)
        refresh()
    }

    override fun onDetachedFromWindow() {
        try {
            cm?.unregisterNetworkCallback(netCallback)
        } catch (_: Exception) {
        }
        LiveStore.remove(liveListener)
        super.onDetachedFromWindow()
    }
}
