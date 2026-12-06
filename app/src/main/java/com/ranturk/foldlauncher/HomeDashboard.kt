package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Small home-screen tile with the Home Assistant mark. Tap opens the Home panel. */
class HaHomeTile(ctx: Context, private val live: Boolean = false) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lightsOn = -1
    // Live status (style "live"): lock and thermostat at a glance.
    private var lockName: String? = null
    private var locked: Boolean? = null
    private var tempNow: Double = Double.NaN
    private var tempSet: Double = Double.NaN
    private var hvac: String = ""
    private val bulb = ctx.getDrawable(R.drawable.ic_bulb)?.mutate()
    private val lockIcon = ctx.getDrawable(R.drawable.ic_lock)?.mutate()
    private val thermo = ctx.getDrawable(R.drawable.ic_thermo)?.mutate()
    private val moon = ctx.getDrawable(R.drawable.ic_moon)?.mutate()
    private var routineId: String? = null
    private val hits = ArrayList<Pair<RectF, String>>()
    private val main = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 60_000) }
    }

    init {
        isClickable = true
        isLongClickable = true
        setOnClickListener { HomeDashboard.show(context) { refresh() } }
    }

    private fun refresh() {
        if (!HomeAssistant.configured(context)) return
        Thread {
            val arr = try { JSONArray(HomeAssistant.get(context, "/api/states") ?: "[]") } catch (e: Exception) { JSONArray() }
            val all = (0 until arr.length()).map { arr.getJSONObject(it) }
            val n = all.count {
                val id = it.optString("entity_id"); val nm = it.optJSONObject("attributes")?.optString("friendly_name") ?: ""
                it.optString("state") == "on" && ((id.startsWith("light.") && !Regex("(?i)segment\\s*\\d+").containsMatchIn(nm)) ||
                    (id.startsWith("switch.") && Regex("(?i)christmas|holiday|string lights|fairy").containsMatchIn(nm)))
            }
            val lock = all.filter { it.optString("entity_id").startsWith("lock.") }
                .let { l -> l.firstOrNull { (it.optJSONObject("attributes")?.optString("friendly_name") ?: "").contains("front", true) } ?: l.firstOrNull() }
            val climate = all.firstOrNull { it.optString("entity_id").startsWith("climate.") }
            val routine = all.firstOrNull { o ->
                val id = o.optString("entity_id")
                (id.startsWith("script.") || id.startsWith("scene.")) &&
                    Regex("(?i)bed|night|sleep|goodnight").containsMatchIn(id + " " + (o.optJSONObject("attributes")?.optString("friendly_name") ?: ""))
            }?.optString("entity_id")
            main.post {
                routineId = routine
                lightsOn = n
                lockName = lock?.optJSONObject("attributes")?.optString("friendly_name")
                locked = lock?.let { it.optString("state") == "locked" }
                val a = climate?.optJSONObject("attributes")
                tempNow = a?.optDouble("current_temperature", Double.NaN) ?: Double.NaN
                tempSet = a?.optDouble("temperature", Double.NaN) ?: Double.NaN
                hvac = a?.optString("hvac_action", climate.optString("state")) ?: ""
                invalidate()
            }
        }.start()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val d = resources.displayMetrics.density
        val i = 3 * d
        val r = tileRadius(this, w, h)
        p.shader = LinearGradient(0f, 0f, w, h, 0xFF41BDF5.toInt(), 0xFF0B7DC2.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(i, i, w - i, h - i, r, r, p)
        p.shader = null
        drawGloss(c, this, i, w, h, r)
        if (live) { drawLive(c, w, h, d); return }
        HomeDashboard.drawHaMark(c, w / 2f, h / 2f - (if (lightsOn > 0) h * 0.06f else 0f), min(w, h) * 0.5f, p, d)
        if (lightsOn > 0) {
            p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD; p.textSize = min(13 * d, h * 0.13f)
            c.drawText("$lightsOn on", w / 2f, h - h * 0.12f, p)
            p.typeface = Typeface.DEFAULT
        }
    }

    /** One app-style tile: rounded gradient square with a white glyph (or the temperature). */
    private fun appTile(c: Canvas, x: Float, y: Float, s: Float, from: Int, to: Int, ic: android.graphics.drawable.Drawable?, text: String?, ink: Int, d: Float) {
        val r = s * 0.27f
        p.shader = LinearGradient(x, y, x, y + s, from, to, Shader.TileMode.CLAMP)
        p.setShadowLayer(4 * d, 0f, 1.5f * d, 0x33000000)
        c.drawRoundRect(x, y, x + s, y + s, r, r, p)
        p.clearShadowLayer(); p.shader = null
        p.color = 0x2EFFFFFF
        c.drawRoundRect(x + s * 0.08f, y + s * 0.05f, x + s * 0.92f, y + s * 0.45f, r * 0.8f, r * 0.8f, p)
        if (text != null) {
            p.color = ink; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = s * (if (text.length > 3) 0.3f else 0.36f)
            c.drawText(text, x + s / 2, y + s / 2 - (p.descent() + p.ascent()) / 2, p)
            p.typeface = Typeface.DEFAULT
        } else ic?.let {
            val g = (s * 0.5f).toInt()
            it.setTint(ink)
            it.setBounds((x + (s - g) / 2).toInt(), (y + (s - g) / 2).toInt(), (x + (s + g) / 2).toInt(), (y + (s + g) / 2).toInt())
            it.draw(c)
        }
    }

    /** Live layout, styled like the folder cards: mark + "Home", then lights / lock / thermostat / bedtime as app tiles. */
    private fun drawLive(c: Canvas, w: Float, h: Float, d: Float) {
        val pad = 16 * d
        val markS = 22 * d
        HomeDashboard.drawHaMark(c, pad + markS / 2, pad + markS / 2, markS, p, d)
        p.color = Color.WHITE; p.textAlign = Paint.Align.LEFT; p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = min(16 * d, h * 0.12f)
        c.drawText("Home", pad + markS + 8 * d, pad + markS / 2 - (p.descent() + p.ascent()) / 2, p)
        p.typeface = Typeface.DEFAULT
        hits.clear()
        val top = pad + markS + 12 * d
        val availW = w - pad * 2
        val gap = min(12 * d, availW * 0.05f)
        // Leave room for a caption under each tile when the card is tall enough.
        val capH = 16 * d
        val byW = (availW - gap * 3) / 4
        val roomy = h - top - pad * 0.8f - capH - 4 * d >= min(byW, 46 * d) * 0.85f
        val icon = min(46 * d, min(byW, h - top - pad * 0.8f - (if (roomy) capH + 4 * d else 0f)))
        val step = (availW - icon) / 3
        val lightsOnNow = lightsOn > 0
        val tiles = listOf(
            "lights" to Triple(if (lightsOnNow) 0xFFFFD66B.toInt() to 0xFFF5A524.toInt() else 0x40FFFFFF to 0x26FFFFFF,
                bulb to null, if (lightsOn < 0) "Lights" else if (lightsOn == 0) "Off" else "$lightsOn on"),
            "lock" to Triple(when (locked) {
                true -> 0xFF4ADE80.toInt() to 0xFF16A34A.toInt()
                false -> 0xFFFF8A65.toInt() to 0xFFE5484D.toInt()
                null -> 0x40FFFFFF to 0x26FFFFFF
            }, lockIcon to null, when (locked) { true -> "Locked"; false -> "Unlocked"; null -> "Lock" }),
            "thermo" to Triple(when {
                hvac.contains("heat") -> 0xFFFFB37A.toInt() to 0xFFF0703C.toInt()
                hvac.contains("cool") -> 0xFF7CC4FF.toInt() to 0xFF2F80ED.toInt()
                else -> 0xFFF7F8FA.toInt() to 0xFFDDE2E8.toInt()
            }, thermo to (if (tempNow.isNaN()) null else "${tempNow.roundToInt()}°"),
                if (hvac.contains("heat")) "Heating" else if (hvac.contains("cool")) "Cooling" else if (!tempSet.isNaN()) "Set ${tempSet.roundToInt()}°" else "Climate"),
            "bed" to Triple(0xFF7B6CF6.toInt() to 0xFF3B2F9E.toInt(), moon to null, "Bedtime"),
        )
        tiles.forEachIndexed { i, (key, t) ->
            val (cols, glyph, caption) = t
            val x = pad + i * step
            val heat = key == "thermo" && !hvac.contains("heat") && !hvac.contains("cool")
            appTile(c, x, top, icon, cols.first, cols.second, glyph.first, glyph.second,
                if (heat) 0xFF1E2024.toInt() else if (key == "lights" && !lightsOnNow || key == "lock" && locked == null) 0xE6FFFFFF.toInt() else Color.WHITE, d)
            hits += RectF(x, top, x + icon, top + icon) to key
            if (roomy) {
                p.color = 0xE6FFFFFF.toInt(); p.textAlign = Paint.Align.CENTER; p.textSize = min(11.5f * d, step * 0.22f)
                var cap = caption
                while (cap.length > 3 && p.measureText(cap) > step + gap * 0.5f) cap = cap.dropLast(2) + "…"
                c.drawText(cap, x + icon / 2, top + icon + 4 * d - p.ascent(), p)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        if (live && e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 400) {
            val hit = hits.firstOrNull { it.first.contains(e.x, e.y) }?.second
            val id = routineId
            if (hit == "bed" && id != null) {
                // Run the bedtime routine straight from the card.
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.onTouchEvent(cancel); cancel.recycle()
                performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                Thread { HomeAssistant.service(context, id.substringBefore('.'), "turn_on", id) }.start()
                android.widget.Toast.makeText(context, "Bedtime started", android.widget.Toast.LENGTH_SHORT).show()
                main.postDelayed({ refresh() }, 2500)
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); main.post(poll) }
    override fun onDetachedFromWindow() { main.removeCallbacks(poll); super.onDetachedFromWindow() }
}

/**
 * The Home panel: a polished, scrollable sheet with
 *  - a header (how many lights are on, "All off")
 *  - Bedtime (and other scenes/scripts with bed/night/sleep/goodnight in the name)
 *  - Thermostat card (big target temperature, − / +, modes) and Front door card (tap twice to unlock)
 *  - every light and room as a full-width dimmer row with an icon and its full name
 *  - kitchen / dining / living room switches
 */
object HomeDashboard {
    private const val BG = 0xF7121418.toInt()
    private const val CARD = 0xFF1C1F25.toInt()
    private const val CARD2 = 0xFF252932.toInt()
    private const val TEXT = 0xFFF2F4F7.toInt()
    private const val MUTED = 0x99D5DBE5.toInt()
    private const val AMBER = 0xFFF2B451.toInt()

    /** Home Assistant's house-with-nodes mark, in white. */
    fun drawHaMark(c: Canvas, cx: Float, cy: Float, size: Float, p: Paint, d: Float) {
        val s = size / 2f
        val house = Path().apply {
            moveTo(cx, cy - s)
            lineTo(cx + s, cy - s * 0.05f)
            lineTo(cx + s * 0.78f, cy - s * 0.05f)
            lineTo(cx + s * 0.78f, cy + s)
            lineTo(cx - s * 0.78f, cy + s)
            lineTo(cx - s * 0.78f, cy - s * 0.05f)
            lineTo(cx - s, cy - s * 0.05f)
            close()
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.13f; p.strokeJoin = Paint.Join.ROUND; p.color = Color.WHITE
        c.drawPath(house, p)
        // The node "tree" inside the house.
        p.strokeWidth = s * 0.09f; p.strokeCap = Paint.Cap.ROUND
        c.drawLine(cx, cy + s * 0.92f, cx, cy - s * 0.15f, p)
        c.drawLine(cx, cy + s * 0.35f, cx - s * 0.32f, cy + s * 0.08f, p)
        c.drawLine(cx, cy + s * 0.2f, cx + s * 0.32f, cy - s * 0.08f, p)
        p.style = Paint.Style.FILL
        c.drawCircle(cx, cy - s * 0.2f, s * 0.12f, p)
        c.drawCircle(cx - s * 0.36f, cy + s * 0.05f, s * 0.11f, p)
        c.drawCircle(cx + s * 0.36f, cy - s * 0.11f, s * 0.11f, p)
    }

    private class Light(val name: String, val domain: String, val ids: List<String>, var on: Boolean, var pct: Int, val dimmable: Boolean, val offline: Boolean = false)

    fun show(ctx: Context, onClose: () -> Unit = {}) {
        val main = Handler(Looper.getMainLooper())
        val d = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(ColorDrawable(0x99000000.toInt()))
        lateinit var sheetRef: View
        val zone = ctx.dp(90).toFloat()
        // Swipe up from the bottom edge to close: the sheet follows the finger, then flies away or springs back.
        val root = object : FrameLayout(ctx) {
            var startY = -1f; var dragging = false
            fun nearBottom(y: Float) = y > height - zone || (sheetRef.bottom > 0 && y > sheetRef.bottom - zone)
            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { startY = if (nearBottom(e.y)) e.y else -1f; dragging = false }
                    MotionEvent.ACTION_MOVE -> if (startY >= 0 && startY - e.y > ctx.dp(14)) { dragging = true; return true }
                }
                return false
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (!dragging) return super.onTouchEvent(e)
                val dy = (e.y - startY).coerceAtMost(0f)
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> { sheetRef.translationY = dy; sheetRef.alpha = 1f + dy / (height * 1.4f) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        dragging = false
                        if (-dy > ctx.dp(110)) {
                            sheetRef.animate().translationY(-height.toFloat()).alpha(0f).setDuration(260)
                                .setInterpolator(PathInterpolator(0.4f, 0f, 1f, 1f)).withEndAction { d.dismiss() }.start()
                        } else {
                            sheetRef.animate().translationY(0f).alpha(1f).setDuration(320).setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
                        }
                    }
                }
                return true
            }
        }
        val sheet = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(BG); cornerRadius = ctx.dp(32).toFloat() }
            clipToOutline = true
        }
        val w = min(ctx.resources.displayMetrics.widthPixels - ctx.dp(24), ctx.dp(620))
        root.addView(sheet, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL).apply {
            topMargin = ctx.dp(36); bottomMargin = ctx.dp(20)
        })
        sheetRef = sheet
        root.setOnClickListener { d.dismiss() }
        sheet.isClickable = true

        // Header
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(22), ctx.dp(20), ctx.dp(16), ctx.dp(8))
        }
        val logo = object : View(ctx) {
            val pp = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                pp.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), 0xFF41BDF5.toInt(), 0xFF0B7DC2.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dp(12).toFloat(), dp(12).toFloat(), pp)
                pp.shader = null
                drawHaMark(c, width / 2f, height / 2f, width * 0.56f, pp, resources.displayMetrics.density)
            }
        }
        // Tapping the logo opens the Home Assistant app (or the web UI if the app isn't installed).
        logo.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            val pm = ctx.packageManager
            val launch = listOf("io.homeassistant.companion.android", "io.homeassistant.companion.android.minimal")
                .firstNotNullOfOrNull { p -> pm.getLaunchIntentForPackage(p) }
                ?: HomeAssistant.baseUrl(ctx)?.let { u -> android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)) }
            if (launch != null) {
                try { ctx.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); d.dismiss() } catch (_: Exception) {}
            }
        }
        header.addView(logo, LinearLayout.LayoutParams(ctx.dp(42), ctx.dp(42)))
        val titles = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ctx.dp(14), 0, 0, 0) }
        titles.addView(TextView(ctx).apply { text = "Home"; textSize = 24f; typeface = Typeface.DEFAULT_BOLD; setTextColor(TEXT) })
        val subtitle = TextView(ctx).apply { text = "Connecting…"; textSize = 13.5f; setTextColor(MUTED) }
        titles.addView(subtitle)
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val close = TextView(ctx).apply {
            text = "✕"; textSize = 18f; setTextColor(TEXT); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF) }
            setOnClickListener { d.dismiss() }
        }
        header.addView(close, LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40)))
        sheet.addView(header)

        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ctx.dp(16), ctx.dp(6), ctx.dp(16), ctx.dp(28)) }
        scroll.addView(body)
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        // Grab handle hinting at swipe-up-to-close.
        sheet.addView(FrameLayout(ctx).apply {
            addView(View(ctx).apply { background = GradientDrawable().apply { setColor(0x59FFFFFF); cornerRadius = ctx.dp(3).toFloat() } },
                FrameLayout.LayoutParams(ctx.dp(44), ctx.dp(5), Gravity.CENTER))
        }, LinearLayout.LayoutParams(-1, ctx.dp(26)))

        fun call(domain: String, service: String, id: String, extra: JSONObject? = null) =
            Thread { HomeAssistant.service(ctx, domain, service, id, extra) }.start()

        fun section(t: String, action: String? = null, onAction: (() -> Unit)? = null) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(6), ctx.dp(22), ctx.dp(6), ctx.dp(10))
            addView(TextView(ctx).apply {
                text = t; textSize = 13f; letterSpacing = 0.08f; typeface = Typeface.DEFAULT_BOLD; setTextColor(MUTED)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (action != null) addView(TextView(ctx).apply {
                text = action; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFF7CC7FF.toInt())
                setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
                setOnClickListener { onAction?.invoke() }
            })
        }

        fun card() = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(16), ctx.dp(18), ctx.dp(16))
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = ctx.dp(24).toFloat() }
        }

        fun iconBubble(res: Int, tint: Int, bg: Int) = ImageView(ctx).apply {
            setImageResource(res); setColorFilter(tint)
            setPadding(ctx.dp(9), ctx.dp(9), ctx.dp(9), ctx.dp(9))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        }

        fun name(o: JSONObject) = o.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: o.optString("entity_id")

        fun loading(msg: String) {
            body.removeAllViews()
            body.addView(TextView(ctx).apply { text = msg; textSize = 15f; setTextColor(MUTED); setPadding(ctx.dp(8), ctx.dp(20), ctx.dp(8), 0) })
        }

        lateinit var reload: () -> Unit

        fun render(all: List<JSONObject>) {
            body.removeAllViews()
            // ---- Lights
            // Offline lights still show (greyed) so you can see they exist.
            val lightObjs = all.filter { it.optString("entity_id").startsWith("light.") }
                .filter { !Regex("(?i)segment\\s*\\d+|dreamview|music mode").containsMatchIn(name(it)) }
            fun groupName(n: String) = when {
                Regex("(?i)master\\s*bed|nightstand").containsMatchIn(n) -> "Master bedroom"
                Regex("(?i)bath").containsMatchIn(n) -> "Master bath"
                else -> n.replace(Regex("(?i)\\s*(\\d+|left|right|light\\s*\\d+|bulb\\s*\\d*)$"), "").trim().ifBlank { n }
            }
            fun dimmable(o: JSONObject): Boolean {
                val a = o.optJSONObject("attributes") ?: return false
                val m = a.optJSONArray("supported_color_modes") ?: return a.has("brightness")
                return (0 until m.length()).any { m.optString(it) != "onoff" }
            }
            val lights = lightObjs.groupBy { groupName(name(it)) }.map { (g, list) ->
                val on = list.filter { it.optString("state") == "on" }
                val pct = on.maxOfOrNull { (it.optJSONObject("attributes")?.optInt("brightness", 255) ?: 255) * 100 / 255 } ?: 0
                Light(g, "light", list.map { it.optString("entity_id") }, on.isNotEmpty(), pct.coerceIn(if (on.isEmpty()) 0 else 1, 100),
                    list.all { dimmable(it) }, list.all { it.optString("state") == "unavailable" })
            }.let { ls ->
                // Smart plugs that are really lights (Christmas lights) sit in the Lights list too.
                ls + all.filter { o -> o.optString("entity_id").startsWith("switch.") && Regex("(?i)christmas|holiday|string lights|fairy").containsMatchIn(name(o)) }
                    .map { o -> Light(name(o).replace(Regex("(?i)\\s*switch$"), "").replaceFirstChar { it.uppercase() }, "switch", listOf(o.optString("entity_id")),
                        o.optString("state") == "on", 100, false, o.optString("state") == "unavailable") }
            }.sortedWith(compareBy({ it.offline }, { it.name.lowercase() }))
            val switches = all.filter { o -> o.optString("entity_id").startsWith("switch.") &&
                !Regex("(?i)christmas|holiday|string lights|fairy").containsMatchIn(name(o)) &&
                Regex("(?i)kitchen|dining|dinning|living").containsMatchIn(name(o)) &&
                !Regex("(?i)child lock|purifier|music mode").containsMatchIn(name(o)) }
                .map { Light(name(it).replace(Regex("(?i)^living room switch$"), "Living room light"), "switch", listOf(it.optString("entity_id")), it.optString("state") == "on", 100, false) }
                .sortedBy { it.name.lowercase() }
            val onCount = (lights + switches).count { it.on }
            subtitle.text = when (onCount) { 0 -> "Everything is off"; 1 -> "1 light on"; else -> "$onCount lights on" }

            // ---- Routines
            val routines = all.filter { o ->
                val id = o.optString("entity_id")
                (id.startsWith("script.") || id.startsWith("scene.")) && Regex("(?i)bed|night|sleep|goodnight").containsMatchIn(id + " " + name(o))
            }
            if (routines.isNotEmpty()) {
                body.addView(section("ROUTINES"))
                routines.take(3).forEach { o ->
                    val id = o.optString("entity_id")
                    val btn = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(ctx.dp(18), ctx.dp(16), ctx.dp(18), ctx.dp(16))
                        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF4B3CC4.toInt(), 0xFF2A2370.toInt())).apply { cornerRadius = ctx.dp(24).toFloat() }
                    }
                    btn.addView(iconBubble(R.drawable.ic_moon, Color.WHITE, 0x33FFFFFF), LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)))
                    val t = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ctx.dp(14), 0, 0, 0) }
                    val title = TextView(ctx).apply { text = name(o); textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) }
                    val sub = TextView(ctx).apply { text = "Tap to run"; textSize = 13f; setTextColor(0xB3FFFFFF.toInt()) }
                    t.addView(title); t.addView(sub)
                    btn.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
                    btn.setOnClickListener {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                        call(id.substringBefore('.'), "turn_on", id)
                        sub.text = "Running… goodnight"
                        main.postDelayed({ reload() }, 2500)
                    }
                    body.addView(btn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(10) })
                }
            }

            // ---- Climate & security
            val climate = all.firstOrNull { it.optString("entity_id").startsWith("climate.") }
            val lock = all.filter { it.optString("entity_id").startsWith("lock.") }.let { l -> l.firstOrNull { name(it).contains("front", true) } ?: l.firstOrNull() }
            if (climate != null || lock != null) {
                body.addView(section("CLIMATE & SECURITY"))
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                climate?.let { o ->
                    val a = o.optJSONObject("attributes") ?: JSONObject()
                    val id = o.optString("entity_id")
                    val step = a.optDouble("target_temp_step", 1.0).takeIf { it > 0 } ?: 1.0
                    var target = a.optDouble("temperature", Double.NaN)
                    val c = card()
                    val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    val action = a.optString("hvac_action", o.optString("state"))
                    val tint = when { action.contains("heat") -> 0xFFFF8A4C.toInt(); action.contains("cool") -> 0xFF5AB4FF.toInt(); else -> 0xFFB8BEC8.toInt() }
                    top.addView(iconBubble(R.drawable.ic_thermo, tint, (tint and 0x00FFFFFF) or 0x2E000000), LinearLayout.LayoutParams(ctx.dp(38), ctx.dp(38)))
                    top.addView(TextView(ctx).apply {
                        text = name(o); textSize = 14.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(TEXT); maxLines = 2; setPadding(ctx.dp(10), 0, 0, 0)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    c.addView(top)
                    val cur = a.optDouble("current_temperature", Double.NaN)
                    val big = TextView(ctx).apply { textSize = 40f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); setTextColor(TEXT); gravity = Gravity.CENTER }
                    // In Auto (heat_cool) there's no single target, just a low–high range.
                    var lo = a.optDouble("target_temp_low", Double.NaN)
                    var hi = a.optDouble("target_temp_high", Double.NaN)
                    val ranged = target.isNaN() && !lo.isNaN() && !hi.isNaN()
                    fun fmt(v: Double) = if (step < 1) "%.1f".format(v) else "${v.roundToInt()}"
                    fun showT() {
                        big.text = when { ranged -> "${fmt(lo)}–${fmt(hi)}°"; target.isNaN() -> "Off"; else -> "${fmt(target)}°" }
                        big.textSize = if (ranged) 32f else 40f
                    }
                    showT()
                    c.addView(big, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(8) })
                    c.addView(TextView(ctx).apply {
                        text = (if (!cur.isNaN()) "Inside ${cur.roundToInt()}°  ·  " else "") + action.replace('_', ' ').replaceFirstChar { it.uppercase() }
                        textSize = 12.5f; setTextColor(MUTED); gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(-1, -2))
                    val ctl = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                    fun step(label: String, dlt: Double) = TextView(ctx).apply {
                        text = label; textSize = 22f; setTextColor(TEXT); gravity = Gravity.CENTER
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CARD2) }
                        setOnClickListener {
                            if (target.isNaN() && !ranged) return@setOnClickListener
                            if (ranged) { lo += dlt; hi += dlt } else target += dlt
                            showT()
                            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            main.removeCallbacksAndMessages("thermo")
                            val payload = if (ranged) JSONObject().put("target_temp_low", lo).put("target_temp_high", hi) else JSONObject().put("temperature", target)
                            main.postAtTime({ call("climate", "set_temperature", id, payload) }, "thermo", android.os.SystemClock.uptimeMillis() + 900)
                        }
                    }
                    ctl.addView(step("−", -step), LinearLayout.LayoutParams(ctx.dp(50), ctx.dp(50)))
                    ctl.addView(View(ctx), LinearLayout.LayoutParams(ctx.dp(24), 1))
                    ctl.addView(step("+", step), LinearLayout.LayoutParams(ctx.dp(50), ctx.dp(50)))
                    c.addView(ctl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(12) })
                    // Mode chips
                    val modes = a.optJSONArray("hvac_modes")
                    if (modes != null && modes.length() > 1) {
                        val chips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                        (0 until modes.length()).map { modes.optString(it) }.filter { it in setOf("heat", "cool", "heat_cool", "auto", "off") }.take(4).forEach { m ->
                            chips.addView(TextView(ctx).apply {
                                text = when (m) { "heat_cool" -> "Auto"; else -> m.replaceFirstChar { it.uppercase() } }
                                textSize = 12f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                                val sel = o.optString("state") == m
                                setTextColor(if (sel) 0xFF111111.toInt() else TEXT)
                                background = GradientDrawable().apply { setColor(if (sel) Color.WHITE else CARD2); cornerRadius = ctx.dp(99).toFloat() }
                                setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(10), ctx.dp(6))
                                setOnClickListener { call("climate", "set_hvac_mode", id, JSONObject().put("hvac_mode", m)); main.postDelayed({ reload() }, 1500) }
                            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = ctx.dp(3); marginEnd = ctx.dp(3) })
                        }
                        c.addView(chips, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(12) })
                    }
                    row.addView(c, LinearLayout.LayoutParams(0, -1, 1f))
                }
                lock?.let { o ->
                    val id = o.optString("entity_id")
                    var locked = o.optString("state") == "locked"
                    var armed = false
                    val c = card()
                    val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    val icon = iconBubble(R.drawable.ic_lock, Color.WHITE, 0)
                    top.addView(icon, LinearLayout.LayoutParams(ctx.dp(38), ctx.dp(38)))
                    top.addView(TextView(ctx).apply {
                        text = name(o); textSize = 14.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(TEXT); maxLines = 2; setPadding(ctx.dp(10), 0, 0, 0)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    c.addView(top)
                    val state = TextView(ctx).apply { textSize = 28f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
                    c.addView(state, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = ctx.dp(8) })
                    val btn = TextView(ctx).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(0, ctx.dp(14), 0, ctx.dp(14)) }
                    fun paint() {
                        val col = if (locked) 0xFF3DD68C.toInt() else 0xFFFF7A59.toInt()
                        state.text = if (locked) "Locked" else "Unlocked"
                        state.setTextColor(col)
                        (icon.background as GradientDrawable).setColor((col and 0x00FFFFFF) or 0x33000000)
                        icon.setColorFilter(col)
                        btn.text = when { locked && armed -> "Tap again to unlock"; locked -> "Unlock"; else -> "Lock" }
                        btn.setTextColor(if (armed) Color.WHITE else TEXT)
                        btn.background = GradientDrawable().apply { setColor(if (armed) 0xFFD9443B.toInt() else CARD2); cornerRadius = ctx.dp(99).toFloat() }
                    }
                    paint()
                    btn.setOnClickListener {
                        if (locked && !armed) {
                            armed = true; paint(); main.postDelayed({ armed = false; paint() }, 4000); return@setOnClickListener
                        }
                        armed = false; locked = !locked; paint()
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                        call("lock", if (locked) "lock" else "unlock", id)
                    }
                    c.addView(btn, LinearLayout.LayoutParams(-1, -2))
                    row.addView(c, LinearLayout.LayoutParams(0, -1, 1f).apply { if (climate != null) marginStart = ctx.dp(12) })
                }
                body.addView(row, LinearLayout.LayoutParams(-1, -2))
            }

            // ---- Lights and switches
            fun addRows(title: String, list: List<Light>, allOff: Boolean) {
                if (list.isEmpty()) return
                body.addView(section(title, if (allOff && list.any { it.on }) "All off" else null) {
                    list.filter { it.on }.forEach { l -> l.on = false; l.ids.forEach { call(l.domain, "turn_off", it) } }
                    main.postDelayed({ reload() }, 1200)
                    render(all.map { o -> if (list.any { l -> o.optString("entity_id") in l.ids }) JSONObject(o.toString()).put("state", "off") else o })
                })
                list.forEach { l ->
                    body.addView(LightRow(ctx, l.name, l.on, l.pct, l.dimmable, if (l.domain == "switch") R.drawable.ic_power else R.drawable.ic_bulb, l.offline) { on, pct ->
                        l.on = on; l.pct = pct
                        for (id in l.ids) when {
                            !on || pct == 0 -> call(l.domain, "turn_off", id)
                            l.domain == "light" && l.dimmable -> call("light", "turn_on", id, JSONObject().put("brightness_pct", pct))
                            else -> call(l.domain, "turn_on", id)
                        }
                        val n = (lights + switches).count { it.on }
                        subtitle.text = when (n) { 0 -> "Everything is off"; 1 -> "1 light on"; else -> "$n lights on" }
                    }, LinearLayout.LayoutParams(-1, ctx.dp(72)).apply { bottomMargin = ctx.dp(10) })
                }
            }
            addRows("LIGHTS", lights, true)
            addRows("SWITCHES", switches, false)
            if (lights.isEmpty() && switches.isEmpty() && climate == null && lock == null) loading("Nothing found in Home Assistant yet")
        }

        reload = {
            if (!HomeAssistant.configured(ctx)) {
                subtitle.text = "Not connected"
                loading("Add your Home Assistant address and token in launcher settings (Jarvis section).")
            } else Thread {
                val text = HomeAssistant.get(ctx, "/api/states")
                val arr = try { JSONArray(text ?: "[]") } catch (e: Exception) { JSONArray() }
                val all = (0 until arr.length()).map { arr.getJSONObject(it) }
                main.post {
                    val y = scroll.scrollY
                    if (text == null) { subtitle.text = "Couldn't reach Home Assistant"; if (body.childCount == 0) loading("Check your connection and try again.") }
                    else { render(all); scroll.post { scroll.scrollTo(0, y) } }
                }
            }.start()
        }
        loading("Loading your home…")
        reload()
        d.setOnDismissListener { onClose() }
        d.setContentView(root)
        sheet.translationY = ctx.resources.displayMetrics.heightPixels.toFloat()
        d.show()
        sheet.animate().translationY(0f).setDuration(380).setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f)).start()
    }
}

/**
 * A light as a full-width row: icon, full name, status. The whole row is the dimmer; amber fill
 * shows brightness. Tap to switch; slide sideways to dim (dimmable lights only).
 */
class LightRow(
    ctx: Context, private val title: String, private var on: Boolean, private var pct: Int,
    private val dimmable: Boolean, iconRes: Int, private val offline: Boolean = false, private val onChange: (Boolean, Int) -> Unit,
) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = ctx.getDrawable(iconRes)?.mutate()
    private var downX = 0f
    private var downY = 0f
    private var sliding = false
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var shown = if (on) (if (dimmable) pct else 100) / 100f else 0f

    private fun animateFill() {
        val target = if (on) (if (dimmable) pct else 100) / 100f else 0f
        ValueAnimator.ofFloat(shown, target).apply {
            duration = 260
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    init { if (offline) alpha = 0.45f }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = dp(22).toFloat()
        p.shader = null
        p.color = 0xFF1C1F25.toInt()
        c.drawRoundRect(0f, 0f, w, h, r, r, p)
        if (shown > 0f) {
            c.save()
            c.clipRect(0f, 0f, w * shown, h)
            p.shader = LinearGradient(0f, 0f, w, 0f, 0xFFF7C566.toInt(), 0xFFE89E3C.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(0f, 0f, w, h, r, r, p)
            p.shader = null
            c.restore()
        }
        val lit = on && shown > 0.12f
        // Icon bubble
        val ib = h * 0.56f
        val ix = dp(14).toFloat()
        val iy = (h - ib) / 2
        p.color = if (lit) 0x33FFFFFF else 0xFF2A2E36.toInt()
        c.drawCircle(ix + ib / 2, h / 2, ib / 2, p)
        val isz = (ib * 0.55f).toInt()
        icon?.setTint(if (on) (if (lit) 0xFF3A2500.toInt() else 0xFFF2B451.toInt()) else 0xFF9AA2AE.toInt())
        icon?.setBounds((ix + (ib - isz) / 2).toInt(), (iy + (ib - isz) / 2).toInt(), (ix + (ib + isz) / 2).toInt(), (iy + (ib + isz) / 2).toInt())
        icon?.draw(c)
        // Name and status
        val status = if (offline) "Offline" else if (!on) "Off" else if (dimmable) "$pct%" else "On"
        p.textSize = dp(13).toFloat(); p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.RIGHT
        val statusOnFill = on && shown * w > w - dp(70)
        p.color = if (statusOnFill) 0xFF3A2500.toInt() else 0xFFB8BEC8.toInt()
        c.drawText(status, w - dp(18), h / 2 + dp(5), p)
        val sw = p.measureText(status)
        p.textAlign = Paint.Align.LEFT
        p.textSize = dp(16).toFloat()
        val tx = ix + ib + dp(14)
        p.color = if (on && shown * w > tx + dp(40)) 0xFF2A1A00.toInt() else 0xFFF2F4F7.toInt()
        var t = title
        val maxW = w - tx - sw - dp(30)
        while (t.length > 3 && p.measureText(t) > maxW) t = t.dropLast(2) + "…"
        c.drawText(t, tx, h / 2 + dp(6), p)
        p.typeface = Typeface.DEFAULT
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (offline) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; sliding = false; parent?.requestDisallowInterceptTouchEvent(false); return true }
            MotionEvent.ACTION_MOVE -> {
                if (dimmable && !sliding && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)) {
                    sliding = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (sliding) {
                    pct = (e.x / width * 100).roundToInt().coerceIn(0, 100)
                    on = pct > 0
                    shown = pct / 100f
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (sliding) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    onChange(on, pct)
                } else if (abs(e.x - downX) < slop && abs(e.y - downY) < slop) {
                    on = !on
                    if (on && pct == 0) pct = 100
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    animateFill()
                    onChange(on, pct)
                }
            }
        }
        return true
    }
}
