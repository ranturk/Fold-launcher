package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Lives around the camera hole at the top of the screen, above every app (through the accessibility
 * service), never taking touches:
 *  - **Island**: a black pill hugging the hole that stretches out with a springy motion for music,
 *    charging and new notifications, then melts back into the hole.
 *  - **Buddy**: a tiny robot of our own who peeks out from behind the hole, hangs from it and wanders
 *    along the status bar now and then.
 * Prefs: punch_island, punch_buddy.
 */
object PunchOverlay {
    private var svc: AccessibilityService? = null
    private var wm: WindowManager? = null
    private var view: PunchView? = null
    private val main = Handler(Looper.getMainLooper())
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == "punch_island" || k == "punch_buddy" || k == "punch_status") main.post { refresh() } else if (k == "punch_where") main.post { applyWhere() }
    }

    /** Whether the launcher's home screen is in front (where the real status bar is hidden). */
    private var home = true
    fun setHome(h: Boolean) {
        if (h == home) return
        home = h
        main.post { applyWhere() }
    }

    /** "Only on the home screen": fade everything away over other apps, where Samsung's status bar stays. */
    private fun applyWhere() {
        val s = svc ?: return
        val show = home || Prefs.sp(s).getString("punch_where", "home") == "everywhere"
        view?.let { v -> v.animate().cancel(); v.animate().alpha(if (show) 1f else 0f).setDuration(if (show) 260 else 160).start() }
        view?.shown = show
        tapView?.let { t ->
            val lp = t.layoutParams as? WindowManager.LayoutParams ?: return
            val flags = if (show) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (flags != lp.flags) { lp.flags = flags; try { wm?.updateViewLayout(t, lp) } catch (_: Exception) {} }
        }
    }

    fun start(s: AccessibilityService) {
        svc = s
        Prefs.sp(s).registerOnSharedPreferenceChangeListener(prefListener)
        refresh()
    }

    fun stop() {
        remove()
        svc?.let { Prefs.sp(it).unregisterOnSharedPreferenceChangeListener(prefListener) }
        svc = null
    }

    /** Folding, unfolding or rotating moves the hole: rebuild once things settle. */
    fun onConfig() { main.removeCallbacks(rebuild); main.postDelayed(rebuild, 600) }
    private val rebuild = Runnable { refresh() }

    private fun remove() {
        tapView?.let { t -> try { wm?.removeView(t) } catch (_: Exception) {} }
        tapView = null
        view?.let { v -> v.release(); try { wm?.removeView(v) } catch (_: Exception) {} }
        view = null
    }

    fun refresh() {
        remove()
        val s = svc ?: return
        val island = Prefs.bool(s, "punch_island", true)
        val buddy = Prefs.bool(s, "punch_buddy", true)
        if (!island && !buddy) return
        val display = s.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val dm = s.resources.displayMetrics
        // The hole: a small cut-out along the top edge (none in landscape, so nothing shows then).
        val hole = display.cutout?.boundingRects?.firstOrNull { it.top <= 4 && it.width() < dm.widthPixels / 3 && it.height() > 0 } ?: return
        val manager = s.getSystemService(WindowManager::class.java) ?: return
        val d = dm.density
        val v = PunchView(s, RectF(hole), island, buddy, Prefs.bool(s, "punch_status", true))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, (hole.bottom + 250 * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        try { manager.addView(v, lp); wm = manager; view = v } catch (_: Exception) { return }
        // A small invisible touch area over the island, so tapping it opens the status panel.
        if (island) {
            val tap = TapView(s, v)
            val tlp = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            try { manager.addView(tap, tlp); tapView = tap; v.onTapArea = { r -> moveTap(r) } } catch (_: Exception) {}
        }
        applyWhere()
    }

    private var tapView: TapView? = null

    /** Keeps the touch area over the island (or the open panel), in screen pixels. */
    private fun moveTap(r: android.graphics.Rect) {
        val t = tapView ?: return
        val lp = t.layoutParams as? WindowManager.LayoutParams ?: return
        if (lp.x == r.left && lp.y == r.top && lp.width == r.width() && lp.height == r.height()) return
        lp.x = r.left; lp.y = r.top; lp.width = r.width().coerceAtLeast(1); lp.height = r.height().coerceAtLeast(1)
        try { wm?.updateViewLayout(t, lp) } catch (_: Exception) {}
    }

    private class TapView(ctx: Context, private val island: PunchView) : View(ctx) {
        private val loc = IntArray(2)
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_OUTSIDE -> island.collapse()
                android.view.MotionEvent.ACTION_UP -> {
                    getLocationOnScreen(loc)
                    island.onTap(e.x + loc[0], e.y + loc[1])
                }
            }
            return true
        }
    }

    private class PunchView(private val ctx: Context, private val holeScreen: RectF, private val island: Boolean, private val buddy: Boolean,
                            private val statusMode: Boolean) : View(ctx) {
        /** False while hidden over other apps: no buddy outings, no pop-outs, panel closed. */
        var shown = true
            set(v) { field = v; if (!v) collapse() }
        /** Tells the touch window where the island (or open panel) is, in screen pixels. */
        var onTapArea: ((android.graphics.Rect) -> Unit)? = null
        // ---------------- status panel (tap the island)
        private var expanded = false
        private var expandedAt = 0L
        private val btnNotes = RectF(); private val btnQuick = RectF()
        private var battPct = -1; private var charging = false
        private val battery = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                i ?: return
                val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                battPct = if (lvl >= 0) lvl * 100 / sc.coerceAtLeast(1) else -1
                val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
                invalidate()
            }
        }
        private val tick = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { invalidate(); if (expanded && SystemClock.uptimeMillis() - expandedAt > 60_000) collapse() }
        }

        fun onTap(sx: Float, sy: Float) {
            val x = sx - loc[0]; val y = sy - loc[1]
            if (!expanded) { expanded = true; expandedAt = SystemClock.uptimeMillis(); performHaptic(); wV += 600 * d; kick(); main.postDelayed(autoClose, 9_000); return }
            val svc = ctx as? AccessibilityService
            when {
                btnNotes.contains(x, y) -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                btnQuick.contains(x, y) -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            }
            collapse()
        }

        private val autoClose = Runnable { collapse() }
        fun collapse() { if (!expanded) return; expanded = false; main.removeCallbacks(autoClose); kick() }
        private fun performHaptic() { performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK) }

        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val d = resources.displayMetrics.density
        private val main = Handler(Looper.getMainLooper())
        private val hole = RectF()
        private val loc = IntArray(2)
        private var last = 0L
        private var t = 0f

        // ---------------- island state
        private var w = 0f; private var wV = 0f
        private var h = 0f; private var hV = 0f
        private var content = 0f                      // fades content in once the pill is wide enough
        private var transientUntil = 0L
        private var tIcon: Drawable? = null
        private var tIconBmp: Bitmap? = null
        private var tTitle = ""; private var tSub = ""; private var tAccent = Color.WHITE; private var tTint = false
        private var mc: MediaController? = null
        private var playing = false
        private var art: Bitmap? = null
        private var seen = HashSet<String>()

        // ---------------- buddy state
        private enum class Act { HIDDEN, PEEK, HANG, WALK }
        private var act = Act.HIDDEN
        private var actStart = 0f
        private var actLen = 0f
        private var side = 1f
        private var nextActAt = 0L

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            seen.addAll(NotifStore.byPkg.values.flatten().map { it.key })
            nextActAt = SystemClock.uptimeMillis() + 6_000
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (island) {
                NotifStore.addListener(notesListener)
                try { ctx.registerReceiver(power, IntentFilter(Intent.ACTION_POWER_CONNECTED)) } catch (_: Exception) {}
                try {
                    val msm = ctx.getSystemService(MediaSessionManager::class.java)
                    val comp = ComponentName(ctx, BadgeService::class.java)
                    msm?.addOnActiveSessionsChangedListener(sessions, comp, main)
                    pickSession(msm?.getActiveSessions(comp))
                } catch (_: Exception) {}
            }
            if (buddy) main.postDelayed(buddyTick, 4_000)
            if (island) {
                try { ctx.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) {}
                try { ctx.registerReceiver(tick, IntentFilter(Intent.ACTION_TIME_TICK)) } catch (_: Exception) {}
            }
            kick()
        }

        fun release() {
            main.removeCallbacksAndMessages(null)
            NotifStore.removeListener(notesListener)
            try { ctx.unregisterReceiver(power) } catch (_: Exception) {}
            try { ctx.unregisterReceiver(battery) } catch (_: Exception) {}
            try { ctx.unregisterReceiver(tick) } catch (_: Exception) {}
            try { ctx.getSystemService(MediaSessionManager::class.java)?.removeOnActiveSessionsChangedListener(sessions) } catch (_: Exception) {}
            mc?.unregisterCallback(mcCb); mc = null
        }

        override fun onDetachedFromWindow() { release(); super.onDetachedFromWindow() }

        override fun onLayout(changed: Boolean, l: Int, tt: Int, r: Int, b: Int) {
            super.onLayout(changed, l, tt, r, b)
            getLocationOnScreen(loc)
            hole.set(holeScreen.left - loc[0], holeScreen.top - loc[1], holeScreen.right - loc[0], holeScreen.bottom - loc[1])
            val r0 = holeR()
            if (w == 0f) { w = idleW(r0); h = idleH(r0) }
        }

        private fun holeR() = min(hole.width(), hole.height()) / 2f
        private fun idleW(r: Float) = r * 2 + 14 * d + (if (statusMode) 2 * 50 * d else 0f)
        private fun idleH(r: Float) = r * 2 + 8 * d

        // ---------------- events for the island
        private val notesListener: () -> Unit = { main.post { onNotes() } }
        private fun onNotes() {
            val now = System.currentTimeMillis()
            val all = NotifStore.byPkg.flatMap { (pkg, l) -> l.map { pkg to it } }
            val fresh = all.filter { it.second.key !in seen && now - it.second.time < 20_000 }
                .filter { (pkg, _) -> pkg != mc?.packageName }
                .maxByOrNull { it.second.time }
            seen = all.map { it.second.key }.toHashSet()
            if (fresh != null) {
                val (pkg, n) = fresh
                val icon = try { ctx.packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
                showTransient(icon, null, n.title.ifBlank { "Notification" }, n.text.replace('\n', ' '), Color.WHITE)
            }
        }

        private val power = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                main.postDelayed({
                    val pct = ctx.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    showTransient(ctx.getDrawable(R.drawable.ic_bolt), null, "Charging", if (pct >= 0) "$pct%" else "", 0xFF6CDB8B.toInt(), tint = true)
                }, 300)
            }
        }

        private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { pickSession(it) }
        private val mcCb = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) { update() }
            override fun onMetadataChanged(metadata: MediaMetadata?) { update() }
            override fun onSessionDestroyed() { mc = null; playing = false; kick() }
        }

        private fun pickSession(list: List<MediaController>?) {
            val best = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
            if (best?.sessionToken != mc?.sessionToken) {
                mc?.unregisterCallback(mcCb)
                mc = best
                best?.registerCallback(mcCb, main)
            }
            update()
        }

        private fun update() {
            val was = playing
            playing = mc?.playbackState?.state == PlaybackState.STATE_PLAYING
            val md = mc?.metadata
            art = md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            if (playing && !was && md != null) {
                // A new song or playback started: introduce it briefly, then sit compact with a waveform.
                showTransient(null, art, md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Playing",
                    md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "", 0xFFFFB35C.toInt())
            }
            kick()
        }

        private fun showTransient(icon: Drawable?, bmp: Bitmap?, title: String, sub: String, accent: Int, tint: Boolean = false) {
            if (!island || !shown) return
            tIcon = icon?.mutate(); tIconBmp = bmp; tTitle = title; tSub = sub; tAccent = accent; tTint = tint
            transientUntil = SystemClock.uptimeMillis() + 3_400
            wV += 900 * d   // a little extra kick so it bounces out
            kick()
        }

        // ---------------- buddy scheduling
        private val buddyTick = object : Runnable {
            override fun run() {
                if (act == Act.HIDDEN && SystemClock.uptimeMillis() >= nextActAt && isShown && shown) {
                    act = listOf(Act.PEEK, Act.PEEK, Act.HANG, Act.WALK).random()
                    side = if (Random.nextBoolean()) 1f else -1f
                    actStart = t
                    actLen = when (act) { Act.PEEK -> 5.5f; Act.HANG -> 7.5f; else -> 9f }
                    kick()
                }
                main.postDelayed(this, 2_000)
            }
        }

        // ---------------- animation loop (only runs while something is moving)
        private var lastExpanded = false
        private var lastTransient = false
        private fun kick() { if (last == 0L) { last = SystemClock.uptimeMillis(); postOnAnimation(frame) } }

        private val frame = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val dt = ((now - last) / 1000f).coerceIn(0.001f, 0.033f)
                last = now; t += dt
                val r0 = holeR()
                val sw = width.toFloat()
                val transient = now < transientUntil
                val (tw, th) = when {
                    !island -> 0f to 0f
                    expanded -> min(360 * d, sw - 16 * d) to 196 * d
                    transient -> min(330 * d, sw - 24 * d) to max(idleH(r0), 44 * d)
                    playing && !statusMode -> idleW(r0) + 96 * d to idleH(r0)
                    else -> idleW(r0) to idleH(r0)
                }
                // Keep the touch area on the island (or the open panel).
                val tcx = hole.centerX().coerceIn(tw / 2 + 8 * d, sw - tw / 2 - 8 * d)
                val top = hole.centerY() - idleH(r0) / 2
                onTapArea?.invoke(android.graphics.Rect((tcx - tw / 2 - 6 * d + loc[0]).toInt(), (top - 4 * d + loc[1]).toInt().coerceAtLeast(0),
                    (tcx + tw / 2 + 6 * d + loc[0]).toInt(), (top + th + 6 * d + loc[1]).toInt()))
                val k = 230f; val z = 0.55f
                wV += (k * (tw - w) - 2 * z * sqrt(k) * wV) * dt; w += wV * dt
                hV += (k * (th - h) - 2 * z * sqrt(k) * hV) * dt; h += hV * dt
                val contentT = if ((expanded || transient || playing || statusMode) && abs(w - tw) < 40 * d) 1f else 0f
                content += (contentT - content) * min(1f, dt * (if (contentT > content) 7f else 14f))
                if (act != Act.HIDDEN && t - actStart > actLen) {
                    act = Act.HIDDEN
                    nextActAt = now + Random.nextLong(25_000, 75_000)
                }
                invalidate()
                val moving = abs(w - tw) > 0.5f || abs(wV) > 1f || abs(h - th) > 0.5f || abs(hV) > 1f ||
                    abs(content - contentT) > 0.01f || ((transient || playing) && shown) || act != Act.HIDDEN
                if (lastExpanded != expanded || lastTransient != transient) { lastExpanded = expanded; lastTransient = transient; content = 0f }
                if (moving) postOnAnimation(this) else last = 0L
            }
        }

        override fun onDraw(c: Canvas) {
            if (hole.isEmpty) return
            val r0 = holeR()
            val hx = hole.centerX(); val hy = hole.centerY()
            if (buddy) drawBuddy(c, hx, hy, r0)
            if (island && w > 0f) {
                val cx = hx.coerceIn(w / 2 + 8 * d, width - w / 2 - 8 * d)
                // Grows downward from the hole, like a drop hanging off it.
                val top = hy - idleH(r0) / 2
                val rect = RectF(cx - w / 2, top, cx + w / 2, top + h)
                p.shader = null; p.style = Paint.Style.FILL; p.color = Color.BLACK
                val rad = min(h / 2, idleH(r0) / 2 + (h - idleH(r0)) * 0.12f + 6 * d * ((h - idleH(r0)) / (150 * d)).coerceIn(0f, 1f))
                c.drawRoundRect(rect, rad, rad, p)
                if (content > 0.02f) {
                    when {
                        expanded -> drawPanel(c, rect)
                        SystemClock.uptimeMillis() < transientUntil || (playing && !statusMode) -> drawIslandContent(c, rect, r0)
                        statusMode -> drawStatusPill(c, rect)
                    }
                }
            } else if (buddy) {
                // The hole itself hides the buddy when he's behind it.
                p.shader = null; p.color = Color.BLACK
                c.drawCircle(hx, hy, r0 + 1.5f * d, p)
            }
        }

        private fun timeText(): String = android.text.format.DateFormat.format(if (android.text.format.DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm", System.currentTimeMillis()).toString()

        private fun drawBattery(c: Canvas, x: Float, cy: Float, a: Int, scale: Float = 1f) {
            // A tiny battery: outline, fill to the level (green while charging), little nub.
            val bw = 20 * d * scale; val bh = 10 * d * scale
            val r = RectF(x, cy - bh / 2, x + bw, cy + bh / 2)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.color = Color.WHITE; p.alpha = (a * 0.6f).toInt()
            c.drawRoundRect(r, 3 * d * scale, 3 * d * scale, p)
            p.style = Paint.Style.FILL
            c.drawRoundRect(r.right + 1 * d, cy - 2 * d * scale, r.right + 2.6f * d, cy + 2 * d * scale, 1 * d, 1 * d, p)
            val lvl = (battPct.coerceIn(0, 100)) / 100f
            p.color = when { charging -> 0xFF6CDB8B.toInt(); battPct in 0..15 -> 0xFFFF6B5E.toInt(); else -> Color.WHITE }; p.alpha = a
            c.drawRoundRect(r.left + 2 * d, r.top + 2 * d, r.left + 2 * d + (r.width() - 4 * d) * lvl, r.bottom - 2 * d, 1.5f * d, 1.5f * d, p)
            p.alpha = 255
        }

        /** The always-there pill: time on the left of the hole, battery on the right. */
        private fun drawStatusPill(c: Canvas, r: RectF) {
            val a = (255 * content).toInt()
            tp.textAlign = Paint.Align.LEFT; tp.typeface = android.graphics.Typeface.DEFAULT_BOLD; tp.textSize = 12.5f * d; tp.color = Color.WHITE; tp.alpha = a
            val cy = r.centerY() + 4.3f * d
            c.drawText(timeText(), r.left + 12 * d, cy, tp)
            if (playing) {
                p.color = 0xFFFFB35C.toInt(); p.alpha = a
                for (i in 0 until 4) {
                    val bh = (0.35f + 0.65f * abs(sin(t * (5.3f + i * 1.7f) + i))) * (r.height() - 12 * d)
                    val x = r.right - 12 * d - i * 5 * d
                    c.drawRoundRect(x - 1.5f * d, r.centerY() - bh / 2, x + 1.5f * d, r.centerY() + bh / 2, 1.5f * d, 1.5f * d, p)
                }
                p.alpha = 255
            } else if (battPct >= 0) {
                tp.textAlign = Paint.Align.RIGHT; tp.textSize = 11.5f * d
                val bx = r.right - 12 * d - 22.6f * d
                drawBattery(c, bx, r.centerY(), a)
                c.drawText("$battPct", bx - 4 * d, cy, tp)
                tp.textAlign = Paint.Align.LEFT
            }
        }

        /** Tapped open: time and date, battery, connections, sound mode, alarm, waiting notifications. */
        private fun drawPanel(c: Canvas, r: RectF) {
            val a = (255 * content).toInt()
            val pad = 18 * d
            val top = r.top + idleH(holeR()) + 4 * d
            tp.textAlign = Paint.Align.LEFT; tp.color = Color.WHITE
            // Time and date
            tp.typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            tp.textSize = 40 * d; tp.alpha = a
            c.drawText(timeText(), r.left + pad, top + 36 * d, tp)
            tp.typeface = android.graphics.Typeface.DEFAULT; tp.textSize = 13 * d; tp.alpha = (a * 0.7f).toInt()
            c.drawText(android.text.format.DateFormat.format("EEEE, MMM d", System.currentTimeMillis()).toString(), r.left + pad, top + 56 * d, tp)
            // Battery on the right
            if (battPct >= 0) {
                tp.textAlign = Paint.Align.RIGHT; tp.typeface = android.graphics.Typeface.DEFAULT_BOLD; tp.textSize = 22 * d; tp.alpha = a
                c.drawText("$battPct%", r.right - pad, top + 30 * d, tp)
                drawBattery(c, r.right - pad - 32 * d, top + 46 * d, a, 1.4f)
                if (charging) { tp.textSize = 11 * d; tp.typeface = android.graphics.Typeface.DEFAULT; tp.color = 0xFF6CDB8B.toInt(); tp.alpha = a; c.drawText("Charging", r.right - pad, top + 66 * d, tp); tp.color = Color.WHITE }
                tp.textAlign = Paint.Align.LEFT
            }
            // Status chips: Wi‑Fi, mobile signal, Bluetooth, sound mode, alarm
            val chips = ArrayList<Pair<Int, String>>()
            try {
                val wm = ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                if (caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    @Suppress("DEPRECATION") val ssid = wm?.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && !it.startsWith("<") }
                    chips += R.drawable.ic_wifi to (ssid ?: "Wi‑Fi")
                } else chips += R.drawable.ic_wifi to (if (wm?.isWifiEnabled == true) "Not connected" else "Wi‑Fi off")
            } catch (_: Exception) {}
            try {
                val tm = ctx.getSystemService(android.telephony.TelephonyManager::class.java)
                val lvl = tm?.signalStrength?.level
                if (lvl != null) chips += 0 to ("▂▄▆█".take(lvl.coerceIn(1, 4)) + "  " + (tm?.networkOperatorName ?: "")).trim()
            } catch (_: Exception) {}
            try {
                val bt = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
                if (bt?.isEnabled == true) chips += R.drawable.ic_bluetooth to "On"
            } catch (_: Exception) {}
            try {
                val am = ctx.getSystemService(android.media.AudioManager::class.java)
                when (am?.ringerMode) {
                    android.media.AudioManager.RINGER_MODE_VIBRATE -> chips += R.drawable.ic_volume_off to "Vibrate"
                    android.media.AudioManager.RINGER_MODE_SILENT -> chips += R.drawable.ic_volume_off to "Silent"
                    else -> chips += R.drawable.ic_volume to "Sound"
                }
            } catch (_: Exception) {}
            try {
                ctx.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.let {
                    chips += R.drawable.ic_alarm to android.text.format.DateFormat.format(if (android.text.format.DateFormat.is24HourFormat(ctx)) "EEE HH:mm" else "EEE h:mm a", it.triggerTime).toString()
                }
            } catch (_: Exception) {}
            var x = r.left + pad - 2 * d
            var y = top + 74 * d
            tp.typeface = android.graphics.Typeface.DEFAULT; tp.textSize = 12 * d
            for ((icon, label) in chips) {
                val lw = tp.measureText(label).coerceAtMost(110 * d)
                val cw = (if (icon != 0) 20 * d else 0f) + lw + 16 * d
                if (x + cw > r.right - pad + 2 * d) { x = r.left + pad - 2 * d; y += 30 * d }
                if (y + 24 * d > r.bottom - 44 * d) break
                p.color = 0xFF1E2128.toInt(); p.alpha = a
                c.drawRoundRect(x, y, x + cw, y + 24 * d, 12 * d, 12 * d, p)
                var tx = x + 8 * d
                if (icon != 0) ctx.getDrawable(icon)?.mutate()?.let { ic -> ic.setTint(Color.WHITE); ic.alpha = a; ic.setBounds(tx.toInt(), (y + 5 * d).toInt(), (tx + 14 * d).toInt(), (y + 19 * d).toInt()); ic.draw(c) }
                if (icon != 0) tx += 18 * d
                tp.color = Color.WHITE; tp.alpha = a
                c.drawText(TextUtils.ellipsize(label, tp, lw, TextUtils.TruncateAt.END).toString(), tx, y + 16.5f * d, tp)
                x += cw + 6 * d
            }
            // Bottom row: waiting notifications' app icons, and the two system panels.
            val by = r.bottom - 38 * d
            val pkgs = NotifStore.byPkg.filterValues { it.isNotEmpty() }.keys.take(6)
            var ix = r.left + pad
            for (pkg in pkgs) {
                try { ctx.packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }?.let { ic ->
                    ic.alpha = a; ic.setBounds(ix.toInt(), (by + 4 * d).toInt(), (ix + 22 * d).toInt(), (by + 26 * d).toInt()); ic.draw(c)
                    ix += 27 * d
                }
            }
            tp.typeface = android.graphics.Typeface.DEFAULT_BOLD; tp.textSize = 11.5f * d; tp.textAlign = Paint.Align.CENTER
            val bw = 84 * d
            btnQuick.set(r.right - pad - bw, by, r.right - pad, by + 30 * d)
            btnNotes.set(btnQuick.left - 6 * d - bw, by, btnQuick.left - 6 * d, by + 30 * d)
            for ((b, label) in listOf(btnNotes to "Notifications", btnQuick to "Quick panel")) {
                p.color = 0xFF2A2E37.toInt(); p.alpha = a; c.drawRoundRect(b, 15 * d, 15 * d, p)
                tp.color = Color.WHITE; tp.alpha = a; c.drawText(label, b.centerX(), b.centerY() + 4 * d, tp)
            }
            tp.textAlign = Paint.Align.LEFT; p.alpha = 255
        }

        private fun drawIslandContent(c: Canvas, r: RectF, r0: Float) {
            val a = (255 * content).toInt()
            val transient = SystemClock.uptimeMillis() < transientUntil
            val pad = 8 * d
            if (transient) {
                val s = r.height() - pad * 1.4f
                val ix = r.left + pad + 2 * d; val iy = r.centerY() - s / 2
                tIconBmp?.let { b ->
                    c.save(); val path = android.graphics.Path().apply { addRoundRect(RectF(ix, iy, ix + s, iy + s), 8 * d, 8 * d, android.graphics.Path.Direction.CW) }
                    c.clipPath(path); p.alpha = a
                    c.drawBitmap(b, null, RectF(ix, iy, ix + s, iy + s), p); c.restore(); p.alpha = 255
                } ?: tIcon?.let { ic ->
                    ic.setBounds(ix.toInt(), iy.toInt(), (ix + s).toInt(), (iy + s).toInt())
                    if (tTint) ic.setTint(tAccent)
                    ic.alpha = a; ic.draw(c)
                }
                // Keep text clear of the hole itself.
                val holeL = hole.left - 6 * d; val holeR = hole.right + 6 * d
                val tx = ix + s + 10 * d
                val maxW = (if (holeL > tx && holeL < r.right) holeL else r.right - pad) - tx
                val subRight = r.right - pad
                tp.typeface = android.graphics.Typeface.DEFAULT_BOLD; tp.textSize = 13.5f * d; tp.color = Color.WHITE; tp.alpha = a
                if (tSub.isNotBlank() && maxW < (r.right - tx) * 0.6f && holeR < subRight) {
                    // Hole in the middle: title on the left of it, detail on the right.
                    c.drawText(TextUtils.ellipsize(tTitle, tp, maxW, TextUtils.TruncateAt.END).toString(), tx, r.centerY() + 5 * d, tp)
                    tp.typeface = android.graphics.Typeface.DEFAULT; tp.color = tAccent; tp.alpha = a
                    tp.textAlign = Paint.Align.RIGHT
                    c.drawText(TextUtils.ellipsize(tSub, tp, subRight - holeR - 4 * d, TextUtils.TruncateAt.END).toString(), subRight, r.centerY() + 5 * d, tp)
                    tp.textAlign = Paint.Align.LEFT
                } else {
                    c.drawText(TextUtils.ellipsize(tTitle, tp, r.right - pad - tx, TextUtils.TruncateAt.END).toString(), tx, r.centerY() - 1 * d, tp)
                    tp.typeface = android.graphics.Typeface.DEFAULT; tp.textSize = 12f * d; tp.color = tAccent; tp.alpha = (a * 0.85f).toInt()
                    if (tSub.isNotBlank()) c.drawText(TextUtils.ellipsize(tSub, tp, r.right - pad - tx, TextUtils.TruncateAt.END).toString(), tx, r.centerY() + 13 * d, tp)
                }
            } else if (playing) {
                // Compact: album art on the left of the hole, a little waveform on the right.
                val s = r.height() - 8 * d
                val ix = r.left + 5 * d; val iy = r.centerY() - s / 2
                art?.let { b ->
                    c.save(); val path = android.graphics.Path().apply { addCircle(ix + s / 2, iy + s / 2, s / 2, android.graphics.Path.Direction.CW) }
                    c.clipPath(path); p.alpha = a; c.drawBitmap(b, null, RectF(ix, iy, ix + s, iy + s), p); c.restore(); p.alpha = 255
                } ?: run { p.color = 0xFFFFB35C.toInt(); p.alpha = a; c.drawCircle(ix + s / 2, iy + s / 2, s / 3, p) }
                p.color = 0xFFFFB35C.toInt(); p.alpha = a
                val bx = r.right - 9 * d
                for (i in 0 until 4) {
                    val bh = (0.35f + 0.65f * abs(sin(t * (5.3f + i * 1.7f) + i))) * (r.height() - 12 * d)
                    val x = bx - i * 5 * d
                    c.drawRoundRect(x - 1.5f * d, r.centerY() - bh / 2, x + 1.5f * d, r.centerY() + bh / 2, 1.5f * d, 1.5f * d, p)
                }
                p.alpha = 255
            }
        }

        // ---------------- the little robot
        private fun drawBuddy(c: Canvas, hx: Float, hy: Float, r0: Float) {
            if (act == Act.HIDDEN) return
            val u = ((t - actStart) / actLen).coerceIn(0f, 1f)
            val bodyH = 17 * d
            var x = hx; var y = hy; var tilt = 0f; var look = 0f; var walkPhase = 0f
            var armsUp = false
            fun ease(v: Float) = (1 - cos(v.coerceIn(0f, 1f) * Math.PI.toFloat())) / 2
            when (act) {
                Act.PEEK -> {
                    // Slides out sideways from behind the hole, leans, looks around, slips back.
                    val out = when { u < 0.18f -> ease(u / 0.18f); u > 0.82f -> 1 - ease((u - 0.82f) / 0.18f); else -> 1f }
                    x = hx + side * (r0 * 0.2f + out * (r0 + 6 * d))
                    tilt = side * 14f * out
                    look = if (u in 0.25f..0.75f) sin((u - 0.25f) * 12f) * 0.9f else side * 0.5f
                }
                Act.HANG -> {
                    // Drops down and hangs from the bottom of the hole by both hands, swinging gently.
                    val drop = when { u < 0.15f -> ease(u / 0.15f); u > 0.85f -> 1 - ease((u - 0.85f) / 0.15f); else -> 1f }
                    tilt = sin((t - actStart) * 3.2f) * 16f * (1f - u * 0.6f) * drop
                    val anchor = hy + r0
                    y = hy + (anchor + bodyH * 0.62f + 2 * d - hy) * drop
                    look = sin((t - actStart) * 1.3f) * 0.8f
                    armsUp = true
                }
                Act.WALK -> {
                    // Pops out, strolls along the status bar, has a look, strolls back.
                    val dist = 64 * d
                    val pos = when { u < 0.4f -> ease(u / 0.4f); u > 0.6f -> 1 - ease((u - 0.6f) / 0.4f); else -> 1f }
                    x = hx + side * (r0 * 0.3f + pos * dist)
                    y = hy + sin(t * 14f) * (if (u < 0.4f || u > 0.6f) 0.8f * d else 0f)
                    walkPhase = if (u < 0.4f || u > 0.6f) t * 14f else 0f
                    look = when { u < 0.4f -> side; u > 0.6f -> -side; else -> sin((u - 0.4f) * 30f) }
                }
                Act.HIDDEN -> {}
            }
            c.save()
            // Hanging swings around the hands on the hole's edge; otherwise he leans from his feet.
            if (armsUp) c.rotate(tilt, hx, hy + r0) else c.rotate(tilt, x, y + bodyH / 2)
            drawRobot(c, x, y, bodyH, look, walkPhase, armsUp)
            c.restore()
        }

        /** Our own little robot: a rounded white body, a dark visor with two glowing eyes and a blinking antenna. */
        private fun drawRobot(c: Canvas, x: Float, y: Float, bh: Float, look: Float, walk: Float, armsUp: Boolean) {
            val bw = bh * 0.78f
            p.shader = null; p.style = Paint.Style.FILL
            // legs
            p.color = 0xFFB9C0CB.toInt()
            val legY = y + bh * 0.38f
            for (s in listOf(-1f, 1f)) {
                val lift = if (walk != 0f) max(0f, sin(walk + if (s > 0) Math.PI.toFloat() else 0f)) * 2 * d else 0f
                c.drawRoundRect(x + s * bw * 0.22f - 1.6f * d, legY - lift, x + s * bw * 0.22f + 1.6f * d, legY + 4.5f * d - lift, 1.6f * d, 1.6f * d, p)
            }
            // arms
            p.strokeWidth = 2.2f * d; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFFD7DCE3.toInt(); p.style = Paint.Style.STROKE
            for (s in listOf(-1f, 1f)) {
                val sx = x + s * bw * 0.5f; val sy = y - bh * 0.05f
                if (armsUp) c.drawLine(sx, sy, x + s * bw * 0.32f, y - bh * 0.62f - 2 * d, p)
                else c.drawLine(sx, sy, sx + s * 2.5f * d, sy + bh * 0.22f + sin(walk + s) * 1.2f * d, p)
            }
            p.style = Paint.Style.FILL
            // body
            val body = RectF(x - bw / 2, y - bh / 2, x + bw / 2, y + bh * 0.42f)
            p.color = 0xFFEEF1F5.toInt(); c.drawRoundRect(body, bw * 0.42f, bw * 0.42f, p)
            p.color = 0x22000000; c.drawRoundRect(RectF(body.left, body.centerY(), body.right, body.bottom), bw * 0.42f, bw * 0.42f, p)
            // visor and eyes
            val visor = RectF(x - bw * 0.36f, y - bh * 0.36f, x + bw * 0.36f, y - bh * 0.02f)
            p.color = 0xFF1B1F2A.toInt(); c.drawRoundRect(visor, visor.height() / 2, visor.height() / 2, p)
            val blink = if ((t * 10).toInt() % 37 == 0) 0.25f else 1f
            p.color = 0xFF6FE3FF.toInt()
            for (s in listOf(-1f, 1f)) {
                val ex = x + s * bw * 0.15f + look * bw * 0.1f
                c.drawOval(ex - 1.5f * d, visor.centerY() - 1.6f * d * blink, ex + 1.5f * d, visor.centerY() + 1.6f * d * blink, p)
            }
            // antenna with a softly blinking tip
            p.color = 0xFFB9C0CB.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d
            c.drawLine(x, body.top, x + look * 1.5f * d, body.top - 4 * d, p)
            p.style = Paint.Style.FILL
            p.color = 0xFFFFB35C.toInt(); p.alpha = (150 + 105 * abs(sin(t * 2.5f))).toInt()
            c.drawCircle(x + look * 1.5f * d, body.top - 4.5f * d, 1.7f * d, p)
            p.alpha = 255
        }
    }
}
