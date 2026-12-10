package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.min

/**
 * Bills due this month as a frosted check-off list. Tap a bill to mark it paid (a check draws itself
 * and the row settles back); it unchecks itself next month. Bills coming due in the next few days get
 * a warm highlight, overdue ones a red one. The + adds a bill; long-press a bill to edit or remove it.
 */
class BillsCard(ctx: Context) : View(ctx) {
    private class Bill(var name: String, var amount: Double, var day: Int, var paid: String)

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density
    private val bold = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var bills = load()
    private val rows = ArrayList<Pair<RectF, Bill>>()
    private val plus = RectF()
    private var anim: Bill? = null
    private var animT = 1f

    private fun monthKey(): String { val c = Calendar.getInstance(); return "${c.get(Calendar.YEAR)}-${c.get(Calendar.MONTH) + 1}" }

    private fun load(): MutableList<Bill> = try {
        val a = JSONArray(Prefs.sp(context).getString("bills_json", "[]"))
        MutableList(a.length()) { i -> a.getJSONObject(i).let { Bill(it.optString("name"), it.optDouble("amount", 0.0), it.optInt("day", 1), it.optString("paid")) } }
    } catch (_: Exception) { mutableListOf() }

    private fun save() {
        val a = JSONArray()
        bills.forEach { a.put(JSONObject().put("name", it.name).put("amount", it.amount).put("day", it.day).put("paid", it.paid)) }
        Prefs.sp(context).edit().putString("bills_json", a.toString()).apply()
    }

    private fun isPaid(b: Bill) = b.paid == monthKey()

    /** Days from today until this month's due date (negative = overdue). */
    private fun daysLeft(b: Bill): Int {
        val c = Calendar.getInstance()
        val today = c.get(Calendar.DAY_OF_MONTH)
        val due = min(b.day, c.getActualMaximum(Calendar.DAY_OF_MONTH))
        return due - today
    }

    private fun sorted() = bills.sortedWith(compareBy<Bill>({ isPaid(it) }, { daysLeft(it) }))

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (plus.contains(e.x, e.y)) { edit(null); return true }
            val b = rows.firstOrNull { it.first.contains(e.x, e.y) }?.second ?: return false
            b.paid = if (isPaid(b)) "" else monthKey()
            save()
            performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
            anim = b
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 520; interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { animT = it.animatedValue as Float; invalidate() }
                start()
            }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val b = rows.firstOrNull { it.first.contains(e.x, e.y) }?.second
            if (b != null) edit(b) else performLongClick()
        }
    })

    init { isClickable = true; isLongClickable = true }

    override fun onTouchEvent(e: MotionEvent): Boolean { gestures.onTouchEvent(e); return true }

    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) { bills = load(); invalidate() } }

    /** Add (b == null) or change a bill. */
    private fun edit(b: Bill?) {
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        val name = EditText(context).apply { hint = "Bill (e.g. Rent)"; setText(b?.name ?: ""); setSingleLine() }
        val amount = EditText(context).apply { hint = "Amount"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; setText(b?.amount?.takeIf { it > 0 }?.let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.2f".format(it) } ?: "") }
        val day = EditText(context).apply { hint = "Due day of the month (1–31)"; inputType = InputType.TYPE_CLASS_NUMBER; setText(b?.day?.toString() ?: "") }
        box.addView(name); box.addView(amount); box.addView(day)
        val dlg = AlertDialog.Builder(context).setTitle(if (b == null) "Add a bill" else "Edit bill").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim(); if (n.isEmpty()) return@setPositiveButton
                val amt = amount.text.toString().replace("$", "").replace(",", "").toDoubleOrNull() ?: 0.0
                val dd = day.text.toString().toIntOrNull()?.coerceIn(1, 31) ?: 1
                if (b == null) bills.add(Bill(n, amt, dd, "")) else { b.name = n; b.amount = amt; b.day = dd }
                save(); invalidate()
            }
            .setNegativeButton("Cancel", null)
        if (b != null) dlg.setNeutralButton("Remove") { _, _ -> bills.remove(b); save(); invalidate() }
        dlg.show()
    }

    private fun money(v: Double) = if (v % 1.0 == 0.0) "$" + "%,d".format(v.toLong()) else "$" + "%,.2f".format(v)

    private fun text(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface, align: Paint.Align = Paint.Align.LEFT, maxW: Float = 0f) {
        p.shader = null; p.typeface = tf; p.textSize = size; p.color = color; p.textAlign = align
        val s = if (maxW > 0) TextUtils.ellipsize(t, android.text.TextPaint(p), maxW, TextUtils.TruncateAt.END).toString() else t
        c.drawText(s, x, y, p)
    }

    override fun onDraw(c: Canvas) {
        val pad = 18 * d
        val w = width.toFloat(); val h = height.toFloat()
        val month = Calendar.getInstance()
        val left = bills.filter { !isPaid(it) }.sumOf { it.amount }
        text(c, "Bills", pad, pad + 16 * d, 19 * d, Color.WHITE, bold)
        val sub = if (bills.isEmpty()) "" else if (left > 0) "${money(left)} left in ${android.text.format.DateFormat.format("MMMM", month)}" else "All paid this month"
        text(c, sub, pad, pad + 36 * d, 13 * d, 0xB3FFFFFF.toInt(), medium, maxW = w - pad * 2 - 40 * d)
        // + button
        val ps = 32 * d
        plus.set(w - pad - ps, pad - 2 * d, w - pad, pad - 2 * d + ps)
        p.shader = null; p.color = 0x33FFFFFF; c.drawOval(plus, p)
        p.color = Color.WHITE; p.strokeWidth = 2.2f * d; p.strokeCap = Paint.Cap.ROUND
        c.drawLine(plus.centerX() - 7 * d, plus.centerY(), plus.centerX() + 7 * d, plus.centerY(), p)
        c.drawLine(plus.centerX(), plus.centerY() - 7 * d, plus.centerX(), plus.centerY() + 7 * d, p)
        rows.clear()
        if (bills.isEmpty()) {
            text(c, "Tap + to add your first bill", w / 2, h / 2 + 10 * d, 15 * d, 0x99FFFFFF.toInt(), medium, Paint.Align.CENTER)
            return
        }
        val rowH = 46 * d
        var y = pad + 50 * d
        val list = sorted()
        for ((i, b) in list.withIndex()) {
            if (y + rowH > h - pad * 0.5f) {
                val more = list.size - i
                text(c, "+$more more", pad, y + 18 * d, 13 * d, 0x99FFFFFF.toInt(), medium)
                break
            }
            val r = RectF(pad * 0.6f, y, w - pad * 0.6f, y + rowH - 6 * d)
            rows += r to b
            val paid = isPaid(b)
            val dl = daysLeft(b)
            val t = if (anim === b) animT else 1f
            // Soon (warm) or overdue (red) highlight behind unpaid rows.
            if (!paid && dl <= 3) {
                val col = if (dl < 0) 0x40FF5A5A else 0x33FFB347
                p.shader = LinearGradient(r.left, 0f, r.right, 0f, col, col and 0x00FFFFFF, Shader.TileMode.CLAMP)
                c.drawRoundRect(r, 14 * d, 14 * d, p); p.shader = null
            }
            // Check circle; the tick draws itself when you tap.
            val cx = r.left + 20 * d; val cy = r.centerY(); val cr = 10 * d
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * d; p.color = if (paid) 0xFF6CDB8B.toInt() else 0x99FFFFFF.toInt()
            if (paid) { p.style = Paint.Style.FILL; p.alpha = (255 * t).toInt() }
            c.drawCircle(cx, cy, cr * (if (paid) 0.85f + 0.15f * t else 1f), p)
            p.style = Paint.Style.FILL
            if (paid) {
                val tick = Path().apply { moveTo(cx - 4.5f * d, cy); lineTo(cx - 1.2f * d, cy + 3.5f * d); lineTo(cx + 5f * d, cy - 3.5f * d) }
                val pm = android.graphics.PathMeasure(tick, false); val part = Path()
                pm.getSegment(0f, pm.length * t, part, true)
                p.style = Paint.Style.STROKE; p.color = 0xFF0E2A18.toInt(); p.strokeWidth = 2.2f * d; p.strokeCap = Paint.Cap.ROUND
                c.drawPath(part, p); p.style = Paint.Style.FILL
            }
            val a = if (paid) 0x80 else 0xFF
            val tx = cx + cr + 12 * d
            val amtW = 90 * d
            text(c, b.name, tx, cy - 2 * d, 15.5f * d, (a shl 24) or 0xFFFFFF, bold, maxW = r.right - tx - amtW)
            val due = when {
                paid -> "Paid"
                dl < 0 -> "Overdue · was due the ${ordinal(b.day)}"
                dl == 0 -> "Due today"
                dl == 1 -> "Due tomorrow"
                else -> "Due the ${ordinal(b.day)} · in $dl days"
            }
            text(c, due, tx, cy + 15 * d, 12 * d, if (!paid && dl < 0) 0xFFFF8A80.toInt() else (((a * 0.7f).toInt()) shl 24) or 0xFFFFFF, medium, maxW = r.right - tx - amtW)
            if (b.amount > 0) text(c, money(b.amount), r.right - 10 * d, cy + 5 * d, 15 * d, (a shl 24) or 0xFFFFFF, bold, Paint.Align.RIGHT)
            if (paid && anim === b) {
                // A soft green wash sweeps across the row as it's checked off.
                p.color = 0xFF6CDB8B.toInt(); p.alpha = (60 * (1f - t)).toInt()
                c.drawRoundRect(r.left, r.top, r.left + r.width() * t, r.bottom, 14 * d, 14 * d, p)
            }
            y += rowH
        }
    }

    private fun ordinal(n: Int) = n.toString() + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }
}
