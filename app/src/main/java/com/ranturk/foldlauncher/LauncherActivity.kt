package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.concurrent.thread
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

class LauncherActivity : Activity(), GestureFrame.Callback, DrawerPanel.Host,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private enum class Source { HOME, DOCK }

    private val repo get() = LauncherApp.instance.apps

    private lateinit var profile: String
    private lateinit var home: HomeLayout
    private lateinit var drawer: Store.DrawerData
    private lateinit var root: GestureFrame
    private lateinit var bg: BackgroundView
    private lateinit var pager: ViewPager2
    private lateinit var dots: PageIndicator
    private lateinit var dock: LinearLayout
    private lateinit var panel: DrawerPanel
    private lateinit var widgets: WidgetController

    private var cols = 4
    private var rows = 5
    private var dockCount = 6
    private var iconSize = 0
    private var dockH = 0
    private var pendingMove: Item? = null
    private var needsRecreate = false
    private var lastStop = 0L
    private val appsListener: () -> Unit = { refreshAll() }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        profile = Prefs.profile(this)
        cols = Prefs.gridCols(this)
        rows = Prefs.gridRows(this)
        dockCount = Prefs.dockCount(this)
        iconSize = dp(Prefs.iconSizeDp(this))
        dockH = iconSize + dp(28)

        val firstRun = !Store.hasHome(this, profile)
        home = Store.loadHome(this, profile)
        drawer = Store.loadDrawer(this)
        widgets = WidgetController(this) { id, target -> placeWidget(id, target) }
        normalize()
        if (firstRun) seedDefaults()

        buildViews()
        repo.addListener(appsListener)
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(this)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
        loadBackground()
        pager.setCurrentItem(1, false)
    }

    override fun onStart() {
        super.onStart()
        try {
            LauncherApp.instance.widgetHost.startListening()
        } catch (_: Exception) {
        }
        // Rebuild widget views after being away for a while; this clears "Problem loading widget".
        if (lastStop > 0 && System.currentTimeMillis() - lastStop > 30_000) {
            widgets.clearViews()
            refreshPages()
        }
    }

    override fun onResume() {
        super.onResume()
        if (needsRecreate) {
            needsRecreate = false
            recreate()
            return
        }
        applyStatusBar()
        UpdateChecker.maybeCheck(this)
    }

    override fun onStop() {
        super.onStop()
        try {
            LauncherApp.instance.widgetHost.stopListening()
        } catch (_: Exception) {
        }
        lastStop = System.currentTimeMillis()
    }

    override fun onDestroy() {
        repo.removeListener(appsListener)
        Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(this)
        widgets.clearViews()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyStatusBar()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingMove = null
        if (panel.isOpen()) panel.close() else if (pager.currentItem != 1) pager.setCurrentItem(1, true)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        when {
            pendingMove != null -> { pendingMove = null; toast("Move cancelled") }
            panel.isOpen() -> panel.close()
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == null) return
        when {
            key == "bing_updated" || key == "bing_enabled" || key == "bing_different" -> loadBackground()
            key == "dock_count" || key == "hide_status_bar" || key.startsWith("grid_") ||
                key.startsWith("drawer_cols") || key.startsWith("drawer_rows") -> needsRecreate = true
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == WidgetController.REQ_PICK) {
            if (resultCode == RESULT_OK && data != null) {
                val provider = data.parcelable<ComponentName>("provider")
                val user = data.parcelable<UserHandle>("user")
                if (provider != null && user != null) widgets.begin(provider, user)
            }
            return
        }
        widgets.handleResult(requestCode, resultCode)
    }

    // ---------------------------------------------------------------- views

    private fun buildViews() {
        root = GestureFrame(this)
        root.callback = this
        bg = BackgroundView(this)
        root.addView(bg, FrameLayout.LayoutParams(MATCH, MATCH))

        pager = ViewPager2(this)
        pager.offscreenPageLimit = 3
        pager.adapter = HomeAdapter()
        root.addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))

        dots = PageIndicator(this)
        root.addView(dots, FrameLayout.LayoutParams(MATCH, dp(16), Gravity.BOTTOM))

        panel = DrawerPanel(this, this)
        root.addView(panel, FrameLayout.LayoutParams(MATCH, MATCH))

        dock = LinearLayout(this)
        dock.orientation = LinearLayout.HORIZONTAL
        dock.gravity = Gravity.CENTER_VERTICAL
        root.addView(dock, FrameLayout.LayoutParams(MATCH, dockH, Gravity.BOTTOM))
        buildDock()

        dots.count = pagerCount()
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                val p = position + positionOffset
                val total = pagerCount() - 1
                val f = if (total > 0) p / total else 0.5f
                bg.setScroll(f)
                panel.setWallpaperScroll(f)
                dots.setPosition(p)
            }
        })

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
            ).top
            val bottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            applyInsets(top, bottom)
            insets
        }
        setContentView(root)
        panel.refresh(drawer)
    }

    private fun applyInsets(top: Int, bottom: Int) {
        (dock.layoutParams as FrameLayout.LayoutParams).height = dockH + bottom
        dock.setPadding(dp(8), 0, dp(8), bottom)
        (dots.layoutParams as FrameLayout.LayoutParams).bottomMargin = dockH + bottom
        (pager.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = top + dp(8)
            bottomMargin = dockH + bottom + dp(16)
        }
        panel.applyInsets(top, bottom)
        root.requestLayout()
    }

    private fun applyStatusBar() {
        val c = window.insetsController ?: return
        if (Prefs.bool(this, "hide_status_bar", true)) {
            c.hide(WindowInsets.Type.statusBars())
            c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsets.Type.statusBars())
        }
    }

    private fun pagerCount() = home.pages.size + 1

    private inner class HomeAdapter : RecyclerView.Adapter<FrameHolder>() {
        override fun getItemCount() = pagerCount()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = FrameHolder.create(parent.context)
        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            holder.frame.removeAllViews()
            val v = if (position == 0) buildFeed() else buildPage(position - 1)
            holder.frame.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    private fun buildPage(index: Int): View {
        val cl = CellLayout(this, cols, rows)
        cl.listener = object : CellLayout.Listener {
            override fun onEmptyTap(cx: Int, cy: Int) {
                pendingMove?.let { moveItemTo(it, index, cx, cy) }
            }
            override fun onEmptyLongPress(cx: Int, cy: Int) = homeMenu(index, cx, cy)
            override fun onDoubleTap() = lockScreen()
        }
        val page = home.pages.getOrNull(index) ?: return cl
        for (item in page) {
            val v = viewForItem(item, Source.HOME, index) ?: continue
            cl.addCell(v, item.x, item.y, item.w, item.h)
        }
        return cl
    }

    private fun viewForItem(item: Item, source: Source, index: Int): View? {
        val labels = source == Source.HOME
        return when (item.type) {
            Item.APP -> {
                val key = item.key ?: return null
                if (!repo.apps.containsKey(key)) return null
                IconView(this, labels, iconSize).apply {
                    bind(repo.icon(key), repo.label(key))
                    setOnClickListener { repo.launch(key, it) }
                    setOnLongClickListener { appMenu(item, source, index); true }
                }
            }
            Item.FOLDER -> IconView(this, labels, iconSize).apply {
                bind(folderIcon(item), item.title ?: "Folder")
                setOnClickListener { openFolder(item) }
                setOnLongClickListener { folderMenu(item, source, index); true }
            }
            Item.WIDGET -> {
                val v = widgets.viewFor(item.widgetId) ?: return null
                (v.parent as? ViewGroup)?.removeView(v)
                v.setOnLongClickListener { widgetMenu(item); true }
                v
            }
            else -> null
        }
    }

    private fun folderIcon(item: Item) = FolderIconDrawable(item.apps.take(4).mapNotNull { repo.icon(it) })

    private fun buildFeed(): View {
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(8), dp(12), dp(24))
        col.addView(TextView(this).apply {
            text = "Widgets"
            setTextColor(Color.WHITE)
            textSize = 22f
            setShadowLayer(6f, 0f, 1f, 0x99000000.toInt())
            setPadding(dp(4), 0, 0, dp(12))
        })
        for (item in home.feed) {
            val v = widgets.viewFor(item.widgetId) ?: continue
            (v.parent as? ViewGroup)?.removeView(v)
            v.setOnLongClickListener { feedMenu(item); true }
            val card = FrameLayout(this)
            card.background = rounded(0x33000000, dp(20).toFloat())
            card.clipToOutline = true
            card.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
            col.addView(card, LinearLayout.LayoutParams(MATCH, dp(item.h)).apply { bottomMargin = dp(12) })
        }
        col.addView(TextView(this).apply {
            text = "+  Add widget"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 16f
            background = rounded(0x33FFFFFF, dp(24).toFloat())
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { pickWidget(WidgetController.Target(feed = true)) }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        scroll.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        return scroll
    }

    private fun buildDock() {
        dock.removeAllViews()
        val mid = dockCount / 2
        for (i in 0 until dockCount) {
            if (i == mid) {
                val orb = OrbView(this)
                orb.setOnClickListener { toast("Jarvis arrives in the next build") }
                dock.addView(orb, LinearLayout.LayoutParams(0, MATCH, 1.2f))
            }
            val item = home.dock.getOrNull(i)
            val v = item?.let { viewForItem(it, Source.DOCK, i) } ?: View(this).apply {
                setOnLongClickListener { dockEmptyMenu(i); true }
            }
            dock.addView(v, LinearLayout.LayoutParams(0, MATCH, 1f))
        }
    }

    private fun refreshPages() {
        pager.adapter?.notifyDataSetChanged()
        dots.count = pagerCount()
    }

    private fun refreshAll() {
        normalize()
        panel.refresh(drawer)
        refreshPages()
        buildDock()
    }

    private fun save() = Store.saveHome(this, profile, home)

    private fun saveAndRefresh() {
        save()
        refreshPages()
        buildDock()
    }

    private fun saveDrawer() {
        Store.saveDrawer(this, drawer)
        panel.refresh(drawer)
    }

    // ---------------------------------------------------------------- layout helpers

    private fun pageOf(item: Item) = home.pages.indexOfFirst { p -> p.any { it === item } }

    private fun fits(page: List<Item>, x: Int, y: Int, w: Int, h: Int, ignore: Item?): Boolean {
        if (x < 0 || y < 0 || x + w > cols || y + h > rows) return false
        return page.none { it !== ignore && x < it.x + it.w && it.x < x + w && y < it.y + it.h && it.y < y + h }
    }

    private fun findSpot(p: Int, w: Int, h: Int): Pair<Int, Int>? {
        val page = home.pages.getOrNull(p) ?: return null
        for (y in 0..rows - h) for (x in 0..cols - w) if (fits(page, x, y, w, h, null)) return Pair(x, y)
        return null
    }

    private fun collapse(f: Item) {
        if (f.type == Item.FOLDER && f.apps.size == 1) {
            f.type = Item.APP
            f.key = f.apps[0]
            f.apps.clear()
            f.title = null
        }
    }

    private fun fixFolder(item: Item) {
        if (item.apps.isEmpty()) {
            home.pages.forEach { p -> p.removeAll { it === item } }
            val i = home.dock.indexOfFirst { it === item }
            if (i >= 0) home.dock[i] = null
        } else {
            collapse(item)
        }
    }

    private fun normalize() {
        val known = repo.apps
        if (known.isNotEmpty()) {
            fun ok(k: String?) = k != null && known.containsKey(k)
            for (page in home.pages) {
                page.removeAll { it.type == Item.APP && !ok(it.key) }
                page.forEach { item -> if (item.type == Item.FOLDER) item.apps.retainAll { k -> ok(k) } }
                page.removeAll { it.type == Item.FOLDER && it.apps.isEmpty() }
                page.forEach { collapse(it) }
            }
            for (i in home.dock.indices) {
                val d = home.dock[i] ?: continue
                when (d.type) {
                    Item.APP -> if (!ok(d.key)) home.dock[i] = null
                    Item.FOLDER -> {
                        d.apps.retainAll { k -> ok(k) }
                        if (d.apps.isEmpty()) home.dock[i] = null else collapse(d)
                    }
                }
            }
            drawer.tray.retainAll { ok(it) }
        }
        while (home.dock.size < dockCount) home.dock.add(null)
        while (home.dock.size > dockCount) {
            val idx = home.dock.lastIndexOf(null)
            home.dock.removeAt(if (idx >= 0) idx else home.dock.size - 1)
        }
        if (home.pages.isEmpty()) home.pages.add(mutableListOf())
        for (page in home.pages) for (item in page) {
            item.w = item.w.coerceIn(1, cols)
            item.h = item.h.coerceIn(1, rows)
            item.x = item.x.coerceIn(0, cols - item.w)
            item.y = item.y.coerceIn(0, rows - item.h)
        }
    }

    private fun seedDefaults() {
        val picks = listOfNotNull(
            defaultApp(Intent(Intent.ACTION_DIAL)),
            defaultApp(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)),
            defaultApp(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))),
            defaultApp(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)),
        ).distinct()
        val slots = listOf(0, 1, dockCount - 2, dockCount - 1).distinct()
        picks.zip(slots).forEach { (k, s) -> if (s in home.dock.indices) home.dock[s] = Item.app(k) }
        save()
    }

    @Suppress("DEPRECATION")
    private fun defaultApp(intent: Intent): String? {
        val ri = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) ?: return null
        val pkg = ri.activityInfo?.packageName ?: return null
        if (pkg == "android") return null
        return repo.findByPackage(pkg)
    }

    // ---------------------------------------------------------------- actions

    private fun addToHome(key: String) {
        val start = max(0, pager.currentItem - 1)
        val order = (start until home.pages.size) + (0 until start)
        for (p in order) {
            val spot = findSpot(p, 1, 1) ?: continue
            home.pages[p].add(Item.app(key).also { it.x = spot.first; it.y = spot.second })
            saveAndRefresh()
            panel.close()
            pager.setCurrentItem(p + 1, true)
            return
        }
        home.pages.add(mutableListOf(Item.app(key)))
        saveAndRefresh()
        panel.close()
        pager.setCurrentItem(pagerCount() - 1, true)
    }

    private fun placeApp(key: String, page: Int, cx: Int, cy: Int) {
        val p = home.pages.getOrNull(page) ?: return addToHome(key)
        if (fits(p, cx, cy, 1, 1, null)) {
            p.add(Item.app(key).also { it.x = cx; it.y = cy })
            saveAndRefresh()
        } else {
            addToHome(key)
        }
    }

    private fun toFolder(item: Item, other: String) {
        val first = item.key ?: return
        if (first == other) return
        item.type = Item.FOLDER
        item.key = null
        item.apps.clear()
        item.apps.add(first)
        item.apps.add(other)
        item.title = "Folder"
        saveAndRefresh()
        renameFolder(item)
    }

    private fun startMove(item: Item) {
        pendingMove = item
        panel.close()
        toast("Tap an empty spot to move it there. Press back to cancel.")
    }

    private fun moveItemTo(item: Item, page: Int, cx: Int, cy: Int) {
        val from = pageOf(item)
        if (from < 0 || page !in home.pages.indices) {
            pendingMove = null
            return
        }
        val x = min(cx, cols - item.w)
        val y = min(cy, rows - item.h)
        if (fits(home.pages[page], x, y, item.w, item.h, item)) {
            home.pages[from].removeAll { it === item }
            item.x = x
            item.y = y
            home.pages[page].add(item)
            pendingMove = null
            saveAndRefresh()
        } else {
            toast("It doesn't fit there")
        }
    }

    private fun pickWidget(t: WidgetController.Target) {
        widgets.pendingTarget = t
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, WidgetPickerActivity::class.java), WidgetController.REQ_PICK)
    }

    private fun placeWidget(id: Int, t: WidgetController.Target) {
        val info = widgets.awm.getAppWidgetInfo(id) ?: return
        if (t.feed) {
            val hdp = max(120, (info.minHeight / resources.displayMetrics.density).toInt() + 24)
            home.feed.add(Item(Item.WIDGET, widgetId = id, h = hdp))
            saveAndRefresh()
            pager.setCurrentItem(0, true)
            return
        }
        val (w, h) = spanFor(info)
        var page = t.page.coerceIn(0, home.pages.size - 1)
        val tx = min(max(t.cx, 0), cols - w)
        val ty = min(max(t.cy, 0), rows - h)
        var spot: Pair<Int, Int>? =
            if (t.cx >= 0 && fits(home.pages[page], tx, ty, w, h, null)) Pair(tx, ty) else findSpot(page, w, h)
        if (spot == null) {
            home.pages.add(mutableListOf())
            page = home.pages.size - 1
            spot = Pair(0, 0)
        }
        home.pages[page].add(Item(Item.WIDGET, widgetId = id, x = spot.first, y = spot.second, w = w, h = h))
        saveAndRefresh()
        pager.setCurrentItem(page + 1, true)
    }

    private fun spanFor(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val cw = max(1, pager.width / cols)
        val ch = max(1, pager.height / rows)
        val w = if (info.targetCellWidth > 0) info.targetCellWidth else ceil(info.minWidth.toFloat() / cw).toInt()
        val h = if (info.targetCellHeight > 0) info.targetCellHeight else ceil(info.minHeight.toFloat() / ch).toInt()
        return Pair(w.coerceIn(1, cols), h.coerceIn(1, rows))
    }

    private fun lockScreen() {
        if (!Prefs.bool(this, "double_tap_lock", true)) return
        val s = LockService.instance
        if (s != null) {
            s.lock()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Double-tap to lock")
            .setMessage("To lock the screen with a double-tap, turn on Fold Launcher in Settings › Accessibility › Installed apps.")
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("Not now", null)
            .show()
    }

    @SuppressLint("WrongConstant")
    private fun expandNotifications() {
        try {
            val sb = getSystemService("statusbar")
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
        } catch (e: Exception) {
            LockService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
        }
    }

    // ---------------------------------------------------------------- menus

    private fun opt(label: String, f: () -> Unit): Pair<String, () -> Unit> = label to f

    private fun menu(title: String?, options: List<Pair<String, () -> Unit>>) {
        if (options.isEmpty()) return
        val labels: Array<CharSequence> = options.map<Pair<String, () -> Unit>, CharSequence> { it.first }.toTypedArray()
        val b = AlertDialog.Builder(this).setItems(labels) { _, w -> options[w].second() }
        if (title != null) b.setTitle(title)
        b.show()
    }

    private fun shortcutOpts(key: String): MutableList<Pair<String, () -> Unit>> =
        repo.shortcuts(key).take(4).map { s -> opt(s.shortLabel?.toString() ?: "Shortcut") { repo.startShortcut(s) } }
            .toMutableList()

    private fun appMenu(item: Item, source: Source, index: Int) {
        val key = item.key ?: return
        val opts = shortcutOpts(key)
        if (source == Source.HOME) {
            opts += opt("Move") { startMove(item) }
            opts += opt("Make folder with…") { pickApp { k -> toFolder(item, k) } }
            opts += opt("Remove from home") {
                home.pages.forEach { p -> p.removeAll { it === item } }
                saveAndRefresh()
            }
        } else {
            opts += opt("Replace…") { pickApp { k -> item.key = k; saveAndRefresh() } }
            opts += opt("Make folder with…") { pickApp { k -> toFolder(item, k) } }
            opts += opt("Remove from dock") { home.dock[index] = null; saveAndRefresh() }
        }
        opts += opt("App info") { repo.appInfo(key) }
        opts += opt("Uninstall") { repo.uninstallIntent(key)?.let { startActivity(it) } }
        menu(repo.label(key), opts)
    }

    private fun folderMenu(item: Item, source: Source, index: Int) {
        val opts = mutableListOf(
            opt("Open") { openFolder(item) },
            opt("Rename") { renameFolder(item) },
            opt("Add app…") { pickApp { k -> if (!item.apps.contains(k)) item.apps.add(k); saveAndRefresh() } },
        )
        if (source == Source.HOME) opts += opt("Move") { startMove(item) }
        opts += opt("Remove folder") {
            if (source == Source.DOCK) home.dock[index] = null
            else home.pages.forEach { p -> p.removeAll { it === item } }
            saveAndRefresh()
        }
        menu(item.title ?: "Folder", opts)
    }

    private fun openFolder(item: Item) {
        val fcols = 4
        val keys = item.apps.filter { repo.apps.containsKey(it) }
        val frows = max(1, (keys.size + fcols - 1) / fcols)
        val cellH = iconSize + dp(32)
        val grid = CellLayout(this, fcols, frows)
        var dialog: AlertDialog? = null
        keys.forEachIndexed { i, key ->
            val iv = IconView(this, true, iconSize)
            iv.bind(repo.icon(key), repo.label(key))
            iv.setOnClickListener { dialog?.dismiss(); repo.launch(key, it) }
            iv.setOnLongClickListener {
                menu(repo.label(key), listOf(
                    opt("Remove from folder") {
                        dialog?.dismiss()
                        item.apps.remove(key)
                        fixFolder(item)
                        saveAndRefresh()
                    },
                    opt("App info") { repo.appInfo(key) },
                ))
                true
            }
            grid.addCell(iv, i % fcols, i / fcols, 1, 1)
        }
        val frame = FrameLayout(this)
        frame.setPadding(dp(8), dp(8), dp(8), dp(8))
        frame.addView(grid, FrameLayout.LayoutParams(MATCH, cellH * frows))
        val scroll = ScrollView(this)
        scroll.addView(frame)
        dialog = AlertDialog.Builder(this)
            .setTitle(item.title ?: "Folder")
            .setView(scroll)
            .setNeutralButton("Rename") { _, _ -> renameFolder(item) }
            .setPositiveButton("Add app") { _, _ ->
                pickApp { k -> if (!item.apps.contains(k)) item.apps.add(k); saveAndRefresh() }
            }
            .show()
    }

    private fun renameFolder(item: Item) {
        val input = EditText(this)
        input.setText(item.title ?: "Folder")
        input.setSelectAllOnFocus(true)
        val frame = FrameLayout(this)
        frame.setPadding(dp(20), dp(8), dp(20), 0)
        frame.addView(input)
        AlertDialog.Builder(this)
            .setTitle("Folder name")
            .setView(frame)
            .setPositiveButton("Save") { _, _ ->
                item.title = input.text.toString().ifBlank { "Folder" }
                saveAndRefresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun dockEmptyMenu(i: Int) {
        menu(null, listOf(
            opt("Add app…") { pickApp { k -> home.dock[i] = Item.app(k); saveAndRefresh() } },
            opt("Launcher settings") { startActivity(Intent(this, SettingsActivity::class.java)) },
        ))
    }

    private fun widgetMenu(item: Item) {
        val opts = mutableListOf(
            opt("Resize") { resizeMenu(item) },
            opt("Move") { startMove(item) },
        )
        if (widgets.awm.getAppWidgetInfo(item.widgetId)?.configure != null) {
            opts += opt("Widget settings") { widgets.reconfigure(item.widgetId) }
        }
        opts += opt("Remove") {
            home.pages.forEach { p -> p.removeAll { it === item } }
            widgets.delete(item.widgetId)
            saveAndRefresh()
        }
        menu("Widget", opts)
    }

    private fun resizeMenu(item: Item) {
        val p = pageOf(item)
        if (p < 0) return
        fun tryResize(w: Int, h: Int) {
            if (w >= 1 && h >= 1 && fits(home.pages[p], item.x, item.y, w, h, item)) {
                item.w = w
                item.h = h
                saveAndRefresh()
            } else {
                toast("No room for that size")
            }
            resizeMenu(item)
        }
        menu("Size: ${item.w} × ${item.h}", listOf(
            opt("Wider") { tryResize(item.w + 1, item.h) },
            opt("Narrower") { tryResize(item.w - 1, item.h) },
            opt("Taller") { tryResize(item.w, item.h + 1) },
            opt("Shorter") { tryResize(item.w, item.h - 1) },
            opt("Done") { },
        ))
    }

    private fun feedMenu(item: Item) {
        val i = home.feed.indexOf(item)
        val opts = mutableListOf(
            opt("Taller") { item.h += 40; saveAndRefresh() },
            opt("Shorter") { item.h = max(80, item.h - 40); saveAndRefresh() },
        )
        if (i > 0) opts += opt("Move up") { home.feed.removeAt(i); home.feed.add(i - 1, item); saveAndRefresh() }
        if (i in 0 until home.feed.size - 1) opts += opt("Move down") {
            home.feed.removeAt(i); home.feed.add(i + 1, item); saveAndRefresh()
        }
        if (widgets.awm.getAppWidgetInfo(item.widgetId)?.configure != null) {
            opts += opt("Widget settings") { widgets.reconfigure(item.widgetId) }
        }
        opts += opt("Remove") {
            home.feed.remove(item)
            widgets.delete(item.widgetId)
            saveAndRefresh()
        }
        menu("Widget", opts)
    }

    private fun homeMenu(page: Int, cx: Int, cy: Int) {
        val opts = mutableListOf(
            opt("Add widget") { pickWidget(WidgetController.Target(false, page, cx, cy)) },
            opt("Add app…") { pickApp { k -> placeApp(k, page, cx, cy) } },
            opt("Add page") {
                home.pages.add(mutableListOf())
                saveAndRefresh()
                pager.setCurrentItem(pagerCount() - 1, true)
            },
        )
        if (home.pages.size > 1 && home.pages.getOrNull(page)?.isEmpty() == true) {
            opts += opt("Remove this page") { home.pages.removeAt(page); saveAndRefresh() }
        }
        opts += opt("Hidden apps") { hiddenAppsDialog() }
        opts += opt("New wallpaper now") {
            BingWallpaper.runNow(this)
            toast("Getting today's Bing image…")
        }
        opts += opt("Launcher settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        menu(null, opts)
    }

    private fun hiddenAppsDialog() {
        val keys = repo.sortedKeys()
        val labels: Array<CharSequence> = keys.map<String, CharSequence> { repo.label(it) }.toTypedArray()
        val checked = BooleanArray(keys.size) { drawer.hidden.contains(keys[it]) }
        AlertDialog.Builder(this)
            .setTitle("Hidden apps")
            .setMultiChoiceItems(labels, checked) { _, w, c -> checked[w] = c }
            .setPositiveButton("Save") { _, _ ->
                drawer.hidden.clear()
                keys.forEachIndexed { i, k -> if (checked[i]) drawer.hidden.add(k) }
                saveDrawer()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickApp(cb: (String) -> Unit) {
        val keys = repo.sortedKeys()
        val adapter = object : BaseAdapter() {
            override fun getCount() = keys.size
            override fun getItem(position: Int): Any = keys[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@LauncherActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(20), dp(8), dp(20), dp(8))
                    addView(ImageView(context), LinearLayout.LayoutParams(dp(36), dp(36)))
                    addView(TextView(context).apply { textSize = 16f; setPadding(dp(16), 0, 0, 0) })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(repo.icon(keys[position]))
                (row.getChildAt(1) as TextView).text = repo.label(keys[position])
                return row
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Choose an app")
            .setAdapter(adapter) { _, w -> cb(keys[w]) }
            .show()
    }

    private fun drawerAppMenu(key: String, fromTray: Boolean) {
        val opts = shortcutOpts(key)
        opts += opt("Add to home") { addToHome(key) }
        opts += opt("Add to dock") {
            val i = home.dock.indexOfFirst { it == null }
            if (i >= 0) {
                home.dock[i] = Item.app(key)
                saveAndRefresh()
            } else {
                toast("The dock is full")
            }
        }
        if (fromTray) {
            opts += opt("Remove from tray") { drawer.tray.remove(key); saveDrawer() }
        } else {
            opts += opt("Add to tray") { if (!drawer.tray.contains(key)) drawer.tray.add(key); saveDrawer() }
            opts += opt("Move earlier") { moveInDrawer(key, -1) }
            opts += opt("Move later") { moveInDrawer(key, 1) }
            opts += opt("Hide") { drawer.hidden.add(key); saveDrawer() }
        }
        opts += opt("App info") { repo.appInfo(key) }
        opts += opt("Uninstall") { repo.uninstallIntent(key)?.let { startActivity(it) } }
        menu(repo.label(key), opts)
    }

    private fun moveInDrawer(key: String, dir: Int) {
        val list = panel.orderedKeys(drawer).toMutableList()
        val i = list.indexOf(key)
        val j = i + dir
        if (i < 0 || j !in list.indices) return
        list[i] = list[j]
        list[j] = key
        drawer.order.clear()
        drawer.order.addAll(list)
        saveDrawer()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun loadBackground() {
        val f = if (Prefs.bool(this, "bing_enabled", true)) BingWallpaper.fileFor(this, profile) else null
        if (f == null) {
            bg.setBitmap(null)
            panel.setWallpaper(null)
            return
        }
        val target = resources.displayMetrics.heightPixels
        thread {
            val bmp = decodeSampled(f, target)
            runOnUiThread {
                if (!isDestroyed) {
                    bg.setBitmap(bmp)
                    panel.setWallpaper(bmp)
                }
            }
        }
    }

    // ---------------------------------------------------------------- GestureFrame.Callback

    override fun canIntercept() = !panel.isOpen() && pager.currentItem != 0

    override fun onOutsideTap(y: Float): Boolean {
        if (panel.isOpen() && y < panel.translationY) {
            panel.close()
            return true
        }
        return false
    }

    override fun onSwipeDown() = expandNotifications()
    override fun onDragStart() = panel.startDrag()
    override fun onDrag(dy: Float) = panel.dragBy(dy)
    override fun onDragEnd(vy: Float) = panel.release(vy)

    // ---------------------------------------------------------------- DrawerPanel.Host

    override fun dockHeight() = dock.height

    override fun onPanelMoved(t: Float, trayOffset: Float, h: Float) {
        val a = if (trayOffset > 0f) (t / trayOffset).coerceIn(0f, 1f) else 1f
        dock.alpha = a
        dock.visibility = if (a <= 0.01f) View.INVISIBLE else View.VISIBLE
        val homeAlpha = if (t >= trayOffset) 1f else a
        pager.alpha = homeAlpha
        dots.alpha = homeAlpha
    }

    override fun onAppLongPress(key: String, v: View, fromTray: Boolean) = drawerAppMenu(key, fromTray)

    override fun onTrayEmptyLongPress() {
        pickApp { k -> if (!drawer.tray.contains(k)) drawer.tray.add(k); saveDrawer() }
    }

    override fun launch(key: String, v: View) = repo.launch(key, v)
}
