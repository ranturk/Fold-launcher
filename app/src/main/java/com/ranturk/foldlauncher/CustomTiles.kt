package com.ranturk.foldlauncher

import android.Manifest
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Date
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/** Base for the launcher's own widgets: long-press anywhere on it (even on a row) to move or edit it. */
open class TileFrame(ctx: Context) : FrameLayout(ctx) {
    protected val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var pressed = false
    private var longPressed = false
    private val checkLong = Runnable { if (pressed && parent != null) longPressed = performLongClick() }

    private var cancelled = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        handle(ev)
        if (longPressed) {
            if (!cancelled) {
                val c = MotionEvent.obtain(ev)
                c.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(c)
                c.recycle()
                cancelled = true
            }
            return true
        }
        cancelled = false
        return super.dispatchTouchEvent(ev) || true
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP && !longPressed && abs(ev.x - downX) < slop && abs(ev.y - downY) < slop) performClick()
        return true
    }

    private fun handle(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressed = false; pressed = true; downX = ev.x; downY = ev.y
                removeCallbacks(checkLong)
                postDelayed(checkLong, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) {
                pressed = false; removeCallbacks(checkLong)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false; removeCallbacks(checkLong)
            }
        }
    }

    protected fun text(size: Float, color: Int = Color.WHITE, bold: Boolean = false, thin: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        typeface = when {
            bold -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            thin -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
            else -> Typeface.DEFAULT
        }
        includeFontPadding = false
    }

    protected fun icon(res: Int, tint: Int, sizeDp: Int) = ImageView(context).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    protected fun header(res: Int, title: String, tint: Int): Pair<LinearLayout, TextView> {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(icon(res, tint, 16))
        row.addView(text(13f, 0xCCFFFFFF.toInt(), bold = true).apply { this.text = title; setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val count = text(12f, tint, bold = true)
        row.addView(count)
        return row to count
    }

    /** Open an app's notification target; allowed while the launcher is on screen. */
    protected fun send(pi: PendingIntent?, fallbackPkg: String?) {
        try {
            if (pi != null) {
                if (Build.VERSION.SDK_INT >= 34) {
                    val o = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    pi.send(context, 0, null, null, null, null, o.toBundle())
                } else {
                    pi.send()
                }
                return
            }
        } catch (_: Exception) {
        }
        fallbackPkg?.let { p -> context.packageManager.getLaunchIntentForPackage(p)?.let { context.startActivity(it) } }
    }
}

// --------------------------------------------------------------------------------------------- Inbox

/** Newest emails from your mail apps' notifications. Updates live. */
class InboxTile(ctx: Context) : TileFrame(ctx) {
    private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(12)) }
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val count: TextView
    private val listener: () -> Unit = { render() }

    init {
        val (h, c) = header(R.drawable.ic_mail, "Inbox", 0xFF5EEBFF.toInt())
        count = c
        col.addView(h)
        col.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(8) })
        addView(col, LayoutParams(MATCH, MATCH))
        setOnClickListener { send(null, MailStore.mails.firstOrNull()?.pkg ?: "com.google.android.gm") }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MailStore.addListener(listener)
        render()
    }

    override fun onDetachedFromWindow() {
        MailStore.removeListener(listener)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { render() }
    }

    private fun render() {
        list.removeAllViews()
        val mails = MailStore.mails
        count.text = if (mails.isEmpty()) "" else mails.size.toString()
        if (mails.isEmpty()) {
            list.addView(text(14f, 0x99FFFFFF.toInt()).apply { text = "You're all caught up" })
            return
        }
        val rowH = dp(44)
        val fit = ((height - dp(50)) / rowH).coerceIn(1, 12)
        mails.take(fit).forEach { m ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(4))
                setOnClickListener { send(m.intent, m.pkg) }
            }
            val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            top.addView(text(14f, bold = true).apply { text = m.sender }, LinearLayout.LayoutParams(0, WRAP, 1f))
            top.addView(text(11f, 0x80FFFFFF.toInt()).apply {
                text = DateUtils.getRelativeTimeSpanString(m.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
            })
            row.addView(top)
            row.addView(text(12.5f, 0xB3FFFFFF.toInt()).apply { text = m.subject; setPadding(0, dp(2), 0, 0) })
            list.addView(row, LinearLayout.LayoutParams(MATCH, rowH))
        }
    }
}

// ------------------------------------------------------------------------------------------ Calendar

/** Upcoming events from the phone's calendars (next 7 days). */
class CalendarTile(ctx: Context, private val askPermission: () -> Unit) : TileFrame(ctx) {
    private class Ev(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val color: Int)

    private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(12)) }
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val count: TextView
    private var events: List<Ev> = emptyList()
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = load()
    }
    private val refresh = object : Runnable {
        override fun run() {
            load()
            main.postDelayed(this, 5 * 60_000L)
        }
    }

    init {
        val today = DateFormat.format("EEEE, MMM d", Date()).toString()
        val (h, c) = header(R.drawable.ic_event, today, 0xFFFFB86B.toInt())
        count = c
        col.addView(h)
        col.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(8) })
        addView(col, LayoutParams(MATCH, MATCH))
        setOnClickListener {
            if (!allowed()) askPermission() else open(Uri.parse("content://com.android.calendar/time/${System.currentTimeMillis()}"))
        }
    }

    private fun allowed() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun open(uri: Uri) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (allowed()) {
            try {
                context.contentResolver.registerContentObserver(CalendarContract.Events.CONTENT_URI, true, observer)
            } catch (_: Exception) {
            }
        }
        main.post(refresh)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(refresh)
        try {
            context.contentResolver.unregisterContentObserver(observer)
        } catch (_: Exception) {
        }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { render() }
    }

    private fun load() {
        if (!allowed()) {
            render()
            return
        }
        val app = context.applicationContext
        thread {
            val now = System.currentTimeMillis()
            val out = ArrayList<Ev>()
            try {
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                    ContentUris.appendId(it, now - 12 * 3600_000L)
                    ContentUris.appendId(it, now + 7 * 24 * 3600_000L)
                }.build()
                val proj = arrayOf(
                    CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR,
                )
                app.contentResolver.query(uri, proj, "${CalendarContract.Instances.VISIBLE}=1", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                    while (c.moveToNext()) {
                        val end = c.getLong(3)
                        if (end < now) continue
                        out.add(Ev(c.getLong(0), c.getString(1) ?: "(No title)", c.getLong(2), end, c.getInt(4) == 1, c.getInt(5)))
                    }
                }
            } catch (_: Exception) {
            }
            main.post {
                events = out
                render()
            }
        }
    }

    private fun dayLabel(t: Long): String {
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR)
        cal.timeInMillis = t
        val d = cal.get(Calendar.DAY_OF_YEAR)
        return when (d - today) {
            0 -> "Today"
            1 -> "Tomorrow"
            else -> DateFormat.format("EEE", t).toString()
        }
    }

    private fun render() {
        list.removeAllViews()
        if (!allowed()) {
            count.text = ""
            list.addView(text(14f, 0x99FFFFFF.toInt()).apply { text = "Tap to show your calendar" })
            return
        }
        count.text = ""
        if (events.isEmpty()) {
            list.addView(text(14f, 0x99FFFFFF.toInt()).apply { text = "Nothing coming up this week" })
            return
        }
        val tf = DateFormat.getTimeFormat(context)
        val rowH = dp(40)
        val fit = ((height - dp(50)) / rowH).coerceIn(1, 12)
        events.take(fit).forEach { e ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { open(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id)) }
            }
            row.addView(View(context).apply {
                background = rounded(0xFF000000.toInt() or (e.color and 0xFFFFFF), dp(2).toFloat())
            }, LinearLayout.LayoutParams(dp(4), dp(28)))
            val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
            texts.addView(text(14f, bold = true).apply { text = e.title })
            texts.addView(text(12f, 0xB3FFFFFF.toInt()).apply {
                text = dayLabel(e.begin) + " · " + if (e.allDay) "All day" else tf.format(Date(e.begin)) + " – " + tf.format(Date(e.end))
                setPadding(0, dp(2), 0, 0)
            })
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            list.addView(row, LinearLayout.LayoutParams(MATCH, rowH))
        }
    }
}

// ------------------------------------------------------------------------------------ Weather & clock

/** Big clock and date with current weather and today's high/low (Open-Meteo, no account needed). */
class WeatherClockTile(ctx: Context, private val askPermission: () -> Unit) : TileFrame(ctx) {
    private val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(12), dp(18), dp(12)) }
    private val time = text(48f, thin = true)
    private val date = text(13f, 0xB3FFFFFF.toInt())
    private val wIcon = ImageView(ctx)
    private val temp = text(30f, thin = true)
    private val desc = text(12f, 0xB3FFFFFF.toInt())
    private val hilo = text(12f, 0x99FFFFFF.toInt())

    private val tick = object : Runnable {
        override fun run() {
            renderTime()
            main.postDelayed(this, 1000L * (60 - (System.currentTimeMillis() / 1000 % 60)).coerceAtLeast(1))
        }
    }
    private val fetchLoop = object : Runnable {
        override fun run() {
            fetch()
            main.postDelayed(this, 30 * 60_000L)
        }
    }

    init {
        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        left.addView(time)
        left.addView(date.apply { setPadding(dp(2), dp(4), 0, 0) })
        row.addView(left, LinearLayout.LayoutParams(0, WRAP, 1f))
        val right = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        wIcon.imageTintList = ColorStateList.valueOf(0xFFFFD27A.toInt())
        top.addView(wIcon, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(6) })
        top.addView(temp)
        right.addView(top)
        right.addView(desc.apply { gravity = Gravity.END })
        right.addView(hilo.apply { gravity = Gravity.END })
        row.addView(right)
        addView(row, LayoutParams(MATCH, MATCH))
        setOnClickListener {
            if (!allowed()) {
                askPermission()
            } else {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=weather")))
                } catch (_: Exception) {
                }
            }
        }
        showCached()
    }

    private fun allowed() = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.post(tick)
        main.post(fetchLoop)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(tick)
        main.removeCallbacks(fetchLoop)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Scale the clock with the tile.
        val px = (h * 0.36f).coerceIn(dp(26).toFloat(), dp(110).toFloat())
        post {
            time.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
            temp.setTextSize(TypedValue.COMPLEX_UNIT_PX, px * 0.6f)
        }
    }

    private fun renderTime() {
        val now = Date()
        time.text = DateFormat.format(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", now)
        date.text = DateFormat.format("EEEE, MMMM d", now)
    }

    private fun showCached() {
        val j = Prefs.sp(context).getString("weather_json", null) ?: run {
            temp.text = ""
            desc.text = if (allowed()) "Loading weather…" else "Tap to show weather"
            return
        }
        try {
            show(JSONObject(j))
        } catch (_: Exception) {
        }
    }

    private fun show(o: JSONObject) {
        val cur = o.getJSONObject("current")
        val daily = o.getJSONObject("daily")
        val code = cur.optInt("weather_code")
        val day = cur.optInt("is_day", 1) == 1
        temp.text = "${cur.optDouble("temperature_2m").roundToInt()}°"
        desc.text = describe(code)
        hilo.text = "H ${daily.getJSONArray("temperature_2m_max").optDouble(0).roundToInt()}°  L ${daily.getJSONArray("temperature_2m_min").optDouble(0).roundToInt()}°"
        wIcon.setImageResource(iconFor(code, day))
    }

    private fun describe(c: Int) = when (c) {
        0 -> "Clear"
        1, 2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        in 51..57 -> "Drizzle"
        in 61..67 -> "Rain"
        in 71..77 -> "Snow"
        in 80..82 -> "Showers"
        85, 86 -> "Snow showers"
        in 95..99 -> "Thunderstorms"
        else -> ""
    }

    private fun iconFor(c: Int, day: Boolean) = when (c) {
        0, 1 -> if (day) R.drawable.ic_sun else R.drawable.ic_moon
        2, 3, 45, 48 -> R.drawable.ic_cloud
        in 51..67, in 80..82 -> R.drawable.ic_rain
        in 71..77, 85, 86 -> R.drawable.ic_snow
        in 95..99 -> R.drawable.ic_flash
        else -> R.drawable.ic_cloud
    }

    private fun fetch() {
        if (!allowed()) {
            showCached()
            return
        }
        val app = context.applicationContext
        val lm = app.getSystemService(LocationManager::class.java)
        val loc: Location? = try {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER, "fused")
                .mapNotNull { p -> try { lm?.getLastKnownLocation(p) } catch (e: Exception) { null } }
                .maxByOrNull { it.time }
        } catch (e: SecurityException) {
            null
        }
        val sp = Prefs.sp(app)
        val lat = loc?.latitude ?: sp.getFloat("weather_lat", Float.NaN).toDouble()
        val lon = loc?.longitude ?: sp.getFloat("weather_lon", Float.NaN).toDouble()
        if (loc == null && lat.isNaN()) {
            // No fix yet: ask for one, then try again.
            try {
                lm?.getCurrentLocation(LocationManager.NETWORK_PROVIDER, null, app.mainExecutor) { l ->
                    if (l != null) {
                        sp.edit().putFloat("weather_lat", l.latitude.toFloat()).putFloat("weather_lon", l.longitude.toFloat()).apply()
                        fetch()
                    }
                }
            } catch (_: Exception) {
            }
            return
        }
        if (loc != null) sp.edit().putFloat("weather_lat", lat.toFloat()).putFloat("weather_lon", lon.toFloat()).apply()
        val unit = if (java.util.Locale.getDefault().country in setOf("US", "LR", "MM")) "fahrenheit" else "celsius"
        thread {
            try {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min" +
                    "&temperature_unit=$unit&timezone=auto&forecast_days=1"
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val o = JSONObject(body)
                sp.edit().putString("weather_json", body).apply()
                main.post { show(o) }
            } catch (_: Exception) {
            }
        }
    }
}

// ------------------------------------------------------------------------------- Home Assistant tile

/** One Home Assistant device or scene: shows its state; tap to toggle / lock / start / run. */
class HaTile(ctx: Context, private val entityId: String, private val name: String) : TileFrame(ctx) {
    private val domain = entityId.substringBefore('.')
    private val circle = ImageView(ctx)
    private val title = text(14f, bold = true)
    private val state = text(12f, 0xB3FFFFFF.toInt())
    private var current = ""
    private val poll = object : Runnable {
        override fun run() {
            if (onScreen()) load()
            main.postDelayed(this, 30_000L)
        }
    }

    init {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        circle.setImageResource(iconRes())
        circle.setPadding(dp(9), dp(9), dp(9), dp(9))
        row.addView(circle, LinearLayout.LayoutParams(dp(40), dp(40)))
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        title.text = name
        texts.addView(title)
        texts.addView(state.apply { setPadding(0, dp(3), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(row, LayoutParams(MATCH, MATCH))
        paint(false)
        setOnClickListener { act() }
    }

    private fun iconRes() = when (domain) {
        "light" -> R.drawable.ic_bulb
        "lock" -> R.drawable.ic_lock
        "climate", "sensor" -> R.drawable.ic_thermo
        "scene", "script" -> R.drawable.ic_flash
        "switch", "fan", "input_boolean", "media_player" -> R.drawable.ic_power
        else -> R.drawable.ic_home
    }

    private fun isOn(s: String) = s in setOf("on", "open", "unlocked", "cleaning", "playing", "heat", "cool", "heat_cool", "auto")

    private fun paint(on: Boolean) {
        circle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (on) 0xFFFFC857.toInt() else 0x26FFFFFF)
        }
        circle.imageTintList = ColorStateList.valueOf(if (on) 0xFF0E1116.toInt() else Color.WHITE)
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

    private fun load() {
        val app = context.applicationContext
        thread {
            val body = HomeAssistant.get(app, "/api/states/$entityId")
            main.post {
                if (body == null) {
                    state.text = if (HomeAssistant.configured(app)) "Can't reach Home Assistant" else "Set up Home Assistant in settings"
                    return@post
                }
                try {
                    val o = JSONObject(body)
                    current = o.optString("state")
                    val unit = o.optJSONObject("attributes")?.optString("unit_of_measurement").orEmpty()
                    state.text = pretty(current, unit, o.optJSONObject("attributes"))
                    paint(isOn(current))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun pretty(s: String, unit: String, attrs: JSONObject?): String {
        if (domain == "climate") {
            val t = attrs?.optDouble("current_temperature")
            if (t != null && !t.isNaN()) return "${t.roundToInt()}° · $s"
        }
        if (unit.isNotEmpty()) return "$s $unit"
        return s.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun act() {
        // A thermostat needs more than a toggle: open the Home panel with its − / + controls.
        if (domain == "climate") { HomeDashboard.show(context); return }
        val (svcDomain, svc) = when (domain) {
            "light", "switch", "fan", "input_boolean", "cover" -> domain to "toggle"
            "media_player" -> domain to "media_play_pause"
            "lock" -> domain to (if (current == "locked") "unlock" else "lock")
            "vacuum" -> domain to (if (current == "cleaning") "return_to_base" else "start")
            "scene", "script" -> domain to "turn_on"
            "button" -> domain to "press"
            else -> return
        }
        paint(!isOn(current))
        val app = context.applicationContext
        thread {
            HomeAssistant.service(app, svcDomain, svc, entityId)
            main.postDelayed({ load() }, 900)
        }
    }

    companion object {
        val DOMAINS = setOf(
            "light", "switch", "lock", "cover", "fan", "vacuum", "scene", "script", "climate", "sensor",
            "binary_sensor", "media_player", "input_boolean", "button",
        )

        /** Entities to choose from: (entity_id, friendly name), sorted by name. Blocking. */
        fun list(c: Context): List<Pair<String, String>>? {
            val body = HomeAssistant.get(c, "/api/states") ?: return null
            return try {
                val arr = JSONArray(body)
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .filter { it.optString("entity_id").substringBefore('.') in DOMAINS }
                    .map { it.optString("entity_id") to (it.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: it.optString("entity_id")) }
                    .sortedBy { it.second.lowercase() }
            } catch (e: Exception) {
                null
            }
        }
    }
}
