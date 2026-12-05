package com.ranturk.foldlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.view.View
import android.widget.Toast

class AppEntry(
    val key: String,
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    val info: LauncherActivityInfo,
)

/** Keeps the list of installed apps up to date and launches them. */
class AppRepository(private val ctx: Context) {
    private val launcherApps = ctx.getSystemService(LauncherApps::class.java)!!
    private val userManager = ctx.getSystemService(UserManager::class.java)!!
    private val handler = Handler(Looper.getMainLooper())
    private val iconCache = HashMap<String, Drawable.ConstantState>()
    private val listeners = mutableListOf<() -> Unit>()

    var apps: Map<String, AppEntry> = emptyMap()
        private set

    init {
        reload()
        launcherApps.registerCallback(object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(packageName)
            override fun onPackageAdded(packageName: String, user: UserHandle) = changed(packageName)
            override fun onPackageChanged(packageName: String, user: UserHandle) = changed(packageName)
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                packageNames.forEach { changed(it) }
            }
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                packageNames.forEach { changed(it) }
            }
        }, handler)
    }

    private fun changed(pkg: String) {
        iconCache.keys.removeAll { it.startsWith("$pkg/") }
        reload()
        listeners.toList().forEach { it() }
    }

    fun clearIcons() = iconCache.clear()

    fun reload() {
        val map = LinkedHashMap<String, AppEntry>()
        for (u in userManager.userProfiles) {
            for (info in launcherApps.getActivityList(null, u)) {
                val k = keyOf(info.componentName, u)
                map[k] = AppEntry(k, info.label.toString(), info.componentName, u, info)
            }
        }
        apps = map
    }

    fun keyOf(cn: ComponentName, u: UserHandle) = cn.flattenToShortString() + "#" + userManager.getSerialNumberForUser(u)

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** A fresh copy of the app's icon, safe to use in one view. */
    fun icon(key: String): Drawable? {
        val e = apps[key] ?: return null
        val cs = iconCache[key] ?: run {
            val base = e.info.getBadgedIcon(0)
            (IconPack.iconFor(ctx, e.component, base) ?: base)?.constantState
        }?.also { iconCache[key] = it }
        return cs?.newDrawable(ctx.resources)?.mutate() ?: e.info.getBadgedIcon(0)
    }

    /** The app's full adaptive icon (background + foreground layers), if it has one. */
    fun adaptive(key: String): android.graphics.drawable.AdaptiveIconDrawable? {
        val e = apps[key] ?: return null
        return try { e.info.getIcon(0) as? android.graphics.drawable.AdaptiveIconDrawable } catch (t: Throwable) { null }
    }

    /** The app's one-colour "themed icon" glyph (Android 13+), tinted white, or null if it has none. */
    fun mono(key: String): Drawable? {
        if (android.os.Build.VERSION.SDK_INT < 33) return null
        val e = apps[key] ?: return null
        return try {
            val d = e.info.getIcon(0) as? android.graphics.drawable.AdaptiveIconDrawable ?: return null
            d.monochrome?.mutate()?.apply { setTint(android.graphics.Color.WHITE) }
        } catch (t: Throwable) {
            null
        }
    }

    fun label(key: String) = apps[key]?.label ?: ""

    fun sortedKeys(): List<String> = apps.values.sortedBy { it.label.lowercase() }.map { it.key }

    fun findByPackage(pkg: String): String? = apps.values.firstOrNull { it.component.packageName == pkg }?.key

    fun launch(key: String, v: View?) {
        val e = apps[key] ?: return
        val bounds = v?.let {
            val loc = IntArray(2)
            it.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + it.width, loc[1] + it.height)
        }
        try {
            launcherApps.startMainActivity(e.component, e.user, bounds, null)
        } catch (ex: Exception) {
            Toast.makeText(ctx, "Couldn't open ${e.label}", Toast.LENGTH_SHORT).show()
        }
    }

    fun appInfo(key: String) {
        val e = apps[key] ?: return
        try {
            launcherApps.startAppDetailsActivity(e.component, e.user, null, null)
        } catch (_: Exception) {
        }
    }

    fun uninstallIntent(key: String): Intent? = apps[key]?.let {
        Intent(Intent.ACTION_DELETE, Uri.parse("package:${it.component.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun shortcuts(key: String): List<ShortcutInfo> {
        val e = apps[key] ?: return emptyList()
        return try {
            if (!launcherApps.hasShortcutHostPermission()) return emptyList()
            val q = LauncherApps.ShortcutQuery()
                .setPackage(e.component.packageName)
                .setActivity(e.component)
                .setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                )
            launcherApps.getShortcuts(q, e.user) ?: emptyList()
        } catch (ex: Exception) {
            emptyList()
        }
    }

    fun startShortcut(s: ShortcutInfo) {
        try {
            launcherApps.startShortcut(s, null, null)
        } catch (_: Exception) {
        }
    }
}
