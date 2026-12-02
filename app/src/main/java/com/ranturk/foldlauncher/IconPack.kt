package com.ranturk.foldlauncher

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** Loads icon packs in the common ADW/Nova format (appfilter.xml). */
object IconPack {
    private val ACTIONS = listOf(
        "org.adw.launcher.THEMES",
        "com.novalauncher.THEME",
        "com.gau.go.launcherex.theme",
        "com.anddoes.launcher.THEME",
        "com.teslacoilsw.launcher.THEME",
    )

    private var loadedPkg: String? = null
    private var res: Resources? = null
    private val map = HashMap<String, String>()
    private var backs = emptyList<String>()
    private var scale = 1f

    /** Installed icon packs: package name to label. */
    fun installed(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        val seen = LinkedHashMap<String, String>()
        for (a in ACTIONS) {
            @Suppress("DEPRECATION")
            val list = pm.queryIntentActivities(Intent(a), PackageManager.GET_META_DATA)
            for (ri in list) {
                val pkg = ri.activityInfo.packageName
                if (!seen.containsKey(pkg)) seen[pkg] = ri.loadLabel(pm).toString()
            }
        }
        return seen.entries.map { it.key to it.value }.sortedBy { it.second.lowercase() }
    }

    fun reset() {
        loadedPkg = null
        res = null
        map.clear()
        backs = emptyList()
        scale = 1f
    }

    private fun ensure(c: Context): Boolean {
        val pkg = Prefs.sp(c).getString("icon_pack", "") ?: ""
        if (pkg.isEmpty()) {
            if (loadedPkg != null) reset()
            return false
        }
        if (pkg == loadedPkg) return res != null
        reset()
        loadedPkg = pkg
        try {
            val r = c.packageManager.getResourcesForApplication(pkg)
            res = r
            parse(r, pkg, c)
        } catch (e: Exception) {
            res = null
        }
        return res != null
    }

    @SuppressLint("DiscouragedApi")
    private fun parse(r: Resources, pkg: String, c: Context) {
        val parser: XmlPullParser = run {
            val id = r.getIdentifier("appfilter", "xml", pkg)
            if (id != 0) {
                r.getXml(id)
            } else {
                val f = XmlPullParserFactory.newInstance().newPullParser()
                val stream = c.packageManager.getResourcesForApplication(pkg).assets.open("appfilter.xml")
                f.setInput(stream, "utf-8")
                f
            }
        }
        val b = ArrayList<String>()
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "item" -> {
                        val comp = parser.getAttributeValue(null, "component")
                        val drawable = parser.getAttributeValue(null, "drawable")
                        if (comp != null && drawable != null) {
                            val inner = comp.removePrefix("ComponentInfo{").removeSuffix("}")
                            ComponentName.unflattenFromString(inner)?.let { map[it.flattenToString()] = drawable }
                        }
                    }
                    "iconback" -> for (i in 0 until parser.attributeCount) b.add(parser.getAttributeValue(i))
                    "scale" -> scale = parser.getAttributeValue(null, "factor")?.toFloatOrNull() ?: 1f
                }
            }
            ev = parser.next()
        }
        backs = b
    }

    @SuppressLint("DiscouragedApi", "UseCompatLoadingForDrawables")
    private fun drawable(name: String): Drawable? {
        val r = res ?: return null
        val id = r.getIdentifier(name, "drawable", loadedPkg)
        if (id == 0) return null
        return try {
            r.getDrawable(id, null)
        } catch (e: Exception) {
            null
        }
    }

    /** The pack's icon for this app, or the original icon on the pack's background, or null without a pack. */
    fun iconFor(c: Context, cn: ComponentName, original: Drawable?): Drawable? {
        if (!ensure(c)) return null
        map[cn.flattenToString()]?.let { name -> drawable(name)?.let { return it } }
        if (backs.isEmpty() || original == null) return null
        val back = drawable(backs[(cn.hashCode() and 0x7fffffff) % backs.size]) ?: return null
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        back.setBounds(0, 0, size, size)
        back.draw(canvas)
        val s = (size * scale).toInt()
        val off = (size - s) / 2
        original.setBounds(off, off, off + s, off + s)
        original.draw(canvas)
        return BitmapDrawable(c.resources, bmp)
    }
}
