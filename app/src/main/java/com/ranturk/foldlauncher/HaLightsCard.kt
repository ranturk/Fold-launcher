package com.ranturk.foldlauncher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Home Assistant lights as a home-screen widget, with the same tiles as the bedside clock:
 * grey when off, amber fill showing brightness when on; tap to switch, slide to dim (dimmable lights only).
 * Master bedroom and bathroom bulbs act as one tile; kitchen, dining and living room switches included.
 */
class HaLightsCard(ctx: Context) : FrameLayout(ctx) {
    private class Entry(val name: String, val domain: String, val ids: List<String>, val on: Boolean, val pct: Int, val dimmable: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(14)) }
    private var busyUntil = 0L
    private val poll = object : Runnable {
        override fun run() { if (onScreen()) load(); main.postDelayed(this, 30_000) }
    }

    init {
        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        scroll.addView(body)
        addView(scroll, LayoutParams(-1, -1))
        isLongClickable = true
        message("Loading lights…")
    }

    private fun message(t: String) {
        body.removeAllViews()
        body.addView(header())
        body.addView(TextView(context).apply { text = t; setTextColor(0x99FFFFFF.toInt()); textSize = 14f; setPadding(dp(4), dp(6), 0, 0) })
    }

    private fun header() = TextView(context).apply {
        text = "Lights"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        setPadding(dp(4), 0, 0, dp(10))
    }

    private fun name(o: JSONObject) = o.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: o.optString("entity_id")

    private fun load() {
        // Don't redraw right after you touched a tile; let Home Assistant catch up.
        if (System.currentTimeMillis() < busyUntil) return
        if (!HomeAssistant.configured(context)) { message("Set your Home Assistant address and token in Settings › Jarvis & Home Assistant."); return }
        Thread {
            val body = HomeAssistant.get(context, "/api/states")
            val arr = try { JSONArray(body ?: "[]") } catch (e: Exception) { JSONArray() }
            val all = (0 until arr.length()).map { arr.getJSONObject(it) }
            main.post { if (body == null) message("Couldn't reach Home Assistant") else show(build(all)) }
        }.start()
    }

    private fun build(all: List<JSONObject>): List<Entry> {
        val lightObjs = all.filter { it.optString("entity_id").startsWith("light.") && it.optString("state") != "unavailable" }
            .filter { o -> !Regex("(?i)segment\\s*\\d+|dreamview|music mode").containsMatchIn(name(o)) }
        fun groupName(n: String): String = when {
            Regex("(?i)master\\s*bed|nightstand").containsMatchIn(n) -> "Master bedroom"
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
            Entry(g, "light", list.map { it.optString("entity_id") }, on.isNotEmpty(), pct.coerceIn(if (on.isEmpty()) 0 else 1, 100), list.all { dimmable(it) })
        }
        val switches = all.filter { o ->
            o.optString("entity_id").startsWith("switch.") && Regex("(?i)kitchen|dining|dinning|living").containsMatchIn(name(o)) &&
                !Regex("(?i)child lock|purifier|music mode").containsMatchIn(name(o))
        }.map { Entry(name(it).replace(Regex("(?i)^living room switch$"), "Living room light"), "switch", listOf(it.optString("entity_id")), it.optString("state") == "on", 100, false) }
        return (lights + switches).sortedBy { it.name.lowercase() }
    }

    private fun show(list: List<Entry>) {
        body.removeAllViews()
        body.addView(header())
        if (list.isEmpty()) { message("No lights found"); return }
        val cols = if (width > dp(360)) 3 else 2
        list.chunked(cols).forEachIndexed { r, rowItems ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { i, e ->
                val tile = LightTile(context, e.name, e.on, if (e.on) e.pct else 0, e.dimmable) { isOn, pct ->
                    busyUntil = System.currentTimeMillis() + 4000
                    Thread {
                        for (id in e.ids) when {
                            !isOn || pct == 0 -> HomeAssistant.service(context, e.domain, "turn_off", id)
                            e.domain == "light" && e.dimmable -> HomeAssistant.service(context, "light", "turn_on", id, JSONObject().put("brightness_pct", pct))
                            else -> HomeAssistant.service(context, e.domain, "turn_on", id)
                        }
                    }.start()
                }
                row.addView(tile, LinearLayout.LayoutParams(0, dp(64), 1f).apply { if (i > 0) marginStart = dp(10) })
            }
            repeat(cols - rowItems.size) { row.addView(android.view.View(context), LinearLayout.LayoutParams(0, dp(64), 1f).apply { marginStart = dp(10) }) }
            body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = dp(10) })
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.post(poll)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(poll)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        if (v == VISIBLE && isAttachedToWindow) { main.removeCallbacks(poll); main.post(poll) }
    }
}
