package com.ranturk.foldlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.ceil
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
        fun openDrawerFolder(id: String)
        fun openTrayFolder(id: String)
        fun openMediaPlayer(provider: () -> android.media.session.MediaController?)
        fun bindBadge(v: IconView, keys: List<String>)
    }

    private val repo get() = LauncherApp.instance.apps
    private val cols = Prefs.drawerCols(ctx)
    private val rows = Prefs.drawerRows(ctx)
    private val trayCols = Prefs.dockCount(ctx)
    private val iconSize = ctx.dp(Prefs.iconSizeDp(ctx))
    private val cellH = iconSize + ctx.dp(32)
    private val radius = ctx.dp(28).toFloat()
    private var cornerRadius = radius

    private val blur = BackgroundView(ctx, 0)
    private val tint = View(ctx)
    private val body = FrameLayout(ctx)
    private val dockSpacer = View(ctx)
    private var quickRow: View? = null
    private val trayBlock = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val trayFrame = FrameLayout(ctx)
    private val navSpacer = View(ctx)
    private val tray = CellLayout(ctx, trayCols, TRAY_ROWS)
    private val hint = TextView(ctx)
    private val rest = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val search = EditText(ctx)
    private val pager = ViewPager2(ctx)
    private val dots = PageIndicator(ctx)
    private val results = RecyclerView(ctx)
    private lateinit var torchIcon: ImageView

    private var keys: List<String> = emptyList()
    private var found: List<String> = emptyList()
    private var data = Store.DrawerData(mutableListOf(), mutableSetOf(), mutableListOf())

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var dragStart = 0f
    private var homeDragStart = 0f
    private var vt: VelocityTracker? = null
    private var anim: ValueAnimator? = null

    private val cameraManager = ctx.getSystemService(CameraManager::class.java)
    private val torchId: String? = try {
        cameraManager?.cameraIdList?.firstOrNull {
            cameraManager!!.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (e: Exception) {
        null
    }
    private var torchOn = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) {
                torchOn = enabled
                updateTorch()
            }
        }
    }

    init {
        visibility = INVISIBLE
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (pill) {
                    // Canvas home: the dock pill itself grows to hold the tray and drawer.
                    val side = dp(12)
                    outline.setRoundRect(side, 0, view.width - side, view.height - pillBottom, dp(40).toFloat())
                } else {
                    outline.setRoundRect(0, 0, view.width, view.height + radius.toInt(), cornerRadius)
                }
            }
        }

        // Frosted glass: the wallpaper, blurred, held still while the sheet slides over it.
        addView(blur, LayoutParams(MATCH, MATCH))
        tint.setBackgroundColor(SOLID_TINT)
        addView(tint, LayoutParams(MATCH, MATCH))
        addView(body, LayoutParams(MATCH, MATCH))

        // ---- Tray (the "second tray" above the dock) ----
        val handle = View(ctx).apply { background = rounded(0x66FFFFFF, ctx.dp(2).toFloat()) }
        trayBlock.addView(handle, LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = ctx.dp(10)
            bottomMargin = ctx.dp(10)
        })
        // The dock itself slides up into this space, so the tray opens underneath it like Microsoft Launcher.
        trayBlock.addView(dockSpacer, LinearLayout.LayoutParams(MATCH, Prefs.dockRowPx(ctx)))
        tray.listener = object : CellLayout.Listener {
            override fun onEmptyLongPress(cx: Int, cy: Int) = host.onTrayEmptyLongPress()
        }
        hint.text = "Long-press here to pin favorite apps"
        hint.textSize = 13f
        hint.setTextColor(0x99FFFFFF.toInt())
        hint.gravity = Gravity.CENTER
        hint.setOnLongClickListener { host.onTrayEmptyLongPress(); true }
        trayFrame.addView(tray, LayoutParams(MATCH, MATCH))
        trayFrame.addView(hint, LayoutParams(MATCH, MATCH))
        trayBlock.addView(trayFrame, LinearLayout.LayoutParams(MATCH, cellH))

        val quick = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(12))
        }
        torchIcon = quickButton(quick, R.drawable.ic_flash, "Flashlight") { toggleTorch() }
        val card = SpotifyCard(ctx)
        card.onExpand = { host.openMediaPlayer { card.controller } }
        quick.addView(card, LinearLayout.LayoutParams(0, WRAP, 2.8f).apply {
            marginStart = ctx.dp(6)
            marginEnd = ctx.dp(6)
        })
        quickButton(quick, R.drawable.ic_settings, "Settings") { open(Intent(Settings.ACTION_SETTINGS)) }
        if (torchId == null) (torchIcon.parent as View).visibility = GONE
        trayBlock.addView(quick, LinearLayout.LayoutParams(MATCH, WRAP))
        quickRow = quick
        trayBlock.addView(navSpacer, LinearLayout.LayoutParams(MATCH, 0))

        // ---- Full drawer ----
        search.hint = "Search apps"
        search.textSize = 15f
        search.setTextColor(Color.WHITE)
        search.setHintTextColor(0x99FFFFFF.toInt())
        search.background = GradientDrawable().apply {
            setColor(0x1AFFFFFF)
            cornerRadius = ctx.dp(22).toFloat()
            setStroke(ctx.dp(1), 0x1FFFFFFF)
        }
        val searchIcon = ctx.getDrawable(R.drawable.ic_search)?.mutate()
        searchIcon?.setTint(0x99FFFFFF.toInt())
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(searchIcon, null, null, null)
        search.compoundDrawablePadding = ctx.dp(10)
        search.setPadding(ctx.dp(16), 0, ctx.dp(16), 0)
        search.setSingleLine(true)
        search.imeOptions = EditorInfo.IME_ACTION_GO
        search.doAfterTextChanged { onQuery(it?.toString() ?: "") }
        search.setOnEditorActionListener { v, _, _ ->
            found.firstOrNull()?.let { host.launch(it, v) }
            true
        }
        rest.addView(search, LinearLayout.LayoutParams(MATCH, ctx.dp(44)).apply {
            setMargins(ctx.dp(16), 0, ctx.dp(16), ctx.dp(12))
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

        body.addView(rest, LayoutParams(MATCH, MATCH))
        body.addView(trayBlock, LayoutParams(MATCH, WRAP, Gravity.TOP))

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                dots.setPosition(position + positionOffset)
            }
        })
    }

    private fun quickButton(row: LinearLayout, icon: Int, label: String, onClick: () -> Unit): ImageView {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            setOnClickListener { onClick() }
        }
        val img = ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x24FFFFFF) }
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        col.addView(img, LinearLayout.LayoutParams(dp(46), dp(46)))
        col.addView(TextView(context).apply {
            text = label
            textSize = 11f
            setTextColor(0xCCFFFFFF.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
        row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        return img
    }

    private fun open(i: Intent) {
        try {
            context.startActivity(i)
        } catch (_: Exception) {
        }
    }

    private fun toggleTorch() {
        val id = torchId ?: return
        try {
            cameraManager?.setTorchMode(id, !torchOn)
        } catch (_: Exception) {
        }
    }

    private fun updateTorch() {
        (torchIcon.background as? GradientDrawable)?.setColor(if (torchOn) 0xFF5EEBFF.toInt() else 0x24FFFFFF)
        torchIcon.imageTintList = ColorStateList.valueOf(if (torchOn) 0xFF0E1116.toInt() else Color.WHITE)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            cameraManager?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
        } catch (_: Exception) {
        }
    }

    override fun onDetachedFromWindow() {
        try {
            cameraManager?.unregisterTorchCallback(torchCallback)
        } catch (_: Exception) {
        }
        super.onDetachedFromWindow()
    }

    fun setWallpaper(b: Bitmap?) {
        blur.setBitmap(b)
        tint.setBackgroundColor(if (b == null) SOLID_TINT else GLASS_TINT)
    }

    fun setWallpaperScroll(f: Float) = blur.setScroll(f)

    /** Side-mounted dock: the dock doesn't ride inside the tray, so drop its space. */
    fun setDockInTray(inTray: Boolean) {
        dockSpacer.layoutParams = dockSpacer.layoutParams.apply { height = if (inTray) Prefs.dockRowPx(context) else 0 }
    }

    /** Canvas home keeps the tray to just your apps (flashlight, media and settings live as widgets). */
    fun setQuickRow(show: Boolean) {
        quickRow?.visibility = if (show) VISIBLE else GONE
    }

    private var pill = false
    private var pillBottom = 0

    fun setPill(on: Boolean, bottomInset: Int) {
        pill = on
        pillBottom = bottomInset
        body.setPadding(if (on) dp(14) else 0, 0, if (on) dp(14) else 0, 0)
        invalidateOutline()
    }

    fun applyInsets(top: Int, bottom: Int) {
        rest.setPadding(0, top + dp(12), 0, bottom + dp(8))
        navSpacer.layoutParams = navSpacer.layoutParams.apply { height = bottom }
    }

    /** Where the dock row's top edge should sit for a given sheet position (handle area above it). */
    fun dockTopFor(t: Float): Float = t + dp(24)

    // ---- Content ----

    /** Top-level drawer entries in order: app keys and "folder:<id>" tokens. */
    fun orderedKeys(d: Store.DrawerData): List<String> {
        val apps = repo.apps
        val inFolders = d.folders.values.flatMap { it.apps }.toHashSet()
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        fun visibleApp(k: String) = apps.containsKey(k) && !d.hidden.contains(k) && !inFolders.contains(k)
        for (k in d.order) {
            if (k.startsWith(Store.FOLDER_PREFIX)) {
                if (d.folders.containsKey(k.removePrefix(Store.FOLDER_PREFIX)) && seen.add(k)) out.add(k)
            } else if (visibleApp(k) && seen.add(k)) {
                out.add(k)
            }
        }
        for (id in d.folders.keys) {
            val t = Store.FOLDER_PREFIX + id
            if (seen.add(t)) out.add(t)
        }
        for (k in repo.sortedKeys()) if (visibleApp(k) && seen.add(k)) out.add(k)
        return out
    }

    fun refresh(d: Store.DrawerData) {
        data = d
        keys = orderedKeys(d)
        val trayKeys = trayEntries(d)
        tray.removeAllViews()
        val trayRows = min(TRAY_ROWS, ceil(trayKeys.size / trayCols.toFloat()).toInt())
        tray.rows = max(1, trayRows)
        trayKeys.forEachIndexed { i, k -> tray.addCell(icon(k, true), i % trayCols, i / trayCols, 1, 1) }
        hint.visibility = if (trayKeys.isEmpty()) VISIBLE else GONE
        trayFrame.layoutParams = trayFrame.layoutParams.apply { height = if (trayRows == 0) dp(48) else cellH * trayRows }
        tray.requestLayout()
        pager.adapter?.notifyDataSetChanged()
        dots.count = pageCount()
        if (search.text.isNotEmpty()) onQuery(search.text.toString())
    }

    private fun perPage() = max(1, cols * rows)
    private fun pageCount() = max(1, (keys.size + perPage() - 1) / perPage())

    /** Favorites shown in the tray: app keys and "tfolder:<id>" tokens. */
    fun trayEntries(d: Store.DrawerData): List<String> = d.tray.filter {
        if (it.startsWith(Store.TRAY_FOLDER_PREFIX)) d.trayFolders.containsKey(it.removePrefix(Store.TRAY_FOLDER_PREFIX))
        else repo.apps.containsKey(it)
    }.take(trayCols * TRAY_ROWS)

    private fun icon(k: String, inTray: Boolean): IconView = IconView(context, true, iconSize).apply {
        if (k.startsWith(Store.TRAY_FOLDER_PREFIX)) {
            val id = k.removePrefix(Store.TRAY_FOLDER_PREFIX)
            val f = data.trayFolders[id]
            val apps = f?.apps ?: emptyList()
            bind(FolderIconDrawable(apps.take(4).mapNotNull { repo.icon(it) }, FolderStyle.tileColor(context)), f?.title ?: "Folder")
            setOnClickListener { host.openTrayFolder(id) }
            host.bindBadge(this, apps)
        } else if (k.startsWith(Store.FOLDER_PREFIX)) {
            val id = k.removePrefix(Store.FOLDER_PREFIX)
            val f = data.folders[id]
            val apps = f?.apps ?: emptyList()
            bind(FolderIconDrawable(apps.take(4).mapNotNull { repo.icon(it) }, FolderStyle.tileColor(context)), f?.title ?: "Folder")
            setOnClickListener { host.openDrawerFolder(id) }
            host.bindBadge(this, apps)
        } else {
            bind(repo.icon(k), repo.label(k))
            setOnClickListener { host.launch(k, it) }
            host.bindBadge(this, listOf(k))
        }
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
        found = repo.sortedKeys().filter { !data.hidden.contains(it) && repo.label(it).lowercase().contains(t) }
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

    // ---- Drag and drop inside the drawer ----

    fun isFull() = isOpen() && translationY < 1f

    private fun currentPageLayout(): CellLayout? {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return null
        val holder = rv.findViewHolderForAdapterPosition(pager.currentItem) as? FrameHolder ?: return null
        return holder.frame.getChildAt(0) as? CellLayout
    }

    /** Where a dragged app would land. Returns (index in the drawer, merge into the app there?). */
    fun hoverAt(x: Float, y: Float): Pair<Int, Boolean>? {
        val cl = currentPageLayout() ?: return null
        val loc = IntArray(2)
        cl.getLocationInWindow(loc)
        val cw = cl.cellW
        val ch = cl.cellH
        if (cw == 0 || ch == 0) return null
        val lx = x - loc[0] - cl.originX
        val ly = y - loc[1]
        if (lx < 0 || ly < 0 || lx >= cw * cols || ly >= ch * rows) {
            cl.clearHighlight()
            return null
        }
        val cx = (lx / cw).toInt()
        val cy = (ly / ch).toInt()
        val idx = pager.currentItem * perPage() + cy * cols + cx
        val fx = (lx - cx * cw) / cw
        val fy = (ly - cy * ch) / ch
        val merge = idx < keys.size && fx in 0.22f..0.78f && fy in 0.1f..0.7f
        cl.setHighlight(cx, cy, 1, 1, if (merge) CellLayout.HL_FOLDER else CellLayout.HL_INSERT)
        return Pair(min(idx, keys.size), merge)
    }

    fun clearHover() {
        currentPageLayout()?.clearHighlight()
        tray.clearHighlight()
    }

    /** Where a dragged favorite would land in the tray: (index, merge into the one there?). */
    fun trayHoverAt(x: Float, y: Float): Pair<Int, Boolean>? {
        val loc = IntArray(2)
        tray.getLocationInWindow(loc)
        val cw = tray.cellW
        val ch = tray.cellH
        if (cw == 0 || ch == 0) return null
        val lx = x - loc[0] - tray.originX
        val ly = y - loc[1]
        if (lx < 0 || ly < 0 || lx >= cw * trayCols || ly >= ch * tray.rows) {
            tray.clearHighlight()
            return null
        }
        val count = trayEntries(data).size
        val cx = (lx / cw).toInt()
        val cy = (ly / ch).toInt()
        val idx = cy * trayCols + cx
        val fx = (lx - cx * cw) / cw
        val fy = (ly - cy * ch) / ch
        val merge = idx < count && fx in 0.22f..0.78f && fy in 0.1f..0.7f
        tray.setHighlight(cx, cy, 1, 1, if (merge) CellLayout.HL_FOLDER else CellLayout.HL_INSERT)
        return Pair(min(idx, count), merge)
    }

    fun flipPage(dir: Int) {
        val target = (pager.currentItem + dir).coerceIn(0, pageCount() - 1)
        if (target != pager.currentItem) pager.setCurrentItem(target, true)
    }

    fun entryAt(i: Int): String? = keys.getOrNull(i)

    /** Top of the drawer's app grid, in window coordinates (above it is the "send to home" zone). */
    fun gridTop(): Int {
        val loc = IntArray(2)
        pager.getLocationInWindow(loc)
        return loc[1]
    }

    // ---- Position & animation ----

    private fun trayOffset(): Float = max(0f, (height - trayBlock.height).toFloat())

    fun isOpen() = visibility == VISIBLE

    private fun setPos(t: Float) {
        val h = height.toFloat()
        val c = t.coerceIn(0f, h)
        translationY = c
        visibility = if (c >= h) INVISIBLE else VISIBLE
        val to = trayOffset()
        val full = if (to > 0f) (1f - c / to).coerceIn(0f, 1f) else 1f
        rest.alpha = full
        rest.visibility = if (full < 0.05f) INVISIBLE else VISIBLE
        trayBlock.alpha = 1f - full
        trayBlock.visibility = if (full > 0.95f) INVISIBLE else VISIBLE
        blur.translationY = -c
        cornerRadius = radius * (1f - full)
        invalidateOutline()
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

    fun openTray() {
        anim?.cancel()
        if (!isOpen()) translationY = height.toFloat()
        visibility = VISIBLE
        animateTo(trayOffset())
    }

    /** Straight to the full app drawer. */
    fun openFull() {
        anim?.cancel()
        if (!isOpen()) translationY = height.toFloat()
        visibility = VISIBLE
        animateTo(0f)
    }

    fun trayCapacity() = trayCols * TRAY_ROWS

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
        private const val SOLID_TINT = 0xF20E1116.toInt()
        private const val GLASS_TINT = 0x990E1116.toInt()
    }
}
