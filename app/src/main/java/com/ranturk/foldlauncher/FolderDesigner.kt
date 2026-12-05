package com.ranturk.foldlauncher

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.PathParser
import kotlin.math.min

/** App-store style symbols (Material outlines on a 24×24 grid) and gradient designs for folder cards. */
object CardArt {
    class Symbol(val id: String, val label: String, val path: String)

    val symbols = listOf(
        Symbol("bank", "Finance", "M4,10v7h3v-7H4zM10,10v7h3v-7h-3zM2,22h19v-3H2v3zM16,10v7h3v-7h-3zM11.5,1L2,6v2h19V6l-9.5,-5z"),
        Symbol("money", "Money", "M11.8,10.9c-2.27,-0.59 -3,-1.2 -3,-2.15 0,-1.09 1.01,-1.85 2.7,-1.85 1.78,0 2.44,0.85 2.5,2.1h2.21c-0.07,-1.72 -1.12,-3.3 -3.21,-3.81V3h-3v2.16c-1.94,0.42 -3.5,1.68 -3.5,3.61 0,2.31 1.91,3.46 4.7,4.13 2.5,0.6 3,1.48 3,2.41 0,0.69 -0.49,1.79 -2.7,1.79 -2.06,0 -2.87,-0.92 -2.98,-2.1h-2.2c0.12,2.19 1.76,3.42 3.68,3.83V21h3v-2.15c1.95,-0.37 3.5,-1.5 3.5,-3.55 0,-2.84 -2.43,-3.81 -4.7,-4.4z"),
        Symbol("card", "Payments", "M20,4H4c-1.11,0 -1.99,0.89 -1.99,2L2,18c0,1.11 0.89,2 2,2h16c1.11,0 2,-0.89 2,-2V6c0,-1.11 -0.89,-2 -2,-2zM20,18H4v-6h16v6zM20,8H4V6h16v2z"),
        Symbol("people", "Social", "M16,11c1.66,0 2.99,-1.34 2.99,-3S17.66,5 16,5c-1.66,0 -3,1.34 -3,3s1.34,3 3,3zM8,11c1.66,0 2.99,-1.34 2.99,-3S9.66,5 8,5C6.34,5 5,6.34 5,8s1.34,3 3,3zM8,13c-2.33,0 -7,1.17 -7,3.5V19h14v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5zM16,13c-0.29,0 -0.62,0.02 -0.97,0.05 1.16,0.84 1.97,1.97 1.97,3.45V19h6v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5z"),
        Symbol("chat", "Messages", "M20,2H4c-1.1,0 -1.99,0.9 -1.99,2L2,22l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z"),
        Symbol("cart", "Shopping", "M7,18c-1.1,0 -1.99,0.9 -1.99,2S5.9,22 7,22s2,-0.9 2,-2 -0.9,-2 -2,-2zM1,2v2h2l3.6,7.59 -1.35,2.45c-0.16,0.28 -0.25,0.61 -0.25,0.96 0,1.1 0.9,2 2,2h12v-2H7.42c-0.14,0 -0.25,-0.11 -0.25,-0.25l0.03,-0.12 0.9,-1.63h7.45c0.75,0 1.41,-0.41 1.75,-1.03l3.58,-6.49c0.08,-0.14 0.12,-0.31 0.12,-0.48 0,-0.55 -0.45,-1 -1,-1H5.21l-0.94,-2H1zM17,18c-1.1,0 -1.99,0.9 -1.99,2s0.89,2 1.99,2 2,-0.9 2,-2 -0.9,-2 -2,-2z"),
        Symbol("game", "Games", "M21,6H3c-1.1,0 -2,0.9 -2,2v8c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2zM11,13H8v3H6v-3H3v-2h3V8h2v3h3v2zM15.5,15c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM19.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S18.67,9 19.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z"),
        Symbol("home", "Home", "M10,20v-6h4v6h5v-8h3L12,3 2,12h3v8z"),
        Symbol("flight", "Travel", "M21,16v-2l-8,-5V3.5c0,-0.83 -0.67,-1.5 -1.5,-1.5S10,2.67 10,3.5V9l-8,5v2l8,-2.5V19l-2,1.5V22l3.5,-1 3.5,1v-1.5L13,19v-5.5l8,2.5z"),
        Symbol("car", "Auto", "M18.92,6.01C18.72,5.42 18.16,5 17.5,5h-11c-0.66,0 -1.21,0.42 -1.42,1.01L3,12v8c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-1h12v1c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-8l-2.08,-5.99zM6.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,13 6.5,13s1.5,0.67 1.5,1.5S7.33,16 6.5,16zM17.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM5,11l1.5,-4.5h11L19,11H5z"),
        Symbol("music", "Music", "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z"),
        Symbol("movie", "Video", "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4h-4z"),
        Symbol("camera", "Photos", "M9,2L7.17,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2h-3.17L15,2H9zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zM12,15.2c1.77,0 3.2,-1.43 3.2,-3.2S13.77,8.8 12,8.8 8.8,10.23 8.8,12s1.43,3.2 3.2,3.2z"),
        Symbol("food", "Food", "M11,9H9V2H7v7H5V2H3v7c0,2.12 1.66,3.84 3.75,3.97V22h2.5v-9.03C11.34,12.84 13,11.12 13,9V2h-2v7zM16,6v8h2.5v8H21V2c-2.76,0 -5,2.24 -5,4z"),
        Symbol("heart", "Health", "M12,21.35l-1.45,-1.32C5.4,15.36 2,12.28 2,8.5 2,5.42 4.42,3 7.5,3c1.74,0 3.41,0.81 4.5,2.09C13.09,3.81 14.76,3 16.5,3 19.58,3 22,5.42 22,8.5c0,3.78 -3.4,6.86 -8.55,11.54L12,21.35z"),
        Symbol("fitness", "Fitness", "M20.57,14.86L22,13.43 20.57,12 17,15.57 8.43,7 12,3.43 10.57,2 9.14,3.43 7.71,2 5.57,4.14 4.14,2.71 2.71,4.14l1.43,1.43L2,7.71l1.43,1.43L2,10.57 3.43,12 7,8.43 15.57,17 12,20.57 13.43,22l1.43,-1.43L16.29,22l2.14,-2.14 1.43,1.43 1.43,-1.43 -1.43,-1.43L22,16.29z"),
        Symbol("work", "Work", "M20,6h-4V4c0,-1.11 -0.89,-2 -2,-2h-4c-1.11,0 -2,0.89 -2,2v2H4c-1.11,0 -1.99,0.89 -1.99,2L2,19c0,1.11 0.89,2 2,2h16c1.11,0 2,-0.89 2,-2V8c0,-1.11 -0.89,-2 -2,-2zM14,6h-4V4h4v2z"),
        Symbol("tools", "Tools", "M22.7,19l-9.1,-9.1c0.9,-2.3 0.4,-5 -1.5,-6.9 -2,-2 -5,-2.4 -7.4,-1.3L9,6 6,9 1.6,4.7C0.4,7.1 0.9,10.1 2.9,12.1c1.9,1.9 4.6,2.4 6.9,1.5l9.1,9.1c0.4,0.4 1,0.4 1.4,0l2.3,-2.3c0.5,-0.4 0.5,-1.1 0.1,-1.4z"),
        Symbol("book", "Reading", "M18,2H6c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM6,4h5v8l-2.5,-1.5L6,12V4z"),
        Symbol("cloud", "Cloud", "M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14c0,3.31 2.69,6 6,6h13c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96z"),
        Symbol("shield", "Security", "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12V5l-9,-4z"),
        Symbol("star", "Favorites", "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z"),
    )

    val designs = listOf("Ocean", "Sky", "Mint", "Forest", "Sunset", "Coral", "Rose", "Royal", "Gold", "Graphite", "Midnight", "Glass")

    fun colors(name: String): IntArray = when (name) {
        "Sky" -> intArrayOf(0xFF56CCF2.toInt(), 0xFF2F80ED.toInt())
        "Mint" -> intArrayOf(0xFF43E97B.toInt(), 0xFF2BB8A6.toInt())
        "Forest" -> intArrayOf(0xFF2E8B57.toInt(), 0xFF134E5E.toInt())
        "Sunset" -> intArrayOf(0xFFFFB25E.toInt(), 0xFFFF6A5E.toInt())
        "Coral" -> intArrayOf(0xFFFF8A80.toInt(), 0xFFE0435C.toInt())
        "Rose" -> intArrayOf(0xFFF78CA0.toInt(), 0xFFB044C9.toInt())
        "Royal" -> intArrayOf(0xFF8E7CF0.toInt(), 0xFF4B3CC4.toInt())
        "Gold" -> intArrayOf(0xFFF7D774.toInt(), 0xFFC9952B.toInt())
        "Graphite" -> intArrayOf(0xFF6B7280.toInt(), 0xFF2F343B.toInt())
        "Midnight" -> intArrayOf(0xFF2C3E70.toInt(), 0xFF0F1626.toInt())
        "Glass" -> intArrayOf(0x55FFFFFF, 0x22FFFFFF)
        else -> intArrayOf(0xFF4FACFE.toInt(), 0xFF2B5876.toInt())
    }

    private val cache = HashMap<String, Path>()
    fun path(id: String): Path? {
        val s = symbols.firstOrNull { it.id == id } ?: return null
        return cache.getOrPut(id) { PathParser.createPathFromPathData(s.path) }
    }

    /** "card|<symbol>|<design>|<1 = show name>" */
    class Style(val symbol: String, val design: String, val showName: Boolean) {
        override fun toString() = "card|$symbol|$design|${if (showName) 1 else 0}"
        companion object {
            fun parse(s: String?): Style {
                val p = (s ?: "").split('|')
                return Style(p.getOrNull(1) ?: "star", p.getOrNull(2) ?: "Ocean", p.getOrNull(3) == "1")
            }
        }
    }

    /** Draws the card: glossy gradient tile with the symbol large in the middle, like an App Store icon. */
    fun draw(c: Canvas, w: Float, h: Float, st: Style, name: String?, p: Paint, density: Float) {
        val inset = 3 * density
        val r = min(28 * density, min(w, h) * 0.28f)
        val rect = RectF(inset, inset, w - inset, h - inset)
        val cols = colors(st.design)
        p.reset(); p.isAntiAlias = true
        p.shader = LinearGradient(0f, 0f, w, h, cols[0], cols[1], Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, p)
        // Soft gloss across the top half.
        p.shader = LinearGradient(0f, inset, 0f, h * 0.55f, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, p)
        p.shader = null
        if (st.design == "Glass") {
            p.style = Paint.Style.STROKE; p.strokeWidth = density; p.color = 0x55FFFFFF
            c.drawRoundRect(rect, r, r, p)
            p.style = Paint.Style.FILL
        }
        val labelSpace = if (st.showName && !name.isNullOrBlank()) h * 0.2f else 0f
        val size = min(w, h - labelSpace) * 0.5f
        val cx = w / 2f
        val cy = (h - labelSpace) / 2f + (if (labelSpace > 0) h * 0.02f else 0f)
        val path = path(st.symbol)
        if (path != null) {
            val m = Matrix()
            m.setScale(size / 24f, size / 24f)
            m.postTranslate(cx - size / 2f, cy - size / 2f)
            val drawn = Path(path).apply { transform(m) }
            p.color = 0x33000000
            c.save(); c.translate(0f, size * 0.03f); c.drawPath(drawn, p); c.restore()
            p.color = Color.WHITE
            c.drawPath(drawn, p)
        } else {
            // Older cards used an emoji.
            p.textSize = size; p.textAlign = Paint.Align.CENTER
            c.drawText(st.symbol, cx, cy + size * 0.35f, p)
        }
        if (labelSpace > 0) {
            p.color = 0xEEFFFFFF.toInt(); p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = min(labelSpace * 0.5f, 16 * density)
            var t = name!!
            while (t.length > 2 && p.measureText(t) > w * 0.85f) t = t.dropLast(2) + "…"
            c.drawText(t, cx, h - labelSpace * 0.45f, p)
            p.typeface = Typeface.DEFAULT
        }
    }
}

/**
 * A folder card. Small: the whole tile is the symbol. Larger (about 2×2 and up): a live card like the
 * Home Assistant tile, with the symbol and name on top and the folder's apps below, each with a red dot
 * when it has a notification. Tap an app to open it, or anywhere else to open the folder.
 */
class FolderCard(ctx: Context, private val repo: AppRepository, private val title: String, private val apps: List<String>, style: String) : View(ctx) {
    private val st = CardArt.Style.parse(style)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Total notifications for every app in the folder. */
    private val badge = TileBadge(this) { apps }
    private val hits = ArrayList<Pair<RectF, String>>()
    override fun onAttachedToWindow() { super.onAttachedToWindow(); badge.attach() }
    override fun onDetachedFromWindow() { badge.detach(); super.onDetachedFromWindow() }

    init {
        isClickable = true
        isLongClickable = true
    }

    private val live get() = width >= dp(150) && height >= dp(110) && apps.isNotEmpty()

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        if (!live) {
            hits.clear()
            CardArt.draw(c, width.toFloat(), height.toFloat(), st, title, p, d)
        } else drawLive(c, d)
        badge.draw(c)
    }

    private fun drawLive(c: Canvas, d: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        // Background only (same gradient and gloss as the symbol card).
        CardArt.draw(c, w, h, CardArt.Style("", st.design, false), null, p, d)
        val pad = 16 * d
        val sym = 22 * d
        CardArt.path(st.symbol)?.let { path ->
            val m = Matrix().apply { setScale(sym / 24f, sym / 24f); postTranslate(pad, pad) }
            p.color = Color.WHITE
            c.drawPath(Path(path).apply { transform(m) }, p)
        }
        p.color = Color.WHITE; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.LEFT
        p.textSize = min(16 * d, h * 0.12f)
        c.drawText(title, pad + sym + 8 * d, pad + sym / 2 - (p.descent() + p.ascent()) / 2, p)
        p.typeface = Typeface.DEFAULT
        // App icons
        hits.clear()
        val top = pad + sym + 12 * d
        val availH = h - top - pad
        val availW = w - pad * 2
        val gap = 10 * d
        val icon = min(44 * d, min(availH, (availW - gap * 3) / 4))
        val cols = ((availW + gap) / (icon + gap)).toInt().coerceAtLeast(1)
        val rows = ((availH + gap) / (icon + gap)).toInt().coerceAtLeast(1)
        val max = cols * rows
        val shown = if (apps.size > max) apps.take(max - 1) else apps
        shown.forEachIndexed { i, k ->
            val x = pad + (i % cols) * (icon + gap)
            val y = top + (i / cols) * (icon + gap)
            val dr = repo.icon(k) ?: return@forEachIndexed
            dr.setBounds(x.toInt(), y.toInt(), (x + icon).toInt(), (y + icon).toInt())
            dr.draw(c)
            hits += RectF(x, y, x + icon, y + icon) to k
            if (Badges.countFor(listOf(k)) > 0) {
                p.color = Color.WHITE
                c.drawCircle(x + icon - 3 * d, y + 3 * d, 6.5f * d, p)
                p.color = 0xFFE5484D.toInt()
                c.drawCircle(x + icon - 3 * d, y + 3 * d, 5 * d, p)
            }
        }
        if (apps.size > max) {
            val i = max - 1
            val x = pad + (i % cols) * (icon + gap)
            val y = top + (i / cols) * (icon + gap)
            p.color = 0x33FFFFFF
            c.drawRoundRect(x, y, x + icon, y + icon, icon * 0.3f, icon * 0.3f, p)
            p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = icon * 0.32f
            c.drawText("+${apps.size - i}", x + icon / 2, y + icon / 2 - (p.descent() + p.ascent()) / 2, p)
            p.typeface = Typeface.DEFAULT
        }
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
            android.view.MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            android.view.MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                val hit = hits.firstOrNull { it.first.contains(e.x, e.y) }
                if (hit != null && e.eventTime - e.downTime < 400) {
                    repo.launch(hit.second, this)
                    return true
                }
            }
        }
        return super.onTouchEvent(e)
    }
}

/** Full-screen, polished sheets for designing a folder card and choosing its apps. */
object FolderDesigner {
    private fun sheet(ctx: Context): Pair<Dialog, LinearLayout> {
        val d = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(ColorDrawable(0xCC000000.toInt()))
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(22), ctx.dp(22), ctx.dp(22), ctx.dp(18))
            background = GradientDrawable().apply { setColor(0xF2181A1F.toInt()); cornerRadius = ctx.dp(30).toFloat() }
        }
        val frame = FrameLayout(ctx)
        frame.addView(panel, FrameLayout.LayoutParams(min(ctx.resources.displayMetrics.widthPixels - ctx.dp(32), ctx.dp(560)), -2, Gravity.CENTER).apply {
            topMargin = ctx.dp(40); bottomMargin = ctx.dp(40)
        })
        d.setContentView(frame)
        return d to panel
    }

    private fun title(ctx: Context, t: String) = TextView(ctx).apply {
        text = t; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
    }

    private fun section(ctx: Context, t: String) = TextView(ctx).apply {
        text = t.uppercase(); textSize = 12f; letterSpacing = 0.1f; setTextColor(0x99FFFFFF.toInt())
        setPadding(0, ctx.dp(16), 0, ctx.dp(8))
    }

    private fun pillButton(ctx: Context, t: String, primary: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = t; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF111111.toInt() else Color.WHITE)
        background = GradientDrawable().apply { setColor(if (primary) Color.WHITE else 0x26FFFFFF); cornerRadius = ctx.dp(999).toFloat() }
        setPadding(ctx.dp(18), ctx.dp(13), ctx.dp(18), ctx.dp(13))
        setOnClickListener { onClick() }
    }

    /** Wraps children into rows of [cols]. */
    private fun grid(ctx: Context, views: List<View>, cols: Int, cell: Int): LinearLayout {
        val g = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        views.chunked(cols).forEach { rowViews ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowViews.forEach { row.addView(it, LinearLayout.LayoutParams(0, cell, 1f)) }
            repeat(cols - rowViews.size) { row.addView(View(ctx), LinearLayout.LayoutParams(0, cell, 1f)) }
            g.addView(row)
        }
        return g
    }

    /**
     * Design a folder card. New cards ask for a name and then the apps; existing ones just restyle.
     * [onDone] receives the final name, style and apps.
     */
    fun design(ctx: Context, repo: AppRepository, name: String, style: String?, apps: List<String>, isNew: Boolean,
               onDone: (String, String, List<String>) -> Unit) {
        val (d, panel) = sheet(ctx)
        var st = CardArt.Style.parse(style ?: "card|bank|Ocean|1")
        var curName = name
        val preview = object : View(ctx) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) = CardArt.draw(c, width.toFloat(), height.toFloat(), st, curName, p, resources.displayMetrics.density)
        }
        panel.addView(title(ctx, if (isNew) "New folder card" else "Folder card style"))
        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body)
        body.addView(FrameLayout(ctx).apply {
            addView(preview, FrameLayout.LayoutParams(ctx.dp(132), ctx.dp(132), Gravity.CENTER))
        }, LinearLayout.LayoutParams(-1, ctx.dp(156)))
        val nameField = EditText(ctx).apply {
            setText(curName); hint = "Folder name"; textSize = 16f; setTextColor(Color.WHITE); setHintTextColor(0x66FFFFFF)
            setSingleLine()
            background = GradientDrawable().apply { setColor(0x1FFFFFFF); cornerRadius = ctx.dp(16).toFloat() }
            setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { curName = s.toString(); preview.invalidate() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        body.addView(nameField)
        val showName = TextView(ctx).apply {
            textSize = 14f; setTextColor(Color.WHITE); setPadding(0, ctx.dp(12), 0, 0)
            fun paint() { text = if (st.showName) "◉  Show name on the card" else "○  Show name on the card" }
            paint()
            setOnClickListener { st = CardArt.Style(st.symbol, st.design, !st.showName); paint(); preview.invalidate() }
        }
        body.addView(showName)

        body.addView(section(ctx, "Symbol"))
        val symViews = mutableListOf<View>()
        CardArt.symbols.forEach { s ->
            symViews += object : View(ctx) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c: Canvas) {
                    val sel = st.symbol == s.id
                    val r = min(width, height) / 2f - dp(4)
                    p.color = if (sel) 0x40FFFFFF else 0x14FFFFFF
                    c.drawCircle(width / 2f, height / 2f, r, p)
                    val size = r * 1.0f
                    val m = Matrix().apply { setScale(size / 24f, size / 24f); postTranslate(width / 2f - size / 2f, height / 2f - size / 2f) }
                    p.color = if (sel) Color.WHITE else 0xBBFFFFFF.toInt()
                    CardArt.path(s.id)?.let { c.drawPath(Path(it).apply { transform(m) }, p) }
                }
            }.apply {
                contentDescription = s.label
                setOnClickListener {
                    st = CardArt.Style(s.id, st.design, st.showName)
                    if (curName.isBlank()) { curName = s.label; nameField.setText(s.label) }
                    symViews.forEach { it.invalidate() }; preview.invalidate()
                }
            }
        }
        body.addView(grid(ctx, symViews, 6, ctx.dp(52)))

        body.addView(section(ctx, "Design"))
        val desViews = mutableListOf<View>()
        CardArt.designs.forEach { name2 ->
            desViews += object : View(ctx) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c: Canvas) {
                    val r = min(width, height) / 2f - dp(6)
                    val cols = CardArt.colors(name2)
                    p.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), cols[0], cols[1], Shader.TileMode.CLAMP)
                    c.drawCircle(width / 2f, height / 2f, r, p)
                    p.shader = null
                    if (st.design == name2) {
                        p.style = Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat(); p.color = Color.WHITE
                        c.drawCircle(width / 2f, height / 2f, r + dp(3), p)
                        p.style = Paint.Style.FILL
                    }
                }
            }.apply {
                contentDescription = name2
                setOnClickListener { st = CardArt.Style(st.symbol, name2, st.showName); desViews.forEach { it.invalidate() }; preview.invalidate() }
            }
        }
        body.addView(grid(ctx, desViews, 6, ctx.dp(52)))
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = ctx.dp(8) })
        (panel.layoutParams as FrameLayout.LayoutParams).height = ViewGroup.LayoutParams.MATCH_PARENT

        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pillButton(ctx, "Cancel", false) { d.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(pillButton(ctx, if (isNew) "Choose apps" else "Save", true) {
            val finalName = curName.ifBlank { "Folder" }
            d.dismiss()
            if (isNew) pickApps(ctx, repo, finalName, apps) { chosen -> onDone(finalName, st.toString(), chosen) }
            else onDone(finalName, st.toString(), apps)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ctx.dp(12) })
        panel.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(14) })
        d.show()
    }

    /** Polished app chooser: search, icon grid, tap to tick. */
    fun pickApps(ctx: Context, repo: AppRepository, folderName: String, preselected: List<String>, onDone: (List<String>) -> Unit) {
        val (d, panel) = sheet(ctx)
        (panel.layoutParams as FrameLayout.LayoutParams).height = ViewGroup.LayoutParams.MATCH_PARENT
        val chosen = LinkedHashSet(preselected)
        val header = title(ctx, folderName)
        val count = TextView(ctx).apply { textSize = 14f; setTextColor(0x99FFFFFF.toInt()) }
        fun updateCount() { count.text = if (chosen.isEmpty()) "Tap apps to add them" else "${chosen.size} selected" }
        updateCount()
        panel.addView(header)
        panel.addView(count)
        val search = EditText(ctx).apply {
            hint = "Search apps"; textSize = 15f; setTextColor(Color.WHITE); setHintTextColor(0x66FFFFFF); setSingleLine()
            background = GradientDrawable().apply { setColor(0x1FFFFFFF); cornerRadius = ctx.dp(999).toFloat() }
            setPadding(ctx.dp(18), ctx.dp(12), ctx.dp(18), ctx.dp(12))
        }
        panel.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(12); bottomMargin = ctx.dp(8) })
        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        val holder = FrameLayout(ctx)
        scroll.addView(holder)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val all = repo.apps.keys.sortedBy { repo.label(it).lowercase() }
        val cells = HashMap<String, View>()
        fun cellFor(k: String): View = cells.getOrPut(k) {
            val box = FrameLayout(ctx)
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, ctx.dp(8), 0, ctx.dp(6)) }
            col.addView(ImageView(ctx).apply { setImageDrawable(repo.icon(k)) }, LinearLayout.LayoutParams(ctx.dp(52), ctx.dp(52)))
            col.addView(TextView(ctx).apply {
                text = repo.label(k); textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), 0)
            }, LinearLayout.LayoutParams(-1, -2))
            box.addView(col, FrameLayout.LayoutParams(-1, -1))
            val tick = TextView(ctx).apply {
                text = "✓"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setTextColor(0xFF111111.toInt())
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            }
            box.addView(tick, FrameLayout.LayoutParams(ctx.dp(22), ctx.dp(22), Gravity.TOP or Gravity.END).apply { setMargins(0, ctx.dp(4), ctx.dp(10), 0) })
            fun paint() {
                val on = k in chosen
                tick.visibility = if (on) View.VISIBLE else View.GONE
                box.background = if (on) GradientDrawable().apply { setColor(0x22FFFFFF); cornerRadius = ctx.dp(18).toFloat() } else null
            }
            paint()
            box.setOnClickListener {
                if (k in chosen) chosen.remove(k) else chosen.add(k)
                it.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                paint(); updateCount()
            }
            box
        }
        fun render(q: String) {
            holder.removeAllViews()
            val list = all.filter { q.isBlank() || repo.label(it).contains(q, true) }
            list.forEach { (cellFor(it).parent as? ViewGroup)?.removeView(cellFor(it)) }
            holder.addView(grid(ctx, list.map { cellFor(it) }, 4, ctx.dp(96)))
        }
        render("")
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = render(s.toString().trim())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pillButton(ctx, "Cancel", false) { d.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(pillButton(ctx, "Done", true) { d.dismiss(); onDone(chosen.toList()) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ctx.dp(12) })
        panel.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(12) })
        d.show()
    }
}
