package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.session.MediaController
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.core.view.drawToBitmap
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class LauncherActivity : Activity(), GestureFrame.Callback, DrawerPanel.Host,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private enum class Source { HOME, DOCK }
    private enum class DragSrc { HOME, DOCK, DRAWER, TRAY, FOLDER }

    /** An open folder's app list, and what to do after it changes. */
    private class FolderRef(val apps: MutableList<String>, val inDrawer: Boolean, val onChange: () -> Unit)

    private sealed class DropTarget {
        object Remove : DropTarget()
        class Cell(val page: Int, val cx: Int, val cy: Int, val w: Int = 1, val h: Int = 1) : DropTarget()
        class Merge(val target: Item) : DropTarget()
        class Dock(val slot: Int) : DropTarget()
        class Drawer(val index: Int, val merge: Boolean) : DropTarget()
        class Tray(val index: Int, val merge: Boolean) : DropTarget()
    }

    private class Drag(
        val src: DragSrc,
        val item: Item?,
        val key: String?,
        val view: View,
        val float: ImageView,
        val offX: Float,
        val offY: Float,
        val srcIndex: Int,
        val startX: Float,
        val startY: Float,
        val folder: FolderRef? = null,
    ) {
        var moved = false
        var homeMode = false
        var trayByDwell = false
        var target: DropTarget? = null
    }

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
    private lateinit var dropZone: TextView
    private lateinit var widgets: WidgetController

    private var cols = 4
    private var rows = 5
    private var dockCount = 6
    private var iconSize = 0
    private var dockH = 0
    private var topInset = 0
    private var slop = 0
    private var needsRecreate = false
    private var lastStop = 0L
    private val appsListener: () -> Unit = { refreshAll() }

    private val dockSlots = ArrayList<View>()
    private var drag: Drag? = null
    private var popup: PopupWindow? = null
    private var resizeFrameRaw: EditFrame? = null
    /** Edit mode frame; clears itself if the screen was rebuilt underneath it (e.g. after folding). */
    private var resizeFrame: EditFrame?
        get() {
            val f = resizeFrameRaw
            if (f != null && f.parent == null) resizeFrameRaw = null
            return resizeFrameRaw
        }
        set(v) { resizeFrameRaw = v }
    private val handler = Handler(Looper.getMainLooper())
    private var flipDir = 0
    private val flipRunnable = Runnable { doFlip() }
    private var trayOpenPending = false
    private val trayOpenRunnable = Runnable {
        trayOpenPending = false
        val d = drag
        if (d != null && !panel.isOpen()) {
            d.trayByDwell = true
            clearTargets()
            d.target = null
            panel.openTray()
        }
    }
    private var folderOverlay: View? = null
    /** The open folder's card and grid, so its apps can be rearranged by dragging inside it. */
    private var folderCardView: View? = null
    private var folderGrid: CellLayout? = null
    private val folderCells = HashMap<String, View>()
    private var folderReordered = false

    private fun insideFolder(x: Float, y: Float): Boolean {
        val c = folderCardView ?: return false
        if (folderOverlay == null) return false
        val r = viewRect(c)
        return r.contains(x.toInt(), y.toInt())
    }

    /** Dragging an app inside its open folder: slide it to the spot under your finger. */
    private fun folderReorder(d: Drag, x: Float, y: Float) {
        val g = folderGrid ?: return
        val ref = d.folder ?: return
        val key = d.key ?: return
        val loc = IntArray(2)
        g.getLocationInWindow(loc)
        val cw = g.width / 4f
        val ch = if (g.rows > 0) g.height / g.rows.toFloat() else return
        val col = ((x - loc[0]) / cw).toInt().coerceIn(0, 3)
        val row = ((y - loc[1]) / ch).toInt().coerceIn(0, g.rows - 1)
        val shown = ref.apps.filter { folderCells.containsKey(it) }.toMutableList()
        val target = (row * 4 + col).coerceIn(0, shown.size - 1)
        val from = shown.indexOf(key)
        if (from < 0 || from == target) return
        shown.removeAt(from)
        shown.add(target, key)
        // Keep any hidden/uninstalled entries at the end, in their old order.
        val rest = ref.apps.filter { it !in shown }
        ref.apps.clear(); ref.apps.addAll(shown + rest)
        folderReordered = true
        shown.forEachIndexed { i, k ->
            val v = folderCells[k] ?: return@forEachIndexed
            val lp = v.layoutParams as? CellLayout.LP ?: return@forEachIndexed
            if (lp.cx != i % 4 || lp.cy != i / 4) {
                val ox = v.left; val oy = v.top
                lp.cx = i % 4; lp.cy = i / 4
                v.post {
                    v.translationX = (ox - v.left).toFloat(); v.translationY = (oy - v.top).toFloat()
                    v.animate().translationX(0f).translationY(0f).setDuration(220).start()
                }
            }
        }
        g.requestLayout()
        performHaptic()
    }

    private fun performHaptic() = root.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    private var mediaSheet: MediaSheet? = null
    private var nowPlaying: NowPlayingCard? = null
    private var nowPlayingShown = false
    private var wallpaperBmp: Bitmap? = null
    private var frostedBmp: Bitmap? = null
    private var navBottom = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var orb: View? = null
    private var jarvis: JarvisPanel? = null
    private val history = ArrayList<Pair<Boolean, String>>()
    private var imeBottom = 0

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        profile = Prefs.profile(this)
        canvasMode = Prefs.bool(this, "canvas_home", true)
        dockSide = if (canvasMode) Prefs.sp(this).getString("dock_side", "bottom") ?: "bottom" else "bottom"
        cols = Prefs.gridCols(this)
        rows = Prefs.gridRows(this)
        dockCount = Prefs.dockCount(this)
        iconSize = dp(Prefs.iconSizeDp(this))
        dockH = Prefs.dockRowPx(this)
        slop = ViewConfiguration.get(this).scaledTouchSlop
        Badges.enabled = Prefs.bool(this, "badges", true)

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
        // Start on the clean screen: when the screen goes off (so unlocking lands there) and on launch.
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        if (startClean()) root.postDelayed({ if (!cleaned && startClean()) setCleaned(true) }, 450)
        if (intent?.getBooleanExtra("glass_sheet", false) == true) root.postDelayed({ openGlassSheet() }, 700)
        if (intent?.getBooleanExtra("widget_alpha_sheet", false) == true) root.postDelayed({ openWidgetAlphaSheet(null) }, 700)
    }

    private fun startClean() = Prefs.bool(this, "clean_default", true)
    private var resumedNow = false
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF && startClean() && !cleaned) {
                closeGlassSheet(); setCleaned(true)
            }
        }
    }

    // ---------------------------------------------------------------- glass settings, adjusted live
    private var glassSheet: View? = null

    private fun closeGlassSheet() {
        val v = glassSheet ?: return
        glassSheet = null
        cleanFace?.peekPreview(false)
        v.animate().alpha(0f).translationY(dp(40).toFloat()).setDuration(200).withEndAction { root.removeView(v) }.start()
    }

    /** Two sliders over the clean screen: card darkness and preview frost, changing live as you slide. */
    private fun openGlassSheet() {
        if (glassSheet != null) return
        if (!cleaned) setCleaned(true)
        val sp = Prefs.sp(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(this@LauncherActivity, 26)
            setPadding(dp(22), dp(18), dp(22), dp(14))
            isClickable = true
        }
        card.addView(TextView(this).apply { text = "Glass"; textSize = 19f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD })
        fun slider(label: String, hint: String, key: String, onMove: () -> Unit) {
            card.addView(TextView(this).apply { text = label; textSize = 14f; setTextColor(0xE6FFFFFF.toInt()); setPadding(0, dp(14), 0, 0) })
            card.addView(TextView(this).apply { text = hint; textSize = 12f; setTextColor(0x8CFFFFFF.toInt()) })
            card.addView(android.widget.SeekBar(this).apply {
                max = 100; progress = sp.getInt(key, 50)
                progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        sp.edit().putInt(key, p).apply(); onMove()
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
                })
            }, LinearLayout.LayoutParams(MATCH, dp(40)))
        }
        slider("Glass darkness", "The clock, calendar and notification cards", "clean_glass") { cleanFace?.peekPreview(false); cleanFace?.invalidate() }
        slider("Preview frost", "Clear to milky, on the notification preview", "preview_frost") { cleanFace?.peekPreview(true) }
        card.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            addView(TextView(this@LauncherActivity).apply {
                text = "Reset"; textSize = 14f; setTextColor(0xB3FFFFFF.toInt()); setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener { sp.edit().putInt("clean_glass", 50).putInt("preview_frost", 50).apply(); closeGlassSheet(); root.postDelayed({ openGlassSheet() }, 230) }
            })
            addView(TextView(this@LauncherActivity).apply {
                text = "Done"; textSize = 14f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(14), dp(10), dp(4), dp(10))
                setOnClickListener { closeGlassSheet() }
            })
        })
        val wrap = FrameLayout(this).apply { setOnClickListener { closeGlassSheet() } }
        wrap.addView(card, FrameLayout.LayoutParams(kotlin.math.min(root.width - dp(32), dp(520)), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(28) })
        root.addView(wrap, FrameLayout.LayoutParams(MATCH, MATCH))
        wrap.alpha = 0f; wrap.translationY = dp(40).toFloat()
        wrap.animate().alpha(1f).translationY(0f).setDuration(260).start()
        glassSheet = wrap
    }

    // ---------------------------------------------------------------- transparency for everything on the home screen, adjusted live
    private fun itemAlpha(item: Item): Float {
        val sp = Prefs.sp(this)
        val own = if (item.alpha >= 0) item.alpha
            else if (item.type == Item.WIDGET) sp.getInt("widget_alpha_${item.widgetId}", -1) else -1
        return (if (own >= 0) own else sp.getInt("widget_alpha", 100)).coerceIn(15, 100) / 100f
    }

    /** Resting alpha of home cells that fade as a whole (so the clean screen and drags restore it). */
    private val restAlphas = java.util.WeakHashMap<View, Float>()
    private fun restAlpha(v: View) = restAlphas[v] ?: 1f

    /** Fades a card's glass along with its content; other items fade as a whole. */
    private fun applyItemAlpha(item: Item, cell: View) {
        val a = itemAlpha(item)
        if (item.type in Item.CARDS && cell is FrameLayout && cell.childCount > 0) {
            cell.getChildAt(0).alpha = a
        } else {
            restAlphas[cell] = a
            if (cell.visibility == View.VISIBLE && !(cleaned && cell !is CleanTile)) cell.alpha = a
        }
    }

    private fun applyAllAlpha() { itemViews.entries.toList().forEach { (item, cell) -> applyItemAlpha(item, cell) } }

    /** Sliders for see-through-ness: everything on the home screen, and (from an item's edit buttons) that one item. */
    private fun openWidgetAlphaSheet(item: Item?) {
        if (glassSheet != null) return
        val sp = Prefs.sp(this)
        val master = "widget_alpha"
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(this@LauncherActivity, 26)
            setPadding(dp(22), dp(18), dp(22), dp(14))
            isClickable = true
        }
        card.addView(TextView(this).apply { text = "Transparency"; textSize = 19f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD })
        val bars = ArrayList<android.widget.SeekBar>()
        fun slider(label: String, hint: String, start: Int, set: (Int) -> Unit) {
            card.addView(TextView(this).apply { text = label; textSize = 14f; setTextColor(0xE6FFFFFF.toInt()); setPadding(0, dp(14), 0, 0) })
            card.addView(TextView(this).apply { text = hint; textSize = 12f; setTextColor(0x8CFFFFFF.toInt()) })
            card.addView(android.widget.SeekBar(this).apply {
                min = 15; max = 100; progress = start
                progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        set(p); applyAllAlpha()
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar?) { if (item != null) save() }
                })
                bars += this
            }, LinearLayout.LayoutParams(MATCH, dp(40)))
        }
        val what = when (item?.type) { null -> ""; Item.APP -> "This app"; Item.WIDGET -> "This widget"; else -> "This tile" }
        if (item != null) slider(what, "Overrides the setting for everything", (itemAlpha(item) * 100).roundToInt()) { p ->
            item.alpha = p
            if (item.type == Item.WIDGET) sp.edit().remove("widget_alpha_${item.widgetId}").apply()
        }
        slider("Everything on the home screen", "Widgets, apps and tiles. Solid on the right, see-through on the left", sp.getInt(master, 100)) { p ->
            sp.edit().putInt(master, p).apply()
            if (item != null && item.alpha < 0 && sp.getInt("widget_alpha_${item.widgetId}", -1) < 0) bars.firstOrNull()?.progress = p
        }
        card.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            addView(TextView(this@LauncherActivity).apply {
                text = if (item != null) "Match everything" else "Reset"
                textSize = 14f; setTextColor(0xB3FFFFFF.toInt()); setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener {
                    if (item != null) {
                        item.alpha = -1
                        if (item.type == Item.WIDGET) sp.edit().remove("widget_alpha_${item.widgetId}").apply()
                        save(); bars.firstOrNull()?.progress = sp.getInt(master, 100)
                    } else { sp.edit().putInt(master, 100).apply(); bars.forEach { it.progress = 100 } }
                    applyAllAlpha()
                }
            })
            addView(TextView(this@LauncherActivity).apply {
                text = "Done"; textSize = 14f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(14), dp(10), dp(4), dp(10))
                setOnClickListener { closeGlassSheet() }
            })
        })
        val wrap = FrameLayout(this).apply { setOnClickListener { closeGlassSheet() } }
        wrap.addView(card, FrameLayout.LayoutParams(kotlin.math.min(root.width - dp(32), dp(520)), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(28) })
        root.addView(wrap, FrameLayout.LayoutParams(MATCH, MATCH))
        wrap.alpha = 0f; wrap.translationY = dp(40).toFloat()
        wrap.animate().alpha(1f).translationY(0f).setDuration(260).start()
        glassSheet = wrap
    }

    override fun onStart() {
        super.onStart()
        try {
            LauncherApp.instance.widgetHost.startListening()
        } catch (_: Exception) {
        }
        // Rebuild widget views after being away for a while; this clears "Problem loading widget".
        if (lastStop > 0 && System.currentTimeMillis() - lastStop > 10 * 60_000) {
            widgets.clearViews()
            refreshPages()
        }
    }

    override fun onResume() {
        super.onResume()
        resumedNow = true
        maybeRefreshWallpaper()
        if (needsRecreate) {
            needsRecreate = false
            recreate()
            return
        }
        applyStatusBar()
        (orb as? JarvisOrbView)?.onResume()
        UpdateChecker.maybeCheck(this)
        NotifyMotion.visible = true
        NotifyMotion.flush()
    }

    override fun onPause() {
        super.onPause()
        resumedNow = false
        cleanFace?.dismissPreview()
        NotifyMotion.visible = false
        (orb as? JarvisOrbView)?.onPause()
        cancelTransient()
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
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        popup?.dismiss()
        widgets.clearViews()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyStatusBar()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelTransient()
        if (intent.getBooleanExtra("hidden_apps", false)) {
            root.postDelayed({ hiddenAppsDialog() }, 350)
            return
        }
        if (intent.getBooleanExtra("widget_alpha_sheet", false)) {
            if (panel.isOpen()) panel.close()
            if (cleaned) setCleaned(false)
            root.postDelayed({ openWidgetAlphaSheet(null) }, 350)
            return
        }
        if (intent.getBooleanExtra("glass_sheet", false)) {
            if (panel.isOpen()) panel.close()
            if (pager.currentItem != 1) pager.setCurrentItem(1, false)
            root.postDelayed({ openGlassSheet() }, 350)
            return
        }
        if (panel.isOpen()) panel.close() else if (pager.currentItem != 1) pager.setCurrentItem(1, true)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        when {
            cleanFace?.dismissPreview() == true -> {}
            glassSheet != null -> closeGlassSheet()
            popup?.isShowing == true -> popup?.dismiss()
            mediaSheet != null -> closeMediaSheet()
            sideTray != null -> closeSideTray()
            folderOverlay != null -> closeFolderOverlay()
            jarvis != null -> closeJarvis()
            resizeFrame != null -> dismissResize()
            panel.isOpen() -> panel.close()
        }
    }

    /** Close popups, resize handles and any drag in progress. */
    private fun cancelTransient() {
        popup?.dismiss()
        closeFolderOverlay()
        closeJarvis()
        dismissResize()
        endDrag()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == null) return
        when {
            key == "bing_updated" || key == "bing_enabled" || key == "bing_different" -> loadBackground()
            key == "badges" -> {
                Badges.enabled = Prefs.bool(this, "badges", true)
                Badges.refresh()
            }
            key == "canvas_home" || key == "dock_side" || key == "badge_style" -> needsRecreate = true
            key == "icon_pack" -> {
                IconPack.reset()
                repo.clearIcons()
                needsRecreate = true
            }
            key == "dock_count" || key == "hide_status_bar" || key == "orb_style" || key == "orb_size" || key == "orb_in_dock" || key == "orb_label" || key == "now_playing_card" || key.startsWith("grid_") ||
                key.startsWith("drawer_cols") || key.startsWith("drawer_rows") -> needsRecreate = true
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PHOTO) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                val dest = BingWallpaper.customFile(this, profile)
                thread {
                    val ok = try {
                        contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } } != null
                    } catch (e: Exception) {
                        false
                    }
                    runOnUiThread {
                        if (ok) {
                            Prefs.sp(this).edit().putString("wp_source_$profile", "photo").apply()
                            loadBackground()
                        } else {
                            toast("Couldn't use that photo")
                        }
                    }
                }
            }
            return
        }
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
        resizeFrameRaw = null
        drag = null
        pendingPopup = null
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
        dock.orientation = if (sideDock) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        dock.gravity = if (sideDock) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        dock.clipChildren = false
        dock.clipToPadding = false
        if (sideDock) {
            val h = min(resources.displayMetrics.heightPixels * 82 / 100, (dockCount + 1) * dp(Prefs.iconSizeDp(this) + 22) + dp(28))
            root.addView(dock, FrameLayout.LayoutParams(dockH, h, Gravity.CENTER_VERTICAL or if (dockSide == "left") Gravity.START else Gravity.END))
        } else {
            root.addView(dock, FrameLayout.LayoutParams(MATCH, dockH, Gravity.BOTTOM))
        }
        buildDock()
        if (dockSide == "none") dock.visibility = View.GONE

        dropZone = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(22), 0, dp(22), 0)
            background = rounded(ZONE_IDLE, dp(22).toFloat())
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
        root.addView(dropZone, FrameLayout.LayoutParams(WRAP, dp(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        if (Prefs.bool(this, "now_playing_card", true)) {
            val np = NowPlayingCard(this, onShowChanged = { shown ->
                nowPlayingShown = shown
                root.requestApplyInsets()
            }, onOpen = { provider -> openMediaPlayer(provider) })
            nowPlaying = np
            root.post { updateNowPlayingAllowed() }
            root.addView(np, root.indexOfChild(panel), FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).apply {
                setMargins(dp(12), 0, dp(12), 0)
            })
        }

        dots.count = pagerCount()
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                dots.setPosition(position + positionOffset)
            }

            override fun onPageSelected(position: Int) = updateNowPlayingAllowed()
        })

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
            ).top
            val bottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            applyInsets(top, bottom)
            layoutJarvis()
            insets
        }
        setContentView(root)
        panel.refresh(drawer)
    }

    private fun applyInsets(top: Int, bottom: Int) {
        topInset = top
        navBottom = bottom
        mediaSheet?.applyInsets(top, bottom)
        if (sideDock) {
            // Standing pill on the left or right edge.
            (dock.layoutParams as FrameLayout.LayoutParams).apply { marginStart = dp(6); marginEnd = dp(6) }
            dock.setPadding(dp(6), dp(18), dp(6), dp(18))
            dock.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x47E8ECF2); setStroke(dp(1), 0x33FFFFFF); cornerRadius = dp(999).toFloat()
            }
        } else {
        (dock.layoutParams as FrameLayout.LayoutParams).height = dockH + bottom
        dock.setPadding(dp(8), 0, dp(8), bottom)
        }
        panel.setDockInTray(!sideDock)
        if (canvasMode && !sideDock) {
            // Floating frosted pill holding the dock apps; the widget strip scrolls behind it.
            dock.setPadding(dp(22), 0, dp(22), bottom + dp(6))
            dock.background = android.graphics.drawable.InsetDrawable(
                android.graphics.drawable.GradientDrawable().apply {
                    setColor(0x47E8ECF2); setStroke(dp(1), 0x33FFFFFF); cornerRadius = dp(999).toFloat()
                }, dp(12), dp(4), dp(12), bottom + dp(10),
            )
        } else if (!sideDock) {
            dock.background = null
        }
        (dots.layoutParams as FrameLayout.LayoutParams).bottomMargin = dockH + bottom
        nowPlaying?.let { (it.layoutParams as FrameLayout.LayoutParams).topMargin = top + dp(8) }
        (pager.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = top + dp(8) + if (nowPlayingShown) dp(80) else 0
            // Canvas home: widgets run the full height and scroll behind the floating dock.
            bottomMargin = if (canvasMode) bottom + dp(8) else dockH + bottom + dp(16)
        }
        dots.visibility = if (canvasMode) View.GONE else View.VISIBLE
        (dropZone.layoutParams as FrameLayout.LayoutParams).topMargin = top + dp(8)
        panel.applyInsets(top, bottom)
        panel.setPill(canvasMode, bottom + dp(10))
        panel.setQuickRow(!canvasMode)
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

    /** Pager positions: 0 = left widget page, 1..pages = home pages, last = right widget page. */
    /** One long free-scrolling strip of widgets instead of pages (the "canvas" home). */
    private var canvasMode = false
    /** Where the dock pill sits: bottom, left or right (side docks stand vertically). */
    private var dockSide = "bottom"
    private val sideDock get() = dockSide != "bottom"

    // ---- Side dock: the pill grows sideways into the screen to show the hidden row.
    private var sideTray: FrameLayout? = null

    private fun toggleSideTray() {
        val open = sideTray
        if (open != null) { closeSideTray(); return }
        val right = dockSide == "right"
        val lp0 = dock.layoutParams as FrameLayout.LayoutParams
        val tray = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x52E8ECF2); setStroke(dp(1), 0x33FFFFFF); cornerRadius = dp(999).toFloat()
            }
            isClickable = true
        }
        // Hidden apps stand in columns just like the dock; the pill only grows by as many columns as needed.
        val perCol = dockCount
        val tokens = panel.trayEntries(drawer)
        val slots = tokens.size + 1 // + "All apps"
        val nCols = max(1, (slots + perCol - 1) / perCol)
        val colW = dockH
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dock.paddingTop, 0, dock.paddingBottom)
            alpha = 0f
        }
        val views = tokens.map { token ->
            if (token.startsWith(Store.TRAY_FOLDER_PREFIX)) {
                val id = token.removePrefix(Store.TRAY_FOLDER_PREFIX)
                val f = drawer.trayFolders[id]
                IconView(this, false, iconSize).apply {
                    bind(FolderIconDrawable(f?.apps?.take(4)?.mapNotNull { repo.icon(it) } ?: emptyList()), f?.title ?: "Folder")
                    setOnClickListener { closeSideTray(); openTrayFolder(id) }
                }
            } else {
                IconView(this, false, iconSize).apply {
                    bind(repo.icon(token), repo.label(token))
                    setOnClickListener { closeSideTray(); repo.launch(token, it) }
                }
            }
        } + ImageView(this).apply {
            // All apps: opens the full app drawer.
            setImageDrawable(object : android.graphics.drawable.Drawable() {
                val pp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                override fun draw(c: android.graphics.Canvas) {
                    val b = bounds
                    val step = b.width() / 3f
                    for (i in 0..2) for (j in 0..2) c.drawCircle(b.left + step * (i + 0.5f), b.top + step * (j + 0.5f), step * 0.16f, pp)
                }
                override fun setAlpha(a: Int) {}
                override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
                @Deprecated("Deprecated in Java")
                override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
            })
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnClickListener { closeSideTray(); panel.openFull() }
        }
        val columns = (0 until nCols).map { c ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                for (r in 0 until perCol) {
                    val v = views.getOrNull(c * perCol + r) ?: View(this@LauncherActivity)
                    addView(v, LinearLayout.LayoutParams(MATCH, 0, 1f))
                }
            }
        }
        // The column nearest the dock fills first.
        (if (right) columns.reversed() else columns).forEach { content.addView(it, LinearLayout.LayoutParams(colW, MATCH)) }
        val full = dockH + dp(6) + nCols * colW + dp(8)
        tray.addView(content, FrameLayout.LayoutParams(nCols * colW, MATCH, if (right) Gravity.START else Gravity.END).apply {
            if (right) marginStart = dp(6) else marginEnd = dp(6)
        })
        val lp = FrameLayout.LayoutParams(dockH + dp(6), lp0.height, lp0.gravity).apply { marginStart = lp0.marginStart; marginEnd = lp0.marginEnd }
        root.addView(tray, root.indexOfChild(dock), lp)
        sideTray = tray
        dock.background?.alpha = 0
        android.animation.ValueAnimator.ofInt(dockH + dp(6), full).apply {
            duration = 340
            interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { lp.width = it.animatedValue as Int; tray.layoutParams = lp }
            start()
        }
        content.animate().alpha(1f).setStartDelay(120).setDuration(260).start()
    }

    private fun closeSideTray() {
        val tray = sideTray ?: return
        sideTray = null
        val lp = tray.layoutParams as FrameLayout.LayoutParams
        (tray.getChildAt(0))?.animate()?.alpha(0f)?.setDuration(120)?.start()
        android.animation.ValueAnimator.ofInt(lp.width, dockH + dp(6)).apply {
            duration = 260
            interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { lp.width = it.animatedValue as Int; tray.layoutParams = lp }
            doOnEndCompat { root.removeView(tray); dock.background?.alpha = 255 }
            start()
        }
    }

    private fun android.animation.Animator.doOnEndCompat(f: () -> Unit) = addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(a: android.animation.Animator) = f()
    })

    private fun overDock(x: Float, y: Float): Boolean {
        val dl = IntArray(2)
        dock.getLocationInWindow(dl)
        return when (dockSide) {
            "left" -> x <= dl[0] + dock.width && y >= dl[1] && y <= dl[1] + dock.height
            "right" -> x >= dl[0] && y >= dl[1] && y <= dl[1] + dock.height
            "none" -> false
            else -> y >= dl[1]
        }
    }
    private var stripScroll: android.widget.HorizontalScrollView? = null
    private var stripX = 0

    /** Strip width in fine columns: everything placed, plus one empty screen to grow into. */
    private fun stripCols(): Int {
        val right = home.pages.getOrNull(0)?.maxOfOrNull { it.x + it.w } ?: 0
        return max(2, (right + hc - 1) / hc + 1) * hc
    }

    /** Columns of the grid you're placing into right now. */
    private val gc get() = if (canvasMode) stripCols() else hc

    private fun buildStrip(): View {
        val sc = stripCols()
        val cl = buildPage(0, sc)
        val hsv = StripScroll(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // Walls at the last widget, except while editing or dragging (then it's open-ended).
            limit = {
                if (drag != null || resizeFrame != null) Int.MAX_VALUE else {
                    val right = home.pages.getOrNull(0)?.maxOfOrNull { it.x + it.w } ?: 0
                    val cw = if (cl.width > 0) cl.width / max(1, sc) else 0
                    max(0, right * cw + dp(12) - width)
                }
            }
        }
        val screenW = pager.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        hsv.addView(cl, FrameLayout.LayoutParams(screenW * (sc / hc), MATCH))
        hsv.setOnScrollChangeListener { _, x, _, _, _ -> stripX = x }
        hsv.post { hsv.scrollTo(stripX, 0) }
        stripScroll = hsv
        return hsv
    }

    private fun pagerCount() = if (canvasMode) 1 else home.pages.size + 2
    private fun lastPagePos() = home.pages.size
    private fun isHomePage(pos: Int) = canvasMode || pos in 1..home.pages.size

    private inner class HomeAdapter : RecyclerView.Adapter<FrameHolder>() {
        override fun getItemCount() = pagerCount()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = FrameHolder.create(parent.context)
        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            holder.frame.removeAllViews()
            val v = when {
                canvasMode -> buildStrip()
                position == 0 -> buildFeed(false)
                position > home.pages.size -> buildFeed(true)
                else -> buildPage(position - 1)
            }
            holder.frame.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    /** A grid of items: a home page, or one of the scrolling widget pages. */
    private class Grid(val items: MutableList<Item>, val maxRows: Int, val pos: Int, val cols: Int, val scale: Int)

    private fun feedCols() = cols * FEED_SCALE
    /** Home pages use the same 3x finer grid as the widget pages, for free placement and sizing. */
    private val hc get() = cols * FEED_SCALE
    private val hr get() = rows * FEED_SCALE
    private fun isFeed(g: Grid) = g.maxRows == FEED_ROWS

    private fun gridAt(pos: Int): Grid? = when {
        canvasMode -> home.pages.getOrNull(0)?.let { Grid(it, hr, 1, stripCols(), FEED_SCALE) }
        pos == 0 -> Grid(home.feed, FEED_ROWS, 0, feedCols(), FEED_SCALE)
        pos > home.pages.size -> Grid(home.feed2, FEED_ROWS, pos, feedCols(), FEED_SCALE)
        else -> home.pages.getOrNull(pos - 1)?.let { Grid(it, hr, pos, hc, FEED_SCALE) }
    }

    /** Size of the dragged thing in the target grid's cells (widget pages use finer cells). */
    private fun dims(d: Drag, g: Grid): Pair<Int, Int> {
        val it = d.item
        val src = it?.let { i -> gridOf(i)?.scale } ?: 1
        val w = if (it == null || d.src == DragSrc.DOCK) 1 else it.w
        val h = if (it == null || d.src == DragSrc.DOCK) 1 else it.h
        val nw = max(1, ceil(w * g.scale / src.toFloat()).toInt()).coerceAtMost(g.cols)
        val nh = max(1, ceil(h * g.scale / src.toFloat()).toInt())
        return Pair(nw, nh)
    }

    private fun allGrids(): List<Grid> = (0 until pagerCount()).mapNotNull { gridAt(it) }
    private fun gridOf(item: Item): Grid? = allGrids().firstOrNull { g -> g.items.any { it === item } }
    private fun removeEverywhere(item: Item?) {
        if (item == null) return
        allGrids().forEach { g -> g.items.removeAll { it === item } }
    }

    private fun findCell(v: View?): CellLayout? {
        if (v is CellLayout) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findCell(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun pageLayouts(): List<CellLayout> {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return emptyList()
        return (0 until rv.childCount).mapNotNull { findCell(rv.getChildAt(it)) }
    }

    private fun currentCellLayout(): CellLayout? {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return null
        val holder = rv.findViewHolderForAdapterPosition(pager.currentItem) as? FrameHolder ?: return null
        return findCell(holder.frame)
    }

    private fun buildPage(index: Int, colCount: Int = hc): View {
        val cl = CellLayout(this, colCount, hr)
        cl.listener = object : CellLayout.Listener {
            override fun onEmptyLongPress(cx: Int, cy: Int) = homeMenu(index, cx, cy)
            override fun onDoubleTap() = setCleaned(!cleaned)
            override fun onChildLongPress(child: View) = itemLongPress(child, index)
        }
        val page = home.pages.getOrNull(index) ?: return cl
        for (item in page) {
            val v = viewForItem(item, Source.HOME, index) ?: continue
            val cell = if (item.type in Item.CARDS) cardFor(item, v) else v
            itemViews[item] = cell
            cl.addCell(cell, item.x, item.y, item.w, item.h)
            applyItemAlpha(item, cell)
            // Rebuilt while the screen is cleared (e.g. after unlocking): stay hidden.
            if (cleaned && cell !is CleanTile) { cell.alpha = 0f; cell.visibility = View.INVISIBLE }
        }
        return cl
    }

    private fun viewForItem(item: Item, source: Source, index: Int): View? {
        val labels = source == Source.HOME
        val src = if (source == Source.HOME) DragSrc.HOME else DragSrc.DOCK
        val v: View = when (item.type) {
            Item.APP -> {
                val key = item.key ?: return null
                if (!repo.apps.containsKey(key)) return null
                val pill = source == Source.HOME && item.w >= 2 * item.h
                val onFeed = home.feed.any { it === item } || home.feed2.any { it === item }
                val bubble = !pill && source == Source.HOME && Prefs.bool(this, "bubble_apps", true) &&
                    (onFeed || item.w > FEED_SCALE || item.h > FEED_SCALE)
                IconView(this, (labels && !bubble) || pill, iconSize).apply {
                    val icon = repo.icon(key)
                    bind(icon, repo.label(key))
                    val bold = Prefs.bool(this@LauncherActivity, "bubble_apps", true)
                    if (pill) makePill(if (bold) vividColor(icon) else iconColor(icon), if (bold) repo.mono(key) else null)
                    if (bubble) { makeBubble(vividColor(icon), repo.mono(key)); showSenders(key.substringBefore('/')) }
                    Badges.bind(this, listOf(key))
                    setOnClickListener { repo.launch(key, it) }
                    setOnLongClickListener {
                        if (source == Source.HOME) {
                            holdThenEdit(it, item, index)
                        } else {
                            startDrag(it, src, item, key, index)
                            showPopup(viewRect(it), repo.label(key), appOptions(item, source, index))
                        }
                        true
                    }
                }
            }
            Item.FOLDER -> if (source == Source.HOME && item.style?.startsWith("card|") == true) {
                FolderCard(this, repo, item.title ?: "Folder", item.apps, item.style!!).apply {
                    setOnClickListener { openHomeFolder(item) }
                    setOnLongClickListener { holdThenEdit(it, item, index); true }
                }
            } else IconView(this, labels, iconSize).apply {
                bind(folderIcon(item.apps), item.title ?: "Folder")
                Badges.bind(this, item.apps)
                setOnClickListener { openHomeFolder(item) }
                setOnLongClickListener {
                    startDrag(it, src, item, null, index)
                    showPopup(viewRect(it), item.title ?: "Folder", folderOptions(item, source, index))
                    true
                }
            }
            Item.WIDGET -> {
                val w = widgets.viewFor(item.widgetId) ?: return null
                (w.parent as? ViewGroup)?.removeView(w)
                // Optional: tapping the widget opens an app of your choice (e.g. Calendar or Clock).
                val tapKey = item.title?.takeIf { it.startsWith("tap:") }?.removePrefix("tap:")
                (w as? LauncherWidgetView)?.tapOverride = tapKey?.takeIf { repo.apps.containsKey(it) }?.let { k -> { repo.launch(k, w) } }
                w.setOnLongClickListener { holdThenEdit(it, item, index); true }
                w
            }
            Item.JARVIS -> {
                val box = jarvisItemView()
                val orbView = box.getChildAt(0) as? JarvisOrbView
                val start: (View) -> Unit = { view -> holdThenEdit(view, item, index) }
                orbView?.onLongPress = { start(box) }
                box.setOnLongClickListener { start(it); true }
                box
            }
            Item.INBOX, Item.CALENDAR, Item.WEATHER, Item.HA -> {
                val tile: View = when (item.type) {
                    Item.INBOX -> InboxTile(this)
                    Item.CALENDAR -> CalendarTile(this) { askPermission(android.Manifest.permission.READ_CALENDAR) }
                    Item.WEATHER -> WeatherClockTile(this) { askPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) }
                    else -> HaTile(this, item.key ?: "", item.title ?: item.key ?: "Device")
                }
                tile.setOnLongClickListener { holdThenEdit(it, item, index); true }
                tile
            }
            Item.WIFI -> WifiTile(this).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.BT -> BluetoothTile(this).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.BILLS -> BillsCard(this).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.AUTOBLOCK -> AutoBlockerTile(this).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.FLIPCLOCK -> FlipClockCard(this) { appMatching("clock")?.let { k -> repo.launch(k, root) } }
                .apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.DESKCAL -> DeskCalendarCard(this) { appMatching("calendar")?.let { k -> repo.launch(k, root) } }
                .apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.HAHOME -> HaHomeTile(this, item.style == "live").apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.VOLUME -> VolumePill(this, item.style).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.BRIGHT -> BrightnessPill(this, item.style).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.HALIGHTS -> HaLightsCard(this).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            Item.LOGO -> {
                val key = item.key ?: return null
                if (!repo.apps.containsKey(key)) return null
                LogoTile(this, repo, key).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            }
            Item.SHORTCUT -> {
                val key = item.key ?: return null
                if (!repo.apps.containsKey(key)) return null
                ShortcutButton(this, repo, key, item.title).apply { setOnLongClickListener { holdThenEdit(it, item, index); true } }
            }
            Item.ALARM -> AlarmButton(this).apply {
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            Item.FLASH -> FlashlightButton(this).apply {
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            Item.CLEAN -> CleanTile(this).apply {
                on = cleaned
                onTap = { setCleaned(!cleaned) }
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            Item.MAIL -> MailCard(
                this, repo, (item.key ?: "com.microsoft.office.outlook").substringBefore('|'),
                item.style, item.key?.split('|')?.getOrNull(1)?.ifBlank { null }, item.title,
                when (item.key?.split('|')?.getOrNull(2)) {
                    "web" -> "https://outlook.live.com/mail/"
                    "webwork" -> "https://outlook.office.com/mail/"
                    else -> null
                },
                item.key?.split('|')?.getOrNull(2)?.takeIf { it.startsWith("sc:") }?.removePrefix("sc:"),
            ).apply {
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            Item.VPN -> VpnTile(this, repo).apply {
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            Item.MEDIA -> NowPlayingCard(this, onShowChanged = {}, onOpen = { p -> openMediaPlayer(p) }, persistent = true).apply {
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            Item.LIVE -> {
                val key = item.key ?: return null
                if (!repo.apps.containsKey(key)) return null
                LiveBubble(this, repo, key, item.style == "status").apply {
                    setOnLongClickListener { holdThenEdit(it, item, index); true }
                }
            }
            Item.LABEL -> TextView(this).apply {
                text = item.title ?: "Section"
                setTextColor(0xFF262B45.toInt())
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                maxLines = 1
                setPadding(dp(16), 0, dp(16), 0)
                setAutoSizeTextTypeUniformWithConfiguration(10, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                background = android.graphics.drawable.InsetDrawable(rounded(0xDDE3E1FF.toInt(), dp(999).toFloat()), dp(3))
                isLongClickable = true
                setOnLongClickListener { holdThenEdit(it, item, index); true }
            }
            else -> return null
        }
        v.alpha = if (drag?.item === item) 0.25f else 1f
        return v
    }

    private var orbBox: FrameLayout? = null
    private val itemViews = java.util.WeakHashMap<Item, View>()
    private val feedScroll = IntArray(2)
    private var editChanged = false
    private var jarvisItem: FrameLayout? = null

    /** Jarvis as a home-screen item: the globe with its lettering. One shared view, moved between pages. */
    private fun jarvisItemView(): FrameLayout {
        val box = jarvisItem ?: FrameLayout(this).apply {
            clipChildren = false
            val orb = JarvisOrbView(context, onTap = { orbAction(primary = true) }, onLongPress = {})
            addView(orb, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(18) })
            addView(jarvisLabel(), FrameLayout.LayoutParams(WRAP, dp(16), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }.also { jarvisItem = it }
        (box.parent as? ViewGroup)?.removeView(box)
        return box
    }

    /** "J.A.R.V.I.S" in thin, glowing HUD lettering above the orb. */
    private fun jarvisLabel() = TextView(this).apply {
        text = "J.A.R.V.I.S"
        textSize = 10.5f
        letterSpacing = 0.22f
        typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        setTextColor(0xFF8FE3FF.toInt())
        setShadowLayer(dp(6).toFloat(), 0f, 0f, 0xCC3FE0FF.toInt())
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun folderIcon(apps: List<String>) =
        FolderIconDrawable(apps.take(4).mapNotNull { repo.icon(it) }, FolderStyle.tileColor(this))

    /** Scrolling widget page: a free grid where widgets and apps can be dragged, dropped and resized. */
    private fun buildFeed(right: Boolean): View {
        val feed = if (right) home.feed2 else home.feed
        val pos = if (right) pagerCount() - 1 else 0
        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        scroll.clipToPadding = false
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(0, dp(4), 0, dp(24))
        val shownRows = max(8 * FEED_SCALE, (feed.maxOfOrNull { it.y + it.h } ?: 0) + 3 * FEED_SCALE)
        val cl = CellLayout(this, feedCols(), shownRows)
        cl.listener = object : CellLayout.Listener {
            override fun onEmptyLongPress(cx: Int, cy: Int) = feedMenu(right, cx, cy)
            override fun onDoubleTap() = lockScreen()
            override fun onChildLongPress(child: View) = itemLongPress(child, pos)
        }
        for (item in feed) {
            val v = viewForItem(item, Source.HOME, pos) ?: continue
            val cell = if (item.type in Item.CARDS) cardFor(item, v) else v
            itemViews[item] = cell
            cl.addCell(cell, item.x, item.y, item.w, item.h)
            applyItemAlpha(item, cell)
        }
        col.addView(cl, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(TextView(this).apply {
            text = "+  Add widget"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 15f
            background = rounded(0x26FFFFFF, dp(22).toFloat())
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { pickWidget(WidgetController.Target(feed = true, right = right)) }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), dp(12), dp(16), 0) })
        scroll.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        val side = if (right) 1 else 0
        scroll.setOnScrollChangeListener { _, _, y, _, _ -> feedScroll[side] = y }
        scroll.post { scroll.scrollTo(0, feedScroll[side]) }
        return scroll
    }

    /** Floating rounded card around a widget, in the item's chosen style. */
    private fun cardFor(item: Item, v: View): View {
        val slot = FrameLayout(this).apply { setPadding(dp(3), dp(3), dp(3), dp(3)); clipToPadding = false }
        val card = FrameLayout(this)
        val radius = dp(26).toFloat()
        card.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        when (item.style ?: "glass") {
            "clear" -> {
                card.background = rounded(0x00000000, dp(24).toFloat())
            }
            "solid" -> {
                card.background = rounded(0xF21A1E25.toInt(), dp(24).toFloat())
                card.elevation = dp(6).toFloat()
            }
            "light" -> {
                card.background = rounded(0x33FFFFFF, dp(24).toFloat())
                card.elevation = dp(2).toFloat()
            }
            else -> {
                card.background = rounded(0x2E0E1116, dp(24).toFloat())
                card.elevation = dp(4).toFloat()
            }
        }
        card.clipToOutline = true
        card.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        slot.addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
        // The widget wiggles now and then while its app has a notification.
        if (item.type == Item.WIDGET && Prefs.bool(this, "widget_ring", true)) {
            widgets.awm.getAppWidgetInfo(item.widgetId)?.provider?.packageName?.let { pkg ->
                slot.clipChildren = false; slot.clipToPadding = false
                slot.addView(NotifyRing(this, { NotifStore.byPkg[pkg]?.isNotEmpty() == true }) { card }, FrameLayout.LayoutParams(1, 1))
            }
        }
        slot.setOnLongClickListener { v.performLongClick() }
        return slot
    }

    private fun styleMenu(item: Item) {
        menu("Card style", listOf(
            opt("Dark glass") { item.style = "glass"; saveAndRefresh() },
            opt("Light glass") { item.style = "light"; saveAndRefresh() },
            opt("Solid") { item.style = "solid"; saveAndRefresh() },
            opt("Clear (widget's own look)") { item.style = "clear"; saveAndRefresh() },
        ) + if (item.type == Item.WIDGET && widgets.awm.getAppWidgetInfo(item.widgetId)?.configure != null) {
            listOf(opt("Widget's own settings") { widgets.reconfigure(item.widgetId) })
        } else {
            emptyList()
        })
    }

    private fun feedMenu(right: Boolean, cx: Int, cy: Int) {
        val feed = if (right) home.feed2 else home.feed
        val fc = feedCols()
        fun place(item: Item, w: Int, h: Int) {
            val spot = if (fits(feed, cx, cy, w, h, null, FEED_ROWS, fc)) Pair(cx, cy) else findSpotIn(feed, w, h, FEED_ROWS, fc)
            if (spot != null) {
                item.x = spot.first; item.y = spot.second; item.w = w; item.h = h
                feed.add(item)
                saveAndRefresh()
            }
        }
        val opts = mutableListOf(
            opt("Edit layout") { showResize(null) },
            opt("Add widget") { pickWidget(WidgetController.Target(feed = true, cx = cx, cy = cy, right = right)) },
            opt("Add app…") { pickApp { k -> place(Item.app(k), FEED_SCALE, FEED_SCALE) } },
            opt("Add Fold widget…") { foldWidgetMenu(if (right) pagerCount() - 1 else 0, cx, cy) },
            opt("Add media player") { place(Item(Item.MEDIA), min(fc, FEED_SCALE * 4), FEED_SCALE * 2) },
            opt("Add section label") { labelDialog("") { t -> place(Item(Item.LABEL, title = t), min(fc, FEED_SCALE * 2), 1) } },
            opt("Add live app bubble…") { pickApp { k -> place(Item(Item.LIVE, key = k), min(fc, FEED_SCALE * 3), FEED_SCALE * 2) } },
        )
        if (!hasJarvis()) opts += opt("Add Jarvis") { place(Item(Item.JARVIS), FEED_SCALE * 2, FEED_SCALE * 2) }
        showPopup(touchRect(), null, compactMenu(opts, if (right) pagerCount() - 1 else 0, cx, cy))
    }

    /** The launcher's own glass widgets. Sizes are in home-screen cells (widget pages use finer cells). */
    private fun foldWidgetMenu(pos: Int, cx: Int, cy: Int, extras: List<Pair<String, () -> Unit>> = emptyList(), title: String = "Add") {
        val g = gridAt(pos) ?: return
        fun place(item: Item, w: Int, h: Int) {
            val sw = (w * g.scale).coerceAtMost(g.cols)
            val sh = h * g.scale
            val spot = if (cx >= 0 && fits(g.items, min(cx, g.cols - sw), cy, sw, sh, null, g.maxRows, g.cols)) {
                Pair(min(cx, g.cols - sw), cy)
            } else {
                findSpotIn(g.items, sw, sh, g.maxRows, g.cols)
            }
            if (spot == null) {
                toast("No room on this page")
                return
            }
            item.x = spot.first; item.y = spot.second; item.w = sw; item.h = sh
            g.items.add(item)
            saveAndRefresh()
        }
        val wide = min(cols, 4)
        // Grouped so the list stays short: pick a category, then the widget.
        val controls = listOf(
            opt("Flashlight") { place(Item(Item.FLASH), 1, 2) },
            opt("Clean screen button") { place(Item(Item.CLEAN), 1, 2) },
            opt("Brightness slider") { place(Item(Item.BRIGHT), 1, 3) },
            opt("Volume slider") { place(Item(Item.VOLUME), 1, 3) },
            opt("Wi‑Fi") {
                place(Item(Item.WIFI), 2, 1)
                askPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
            },
            opt("Bluetooth") {
                place(Item(Item.BT), 2, 1)
                askPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
            },
            opt("Auto Blocker") { place(Item(Item.AUTOBLOCK), 2, 1) },
            opt("VPN button") { place(Item(Item.VPN), 1, 2) },
            opt("VPN card (wide)") { place(Item(Item.VPN), wide, 1) },
            opt("Media player") { place(Item(Item.MEDIA), wide, 1) },
        )
        val time = listOf(
            opt("Weather & clock") {
                place(Item(Item.WEATHER), wide, 1)
                askPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            },
            opt("Calendar") { place(Item(Item.CALENDAR), wide, 2) },
            opt("Flip clock (opens Clock)") { place(Item(Item.FLIPCLOCK), wide, 2) },
            opt("Desk calendar (opens Calendar)") { place(Item(Item.DESKCAL), wide, 2) },
            opt("Alarm") { place(Item(Item.ALARM), 1, 2) },
            opt("Bills due") { place(Item(Item.BILLS), 2, 3) },
        )
        val email = listOf(
            opt("Inbox (all mail apps)") { place(Item(Item.INBOX), wide, 2) },
            opt("Outlook — Work") { place(Item(Item.MAIL, key = "com.microsoft.office.outlook", title = "Work"), 2, 2) },
            opt("Outlook — Personal") {
                Ui.prompt(this, "Personal email card", "you@outlook.com", "", "Add",
                    "Shows emails for this address from the Outlook app. Add your personal account to Outlook so its notifications come through.") { acct ->
                    place(Item(Item.MAIL, key = "com.microsoft.office.outlook|${acct.trim()}", title = "Personal", style = "green"), 2, 2)
                }
            },
            opt("Gmail") { place(Item(Item.MAIL, key = "com.google.android.gm", title = "Gmail", style = "red"), 2, 2) },
        )
        val ha = listOf(
            opt("Home tile (opens Home panel)") { place(Item(Item.HAHOME), 1, 1) },
            opt("Home live status") { place(Item(Item.HAHOME, style = "live"), 2, 2) },
            opt("Lights") { place(Item(Item.HALIGHTS), wide, 3) },
            opt("Single device…") { chooseHaEntity { id, name -> place(Item(Item.HA, key = id, title = name), 2, 1) } },
        )
        val apps = listOf(
            opt("Folder card…") { folderCardWizard(null) { item -> place(item, 2, 2) } },
            opt("App logo tile…") { pickApp { k -> place(Item(Item.LOGO, key = k), 1, 1) } },
            opt("App or shortcut button…") {
                pickApp { k ->
                    val scs = repo.shortcuts(k)
                    val choices = listOf(opt("Open ${repo.label(k)}") { place(Item(Item.SHORTCUT, key = k), 1, 2) }) +
                        scs.map { sc -> opt(sc.shortLabel?.toString() ?: "Shortcut") { place(Item(Item.SHORTCUT, key = k, title = sc.id), 1, 2) } }
                    if (scs.isEmpty()) choices[0].second() else menu("What should the button do?", choices)
                }
            },
        )
        // One Add menu, grouped like a phone maker's: Android widgets first, then ours by kind.
        menu(title, extras.take(1) + listOf(
            opt("Controls…") { menu("Controls", controls) },
            opt("Clock, calendar & bills…") { menu("Clock, calendar & bills", time) },
            opt("Email…") { menu("Email", email) },
            opt("Smart home…") { menu("Smart home", ha) },
            opt("Apps & folders…") { menu("Apps & folders", apps) },
        ) + extras.drop(1))
    }

    private fun chooseHaEntity(onPick: (String, String) -> Unit) {
        if (!HomeAssistant.configured(this)) {
            AlertDialog.Builder(this)
                .setTitle("Connect Home Assistant")
                .setMessage("Add your Home Assistant address and a long-lived token in Settings › Jarvis & Home Assistant, then try again.")
                .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java)) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        toast("Loading your devices…")
        val app = applicationContext
        thread {
            val list = HaTile.list(app)
            runOnUiThread {
                if (list.isNullOrEmpty()) {
                    toast("Couldn't load devices from Home Assistant")
                    return@runOnUiThread
                }
                val labels: Array<CharSequence> = list.map<Pair<String, String>, CharSequence> { "${it.second}  ·  ${it.first.substringBefore('.')}" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Choose a device")
                    .setItems(labels) { _, w -> onPick(list[w].first, list[w].second) }
                    .show()
            }
        }
    }

    private fun askPermission(perm: String) {
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(perm), REQ_PERM)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        cleanFace?.reload()
        if (requestCode == REQ_PERM) refreshPages()
    }

    private fun hasJarvis() = allGrids().any { g -> g.items.any { it.type == Item.JARVIS } }

    private fun buildDock() {
        dock.removeAllViews()
        dockSlots.clear()
        val mid = dockCount / 2
        for (i in 0 until dockCount) {
            if (i == mid && Prefs.bool(this, "orb_in_dock", false)) {
                val o: View = orb ?: if (Prefs.sp(this).getString("orb_style", "core") == "simple") {
                    OrbView(this).apply {
                        setOnClickListener { orbAction(primary = true) }
                        setOnLongClickListener { orbAction(primary = false); true }
                    }
                } else {
                    JarvisOrbView(this, onTap = { orbAction(primary = true) }, onLongPress = { orbAction(primary = false) })
                }
                orb = o
                // A little taller than the dock so the globe sits larger than the app icons.
                val (extra, weight) = when (Prefs.sp(this).getString("orb_size", "large")) {
                    "normal" -> Pair(18, 1.6f)
                    "xl" -> Pair(56, 2.1f)
                    else -> Pair(36, 1.85f)
                }
                val box = orbBox ?: FrameLayout(this).apply {
                    clipChildren = false
                    clipToPadding = false
                }.also { orbBox = it }
                (box.parent as? ViewGroup)?.removeView(box)
                box.removeAllViews()
                (o.parent as? ViewGroup)?.removeView(o)
                val orbH = dockH + dp(extra)
                val showLabel = Prefs.bool(this, "orb_label", true)
                val labelH = if (showLabel) dp(16) else 0
                box.addView(o, FrameLayout.LayoutParams(MATCH, orbH, Gravity.BOTTOM))
                if (showLabel) box.addView(jarvisLabel(), FrameLayout.LayoutParams(WRAP, labelH, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
                dock.addView(box, LinearLayout.LayoutParams(0, orbH + labelH * 2, weight).apply { gravity = Gravity.CENTER_VERTICAL })
            }
            val item = home.dock.getOrNull(i)
            val v = item?.let { viewForItem(it, Source.DOCK, i) } ?: View(this).apply {
                setOnLongClickListener { showPopup(viewRect(it), null, dockEmptyOptions(i)); true }
            }
            dock.addView(v, if (sideDock) LinearLayout.LayoutParams(MATCH, 0, 1f) else LinearLayout.LayoutParams(0, MATCH, 1f))
            dockSlots.add(v)
        }
        if (canvasMode) {
            // Little button on the pill that opens the hidden row (the tray).
            dock.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_expand)
                setColorFilter(Color.WHITE)
                rotation = when (dockSide) { "left" -> 90f; "right" -> 270f; else -> 180f }
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x33FFFFFF)
                }
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    if (sideDock) toggleSideTray()
                    else if (panel.isOpen()) panel.close() else panel.openTray()
                }
            }, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                gravity = if (sideDock) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
                if (sideDock) topMargin = dp(6) else marginStart = dp(4)
            })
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
        cleanupDrawerFolders()
        Store.saveDrawer(this, drawer)
        panel.refresh(drawer)
    }

    // ---------------------------------------------------------------- layout helpers

    private fun fits(page: List<Item>, x: Int, y: Int, w: Int, h: Int, ignore: Item?, maxRows: Int = hr, maxCols: Int = gc): Boolean {
        if (x < 0 || y < 0 || x + w > maxCols || y + h > maxRows) return false
        return page.none { it !== ignore && x < it.x + it.w && it.x < x + w && y < it.y + it.h && it.y < y + h }
    }

    private fun findSpotIn(items: List<Item>, w: Int, h: Int, maxRows: Int, maxCols: Int = gc): Pair<Int, Int>? {
        for (y in 0..maxRows - h) for (x in 0..maxCols - w) if (fits(items, x, y, w, h, null, maxRows, maxCols)) return Pair(x, y)
        return null
    }

    private fun findSpot(p: Int, w: Int, h: Int): Pair<Int, Int>? {
        val page = home.pages.getOrNull(p) ?: return null
        for (x in 0..gc - w) for (y in 0..hr - h) if (fits(page, x, y, w, h, null)) return Pair(x, y)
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
            removeEverywhere(item)
            val i = home.dock.indexOfFirst { it === item }
            if (i >= 0) home.dock[i] = null
        } else {
            collapse(item)
        }
    }

    private fun mergeInto(target: Item, key: String) {
        if (target.type == Item.APP) {
            val first = target.key ?: return
            if (first == key) return
            target.type = Item.FOLDER
            target.key = null
            target.apps.clear()
            target.apps.add(first)
            target.apps.add(key)
            target.title = "Folder"
        } else if (target.type == Item.FOLDER && !target.apps.contains(key)) {
            target.apps.add(key)
        }
    }

    private fun cleanupDrawerFolders() {
        val known = repo.apps
        for (id in drawer.trayFolders.keys.toList()) {
            val f = drawer.trayFolders[id] ?: continue
            f.apps.retainAll { known.containsKey(it) }
            val token = Store.TRAY_FOLDER_PREFIX + id
            if (f.apps.size <= 1) {
                drawer.trayFolders.remove(id)
                val i = drawer.tray.indexOf(token)
                if (i >= 0) {
                    drawer.tray.removeAt(i)
                    if (f.apps.size == 1 && !drawer.tray.contains(f.apps[0])) drawer.tray.add(i, f.apps[0])
                }
            }
        }
        val ids = drawer.folders.keys.toList()
        for (id in ids) {
            val f = drawer.folders[id] ?: continue
            f.apps.retainAll { known.containsKey(it) }
            val token = Store.FOLDER_PREFIX + id
            if (f.apps.size <= 1) {
                drawer.folders.remove(id)
                val i = drawer.order.indexOf(token)
                if (i >= 0) {
                    drawer.order.removeAt(i)
                    if (f.apps.size == 1) drawer.order.add(i, f.apps[0])
                }
            }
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
            drawer.tray.retainAll {
                ok(it) || (it.startsWith(Store.TRAY_FOLDER_PREFIX) &&
                    drawer.trayFolders.containsKey(it.removePrefix(Store.TRAY_FOLDER_PREFIX)))
            }
            cleanupDrawerFolders()
        }
        val dockFlag = "dock_no_orb_$profile"
        if (!Prefs.sp(this).getBoolean(dockFlag, false)) {
            // The orb left the dock: open its old spot in the middle for an app.
            if (dockCount == 7 && home.dock.size == 6) home.dock.add(3, null)
            Prefs.sp(this).edit().putBoolean(dockFlag, true).apply()
        }
        while (home.dock.size < dockCount) home.dock.add(null)
        while (home.dock.size > dockCount) {
            val idx = home.dock.lastIndexOf(null)
            home.dock.removeAt(if (idx >= 0) idx else home.dock.size - 1)
        }
        if (home.pages.isEmpty()) home.pages.add(mutableListOf())
        val fixKey = "strip_fix39_$profile"
        if (canvasMode && !Prefs.sp(this).getBoolean(fixKey, false)) {
            // Build 38 squeezed the strip into one screen, so things got resized huge. Shrink anything
            // wider than a screen and pack everything neatly from the left, in its old order.
            val items = home.pages[0].sortedWith(compareBy({ it.x }, { it.y }))
            val screens = max(1, stripCols() / hc - 1)
            val packed = mutableListOf<Item>()
            for (it in items) {
                if (it.w > hc) it.w = max(FEED_SCALE, (it.w / screens).coerceAtMost(hc))
                it.h = it.h.coerceIn(1, hr)
                val spot = findSpotIn(packed, it.w, it.h, hr, (packed.maxOfOrNull { p -> p.x + p.w } ?: 0) + hc * 2) ?: continue
                it.x = spot.first; it.y = spot.second
                packed += it
            }
            home.pages[0].clear()
            home.pages[0].addAll(packed)
            Prefs.sp(this).edit().putBoolean(fixKey, true).apply()
            save()
        }
        val flag = "feed_grid_$profile"
        if (!Prefs.sp(this).getBoolean(flag, false)) {
            val cellDp = max(40, (resources.configuration.screenWidthDp - 24) / cols)
            for (feed in listOf(home.feed, home.feed2)) {
                var y = 0
                for (item in feed) {
                    val rowsTall = max(1, ceil(item.h / cellDp.toFloat()).toInt())
                    item.x = 0
                    item.y = y
                    item.w = cols
                    item.h = rowsTall
                    y += rowsTall
                }
            }
            Prefs.sp(this).edit().putBoolean(flag, true).apply()
        }
        val fine = "feed_fine_$profile"
        if (!Prefs.sp(this).getBoolean(fine, false)) {
            for (feed in listOf(home.feed, home.feed2)) for (item in feed) {
                item.x *= FEED_SCALE; item.y *= FEED_SCALE; item.w *= FEED_SCALE; item.h *= FEED_SCALE
            }
            Prefs.sp(this).edit().putBoolean(fine, true).apply()
        }
        for (feed in listOf(home.feed, home.feed2)) for (item in feed) {
            item.w = item.w.coerceIn(1, feedCols())
            item.x = item.x.coerceIn(0, feedCols() - item.w)
        }
        val homeFine = "home_fine_$profile"
        if (!Prefs.sp(this).getBoolean(homeFine, false)) {
            for (page in home.pages) for (item in page) {
                item.x *= FEED_SCALE; item.y *= FEED_SCALE; item.w *= FEED_SCALE; item.h *= FEED_SCALE
            }
            Prefs.sp(this).edit().putBoolean(homeFine, true).apply()
        }
        val stripKey = "strip_$profile"
        if (canvasMode && !Prefs.sp(this).getBoolean(stripKey, false)) {
            // One-time: keep a copy of the classic layout, then lay every page side by side on one strip.
            Store.saveHome(this, "${profile}_classic", home)
            val strip = mutableListOf<Item>()
            home.pages.forEachIndexed { i, page ->
                for (item in page) { item.x += i * hc; strip += item }
            }
            for (item in home.feed + home.feed2) {
                item.h = item.h.coerceIn(1, hr)
                item.w = item.w.coerceIn(1, hc)
                val right = strip.maxOfOrNull { it.x + it.w } ?: 0
                val spot = findSpotIn(strip, item.w, item.h, hr, right + hc * 2) ?: continue
                item.x = spot.first; item.y = spot.second
                strip += item
            }
            home.pages.clear()
            home.pages.add(strip)
            home.feed.clear()
            home.feed2.clear()
            Prefs.sp(this).edit().putBoolean(stripKey, true).apply()
            save()
        } else if (!canvasMode && Prefs.sp(this).getBoolean(stripKey, false)) {
            home = Store.loadHome(this, "${profile}_classic")
            Prefs.sp(this).edit().putBoolean(stripKey, false).apply()
            save()
        }
        if (home.pages.isEmpty()) home.pages.add(mutableListOf())
        for (page in home.pages) for (item in page) {
            item.w = item.w.coerceIn(1, gc)
            item.h = item.h.coerceIn(1, hr)
            item.x = item.x.coerceIn(0, gc - item.w)
            item.y = item.y.coerceIn(0, hr - item.h)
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

    // ---------------------------------------------------------------- drag and drop

    override fun isItemDragging() = drag != null

    /** Temporary on-screen diagnostics for the long-press problem (Settings: "Touch diagnostics"). */
    override fun onDebug(msg: String) {
        if (Prefs.bool(this, "touch_debug", false)) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun startDrag(v: View, src: DragSrc, item: Item?, key: String?, srcIndex: Int, folder: FolderRef? = null) {
        onDebug("Long-press reached: ${item?.type ?: key?.substringBefore('/') ?: "item"}")
        drag?.let { if (it.float.parent == null) drag = null }
        if (drag != null || resizeFrame != null) {
            onDebug(if (drag != null) "Long-press blocked: a drag is already running" else "Long-press blocked: edit mode is open")
            return
        }
        val bmp = try {
            v.drawToBitmap()
        } catch (e: Throwable) {
            // Some widgets use images that can't be copied; drag a frosted placeholder instead.
            try {
                val b = android.graphics.Bitmap.createBitmap(max(1, v.width), max(1, v.height), android.graphics.Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                c.drawRoundRect(RectF(0f, 0f, v.width.toFloat(), v.height.toFloat()), dp(22).toFloat(), dp(22).toFloat(),
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x995EEBFF.toInt() })
                b
            } catch (e2: Throwable) {
                onDebug("Long-press: couldn't pick up ${e2.javaClass.simpleName}")
                return
            }
        }
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        val iv = ImageView(this)
        iv.setImageBitmap(bmp)
        iv.alpha = 0.95f
        iv.scaleX = 1.08f
        iv.scaleY = 1.08f
        iv.elevation = dp(10).toFloat()
        root.addView(iv, FrameLayout.LayoutParams(v.width, v.height))
        iv.x = loc[0].toFloat()
        iv.y = loc[1].toFloat()
        val x = root.lastX
        val y = root.lastY
        drag = Drag(src, item, key, v, iv, x - loc[0], y - loc[1], srcIndex, x, y, folder)
        v.alpha = 0.25f
        pendingPopup = null
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }

    override fun onItemDrag(action: Int, x: Float, y: Float) {
        when (action) {
            MotionEvent.ACTION_MOVE -> dragMove(x, y)
            MotionEvent.ACTION_UP -> dragDrop()
            MotionEvent.ACTION_CANCEL -> {
                pendingPopup = null
                endDrag()
            }
        }
    }

    private fun dragType(d: Drag): String = when (d.src) {
        DragSrc.HOME, DragSrc.DOCK -> d.item?.type ?: Item.APP
        DragSrc.FOLDER -> Item.APP
        else -> if (d.key?.startsWith(Store.FOLDER_PREFIX) == true || d.key?.startsWith(Store.TRAY_FOLDER_PREFIX) == true) {
            Item.FOLDER
        } else {
            Item.APP
        }
    }

    private fun dragAppKey(d: Drag): String? = if (dragType(d) != Item.APP) null else when (d.src) {
        DragSrc.HOME, DragSrc.DOCK -> d.item?.key
        else -> d.key
    }

    private fun trayShowing() = panel.isOpen() && !panel.isFull()

    private fun dragMove(x: Float, y: Float) {
        val d = drag ?: return
        if (!d.moved) {
            if (hypot(x - d.startX, y - d.startY) < slop) return
            d.moved = true
            popup?.dismiss()
            if (d.src == DragSrc.FOLDER && insideFolder(x, y)) {
                // Starting a rearrange inside the open folder.
            } else if (d.src == DragSrc.FOLDER) {
                closeFolderOverlay()
                if (d.folder?.inDrawer == true) {
                    d.homeMode = true
                    panel.close()
                }
            }
            showDropZone(d)
        }
        d.float.x = x - d.offX
        d.float.y = y - d.offY
        if (d.src == DragSrc.FOLDER && folderOverlay != null) {
            if (insideFolder(x, y)) { folderReorder(d, x, y); return }
            // Dragged out of the folder: carry on as a normal drag to the home screen.
            closeFolderOverlay()
            if (d.folder?.inDrawer == true) { d.homeMode = true; panel.close() }
        }

        if (d.src == DragSrc.DRAWER && !d.homeMode) {
            if (y < max(dropZone.bottom, topInset + dp(52)) + dp(4)) {
                // Dragged above the app grid: switch to placing it on the home screen.
                d.homeMode = true
                panel.clearHover()
                panel.close()
                dropZone.visibility = View.GONE
                d.target = null
                return
            }
            drawerHover(d, x, y)
            return
        }

        val trayMode = trayShowing() && d.item?.type != Item.WIDGET &&
            (d.src != DragSrc.FOLDER || d.folder?.inDrawer == false)
        if (trayMode) {
            trayModeHover(d, x, y)
            return
        }

        if (dropZone.visibility == View.VISIBLE && y < dropZone.bottom + dp(16)) {
            clearTargets()
            scheduleFlip(0)
            cancelTrayOpen()
            setZoneHot(true)
            d.target = DropTarget.Remove
            return
        }
        setZoneHot(false)
        homeHover(d, x, y)
    }

    /** While the tray is open: drop into the tray, onto the raised dock, or drag above it to go home. */
    private fun trayModeHover(d: Drag, x: Float, y: Float) {
        clearTargets()
        d.target = null
        scheduleFlip(0)
        cancelTrayOpen()
        setZoneHot(false)
        if (y < panel.translationY) {
            d.trayByDwell = false
            panel.close()
            return
        }
        if (d.item?.type == Item.WIDGET) return
        val dr = viewRect(dock)
        if (y >= dr.top && y < dr.bottom) {
            dockSlotHover(d, x)
            return
        }
        d.target = panel.trayHoverAt(x, y)?.let { DropTarget.Tray(it.first, it.second) }
    }

    private fun showDropZone(d: Drag) {
        when (d.src) {
            DragSrc.HOME, DragSrc.DOCK, DragSrc.TRAY -> {
                dropZone.text = "✕   Remove"
                dropZone.visibility = View.VISIBLE
            }
            DragSrc.FOLDER -> {
                dropZone.text = "✕   Remove from folder"
                dropZone.visibility = View.VISIBLE
            }
            DragSrc.DRAWER -> {
                dropZone.text = "Drag up here to add to home screen"
                dropZone.visibility = View.VISIBLE
            }
        }
        setZoneHot(false)
    }

    private fun setZoneHot(hot: Boolean) {
        (dropZone.background as? GradientDrawable)?.setColor(if (hot) ZONE_HOT else ZONE_IDLE)
    }

    private fun clearTargets() {
        pageLayouts().forEach { it.clearHighlight() }
        dockSlots.forEach { it.background = null }
        panel.clearHover()
    }

    private fun highlightBg() = GradientDrawable().apply {
        setColor(0x2E5EEBFF)
        cornerRadius = dp(16).toFloat()
        setStroke(dp(2), 0xCC5EEBFF.toInt())
    }

    private fun dockSlotHover(d: Drag, x: Float, y: Float = 0f) {
        if (d.item?.type == Item.WIDGET) return
        val slot = dockSlots.indexOfFirst { v ->
            val r = viewRect(v)
            if (sideDock) y >= r.top && y < r.bottom else x >= r.left && x < r.right
        }
        if (slot < 0) return
        val occ = home.dock.getOrNull(slot)
        if (occ != null && occ === d.item) return
        // Within the dock, dropping on another app swaps the two.
        val ok = occ == null || d.src == DragSrc.DOCK ||
            (dragType(d) == Item.APP && (occ.type == Item.APP || occ.type == Item.FOLDER))
        if (ok) {
            dockSlots[slot].background = highlightBg()
            d.target = DropTarget.Dock(slot)
        }
    }


    private fun scheduleTrayOpen() {
        if (trayOpenPending || panel.isOpen()) return
        trayOpenPending = true
        handler.postDelayed(trayOpenRunnable, 900)
    }

    private fun cancelTrayOpen() {
        if (!trayOpenPending) return
        trayOpenPending = false
        handler.removeCallbacks(trayOpenRunnable)
    }

    private fun homeHover(d: Drag, x: Float, y: Float) {
        clearTargets()
        d.target = null
        val draggedIsApp = dragType(d) == Item.APP
        val dl = IntArray(2)
        dock.getLocationInWindow(dl)

        if (overDock(x, y)) {
            // Over the dock. Hold here a moment and the tray opens so you can drop into it.
            scheduleFlip(0)
            val o = orb?.let { viewRect(it) }
            if (d.item?.type != Item.WIDGET && o != null && x >= o.left && x < o.right) {
                // Hold over the Jarvis orb to open the tray and drop into it.
                scheduleTrayOpen()
                return
            }
            dockSlotHover(d, x, y)
            cancelTrayOpen()
            return
        }
        // Hold just above the dock (around the page dots) to open the hidden row and drop into it.
        if (!sideDock && orb == null && d.item?.type != Item.WIDGET && y >= dl[1] - dp(72)) {
            scheduleFlip(0)
            scheduleTrayOpen()
            return
        }
        cancelTrayOpen()

        val edge = dp(28)
        scheduleFlip(
            when {
                x < edge -> -1
                x > root.width - edge -> 1
                else -> 0
            }
        )
        val grid = gridAt(pager.currentItem) ?: return
        val cl = currentCellLayout() ?: return
        if (cl.cellW == 0 || cl.cellH == 0) return
        if (isFeed(grid)) {
            // Widget page: scroll when dragging near the top or bottom.
            (cl.parent?.parent as? ScrollView)?.let { sv ->
                val r = viewRect(pager)
                if (y < r.top + dp(70)) sv.scrollBy(0, -dp(14)) else if (y > r.bottom - dp(70)) sv.scrollBy(0, dp(14))
            }
        }
        val loc = IntArray(2)
        cl.getLocationInWindow(loc)
        val gx = loc[0] + cl.originX
        val gy = loc[1]
        if (x < gx || y < gy) return
        val fcx = ((x - gx) / cl.cellW).toInt()
        val fcy = ((y - gy) / cl.cellH).toInt()
        if (fcx >= grid.cols || fcy >= cl.rows) return

        if (draggedIsApp) {
            val occ = grid.items.firstOrNull {
                it !== d.item && fcx >= it.x && fcx < it.x + it.w && fcy >= it.y && fcy < it.y + it.h
            }
            if (occ != null && (occ.type == Item.APP || occ.type == Item.FOLDER)) {
                cl.setHighlight(occ.x, occ.y, occ.w, occ.h, CellLayout.HL_FOLDER)
                d.target = DropTarget.Merge(occ)
                return
            }
        }

        val (w, h) = dims(d, grid)
        val cx = if (w == 1) fcx else ((d.float.x - gx) / cl.cellW + 0.5f).toInt()
        val cy = if (h == 1) fcy else ((d.float.y - gy) / cl.cellH + 0.5f).toInt()
        val tx = cx.coerceIn(0, max(0, grid.cols - w))
        val ty = cy.coerceIn(0, max(0, cl.rows - h))
        if (fits(grid.items, tx, ty, w, h, d.item, grid.maxRows, grid.cols)) {
            cl.setHighlight(tx, ty, w, h, CellLayout.HL_CELL)
            d.target = DropTarget.Cell(grid.pos, tx, ty, w, h)
        }
    }

    private fun drawerHover(d: Drag, x: Float, y: Float) {
        clearTargets()
        d.target = null
        val edge = dp(28)
        scheduleFlip(
            when {
                x < edge -> -1
                x > root.width - edge -> 1
                else -> 0
            }
        )
        val r = panel.hoverAt(x, y) ?: return
        d.target = DropTarget.Drawer(r.first, r.second)
    }

    private fun scheduleFlip(dir: Int) {
        if (dir == flipDir) return
        handler.removeCallbacks(flipRunnable)
        flipDir = dir
        if (dir != 0) handler.postDelayed(flipRunnable, 600)
    }

    private fun doFlip() {
        val d = drag
        val dir = flipDir
        flipDir = 0
        if (d == null || dir == 0) return
        if (d.src == DragSrc.DRAWER && !d.homeMode) {
            panel.flipPage(dir)
            return
        }
        if (canvasMode) {
            stripScroll?.let { it.smoothScrollBy((dir * it.width * 0.6f).toInt(), 0) }
            return
        }
        val target = pager.currentItem + dir
        if (target < 0 || target >= pagerCount()) return
        pager.setCurrentItem(target, true)
    }

    private fun itemForDrop(d: Drag): Item? = when (d.src) {
        DragSrc.HOME, DragSrc.DOCK -> d.item
        DragSrc.FOLDER -> d.key?.let { Item.app(it) }
        else -> {
            val key = d.key
            if (key == null) {
                null
            } else if (key.startsWith(Store.FOLDER_PREFIX)) {
                drawer.folders[key.removePrefix(Store.FOLDER_PREFIX)]?.let {
                    Item(Item.FOLDER, title = it.title, apps = it.apps.toMutableList())
                }
            } else if (key.startsWith(Store.TRAY_FOLDER_PREFIX)) {
                drawer.trayFolders[key.removePrefix(Store.TRAY_FOLDER_PREFIX)]?.let {
                    Item(Item.FOLDER, title = it.title, apps = it.apps.toMutableList())
                }
            } else {
                Item.app(key)
            }
        }
    }

    /** Take the dragged thing out of where it came from (drawer apps are copied, not moved). */
    private fun removeFromSource(d: Drag) {
        when (d.src) {
            DragSrc.HOME -> removeEverywhere(d.item)
            DragSrc.DOCK -> if (home.dock.getOrNull(d.srcIndex) === d.item) home.dock[d.srcIndex] = null
            DragSrc.TRAY -> {
                val k = d.key ?: return
                drawer.tray.remove(k)
                if (k.startsWith(Store.TRAY_FOLDER_PREFIX)) drawer.trayFolders.remove(k.removePrefix(Store.TRAY_FOLDER_PREFIX))
            }
            DragSrc.FOLDER -> {
                val k = d.key ?: return
                val f = d.folder ?: return
                f.apps.remove(k)
                f.onChange()
            }
            DragSrc.DRAWER -> {}
        }
    }

    private fun dragDrop() {
        val d = drag ?: return
        if (d.moved && d.src == DragSrc.FOLDER && folderOverlay != null && insideFolder(root.lastX, root.lastY)) {
            // Dropped inside the folder: keep the new order.
            if (folderReordered) d.folder?.onChange?.invoke()
            folderReordered = false
            endDrag()
            return
        }
        val wobble = hypot(root.lastX - d.startX, root.lastY - d.startY) < dp(28)
        if (!d.moved || (wobble && pendingPopup != null)) {
            val menu = pendingPopup
            pendingPopup = null
            endDrag()
            menu?.invoke()
            return
        }
        pendingPopup = null
        val t = d.target
        endDrag()
        when (t) {
            null -> {}
            is DropTarget.Remove -> {
                removeFromSource(d)
                d.item?.let { if (it.type == Item.WIDGET) widgets.delete(it.widgetId) }
                saveAndRefresh()
            }
            is DropTarget.Cell -> {
                val it = itemForDrop(d) ?: return
                removeFromSource(d)
                it.x = t.cx
                it.y = t.cy
                it.w = t.w
                it.h = t.h
                gridAt(t.page)?.items?.add(it)
                saveAndRefresh()
            }
            is DropTarget.Merge -> {
                val k = dragAppKey(d) ?: return
                removeFromSource(d)
                mergeInto(t.target, k)
                saveAndRefresh()
            }
            is DropTarget.Dock -> {
                val occ = home.dock.getOrNull(t.slot)
                if (d.src == DragSrc.DOCK && occ != null && d.item != null) {
                    home.dock[t.slot] = d.item
                    home.dock[d.srcIndex] = occ
                } else if (occ == null) {
                    val it = itemForDrop(d) ?: return
                    removeFromSource(d)
                    it.w = 1
                    it.h = 1
                    home.dock[t.slot] = it
                } else {
                    val k = dragAppKey(d) ?: return
                    if (occ.type == Item.APP && occ.key == k) return
                    removeFromSource(d)
                    mergeInto(occ, k)
                }
                saveAndRefresh()
            }
            is DropTarget.Drawer -> drawerDrop(d, t)
            is DropTarget.Tray -> trayDrop(d, t)
        }
        if (d.src == DragSrc.TRAY && t !is DropTarget.Tray) saveDrawer()
    }

    /** Drop into the tray: reorder, make a folder, or bring something in from home, the dock, the drawer or a folder. */
    private fun trayDrop(d: Drag, t: DropTarget.Tray) {
        val list = panel.trayEntries(drawer).toMutableList()
        val appKey = dragAppKey(d)
        val existing: String? = when {
            d.src == DragSrc.TRAY -> d.key
            appKey != null && list.contains(appKey) -> appKey
            else -> null
        }
        if (existing == null && !t.merge && list.size >= panel.trayCapacity()) {
            toast("The tray is full")
            return
        }
        val e: String = existing ?: appKey ?: run {
            // A folder from home, the dock or the drawer becomes a tray folder.
            val src: Pair<String, List<String>> = when (d.src) {
                DragSrc.HOME, DragSrc.DOCK -> d.item?.takeIf { it.type == Item.FOLDER }?.let { (it.title ?: "Folder") to it.apps.toList() }
                DragSrc.DRAWER -> d.key?.takeIf { it.startsWith(Store.FOLDER_PREFIX) }
                    ?.let { drawer.folders[it.removePrefix(Store.FOLDER_PREFIX)] }?.let { it.title to it.apps.toList() }
                else -> null
            } ?: return
            val id = System.currentTimeMillis().toString(36)
            drawer.trayFolders[id] = Store.DrawerFolder(src.first, src.second.toMutableList())
            Store.TRAY_FOLDER_PREFIX + id
        }
        if (t.merge && !e.startsWith(Store.TRAY_FOLDER_PREFIX)) {
            val target = list.getOrNull(t.index) ?: return
            if (target == e) return
            if (target.startsWith(Store.TRAY_FOLDER_PREFIX)) {
                drawer.trayFolders[target.removePrefix(Store.TRAY_FOLDER_PREFIX)]?.apps?.let { if (!it.contains(e)) it.add(e) }
                list.remove(e)
            } else {
                val id = System.currentTimeMillis().toString(36) + "m"
                drawer.trayFolders[id] = Store.DrawerFolder("Folder", mutableListOf(target, e))
                val ti = list.indexOf(target)
                if (ti >= 0) list[ti] = Store.TRAY_FOLDER_PREFIX + id
                list.remove(e)
            }
        } else {
            val from = list.indexOf(e)
            var to = t.index
            if (from >= 0) {
                list.removeAt(from)
                if (from < to) to--
            }
            list.add(to.coerceIn(0, list.size), e)
        }
        drawer.tray.clear()
        drawer.tray.addAll(list)
        if (d.src == DragSrc.HOME || d.src == DragSrc.DOCK || d.src == DragSrc.FOLDER) {
            removeFromSource(d)
            saveAndRefresh()
        }
        saveDrawer()
    }

    private fun drawerDrop(d: Drag, t: DropTarget.Drawer) {
        val e = d.key ?: return
        val list = panel.orderedKeys(drawer).toMutableList()
        if (t.merge && !e.startsWith(Store.FOLDER_PREFIX)) {
            val target = panel.entryAt(t.index) ?: return
            if (target == e) return
            if (target.startsWith(Store.FOLDER_PREFIX)) {
                drawer.folders[target.removePrefix(Store.FOLDER_PREFIX)]?.apps?.let { if (!it.contains(e)) it.add(e) }
                list.remove(e)
            } else {
                val id = System.currentTimeMillis().toString(36)
                drawer.folders[id] = Store.DrawerFolder("Folder", mutableListOf(target, e))
                val ti = list.indexOf(target)
                if (ti >= 0) list[ti] = Store.FOLDER_PREFIX + id
                list.remove(e)
            }
            commitOrder(list)
            return
        }
        val from = list.indexOf(e)
        if (from < 0) return
        var to = t.index
        list.removeAt(from)
        if (from < to) to--
        list.add(to.coerceIn(0, list.size), e)
        commitOrder(list)
    }

    private fun commitOrder(list: List<String>) {
        drawer.order.clear()
        drawer.order.addAll(list)
        saveDrawer()
    }

    private fun endDrag() {
        val d = drag ?: return
        drag = null
        handler.removeCallbacks(flipRunnable)
        flipDir = 0
        cancelTrayOpen()
        root.removeView(d.float)
        d.view.alpha = restAlpha(d.view)
        clearTargets()
        dropZone.visibility = View.GONE
        setZoneHot(false)
    }

    // ---------------------------------------------------------------- widget resize handles

    private fun showResize(item: Item?) {
        dismissResize()
        popup?.dismiss()
        val f = EditFrame(item)
        resizeFrame = f
        root.addView(f, FrameLayout.LayoutParams(MATCH, MATCH))
        if (!Prefs.bool(this, "edit_hint_seen", false)) {
            Prefs.sp(this).edit().putBoolean("edit_hint_seen", true).apply()
            toast("Edit mode: tap something to select it, drag it to move, drag the dots to resize.")
        }
    }

    private fun dismissResize() {
        val f = resizeFrame ?: return
        resizeFrame = null
        root.removeView(f)
        if (editChanged) {
            editChanged = false
            saveAndRefresh()
        }
    }

    /**
     * Edit mode for the current page. Works by itself, without long-presses:
     * tap an item to select it, drag its body to move it, drag the dots to resize it, tap Done to finish.
     */
    private inner class EditFrame(var item: Item?) : View(this@LauncherActivity) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            color = 0xFF5EEBFF.toInt()
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1A5EEBFF }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
            color = 0xFF5EEBFF.toInt()
        }
        private val gridDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
        private val doneBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF21A1E25.toInt() }
        private val doneText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF5EEBFF.toInt()
            textAlign = Paint.Align.CENTER
            textSize = dp(15).toFloat()
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        private var mode = 0 // 0 none, 1-4 resize handle, 5 move, 6 scroll/swipe
        private var lastY = 0f
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private val r = RectF()
        private val done = RectF()
        private val styleBtn = RectF()
        private val removeBtn = RectF()
        private val fadeBtn = RectF()

        private fun grid(): Grid? = gridAt(pager.currentItem)

        private fun layout(): CellLayout? = currentCellLayout()?.takeIf { it.cellW > 0 && it.cellH > 0 }

        private fun rectOf(it: Item): RectF? {
            val cl = layout() ?: return null
            val loc = IntArray(2)
            cl.getLocationInWindow(loc)
            val ox = loc[0] + cl.originX
            return RectF(
                (ox + it.x * cl.cellW).toFloat(), (loc[1] + it.y * cl.cellH).toFloat(),
                (ox + (it.x + it.w) * cl.cellW).toFloat(), (loc[1] + (it.y + it.h) * cl.cellH).toFloat(),
            )
        }

        private fun handles(b: RectF) = listOf(
            Pair(b.left, b.centerY()), Pair(b.centerX(), b.top), Pair(b.right, b.centerY()), Pair(b.centerX(), b.bottom),
        )

        override fun onDraw(canvas: Canvas) {
            val cl = layout()
            if (cl == null) {
                postInvalidateDelayed(50)
                return
            }
            // Faint dots on every cell corner so you can see where things will snap.
            val loc = IntArray(2)
            cl.getLocationInWindow(loc)
            val ox = loc[0] + cl.originX
            val pr = viewRect(pager)
            val rad = dp(1).toFloat()
            for (gy in 0..cl.rows) {
                val y = (loc[1] + gy * cl.cellH).toFloat()
                if (y < pr.top || y > pr.bottom) continue
                for (gx in 0..cl.cols) canvas.drawCircle((ox + gx * cl.cellW).toFloat(), y, rad, gridDot)
            }
            item?.let { sel ->
                val b = rectOf(sel) ?: return@let
                r.set(b)
                r.inset(dp(3).toFloat(), dp(3).toFloat())
                canvas.drawRoundRect(r, dp(18).toFloat(), dp(18).toFloat(), fill)
                canvas.drawRoundRect(r, dp(18).toFloat(), dp(18).toFloat(), stroke)
                for ((hx, hy) in handles(r)) {
                    canvas.drawCircle(hx, hy, dp(9).toFloat(), dot)
                    canvas.drawCircle(hx, hy, dp(9).toFloat(), dotRing)
                }
            }
            val gapB = dp(10).toFloat()
            val w = min(dp(96).toFloat(), (width - gapB * 5) / 4f)
            val top = (topInset + dp(10)).toFloat()
            // With an item picked: [Style] [Fade] [Done] [Remove]; otherwise just Done in the middle.
            val doneX = if (item != null) width / 2f + gapB / 2 else width / 2f - w / 2
            done.set(doneX, top, doneX + w, top + dp(40))
            canvas.drawRoundRect(done, dp(20).toFloat(), dp(20).toFloat(), doneBg)
            canvas.drawText("Done", done.centerX(), done.centerY() - (doneText.descent() + doneText.ascent()) / 2, doneText)
            if (item != null) {
                fadeBtn.set(done.left - gapB - w, top, done.left - gapB, top + dp(40))
                styleBtn.set(fadeBtn.left - gapB - w, top, fadeBtn.left - gapB, top + dp(40))
                removeBtn.set(done.right + gapB, top, done.right + gapB + w, top + dp(40))
                canvas.drawRoundRect(styleBtn, dp(20).toFloat(), dp(20).toFloat(), doneBg)
                canvas.drawRoundRect(fadeBtn, dp(20).toFloat(), dp(20).toFloat(), doneBg)
                canvas.drawRoundRect(removeBtn, dp(20).toFloat(), dp(20).toFloat(), doneBg)
                val ty = styleBtn.centerY() - (doneText.descent() + doneText.ascent()) / 2
                canvas.drawText(if (item?.type == Item.APP) "Options" else "Style", styleBtn.centerX(), ty, doneText)
                canvas.drawText("Fade", fadeBtn.centerX(), ty, doneText)
                canvas.drawText("Remove", removeBtn.centerX(), ty, doneText)
            } else {
                styleBtn.setEmpty()
                removeBtn.setEmpty()
                fadeBtn.setEmpty()
            }
        }

        private fun handleTouchInner(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    downY = e.y
                    mode = 0
                    if (done.contains(e.x, e.y)) {
                        dismissResize()
                        return true
                    }
                    item?.let { sel ->
                        if (fadeBtn.contains(e.x, e.y)) {
                            openWidgetAlphaSheet(sel)
                            return true
                        }
                        if (styleBtn.contains(e.x, e.y)) {
                            when {
                                sel.type == Item.WIDGET -> menu("Widget", listOf(
                                    opt("Card style…") { styleMenu(sel) },
                                    opt("When tapped, open…") {
                                        menu("When tapped", listOf(
                                            opt("The widget's own action") { sel.title = null; saveAndRefresh() },
                                            opt("Calendar") { appMatching("calendar")?.let { sel.title = "tap:$it"; saveAndRefresh() } ?: toast("No calendar app found") },
                                            opt("Clock") { appMatching("clock")?.let { sel.title = "tap:$it"; saveAndRefresh() } ?: toast("No clock app found") },
                                            opt("Choose an app…") { pickApp { k -> sel.title = "tap:$k"; saveAndRefresh() } },
                                        ))
                                    },
                                ))
                                sel.type in Item.CARDS -> styleMenu(sel)
                                sel.type == Item.FOLDER && sel.style?.startsWith("card|") == true ->
                                    folderCardWizard(sel) { saveAndRefresh() }
                                sel.type == Item.MAIL -> mailCardMenu(sel)
                                sel.type == Item.HAHOME -> menu("Home Assistant tile", listOf(
                                    opt("Logo only") { sel.style = null; saveAndRefresh() },
                                    opt("Live status (lights, lock, thermostat)") {
                                        sel.style = "live"
                                        saveAndRefresh()
                                    },
                                ))
                                sel.type == Item.BRIGHT || sel.type == Item.VOLUME ->
                                    menu("Slider colour", PillColors.names.map { n -> opt(n) { sel.style = n; saveAndRefresh() } })
                                sel.type == Item.LIVE -> menu("Bubble colour", listOf(
                                    opt("App colour") { sel.style = null; saveAndRefresh() },
                                    opt("Changes with status (e.g. VPN location)") { sel.style = "status"; saveAndRefresh() },
                                ))
                                sel.type == Item.LABEL -> labelDialog(sel.title ?: "") { t -> sel.title = t; saveAndRefresh() }
                                sel.type == Item.APP -> {
                                    val page = max(0, (gridOf(sel)?.pos ?: 1) - 1)
                                    menu(repo.label(sel.key ?: ""), appOptions(sel, Source.HOME, page) + listOf(
                                        opt(if (Prefs.bool(this@LauncherActivity, "bubble_apps", true)) "Use classic app icons" else "Use bold app bubbles") {
                                            val on = !Prefs.bool(this@LauncherActivity, "bubble_apps", true)
                                            Prefs.sp(this@LauncherActivity).edit().putBoolean("bubble_apps", on).apply()
                                            saveAndRefresh()
                                        },
                                    ))
                                }
                                else -> toast("Nothing to style here")
                            }
                            return true
                        }
                        if (removeBtn.contains(e.x, e.y)) {
                            removeEverywhere(sel)
                            if (sel.type == Item.WIDGET) widgets.delete(sel.widgetId)
                            item = null
                            saveAndRefresh()
                            postInvalidateDelayed(60)
                            return true
                        }
                    }
                    val sel = item
                    val b = sel?.let { rectOf(it) }
                    if (b != null) {
                        handles(b).forEachIndexed { i, (hx, hy) -> if (hypot(e.x - hx, e.y - hy) < dp(30)) mode = i + 1 }
                        if (mode == 0 && b.contains(e.x, e.y)) mode = 5
                    }
                    if (mode == 0) {
                        // Pick whatever is under the finger; on empty space, drag to scroll instead.
                        val g = grid()
                        val hit = g?.items?.firstOrNull { rectOf(it)?.contains(e.x, e.y) == true }
                        if (hit != null) {
                            item = hit
                            mode = 5
                        } else {
                            mode = 6
                        }
                        invalidate()
                    }
                    lastY = e.y
                    item?.let { startX = it.x; startY = it.y }
                    // Remember where everything was, so pushed items glide back when you move on.
                    origin.clear()
                    grid()?.items?.forEach { origin[it] = intArrayOf(it.x, it.y, it.w, it.h) }
                    item?.let { sel -> itemViews[sel]?.let { selStart = intArrayOf(it.left, it.top) } }
                }
                MotionEvent.ACTION_MOVE -> when (mode) {
                    in 1..4 -> resizeTo(e.x, e.y)
                    5 -> moveBy(e.x - downX, e.y - downY, e.y)
                    6 -> {
                        (layout()?.parent?.parent as? ScrollView)?.scrollBy(0, (lastY - e.y).toInt())
                        lastY = e.y
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (mode == 6 && e.actionMasked == MotionEvent.ACTION_UP) {
                        val dx = e.x - downX
                        val dy = e.y - downY
                        if (abs(dx) > dp(80) && abs(dx) > abs(dy) * 1.5f) {
                            item = null
                            if (canvasMode) stripScroll?.let { it.smoothScrollBy((if (dx < 0) 1 else -1) * (it.width * 0.8f).toInt(), 0) }
                            else pager.setCurrentItem((pager.currentItem + if (dx < 0) 1 else -1).coerceIn(0, pagerCount() - 1), true)
                            postInvalidateDelayed(350)
                        } else if (abs(dx) < slop && abs(dy) < slop) {
                            item = null
                            invalidate()
                        }
                    }
                    mode = 0
                }
            }
            return true
        }

        private val origin = HashMap<Item, IntArray>()
        var holding = false
        private var selStart = intArrayOf(0, 0)

        /** Edit mode opened by a long-press: the same finger keeps moving the item. */
        fun beginHold(x: Float, y: Float) {
            val sel = item ?: return
            holding = true
            mode = 5
            downX = x; downY = y; lastY = y
            startX = sel.x; startY = sel.y
            origin.clear()
            grid()?.items?.forEach { origin[it] = intArrayOf(it.x, it.y, it.w, it.h) }
            itemViews[sel]?.let { selStart = intArrayOf(it.left, it.top) }
        }

        /** The selected tile glides under the finger; the grid snaps underneath it. */
        private fun follow(dx: Float, dy: Float) {
            val v = itemViews[item ?: return] ?: return
            v.animate().cancel()
            v.translationX = selStart[0] + dx - v.left
            v.translationY = selStart[1] + dy - v.top
            v.scaleX = 1.04f; v.scaleY = 1.04f
            v.elevation = dp(12).toFloat()
        }

        private fun settle() {
            val v = itemViews[item ?: return] ?: return
            v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(380)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                .withEndAction { v.elevation = 0f }.start()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) holding = false
            val r = handleTouchInner(e)
            if (e.actionMasked == MotionEvent.ACTION_MOVE && mode == 5) follow(e.x - downX, e.y - downY)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                val wasHolding = holding
                if (mode == 5 || holding) settle()
                holding = false
                // Picked up with a long-press: letting go drops it and leaves edit mode.
                if (wasHolding) postInvalidateDelayed(420)
            }
            return r
        }

        /**
         * New spots for the other items when [sel] takes (nx, ny, nw, nh): anything in the way slides down
         * just below it, from where it started this gesture. Null if it can't fit.
         */
        private fun reflow(g: Grid, sel: Item, nx: Int, ny: Int, nw: Int, nh: Int): Map<Item, IntArray>? {
            val placed = mutableListOf(intArrayOf(nx, ny, nw, nh))
            val out = HashMap<Item, IntArray>()
            fun hits(x: Int, y: Int, w: Int, h: Int) = placed.any { r -> x < r[0] + r[2] && r[0] < x + w && y < r[1] + r[3] && r[1] < y + h }
            val others = g.items.filter { it !== sel }.sortedBy { (origin[it] ?: intArrayOf(it.x, it.y, it.w, it.h))[1] }
            for (it in others) {
                val o = origin[it] ?: intArrayOf(it.x, it.y, it.w, it.h)
                var x = o[0]; var y = o[1]; var w = o[2]; val h = o[3]
                if (hits(x, y, w, h)) {
                    // First try squeezing it narrower beside the moving tile (widgets only, down to half width).
                    val minW = if (it.type == Item.APP || it.type == Item.FOLDER) w else max(FEED_SCALE, (w + 1) / 2)
                    val right = intArrayOf(nx + nw, y, x + w - (nx + nw), h)
                    val left = intArrayOf(x, y, nx - x, h)
                    val fit = listOf(right, left).firstOrNull { c -> c[2] >= minW && c[0] >= 0 && c[0] + c[2] <= g.cols && !hits(c[0], c[1], c[2], c[3]) }
                    if (fit != null) {
                        x = fit[0]; w = fit[2]
                    } else {
                        // Otherwise slide it down just below whatever is in the way.
                        while (hits(x, y, w, h)) {
                            y = placed.filter { r -> x < r[0] + r[2] && r[0] < x + w && y < r[1] + r[3] && r[1] < y + h }.maxOf { r -> r[1] + r[3] }
                        }
                    }
                }
                if (y + h > g.maxRows) return null
                placed += intArrayOf(x, y, w, h)
                out[it] = intArrayOf(x, y, w, h)
            }
            return out
        }

        private fun commit(sel: Item, nx: Int, ny: Int, nw: Int, nh: Int) {
            val g = grid() ?: return
            if (nx == sel.x && ny == sel.y && nw == sel.w && nh == sel.h) return
            if (nx < 0 || ny < 0 || nx + nw > g.cols || ny + nh > g.maxRows) return
            val flow = reflow(g, sel, nx, ny, nw, nh) ?: return
            val cl = (itemViews[sel]?.parent as? CellLayout)
            if (cl == null) {
                sel.x = nx; sel.y = ny; sel.w = nw; sel.h = nh
                flow.forEach { (it, r) -> it.x = r[0]; it.y = r[1]; it.w = r[2] }
                editChanged = true
                saveAndRefresh()
                return
            }
            // Note where every view is now, apply the new layout, then slide each view from old to new.
            val before = HashMap<View, IntArray>()
            // Where each tile is on screen right now (including any slide still in progress).
            for (i in 0 until cl.childCount) cl.getChildAt(i).let { before[it] = intArrayOf(it.left + it.translationX.toInt(), it.top + it.translationY.toInt()) }
            val selView = itemViews[sel]
            sel.x = nx; sel.y = ny; sel.w = nw; sel.h = nh
            (itemViews[sel]?.layoutParams as? CellLayout.LP)?.apply { cx = nx; cy = ny; sw = nw; sh = nh }
            var bottom = ny + nh
            flow.forEach { (it, r) ->
                it.x = r[0]; it.y = r[1]; it.w = r[2]
                bottom = max(bottom, r[1] + it.h)
                (itemViews[it]?.layoutParams as? CellLayout.LP)?.apply { cx = r[0]; cy = r[1]; sw = r[2] }
            }
            if (isFeed(g) && bottom + FEED_SCALE > cl.rows) cl.rows = bottom + 3 * FEED_SCALE
            editChanged = true
            cl.requestLayout()
            cl.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    cl.viewTreeObserver.removeOnPreDrawListener(this)
                    for ((v, o) in before) {
                        if (v.parent !== cl) continue
                        val dx = (o[0] - v.left).toFloat()
                        val dy = (o[1] - v.top).toFloat()
                        if (v === selView && mode == 5) {
                            // The tile under the finger stays exactly where the finger has it.
                            v.translationX = dx; v.translationY = dy
                            continue
                        }
                        if (dx == 0f && dy == 0f) continue
                        v.animate().cancel()
                        v.translationX = dx
                        v.translationY = dy
                        v.animate().translationX(0f).translationY(0f).setDuration(520)
                            .setInterpolator(android.view.animation.PathInterpolator(0.25f, 0.1f, 0.1f, 1f)).start()
                    }
                    return true
                }
            })
            save()
            postInvalidateDelayed(440)
        }

        // Gentle wiggle on every tile while editing.
        private val wiggles = mutableListOf<android.animation.ObjectAnimator>()

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            val cl = currentCellLayout() ?: return
            for (i in 0 until cl.childCount) {
                val v = cl.getChildAt(i)
                val a = android.animation.ObjectAnimator.ofFloat(v, "rotation", -0.5f, 0.5f).apply {
                    duration = 520L + (i % 4) * 60L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    startDelay = (i % 5) * 40L
                    start()
                }
                wiggles += a
            }
        }

        override fun onDetachedFromWindow() {
            wiggles.forEach { a -> a.cancel(); (a.target as? View)?.rotation = 0f }
            wiggles.clear()
            super.onDetachedFromWindow()
        }

        private fun moveBy(dx: Float, dy: Float, y: Float) {
            val sel = item ?: return
            val cl = layout() ?: return
            val g = grid() ?: return
            if (isFeed(g)) {
                (cl.parent?.parent as? ScrollView)?.let { sv ->
                    val pr = viewRect(pager)
                    if (y < pr.top + dp(60)) sv.scrollBy(0, -dp(10)) else if (y > pr.bottom - dp(60)) sv.scrollBy(0, dp(10))
                }
            }
            val nx = (startX + (dx / cl.cellW).roundToInt()).coerceIn(0, g.cols - sel.w)
            val ny = (startY + (dy / cl.cellH).roundToInt()).coerceIn(0, max(0, g.maxRows - sel.h))
            commit(sel, nx, ny, sel.w, sel.h)
            invalidate()
        }

        private fun resizeTo(x: Float, y: Float) {
            val sel = item ?: return
            val cl = layout() ?: return
            val g = grid() ?: return
            val b = rectOf(sel) ?: return
            val cw = cl.cellW.toFloat()
            val ch = cl.cellH.toFloat()
            val gx = b.left - sel.x * cw
            val gy = b.top - sel.y * ch
            var nx = sel.x
            var ny = sel.y
            var nw = sel.w
            var nh = sel.h
            when (mode) {
                1 -> {
                    val right = sel.x + sel.w
                    nx = ((x - gx) / cw).roundToInt().coerceIn(0, right - 1)
                    nw = right - nx
                }
                2 -> {
                    val bottom = sel.y + sel.h
                    ny = ((y - gy) / ch).roundToInt().coerceIn(0, bottom - 1)
                    nh = bottom - ny
                }
                3 -> nw = ((x - b.left) / cw).roundToInt().coerceIn(1, g.cols - sel.x)
                4 -> nh = ((y - b.top) / ch).roundToInt().coerceIn(1, g.maxRows - sel.y)
            }
            commit(sel, nx, ny, nw, nh)
        }
    }

    // ---------------------------------------------------------------- popups & menus

    private fun opt(label: String, f: () -> Unit): Pair<String, () -> Unit> = label to f

    private fun viewRect(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private fun touchRect(): Rect {
        val x = root.lastX.toInt()
        val y = root.lastY.toInt()
        return Rect(x, y, x + 1, y + 1)
    }

    /** A frosted card of options next to the item, like a long-press menu on the home screen. */
    private var pendingPopup: (() -> Unit)? = null

    private fun showPopup(anchor: Rect, title: String?, options: List<Pair<String, () -> Unit>>) {
        if (drag?.moved == false) {
            // Still holding: show the menu only if the finger lifts without moving.
            pendingPopup = { showPopup(anchor, title, options) }
            return
        }
        popup?.dismiss()
        if (options.isEmpty()) return
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
            minimumWidth = dp(240)
        }
        var pw: PopupWindow? = null
        if (title != null) col.addView(Ui.header(this, title, small = true))
        options.forEach { (label, action) -> col.addView(Ui.row(this, label) { pw?.dismiss(); action() }) }
        val scroll = ScrollView(this).apply {
            background = Ui.panel(this@LauncherActivity, 24)
            clipToOutline = true
            isVerticalScrollBarEnabled = false
            addView(col)
        }
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val w = scroll.measuredWidth
        val h = min(scroll.measuredHeight, root.height - dp(48))
        val p = PopupWindow(scroll, w, h, false)
        pw = p
        p.isOutsideTouchable = true
        p.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        p.elevation = dp(12).toFloat()
        val x = (anchor.centerX() - w / 2).coerceIn(dp(8), max(dp(8), root.width - w - dp(8)))
        var y = anchor.top - h - dp(8)
        if (y < topInset + dp(8)) y = anchor.bottom + dp(8)
        y = y.coerceIn(dp(8), max(dp(8), root.height - h - dp(8)))
        p.showAtLocation(root, Gravity.NO_GRAVITY, x, y)
        // Grow out of the thing you pressed.
        scroll.pivotX = (anchor.centerX() - x).toFloat().coerceIn(0f, w.toFloat())
        scroll.pivotY = if (y < anchor.top) h.toFloat() else 0f
        scroll.scaleX = 0.9f; scroll.scaleY = 0.9f; scroll.alpha = 0f
        scroll.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        popup = p
    }

    /** A plain dialog list, used where a popup has nothing to sit next to. */
    private fun menu(title: String?, options: List<Pair<String, () -> Unit>>) {
        if (options.isEmpty()) return
        Ui.sheet(this, title, options)
    }

    private fun shortcutOpts(key: String): MutableList<Pair<String, () -> Unit>> =
        repo.shortcuts(key).take(4).map { s -> opt(s.shortLabel?.toString() ?: "Shortcut") { repo.startShortcut(s) } }
            .toMutableList()

    private fun appOptions(item: Item, source: Source, index: Int): List<Pair<String, () -> Unit>> {
        val key = item.key ?: return emptyList()
        val opts = shortcutOpts(key)
        if (source == Source.HOME) {
            opts += opt(if (item.w >= 2) "Resize (pill)" else "Resize") { showResize(item) }
            opts += opt("Remove from home") {
                removeEverywhere(item)
                saveAndRefresh()
            }
        } else {
            opts += opt("Remove from dock") { home.dock[index] = null; saveAndRefresh() }
        }
        opts += opt("App info") { repo.appInfo(key) }
        opts += opt("Uninstall") { repo.uninstallIntent(key)?.let { startActivity(it) } }
        return opts
    }

    private fun folderOptions(item: Item, source: Source, index: Int): List<Pair<String, () -> Unit>> = listOf(
        opt("Open") { openHomeFolder(item) },
        opt("Rename") { renameDialog(item.title ?: "Folder") { item.title = it; saveAndRefresh() } },
        opt("Add app…") { pickApp { k -> if (!item.apps.contains(k)) item.apps.add(k); saveAndRefresh() } },
        opt("Remove folder") {
            if (source == Source.DOCK) home.dock[index] = null
            else removeEverywhere(item)
            saveAndRefresh()
        },
    )

    private fun dockEmptyOptions(i: Int): List<Pair<String, () -> Unit>> = listOf(
        opt("Add app…") { pickApp { k -> home.dock[i] = Item.app(k); saveAndRefresh() } },
        opt("Settings") { startActivity(Intent(this, SettingsActivity::class.java)) },
    )

    private fun homeMenu(page: Int, cx: Int, cy: Int) {
        val opts = mutableListOf(
            opt("Add widget") { pickWidget(WidgetController.Target(false, page, cx, cy)) },
            opt("Add app…") { pickApp { k -> placeApp(k, page, cx, cy) } },
            opt("Add page") {
                home.pages.add(mutableListOf())
                saveAndRefresh()
                pager.setCurrentItem(lastPagePos(), true)
            },
        )
        if (home.pages.size > 1 && home.pages.getOrNull(page)?.isEmpty() == true) {
            opts += opt("Remove this page") { home.pages.removeAt(page); saveAndRefresh() }
        }
        opts.add(2, opt("Add Fold widget…") { foldWidgetMenu(page + 1, cx, cy) })
        if (!hasJarvis()) opts += opt("Add Jarvis") {
            val p = home.pages.getOrNull(page) ?: return@opt
            val s = 2 * FEED_SCALE
            val spot = if (fits(p, cx, cy, s, s, null)) Pair(cx, cy) else findSpot(page, s, s)
            if (spot != null) { p.add(Item(Item.JARVIS, x = spot.first, y = spot.second, w = s, h = s)); saveAndRefresh() }
        }
        opts += opt("Add media player") {
            val p = home.pages.getOrNull(page) ?: return@opt
            val w = min(cols, 4) * FEED_SCALE
            val h = FEED_SCALE
            val spot = if (fits(p, cx, cy, w, h, null)) Pair(cx, cy) else findSpot(page, w, h)
            if (spot != null) { p.add(Item(Item.MEDIA, x = spot.first, y = spot.second, w = w, h = h)); saveAndRefresh() }
        }
        opts += opt("Add live app bubble…") {
            pickApp { k ->
                val p = home.pages.getOrNull(page) ?: return@pickApp
                val w = min(hc, 3 * FEED_SCALE)
                val h = 2 * FEED_SCALE
                val spot = if (fits(p, cx, cy, w, h, null)) Pair(cx, cy) else findSpot(page, w, h)
                if (spot != null) { p.add(Item(Item.LIVE, key = k, x = spot.first, y = spot.second, w = w, h = h)); saveAndRefresh() }
            }
        }
        opts += opt("Add section label") {
            labelDialog("") { t ->
                val p = home.pages.getOrNull(page) ?: return@labelDialog
                val w = min(hc, 2 * FEED_SCALE)
                val spot = if (fits(p, cx, cy, w, 1, null)) Pair(cx, cy) else findSpot(page, w, 1)
                if (spot != null) { p.add(Item(Item.LABEL, title = t, x = spot.first, y = spot.second, w = w, h = 1)); saveAndRefresh() }
            }
        }
        opts.add(0, opt("Edit layout") { showResize(null) })
        opts += opt("Wallpaper…") { wallpaperMenu() }
        showPopup(touchRect(), null, compactMenu(opts, page + 1, cx, cy))
    }

    private fun wallpaperMenu() {
        val which = if (profile == Prefs.INNER) "inner screen" else "cover screen"
        showPopup(touchRect(), "Wallpaper for the $which", listOf(
            opt("Daily wallpaper") {
                Prefs.sp(this).edit().putString("wp_source_$profile", "bing").apply()
                loadBackground()
            },
            opt("Choose a photo…") {
                val i = if (Build.VERSION.SDK_INT >= 33) {
                    Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                } else {
                    Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(i, REQ_PHOTO)
                } catch (e: Exception) {
                    toast("Couldn't open your photos")
                }
            },
            opt("Get today's wallpaper now") {
                BingWallpaper.runNow(this)
                toast("Getting today's wallpaper…")
            },
        ))
    }

    private fun drawerAppOptions(key: String, fromTray: Boolean): List<Pair<String, () -> Unit>> {
        if (key.startsWith(Store.TRAY_FOLDER_PREFIX)) {
            val id = key.removePrefix(Store.TRAY_FOLDER_PREFIX)
            val f = drawer.trayFolders[id] ?: return emptyList()
            return listOf(
                opt("Open") { openTrayFolder(id) },
                opt("Rename") { renameDialog(f.title) { f.title = it; saveDrawer() } },
                opt("Ungroup") {
                    val i = drawer.tray.indexOf(key)
                    drawer.trayFolders.remove(id)
                    if (i >= 0) {
                        drawer.tray.removeAt(i)
                        drawer.tray.addAll(i, f.apps.filter { !drawer.tray.contains(it) })
                    }
                    saveDrawer()
                },
                opt("Remove from tray") {
                    drawer.trayFolders.remove(id)
                    drawer.tray.remove(key)
                    saveDrawer()
                },
            )
        }
        if (key.startsWith(Store.FOLDER_PREFIX)) {
            val id = key.removePrefix(Store.FOLDER_PREFIX)
            val f = drawer.folders[id] ?: return emptyList()
            return listOf(
                opt("Open") { openDrawerFolder(id) },
                opt("Rename") { renameDialog(f.title) { f.title = it; saveDrawer() } },
                opt("Ungroup") {
                    val list = panel.orderedKeys(drawer).toMutableList()
                    val i = list.indexOf(key)
                    drawer.folders.remove(id)
                    if (i >= 0) {
                        list.removeAt(i)
                        list.addAll(i, f.apps)
                    }
                    commitOrder(list)
                },
            )
        }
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
            opts += opt("Hide") { drawer.hidden.add(key); saveDrawer() }
        }
        opts += opt("App info") { repo.appInfo(key) }
        opts += opt("Uninstall") { repo.uninstallIntent(key)?.let { startActivity(it) } }
        return opts
    }

    // ---------------------------------------------------------------- folders

    private fun openHomeFolder(item: Item) {
        openFolderDialog(item.title ?: "Folder", FolderRef(item.apps, false) {
            fixFolder(item)
            saveAndRefresh()
        }, onRename = {
            renameDialog(item.title ?: "Folder") { item.title = it; saveAndRefresh() }
        }, design = item.style?.takeIf { it.startsWith("card|") }?.let { CardArt.Style.parse(it).design })
    }

    override fun openTrayFolder(id: String) {
        val f = drawer.trayFolders[id] ?: return
        openFolderDialog(f.title, FolderRef(f.apps, false) { saveDrawer() }, onRename = {
            renameDialog(f.title) { f.title = it; saveDrawer() }
        })
    }

    override fun openDrawerFolder(id: String) {
        val f = drawer.folders[id] ?: return
        openFolderDialog(f.title, FolderRef(f.apps, true) { saveDrawer() }, onRename = {
            renameDialog(f.title) { f.title = it; saveDrawer() }
        })
    }

    private fun openFolderDialog(title: String, ref: FolderRef, onRename: () -> Unit, design: String? = null) {
        closeFolderOverlay()
        popup?.dismiss()
        val fcols = 4
        val keys = ref.apps.filter { repo.apps.containsKey(it) }
        val frows = max(1, ceil(keys.size / fcols.toFloat()).toInt())
        val cellH = iconSize + dp(32)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x80000000.toInt())
            isClickable = true
            setOnClickListener { closeFolderOverlay() }
        }
        val cardBg = rounded(FolderStyle.cardColor(this), dp(28).toFloat()).also { FolderStyle.paint(this, it, design) }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            elevation = dp(16).toFloat()
            setPadding(dp(12), dp(14), dp(12), dp(16))
            isClickable = true
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(40), 0, 0, dp(10))
        }
        header.addView(TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener {
                closeFolderOverlay()
                onRename()
            }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val stylePanel = folderStylePanel(cardBg, design)
        stylePanel.visibility = View.GONE
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_palette)
            imageTintList = android.content.res.ColorStateList.valueOf(0xB3FFFFFF.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "Folder color"
            setOnClickListener {
                stylePanel.visibility = if (stylePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        card.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        card.addView(stylePanel, LinearLayout.LayoutParams(MATCH, WRAP))

        val grid = CellLayout(this, fcols, frows)
        folderGrid = grid
        folderCells.clear()
        folderReordered = false
        keys.forEachIndexed { i, key ->
            val iv = IconView(this, true, iconSize)
            iv.bind(repo.icon(key), repo.label(key))
            Badges.bind(iv, listOf(key))
            iv.setOnClickListener {
                closeFolderOverlay()
                repo.launch(key, it)
            }
            iv.setOnLongClickListener {
                startDrag(it, DragSrc.FOLDER, null, key, -1, ref)
                showPopup(viewRect(it), repo.label(key), listOf(
                    opt("Remove from folder") {
                        closeFolderOverlay()
                        ref.apps.remove(key)
                        ref.onChange()
                    },
                    opt("App info") { repo.appInfo(key) },
                ))
                true
            }
            grid.addCell(iv, i % fcols, i / fcols, 1, 1)
            folderCells[key] = iv
        }
        val maxGrid = (root.height * 0.55f).toInt()
        if (cellH * frows > maxGrid) {
            val sv = ScrollView(this)
            sv.addView(grid, FrameLayout.LayoutParams(MATCH, cellH * frows))
            card.addView(sv, LinearLayout.LayoutParams(MATCH, maxGrid))
        } else {
            card.addView(grid, LinearLayout.LayoutParams(MATCH, cellH * frows))
        }
        card.addView(TextView(this).apply {
            text = "+  Add app"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(0x26FFFFFF, dp(20).toFloat())
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener {
                closeFolderOverlay()
                pickApp { k ->
                    if (!ref.apps.contains(k)) ref.apps.add(k)
                    ref.onChange()
                }
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        val w = min(root.width - dp(32), dp(440))
        // Open next to the folder you tapped: above it in the lower half (dock), below it up top.
        val ax = root.lastX
        val ay = root.lastY
        scrim.addView(card, FrameLayout.LayoutParams(w, WRAP, Gravity.TOP or Gravity.START))
        folderCardView = card
        root.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        folderOverlay = scrim
        card.alpha = 0f
        card.post {
            val m = dp(16)
            val x = (ax - card.width / 2f).coerceIn(m.toFloat(), (root.width - card.width - m).toFloat().coerceAtLeast(m.toFloat()))
            val gapY = dp(48)
            val y = if (ay > root.height / 2f) ay - gapY - card.height else ay + gapY
            val top = max(topInset + m, 0).toFloat()
            card.x = x
            card.y = y.coerceIn(top, (root.height - card.height - m).toFloat().coerceAtLeast(top))
            card.pivotX = (ax - card.x).coerceIn(0f, card.width.toFloat())
            card.pivotY = (ay - card.y).coerceIn(0f, card.height.toFloat())
            card.scaleX = 0.6f
            card.scaleY = 0.6f
            card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        }
    }

    private fun closeFolderOverlay() {
        val f = folderOverlay ?: return
        folderOverlay = null
        root.removeView(f)
        if (folderStyleChanged) {
            folderStyleChanged = false
            refreshPages()
            buildDock()
            panel.refresh(drawer)
        }
    }

    private var folderStyleChanged = false

    /** Colour swatches and a transparency slider for folders; changes show live on the open folder. */
    private fun folderStylePanel(cardBg: GradientDrawable, design: String?): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(12))
        }
        val sp = Prefs.sp(this)
        val views = ArrayList<Pair<View, Int?>>()
        fun mark() {
            val cur = FolderStyle.rgb(this)
            val match = FolderStyle.match(this)
            views.forEach { (v, rgb) ->
                val sel = if (rgb == null) match else !match && rgb == cur
                (v.background as GradientDrawable).setStroke(dp(if (sel) 3 else 1), if (sel) Color.WHITE else 0x40FFFFFF)
                v.animate().scaleX(if (sel) 1.12f else 1f).scaleY(if (sel) 1.12f else 1f).setDuration(160).start()
            }
        }
        fun apply() {
            FolderStyle.paint(this, cardBg, design)
            folderStyleChanged = true
            mark()
        }
        // First swatch: match the folder card's own colours.
        val swatches = ArrayList<View>()
        swatches += View(this).apply {
            val cols = CardArt.colors(design ?: "Sunset")
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cols[0] or 0xFF000000.toInt(), cols[1] or 0xFF000000.toInt())).apply { shape = GradientDrawable.OVAL }
            contentDescription = "Match the folder card"
            setOnClickListener { sp.edit().putBoolean("folder_match", true).apply(); apply() }
            views += this to null
        }
        FolderStyle.COLORS.forEach { (name, rgb) ->
            swatches += View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF000000.toInt() or rgb) }
                contentDescription = name
                setOnClickListener { sp.edit().putInt("folder_color", rgb).putBoolean("folder_match", false).apply(); apply() }
                views += this to rgb
            }
        }
        // Two tidy rows of swatches.
        val perRow = (swatches.size + 1) / 2
        swatches.chunked(perRow).forEach { rowViews ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            rowViews.forEach { row.addView(it, LinearLayout.LayoutParams(dp(28), dp(28)).apply { setMargins(dp(4), dp(5), dp(4), dp(5)) }) }
            col.addView(row)
        }
        col.addView(TextView(this).apply {
            text = if (design != null) "First colour matches this folder card" else "First colour matches each folder card"
            textSize = 12f; gravity = Gravity.CENTER
            setTextColor(0x80FFFFFF.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        mark()
        col.addView(TextView(this).apply {
            text = "Transparency"
            textSize = 13f
            setTextColor(0xB3FFFFFF.toInt())
            setPadding(dp(4), dp(14), 0, 0)
        })
        col.addView(android.widget.SeekBar(this).apply {
            max = 80
            progress = 100 - FolderStyle.opacity(this@LauncherActivity)
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    Prefs.sp(this@LauncherActivity).edit().putInt("folder_opacity", 100 - p).apply()
                    FolderStyle.paint(this@LauncherActivity, cardBg, design)
                    folderStyleChanged = true
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
            })
        })
        return col
    }

    // ---------------------------------------------------------------- media player

    override fun openMediaPlayer(provider: () -> MediaController?) {
        closeMediaSheet()
        val s = MediaSheet(this, provider, frostedBmp) { closeMediaSheet() }
        nowPlaying?.allowed = false
        s.applyInsets(topInset, navBottom)
        root.addView(s, FrameLayout.LayoutParams(MATCH, MATCH))
        mediaSheet = s
        s.alpha = 0f
        s.translationY = dp(60).toFloat()
        s.animate().alpha(1f).translationY(0f).setDuration(220).start()
    }

    /** The small player only shows on the home pages, not widget pages, and not over the big player. */
    private fun updateNowPlayingAllowed() {
        val pos = pager.currentItem
        nowPlaying?.allowed = mediaSheet == null && pos >= 1 && pos <= home.pages.size
    }

    /** If today's wallpaper hasn't arrived (the phone can delay background work), fetch it now. */
    private fun maybeRefreshWallpaper() {
        if (!Prefs.bool(this, "bing_enabled", true)) return
        val sp = Prefs.sp(this)
        val now = java.util.Calendar.getInstance()
        if (now.get(java.util.Calendar.HOUR_OF_DAY) < 5) return
        val last = java.util.Calendar.getInstance().apply { timeInMillis = sp.getLong("bing_updated", 0) }
        val sameDay = last.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
            last.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
        if (sameDay || System.currentTimeMillis() - sp.getLong("bing_checked", 0) < 3600_000) return
        sp.edit().putLong("bing_checked", System.currentTimeMillis()).apply()
        BingWallpaper.runNow(this)
    }

    private fun closeMediaSheet() {
        val s = mediaSheet ?: return
        mediaSheet = null
        root.removeView(s)
        updateNowPlayingAllowed()
    }

    /** Page-level long-press: anything other than apps and folders goes to hold-to-move / edit mode. */
    private fun itemLongPress(child: View, index: Int): Boolean {
        if (drag != null || resizeFrame != null) return false
        val item = itemViews.entries.firstOrNull { it.value === child }?.key ?: return false
        if (item.type == Item.APP || item.type == Item.FOLDER) return false
        holdThenEdit(child, item, index)
        return true
    }

    /** Long-press on a widget or card: hold and drag to move it, or let go to edit the whole page. */
    private fun holdThenEdit(v: View, item: Item, index: Int) {
        if (drag != null || resizeFrame != null) return
        if (item.type == Item.APP || item.type == Item.FOLDER) {
            // Apps and folders can travel: other pages, the dock, the hidden tray row. Let go = edit mode.
            startDrag(v, DragSrc.HOME, item, item.key, index)
            if (drag?.moved == false) pendingPopup = { showResize(item) }
            return
        }
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        showResize(item)
        resizeFrame?.beginHold(root.lastX, root.lastY)
    }

    override fun handoff(): View? = resizeFrame?.takeIf { it.holding }

    // ---- Clean screen: widgets flow off the screen and back (two-finger swipe, or the long-press menu).
    private var cleaned = false

    /** Pinch out clears the screen, pinch in brings everything back. */
    override fun onPinch(out: Boolean) {
        if (resizeFrame != null || drag != null) return
        if (out && !cleaned) setCleaned(true) else if (!out && cleaned) setCleaned(false)
    }

    /** Two fingers tapped anywhere (even on a widget) switches between the clean screen and the widgets. */
    override fun onTwoFingerTap() {
        if (resizeFrame != null || drag != null || panel.isOpen() || glassSheet != null) return
        setCleaned(!cleaned)
    }

    private var cleanFace: CleanFace? = null
    private var cleanGear: View? = null
    private var lastFlyStyle = -1

    /** Big clock, date and weather on almost-clear glass, shown while the widgets are away. */
    private fun showCleanFace(on: Boolean) {
        if (on) {
            if (cleanFace != null) return
            val f = CleanFace(this, repo,
                onClock = { appMatching("clock")?.let { k -> repo.launch(k, root) } },
                onCalendar = { appMatching("calendar")?.let { k -> repo.launch(k, root) } },
                onDouble = { setCleaned(false) })
            f.backdrop = bg
            // Below the drawer panel, so the drawer always covers it cleanly.
            root.addView(f, root.indexOfChild(panel).coerceAtLeast(0), FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = topInset + (root.height * 0.06f).toInt() })
            // Frosted gear in the bottom-right corner (above the dock when it's along the bottom).
            val navB = root.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
            val dockGap = if (::dock.isInitialized && dock.isShown && dock.height > 0 && dock.top > root.height / 2) root.height - dock.top else navB
            val gear = GlassGear(this) { openGlassSheet() }
            root.addView(gear, root.indexOfChild(f) + 1, FrameLayout.LayoutParams(dp(50), dp(50), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(18); bottomMargin = dockGap + dp(16)
            })
            gear.alpha = 0f; gear.animate().alpha(1f).setStartDelay(500).setDuration(400).start()
            cleanGear = gear
            f.alpha = 0f; f.translationY = dp(40).toFloat(); f.scaleX = 0.96f; f.scaleY = 0.96f
            f.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setStartDelay(260).setDuration(600)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
            cleanFace = f
        } else {
            val f = cleanFace ?: return
            cleanFace = null
            cleanGear?.let { g -> cleanGear = null; g.animate().alpha(0f).setStartDelay(0).setDuration(200).withEndAction { root.removeView(g) }.start() }
            f.animate().alpha(0f).translationY(dp(30).toFloat()).setStartDelay(0).setDuration(260)
                .withEndAction { root.removeView(f) }.start()
        }
    }

    private fun setCleaned(on: Boolean) {
        val cl = currentCellLayout() ?: return
        cleaned = on
        showCleanFace(on)
        val h = root.height.toFloat()
        val ease = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
        val all = (0 until cl.childCount).map { cl.getChildAt(it) }
        all.filterIsInstance<CleanTile>().forEach { it.on = on }
        val kids = all.filter { it !is CleanTile }.sortedBy { it.top + it.left / 4 }
        // A different motion each time: drift, scatter, pop, sweep, sink or flip.
        var style = kotlin.random.Random.nextInt(6)
        if (style == lastFlyStyle) style = (style + 1 + kotlin.random.Random.nextInt(5)) % 6
        lastFlyStyle = style
        val w = root.width.toFloat()
        val cx = w / 2f; val cy = h / 2f
        fun awayState(v: View, i: Int): FloatArray {
            // translationX, translationY, rotation, rotationX, scale
            val vx = v.left + v.width / 2f - cx; val vy = v.top + v.height / 2f - cy
            return when (style) {
                0 -> floatArrayOf(vx * 0.25f, -h * (0.7f + (i % 3) * 0.12f), if (i % 2 == 0) -6f else 6f, 0f, 1f)
                1 -> floatArrayOf(vx * 1.6f + (if (vx < 0) -w * 0.3f else w * 0.3f), vy * 1.6f, vx / w * 30f, 0f, 0.6f)
                2 -> floatArrayOf(0f, 0f, 0f, 0f, 0.15f)
                3 -> floatArrayOf(if (vx < 0) -w * 0.9f else w * 0.9f, vy * 0.1f, if (vx < 0) -10f else 10f, 0f, 0.9f)
                4 -> floatArrayOf(vx * 0.1f, h * (0.75f + (i % 3) * 0.1f), if (i % 2 == 0) 14f else -14f, 0f, 0.95f)
                else -> floatArrayOf(0f, -dp(30).toFloat(), 0f, 90f, 0.9f)
            }
        }
        val outEase = when (style) {
            2 -> android.view.animation.AnticipateInterpolator(1.6f)
            4 -> android.view.animation.AccelerateInterpolator(1.6f)
            else -> ease
        }
        kids.forEachIndexed { i, v ->
            v.animate().cancel()
            v.cameraDistance = w * 8
            if (on) {
                val s = awayState(v, i)
                v.animate().translationX(s[0]).translationY(s[1]).rotation(s[2]).rotationX(s[3]).scaleX(s[4]).scaleY(s[4]).alpha(0f)
                    .setStartDelay((i * (if (style == 2) 40L else 28L)).coerceAtMost(500))
                    .setDuration(if (style == 2) 420 else 520).setInterpolator(outEase)
                    .withEndAction { v.visibility = View.INVISIBLE }.start()
            } else {
                if (v.visibility != View.VISIBLE) {
                    // Come back in this time's style.
                    val s = awayState(v, i)
                    v.translationX = s[0]; v.translationY = s[1]; v.rotation = s[2]; v.rotationX = s[3]; v.scaleX = s[4]; v.scaleY = s[4]
                    v.visibility = View.VISIBLE
                }
                v.animate().translationY(0f).translationX(0f).rotation(0f).rotationX(0f).scaleX(1f).scaleY(1f).alpha(restAlpha(v))
                    .setStartDelay(((kids.size - i) * 22L).coerceAtMost(420)).setDuration(if (style == 2) 520 else 560)
                    .setInterpolator(if (style == 2) android.view.animation.OvershootInterpolator(1.4f) else android.view.animation.DecelerateInterpolator(1.8f))
                    .withEndAction(null).start()
            }
        }
    }

    /** Finds an installed app by role: the default calendar / clock first, then by name. */
    private fun appMatching(kind: String): String? {
        val pm = packageManager
        val intent = when (kind) {
            "calendar" -> Intent(Intent.ACTION_VIEW).setData(android.net.Uri.parse("content://com.android.calendar/time"))
            else -> Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)
        }
        val pkg = pm.resolveActivity(intent, 0)?.activityInfo?.packageName
        return repo.apps.keys.firstOrNull { pkg != null && it.startsWith("$pkg/") }
            ?: repo.apps.keys.firstOrNull { repo.label(it).contains(kind, true) }
    }

    /** Short long-press menu: the main actions up top, everything you can add tucked into "Add…". */
    /**
     * The long-press menu, kept short like a phone maker's: Edit, Clean screen, Add…, Wallpaper,
     * Settings. Everything you can add sits in one grouped Add menu (Android widgets first).
     */
    private fun compactMenu(opts: List<Pair<String, () -> Unit>>, foldPos: Int = -1, cx: Int = -1, cy: Int = -1): List<Pair<String, () -> Unit>> {
        val widget = opts.firstOrNull { it.first == "Add widget" }?.let { opt("Widgets from apps…", it.second) }
        val others = opts.filter { it.first.startsWith("Add ") && it.first != "Add widget" && it.first != "Add Fold widget…" && it.first != "Add media player" }
            .map { (l, a) -> l.removePrefix("Add ").replaceFirstChar { it.uppercase() } to a }
        val out = mutableListOf<Pair<String, () -> Unit>>()
        opts.firstOrNull { it.first == "Edit layout" }?.let { out += opt("Edit home screen", it.second) }
        out += opt(if (cleaned) "Show widgets" else "Clean screen") { setCleaned(!cleaned) }
        val extras = listOfNotNull(widget) + others
        out += opt("Add…") { if (foldPos >= 0) foldWidgetMenu(foldPos, cx, cy, extras) else menu("Add", extras) }
        opts.firstOrNull { it.first == "Wallpaper…" }?.let { out += opt("Wallpaper", it.second) }
        out += opts.filter { it.first.startsWith("Remove") }
        out += opt("Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        return out
    }

    /**
     * Make or restyle a folder card: name, symbol, design, then the apps inside.
     * Editing an existing card keeps its apps and skips straight to the look.
     */
    private fun folderCardWizard(existing: Item?, done: (Item) -> Unit) {
        if (existing != null) {
            FolderDesigner.design(this, repo, existing.title ?: "Folder", existing.style, existing.apps, false) { name, style, _ ->
                existing.title = name
                existing.style = style
                done(existing)
            }
            return
        }
        FolderDesigner.design(this, repo, "", null, emptyList(), true) { name, style, apps ->
            val item = Item(Item.FOLDER, title = name)
            item.style = style
            item.apps.addAll(apps)
            done(item)
        }
    }

    /**
     * Email card settings: which account inside the app it follows (so two Outlook cards can show two
     * different inboxes), its name and its colour.
     */
    private fun mailCardMenu(sel: Item) {
        val parts = (sel.key ?: "com.microsoft.office.outlook").split('|')
        val pkg = parts[0]
        var acct = parts.getOrNull(1) ?: ""
        var open = parts.getOrNull(2) ?: ""
        fun store() { sel.key = listOf(pkg, acct, open).joinToString("|").trimEnd('|'); saveAndRefresh() }
        fun setAccount(a: String) { acct = a; store() }
        val seen = (MailStore.mails.filter { it.pkg == pkg }.map { it.account.trim() } +
            (Prefs.sp(this).getStringSet("mail_accounts_$pkg", emptySet()) ?: emptySet()))
            .filter { it.isNotBlank() }.distinct()
        menu("Email card", listOf(
            opt("Choose account…") {
                val opts = seen.map { a -> opt(a) { setAccount(a) } } +
                    opt("All accounts") { setAccount("") } +
                    opt("Type an address…") {
                        labelDialog(sel.key?.substringAfter('|', "") ?: "", "Account address") { setAccount(it.trim()) }
                    }
                if (seen.isEmpty()) toast("No ${repo.label(repo.apps.keys.firstOrNull { it.startsWith("$pkg/") } ?: pkg)} accounts seen yet; type the address instead")
                menu("Show emails for", opts)
            },
            opt("When tapped, open…") {
                // Outlook's own shortcuts (the ones on its icon's long-press menu), like AsWidget offers.
                val appK = repo.apps.keys.firstOrNull { it.startsWith("$pkg/") }
                val scs = appK?.let { repo.shortcuts(it) }.orEmpty().filter { it.isEnabled }
                menu("Open", scs.map { sc -> opt("${repo.label(appK!!)}: ${sc.shortLabel ?: sc.id}") { open = "sc:${sc.id}"; store() } } + listOf(
                    opt("The Outlook app") { open = ""; store() },
                    opt("Outlook on the web — personal (outlook.live.com)") { open = "web"; store() },
                    opt("Outlook on the web — work (office.com)") { open = "webwork"; store() },
                ))
            },
            opt("Rename…") { labelDialog(sel.title ?: "", "Card name") { sel.title = it; saveAndRefresh() } },
            opt("Colour…") {
                menu("Card colour", listOf(
                    opt("App colour") { sel.style = null; saveAndRefresh() },
                    opt("Red") { sel.style = "red"; saveAndRefresh() },
                    opt("Green") { sel.style = "green"; saveAndRefresh() },
                ))
            },
        ))
    }

    private fun labelDialog(current: String, title: String = "Section label", onSave: (String) -> Unit) =
        Ui.prompt(this, title, if (title == "Section label") "e.g. Social & Communication" else title, current, "Save") {
            onSave(it.trim().ifBlank { if (title == "Section label") "Section" else current })
        }

    private fun renameDialog(current: String, onSave: (String) -> Unit) =
        Ui.prompt(this, "Folder name", "Folder", current, "Save") { onSave(it.ifBlank { "Folder" }) }

    // ---------------------------------------------------------------- actions

    private fun addToHome(key: String) {
        val start = max(0, pager.currentItem - 1)
        val order = (start until home.pages.size) + (0 until start)
        for (p in order) {
            val spot = findSpot(p, FEED_SCALE, FEED_SCALE) ?: continue
            home.pages[p].add(Item.app(key).also { it.x = spot.first; it.y = spot.second; it.w = FEED_SCALE; it.h = FEED_SCALE })
            saveAndRefresh()
            panel.close()
            pager.setCurrentItem(p + 1, true)
            return
        }
        home.pages.add(mutableListOf(Item.app(key).also { it.w = FEED_SCALE; it.h = FEED_SCALE }))
        saveAndRefresh()
        panel.close()
        pager.setCurrentItem(lastPagePos(), true)
    }

    private fun placeApp(key: String, page: Int, cx: Int, cy: Int) {
        val p = home.pages.getOrNull(page) ?: return addToHome(key)
        if (fits(p, cx, cy, FEED_SCALE, FEED_SCALE, null)) {
            p.add(Item.app(key).also { it.x = cx; it.y = cy; it.w = FEED_SCALE; it.h = FEED_SCALE })
            saveAndRefresh()
        } else {
            addToHome(key)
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
            val feed = if (t.right) home.feed2 else home.feed
            val fc = feedCols()
            val cw = max(1, pager.width / fc)
            val fw = (if (info.targetCellWidth > 0) info.targetCellWidth * FEED_SCALE else ceil(info.minWidth.toFloat() / cw).toInt()).coerceIn(1, fc)
            val fh = (if (info.targetCellHeight > 0) info.targetCellHeight * FEED_SCALE else ceil(info.minHeight.toFloat() / cw).toInt()).coerceIn(1, 12 * FEED_SCALE)
            val spot = if (t.cx >= 0 && fits(feed, min(t.cx, fc - fw), t.cy, fw, fh, null, FEED_ROWS, fc)) {
                Pair(min(t.cx, fc - fw), t.cy)
            } else {
                findSpotIn(feed, fw, fh, FEED_ROWS, fc) ?: Pair(0, 0)
            }
            feed.add(Item(Item.WIDGET, widgetId = id, x = spot.first, y = spot.second, w = fw, h = fh))
            saveAndRefresh()
            pager.setCurrentItem(if (t.right) pagerCount() - 1 else 0, true)
            return
        }
        val (w, h) = spanFor(info)
        var page = t.page.coerceIn(0, home.pages.size - 1)
        val tx = min(max(t.cx, 0), hc - w)
        val ty = min(max(t.cy, 0), hr - h)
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
        val cw = max(1, pager.width / hc)
        val ch = max(1, pager.height / hr)
        val w = if (info.targetCellWidth > 0) info.targetCellWidth * FEED_SCALE else ceil(info.minWidth.toFloat() / cw).toInt()
        val h = if (info.targetCellHeight > 0) info.targetCellHeight * FEED_SCALE else ceil(info.minHeight.toFloat() / ch).toInt()
        return Pair(w.coerceIn(1, hc), h.coerceIn(1, hr))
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

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun loadBackground() {
        val f = if (Prefs.bool(this, "bing_enabled", true)) BingWallpaper.fileFor(this, profile) else null
        if (f == null) {
            wallpaperBmp = null
            frostedBmp = null
            bg.setBitmap(null)
            panel.setWallpaper(null)
            return
        }
        val target = resources.displayMetrics.heightPixels
        thread {
            val bmp = decodeSampled(f, target)
            val soft = frosted(bmp)
            runOnUiThread {
                if (!isDestroyed) {
                    wallpaperBmp = bmp
                    frostedBmp = soft
                    bg.setBitmap(bmp)
                    panel.setWallpaper(soft)
                }
            }
        }
    }

    // ---------------------------------------------------------------- Jarvis

    private fun setOrbThinking(on: Boolean) {
        when (val o = orb) {
            is JarvisOrbView -> o.setThinking(on)
            is OrbView -> o.thinking = on
        }
    }

    /** Tap does the chosen orb action; long-press does the other one. */
    private fun orbAction(primary: Boolean) {
        val prefClaude = Prefs.sp(this).getString("orb_action", "jarvis") == "claude"
        if (prefClaude == primary) openClaude() else toggleJarvis()
    }

    private fun openClaude() {
        closeJarvis()
        val link = Prefs.sp(this).getString("claude_link", "")?.trim().orEmpty()
        if (link.startsWith("http")) {
            val uri = Uri.parse(link)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(CLAUDE_PKG))
                return
            } catch (_: Exception) {
            }
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
                return
            } catch (_: Exception) {
            }
        }
        val i = packageManager.getLaunchIntentForPackage(CLAUDE_PKG)
        if (i != null) {
            startActivity(i)
        } else {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$CLAUDE_PKG")))
            } catch (e: Exception) {
                toast("Install the Claude app from the Play Store first")
            }
        }
    }

    private fun toggleJarvis() {
        if (jarvis != null) closeJarvis() else openJarvis()
    }

    private fun openJarvis() {
        if (jarvis != null) return
        panel.close()
        val p = JarvisPanel(this, onSend = { askJarvis(it) }, onClose = { closeJarvis() })
        jarvis = p
        root.addView(p, FrameLayout.LayoutParams(MATCH, dp(420), Gravity.BOTTOM).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        layoutJarvis()
        if (history.isEmpty()) history.add(false to JarvisBrain.greeting(this))
        history.forEach { (user, text) -> p.addMessage(text, user) }
        p.setStatus(if (HomeAssistant.configured(this)) "Connected to Home Assistant" else "Home Assistant not set up")
        scope.launch {
            val nano = withContext(Dispatchers.IO) { NanoBrain.status() }
            val ha = if (HomeAssistant.configured(this@LauncherActivity)) "Home Assistant" else "Home Assistant not set up"
            val ai = when (nano) {
                "ready" -> "On-device AI"
                "downloading" -> "On-device AI downloading"
                else -> "Basic mode"
            }
            jarvis?.setStatus("$ai · $ha")
        }
        p.focusInput()
    }

    private fun closeJarvis() {
        val p = jarvis ?: return
        jarvis = null
        p.hideKeyboard()
        root.removeView(p)
        setOrbThinking(false)
    }

    private fun layoutJarvis() {
        val p = jarvis ?: return
        val lp = p.layoutParams as FrameLayout.LayoutParams
        val dockTop = if (dock.height > 0) dock.height else dockH
        val bottom = max(imeBottom, dockTop) + dp(8)
        lp.bottomMargin = bottom
        val avail = root.height - topInset - dp(16) - bottom
        lp.height = if (avail > 0) min(dp(460), avail).coerceAtLeast(dp(180)) else dp(420)
        p.layoutParams = lp
    }

    private fun askJarvis(text: String) {
        val p = jarvis ?: return
        if (text.equals("new conversation", true) || text.equals("reset", true)) {
            HomeAssistant.resetConversation()
        }
        history.add(true to text)
        p.addMessage(text, true)
        p.setThinking(true)
        setOrbThinking(true)
        val app = applicationContext
        scope.launch {
            val reply = try {
                withContext(Dispatchers.IO) { JarvisBrain.respond(app, text) }
            } catch (e: Exception) {
                "Something went wrong on my end. Please try again."
            }
            history.add(false to reply)
            setOrbThinking(false)
            jarvis?.setThinking(false)
            jarvis?.addMessage(reply, false)
        }
    }

    // ---------------------------------------------------------------- GestureFrame.Callback

    override fun canIntercept() =
        !panel.isOpen() && isHomePage(pager.currentItem) && resizeFrame == null && drag == null && jarvis == null &&
            folderOverlay == null && mediaSheet == null

    override fun onOutsideTap(y: Float): Boolean {
        if (folderOverlay != null || mediaSheet != null) return false
        val j = jarvis
        if (j != null) {
            val r = viewRect(j)
            val o = orb?.let { viewRect(it) }
            if (!r.contains(root.lastX.toInt(), y.toInt()) && (o == null || !o.contains(root.lastX.toInt(), y.toInt()))) {
                closeJarvis()
                return true
            }
            return false
        }
        if (panel.isOpen() && y < panel.translationY) {
            panel.close()
            return true
        }
        return false
    }

    override fun onSwipeDown() = expandNotifications()

    private val hideBarsRunnable = Runnable { applyStatusBar() }

    override fun onQuickTap(x: Float, y: Float) {
        if (y > max(topInset, dp(24)) + dp(10)) return
        if (!Prefs.bool(this, "hide_status_bar", true)) return
        window.insetsController?.show(WindowInsets.Type.statusBars())
        handler.removeCallbacks(hideBarsRunnable)
        handler.postDelayed(hideBarsRunnable, 4000)
    }
    override fun onDragStart() = panel.startDrag()
    override fun onDrag(dy: Float) = panel.dragBy(dy)
    override fun onDragEnd(vy: Float) = panel.release(vy)

    // ---------------------------------------------------------------- DrawerPanel.Host

    override fun dockHeight() = dock.height

    override fun onPanelMoved(t: Float, trayOffset: Float, h: Float) {
        // The dock rides up with the sheet, revealing the tray underneath it.
        val openness = if (h > 0f) (1f - t / h).coerceIn(0f, 1f) else 0f
        // The clean screen sits under the drawer and fades out as the drawer comes up.
        listOfNotNull(cleanFace, cleanGear).forEach { f ->
            if (openness > 0.001f || f.visibility == View.INVISIBLE) {
                f.alpha = (1f - openness * 2.2f).coerceIn(0f, 1f)
                f.visibility = if (f.alpha <= 0.01f) View.INVISIBLE else View.VISIBLE
            }
        }
        if (dockSide == "none") return
        if (sideDock) {
            // Side dock stays put and fades only while the drawer sheet is actually coming up.
            dock.translationY = 0f
            dock.alpha = (1f - openness * 3f).coerceIn(0f, 1f)
            dock.visibility = if (dock.alpha <= 0.01f) View.INVISIBLE else View.VISIBLE
            return
        }
        dock.translationY = min(0f, panel.dockTopFor(t) - dock.top)
        // Pill mode: once the pill starts growing, the dock's own pill outline hands over to it.
        if (canvasMode) dock.background?.alpha = ((1f - openness * 12f).coerceIn(0f, 1f) * 255).toInt()
        val a = if (trayOffset > 0f) (t / trayOffset).coerceIn(0f, 1f) else 1f
        dock.alpha = a
        dock.visibility = if (a <= 0.01f) View.INVISIBLE else View.VISIBLE
        val homeAlpha = if (t >= trayOffset) 1f else a
        pager.alpha = homeAlpha
        dots.alpha = homeAlpha
    }

    override fun onAppLongPress(key: String, v: View, fromTray: Boolean) {
        startDrag(v, if (fromTray) DragSrc.TRAY else DragSrc.DRAWER, null, key, -1)
        val title = if (key.startsWith(Store.FOLDER_PREFIX)) {
            drawer.folders[key.removePrefix(Store.FOLDER_PREFIX)]?.title
        } else if (key.startsWith(Store.TRAY_FOLDER_PREFIX)) {
            drawer.trayFolders[key.removePrefix(Store.TRAY_FOLDER_PREFIX)]?.title
        } else {
            repo.label(key)
        }
        showPopup(viewRect(v), title, drawerAppOptions(key, fromTray))
    }

    override fun onTrayEmptyLongPress() {
        pickApp { k -> if (!drawer.tray.contains(k)) drawer.tray.add(k); saveDrawer() }
    }

    override fun launch(key: String, v: View) = repo.launch(key, v)

    override fun bindBadge(v: IconView, keys: List<String>) = Badges.bind(v, keys)

    companion object {
        private const val ZONE_IDLE = 0xE61A1E25.toInt()
        private const val ZONE_HOT = 0xF2E5484D.toInt()
        private const val CLAUDE_PKG = "com.anthropic.claude"
        private const val FEED_SCALE = 3
        private const val REQ_PERM = 301
        private const val FEED_ROWS = 80 * FEED_SCALE
        private const val REQ_PHOTO = 201
    }
}


/** Sideways scroller for the widget strip that can stop at the last widget. */
class StripScroll(ctx: android.content.Context) : android.widget.HorizontalScrollView(ctx) {
    var limit: () -> Int = { Int.MAX_VALUE }

    override fun scrollTo(x: Int, y: Int) = super.scrollTo(x.coerceIn(0, max(0, limit())), y)

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) =
        super.onOverScrolled(scrollX.coerceIn(0, max(0, limit())), scrollY, clampedX, clampedY)
}
