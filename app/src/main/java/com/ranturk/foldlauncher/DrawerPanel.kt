package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Slides up from the dock. First stop shows the tray (two rows of favourite apps) just above the dock.
 * Keep swiping and it becomes the full, paged app drawer with search.
 */
class DrawerPanel(ctx: Context, private val host: Host) : FrameLayout(ctx) {
    interface Host {
        fun dockHeight(): Int
        fun onPanelMoved(t: Float, trayOffset: Float, h: Float)
        fun onAppLongPress(key: String, v: View, fromTray: Boolean)
        fun onTrayEmptyLongPress()
        fun launch(key: String, v: View)
    }

    private val repo get() = LauncherApp.instance.apps
    private val cols = Prefs.drawerCols(ctx)
    private val rows = Prefs.drawerRows(ctx)
    private val trayCols = Prefs.dockCount(ctx)
    private val iconSize = ctx.dp(Prefs.iconSizeDp(ctx))
    private val cellH = iconSize + ctx.dp(32)
    private val trayHeight = cellH * TRAY_ROWS

    private val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val tray = CellLayout(ctx, trayCols, TRAY_ROWS)
    private val rest = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val search = EditText(ctx)
    private val pager = ViewPager2(ctx)
    private val dots = PageIndicator(ctx)
    private val results = RecyclerView(ctx)

    private var keys: List<String> = emptyList()
    private var found: List<String> = emptyList()

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var dragStart = 0f
    private var homeDragStart = 0f
    private var vt: VelocityTracker? = null
    private var anim: ValueAnimator? = null

    init {
        setBackgroundColor(0xE6101418.toInt())
        visibility = INVISIBLE

        tray.listener = object : CellLayout.Listener {
            override fun onEmptyLongPress(cx: Int, cy: Int) = host.onTrayEmptyLongPress()
        }
        content.addView(tray, LinearLayout.LayoutParams(MATCH, trayHeight))

        search.hint = "Search apps"
        search.setTextColor(Color.WHITE)
        search.setHintTextColor(0x99FFFFFF.toInt())
        search.background = rounded(0x26FFFFFF, ctx.dp(24).toFloat())
        search.setPadding(ctx.dp(20), 0, ctx.dp(20), 0)
        search.setSingleLine(true)
        search.imeOptions = EditorInfo.IME_ACTION_GO
        search.doAfterTextChanged { onQuery(it?.toString() ?: "") }
        search.setOnEditorActionListener { v, _, _ ->
            found.firstOrNull()?.let { host.launch(it, v) }
            true
        }
        rest.addView(search, LinearLayout.LayoutParams(MATCH, ctx.dp(48)).apply {
            setMargins(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(8))
        })

        val frame = FrameLayout(ctx)
        pager.adapter = PagesAdapter()
        frame.addView(pager, LayoutParams(MATCH, MATCH))
        results.layoutManager = GridLayoutManager(ctx, cols)
        results.adapter = ResultsAdapter()
        results.visibility = GONE
        frame.addView(results, LayoutParams(MATCH, MATCH))
        rest.addView(frame, LinearLayout.LayoutParams(MATCH, 0, 1f))
        rest.addView(dots, LinearLayout.LayoutParams(MATCH, ctx.dp(20)))
        content.addView(rest, LinearLayout.LayoutParams(MATCH, 0, 1f))
        addView(content, LayoutParams(MATCH, MATCH))

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                dots.setPosition(position + positionOffset)
            }
        })
    }

    fun applyInsets(top: Int, bottom: Int) {
        content.setPadding(0, top + dp(8), 0, bottom + dp(8))
    }

    // ---- Content ----

    fun orderedKeys(d: Store.DrawerData): List<String> {
        val apps = repo.apps
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (k in d.order) if (apps.containsKey(k) && !d.hidden.contains(k) && seen.add(k)) out.add(k)
        for (k in repo.sortedKeys()) if (!d.hidden.contains(k) && seen.add(k)) out.add(k)
        return out
    }

    fun refresh(d: Store.DrawerData) {
        keys = orderedKeys(d)
        val trayKeys = d.tray.filter { repo.apps.containsKey(it) }.take(trayCols * TRAY_ROWS)
        tray.removeAllViews()
        trayKeys.forEachIndexed { i, k -> tray.addCell(icon(k, true), i % trayCols, i / trayCols, 1, 1) }
        pager.adapter?.notifyDataSetChanged()
        dots.count = pageCount()
        if (search.text.isNotEmpty()) onQuery(search.text.toString())
    }

    private fun perPage() = max(1, cols * rows)
    private fun pageCount() = max(1, (keys.size + perPage() - 1) / perPage())

    private fun icon(k: String, inTray: Boolean) = IconView(context, true, iconSize).apply {
        bind(repo.icon(k), repo.label(k))
        setOnClickListener { host.launch(k, it) }
        setOnLongClickListener { host.onAppLongPress(k, it, inTray); true }
    }

    private fun onQuery(q: String) {
        val t = q.trim().lowercase()
        if (t.isEmpty()) {
            found = emptyList()
            results.visibility = GONE
            pager.visibility = VISIBLE
            return
        }
        found = keys.filter { repo.label(it).lowercase().contains(t) }
        results.adapter?.notifyDataSetChanged()
        results.visibility = VISIBLE
        pager.visibility = INVISIBLE
    }

    private inner class PagesAdapter : RecyclerView.Adapter<FrameHolder>() {
        override fun getItemCount() = pageCount()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = FrameHolder.create(parent.context)
        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            holder.frame.removeAllViews()
            val cl = CellLayout(context, cols, rows)
            val start = position * perPage()
            val end = min(keys.size, start + perPage())
            for (i in start until end) {
                val j = i - start
                cl.addCell(icon(keys[i], false), j % cols, j / cols, 1, 1)
            }
            holder.frame.addView(cl, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    private inner class ResultsAdapter : RecyclerView.Adapter<FrameHolder>() {
        override fun getItemCount() = found.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameHolder {
            val h = FrameHolder.create(parent.context)
            h.frame.layoutParams = RecyclerView.LayoutParams(MATCH, cellH)
            return h
        }
        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            holder.frame.removeAllViews()
            holder.frame.addView(icon(found[position], false), FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    // ---- Position & animation ----

    private fun trayOffset(): Float = max(0f, (height - content.paddingTop - trayHeight - host.dockHeight()).toFloat())

    fun isOpen() = visibility == VISIBLE

    private fun setPos(t: Float) {
        val h = height.toFloat()
        val c = t.coerceIn(0f, h)
        translationY = c
        visibility = if (c >= h) INVISIBLE else VISIBLE
        val to = trayOffset()
        rest.alpha = if (to > 0f) (1f - c / to).coerceIn(0f, 1f) else 1f
        host.onPanelMoved(c, to, h)
    }

    private fun animateTo(target: Float) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(translationY, target).apply {
            duration = 240
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { setPos(it.animatedValue as Float) }
            start()
        }
        if (target >= height) resetSearch()
    }

    fun close() { if (isOpen()) animateTo(height.toFloat()) }

    fun startDrag() {
        anim?.cancel()
        if (!isOpen()) translationY = height.toFloat()
        homeDragStart = translationY
    }

    fun dragBy(dy: Float) = setPos(homeDragStart + dy)

    fun release(vy: Float) = settle(vy)

    private fun settle(vy: Float) {
        val proj = translationY + vy * 0.15f
        val target = listOf(0f, trayOffset(), height.toFloat()).minByOrNull { abs(it - proj) } ?: height.toFloat()
        animateTo(target)
    }

    private fun resetSearch() {
        if (search.text.isNotEmpty()) search.setText("")
        search.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!isOpen()) translationY = height.toFloat()
    }

    // ---- Dragging the panel itself ----

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX; downY = ev.rawY; dragging = false
                anim?.cancel()
            }
            MotionEvent.ACTION_MOVE -> if (!dragging && shouldDrag(ev)) {
                beginDrag(ev)
                return true
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX; downY = ev.rawY; dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && shouldDrag(ev)) beginDrag(ev)
                if (dragging) setPos(dragStart + ev.rawY - downY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    vt?.computeCurrentVelocity(1000)
                    settle(vt?.yVelocity ?: 0f)
                } else if (anim?.isRunning != true) {
                    settle(0f)
                }
                dragging = false
            }
        }
        return true
    }

    private fun shouldDrag(ev: MotionEvent): Boolean {
        val dx = ev.rawX - downX
        val dy = ev.rawY - downY
        if (abs(dy) < slop || abs(dy) < abs(dx) * 1.3f) return false
        if (results.visibility == VISIBLE && results.canScrollVertically(if (dy > 0) -1 else 1)) return false
        return true
    }

    private fun beginDrag(ev: MotionEvent) {
        dragging = true
        dragStart = translationY
        downY = ev.rawY
    }

    private fun track(ev: MotionEvent) {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            vt?.recycle()
            vt = VelocityTracker.obtain()
        }
        val e = MotionEvent.obtain(ev)
        e.setLocation(ev.rawX, ev.rawY)
        vt?.addMovement(e)
        e.recycle()
    }

    companion object {
        const val TRAY_ROWS = 2
    }
}
