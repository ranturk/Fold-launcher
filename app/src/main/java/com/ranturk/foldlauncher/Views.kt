package com.ranturk.foldlauncher

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** App icon with an optional label underneath. */
class IconView(ctx: Context, showLabel: Boolean, iconSize: Int) : LinearLayout(ctx) {
    val image = ImageView(ctx)
    val label = TextView(ctx)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        addView(image, LayoutParams(iconSize, iconSize))
        if (showLabel) {
            label.setTextColor(Color.WHITE)
            label.textSize = 12f
            label.maxLines = 1
            label.ellipsize = TextUtils.TruncateAt.END
            label.gravity = Gravity.CENTER
            label.setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
            label.setPadding(dp(2), 0, dp(2), 0)
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        isClickable = true
        isLongClickable = true
    }

    fun bind(d: Drawable?, text: CharSequence) {
        image.setImageDrawable(d)
        label.text = text
        contentDescription = text
    }

    private var bubble = false
    private var glyph = false

    /**
     * Round "bubble" look (circle when square, capsule when stretched): a bold colour from the icon
     * with the app's white themed glyph in the middle. Fills its whole cell.
     */
    fun makeBubble(color: Int, mono: Drawable?) {
        bubble = true
        glyph = mono != null
        if (mono != null) image.setImageDrawable(mono)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        if (label.parent != null) removeView(label)
        background = android.graphics.drawable.InsetDrawable(rounded(color, dp(999).toFloat()), dp(3))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (!bubble) return
        val s = ((min(w, h) - dp(6)) * if (glyph) 0.95f else 0.62f).toInt()
        val lp = image.layoutParams
        if (s > 0 && lp.width != s) {
            lp.width = s
            lp.height = s
            post { image.layoutParams = lp }
        }
    }

    /** Wide "pill" look: a bold colour from the icon, the glyph in a darker circle, the name beside it. */
    fun makePill(color: Int, mono: Drawable? = null) {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        val inset = dp(6)
        setPadding(inset * 2, inset, inset * 3, inset)
        val pad = dp(3)
        background = android.graphics.drawable.InsetDrawable(rounded(color, dp(999).toFloat()), pad)
        (image.layoutParams as LayoutParams).apply {
            width = (width * 0.82f).toInt()
            height = width
            marginStart = pad
        }
        if (mono != null) {
            image.setImageDrawable(mono)
            image.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0x33000000)
            }
        }
        if (label.parent == null) addView(label)
        label.layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
        label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        label.textSize = 14f
        label.typeface = android.graphics.Typeface.DEFAULT_BOLD
        label.setShadowLayer(0f, 0f, 0f, 0)
        label.setTextColor(Color.WHITE)
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        image.alpha = if (pressed) 0.6f else 1f
    }

    private var badge = 0
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF4D58.toInt() }
    private val badgeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x660E1116
    }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    fun setBadge(n: Int) {
        if (n != badge) {
            badge = n
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (badge <= 0 || image.width == 0) return
        val r = image.width * 0.19f
        val cx = image.right - r * 0.55f
        val cy = image.top + r * 0.55f
        canvas.drawCircle(cx, cy, r, badgePaint)
        badgeRing.strokeWidth = r * 0.18f
        canvas.drawCircle(cx, cy, r, badgeRing)
        val text = if (badge > 99) "99+" else badge.toString()
        badgeText.textSize = r * (if (text.length > 2) 0.85f else 1.15f)
        canvas.drawText(text, cx, cy - (badgeText.descent() + badgeText.ascent()) / 2f, badgeText)
    }
}

/** Folder icon: up to four app icons in a 2x2 grid on a frosted tile. */
class FolderIconDrawable(private val icons: List<Drawable>, tile: Int = 0x55FFFFFF) : Drawable() {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tile }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val size = min(b.width(), b.height()).toFloat()
        val l = b.left + (b.width() - size) / 2f
        val t = b.top + (b.height() - size) / 2f
        canvas.drawRoundRect(l, t, l + size, t + size, size * 0.28f, size * 0.28f, bg)
        val pad = size * 0.14f
        val cell = (size - pad * 2) / 2f
        val inset = cell * 0.08f
        icons.take(4).forEachIndexed { i, d ->
            val x = l + pad + (i % 2) * cell
            val y = t + pad + (i / 2) * cell
            d.setBounds((x + inset).toInt(), (y + inset).toInt(), (x + cell - inset).toInt(), (y + cell - inset).toInt())
            d.draw(canvas)
        }
    }

    override fun setAlpha(alpha: Int) { bg.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Page dots. */
class PageIndicator(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var pos = 0f
    var count = 1
        set(value) { field = value; invalidate() }

    fun setPosition(p: Float) { pos = p; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (count <= 1) return
        val r = dp(3).toFloat()
        val gap = dp(12).toFloat()
        val total = (count - 1) * gap
        val start = width / 2f - total / 2f
        for (i in 0 until count) {
            val d = min(1f, abs(i - pos))
            paint.alpha = (255 * (1f - 0.6f * d)).toInt()
            canvas.drawCircle(start + i * gap, height / 2f, r, paint)
        }
    }
}

/** Draws the Bing wallpaper filling the screen height, sliding sideways as you change pages. */
class BackgroundView(ctx: Context, private val dim: Int = 0x26000000) : View(ctx) {
    private var bmp: Bitmap? = null
    private var scroll = 0.5f
    private val m = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    init { visibility = INVISIBLE }

    fun setBitmap(b: Bitmap?) {
        bmp = b
        visibility = if (b == null) INVISIBLE else VISIBLE
        invalidate()
    }

    fun setScroll(f: Float) {
        scroll = f.coerceIn(0f, 1f)
        if (bmp != null) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val b = bmp ?: return
        if (width == 0 || height == 0) return
        val s = max(height.toFloat() / b.height, width.toFloat() / b.width)
        val dx = -(b.width * s - width) * scroll
        val dy = -(b.height * s - height) / 2f
        m.setScale(s, s)
        m.postTranslate(dx, dy)
        canvas.drawBitmap(b, m, paint)
        if (dim != 0) canvas.drawColor(dim)
    }
}

/** Jarvis orb: a glowing core with rotating rings. Spins faster and glows brighter while thinking. */
class OrbView(ctx: Context) : View(ctx) {
    private var phase = 0f
    private var r = 0f
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFF7FF6FF.toInt()
    }
    private val oval = RectF()
    var thinking = false
    private val anim = TimeAnimator().apply {
        setTimeListener { _, _, dt ->
            phase = (phase + dt / 6000f * (if (thinking) 3.5f else 1f)) % 1f
            invalidate()
        }
    }

    init {
        isClickable = true
        contentDescription = "Jarvis"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cx = w / 2f
        val cy = h / 2f
        r = min(w, h) / 2f * 0.86f
        if (r <= 0f) return
        glow.shader = RadialGradient(cx, cy, r * 1.4f, intArrayOf(0x9900D8FF.toInt(), 0x0000D8FF), null, Shader.TileMode.CLAMP)
        core.shader = RadialGradient(
            cx, cy, r * 0.62f,
            intArrayOf(0xFFFFFFFF.toInt(), 0xFF5EEBFF.toInt(), 0x0000A0C0),
            floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP,
        )
        ring.strokeWidth = r * 0.07f
    }

    override fun onDraw(canvas: Canvas) {
        if (r <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val t = phase * 2f * PI.toFloat()
        val pulse = 1f + (if (thinking) 0.12f else 0.06f) * sin(t * 3f)
        canvas.save()
        canvas.scale(pulse, pulse, cx, cy)
        canvas.drawCircle(cx, cy, r * 1.4f, glow)
        canvas.drawCircle(cx, cy, r * 0.62f, core)
        canvas.restore()
        for (i in 0..2) {
            val rr = r * (0.78f + 0.11f * i)
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
            val dir = if (i % 2 == 0) 1f else -1f
            val start = phase * 360f * dir * (i + 1)
            ring.alpha = 220 - 60 * i
            canvas.drawArc(oval, start, 70f + 25f * i, false, ring)
            canvas.drawArc(oval, start + 180f, 40f, false, ring)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim.start()
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }
}

/** A bright, saturated colour from an icon, for bubbles and pills. */
fun vividColor(d: Drawable?): Int {
    val base = iconColor(d)
    val hsv = FloatArray(3)
    Color.colorToHSV(base, hsv)
    if (hsv[1] > 0.12f) hsv[1] = hsv[1].coerceIn(0.5f, 0.85f)
    hsv[2] = hsv[2].coerceIn(0.6f, 0.9f)
    return Color.HSVToColor(hsv) or (0xFF shl 24)
}

/** A rich, slightly darkened colour from an icon, for app pills. */
fun iconColor(d: Drawable?): Int {
    if (d == null) return 0xE63A4250.toInt()
    return try {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, 16, 16)
        d.draw(c)
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        for (y in 2 until 14) for (x in 2 until 14) {
            val p = bmp.getPixel(x, y)
            if ((p ushr 24) < 200) continue
            val pr = (p shr 16) and 255; val pg = (p shr 8) and 255; val pb = p and 255
            if (pr > 235 && pg > 235 && pb > 235) continue
            r += pr; g += pg; b += pb; n++
        }
        bmp.recycle()
        if (n == 0) return 0xE63A4250.toInt()
        val hsv = FloatArray(3)
        Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), hsv)
        hsv[1] = (hsv[1] * 1.1f).coerceAtMost(0.85f)
        hsv[2] = hsv[2].coerceIn(0.35f, 0.72f)
        (0xE6 shl 24) or (Color.HSVToColor(hsv) and 0xFFFFFF)
    } catch (e: Exception) {
        0xE63A4250.toInt()
    }
}
