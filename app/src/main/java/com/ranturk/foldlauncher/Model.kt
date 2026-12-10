package com.ranturk.foldlauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One thing on a home screen, in the dock, or on the widget screen. */
class Item(
    var type: String,
    var key: String? = null,
    var widgetId: Int = -1,
    var title: String? = null,
    val apps: MutableList<String> = mutableListOf(),
    var x: Int = 0,
    var y: Int = 0,
    var w: Int = 1,
    var h: Int = 1,
    var style: String? = null,
    /** See-through-ness for this item, 15–100; -1 follows the home screen setting. */
    var alpha: Int = -1,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        key?.let { put("key", it) }
        put("widgetId", widgetId)
        title?.let { put("title", it) }
        put("apps", JSONArray().apply { apps.forEach { put(it) } })
        put("x", x); put("y", y); put("w", w); put("h", h)
        style?.let { put("style", it) }
        if (alpha >= 0) put("alpha", alpha)
    }

    companion object {
        const val APP = "app"
        const val FOLDER = "folder"
        const val WIDGET = "widget"
        const val JARVIS = "jarvis"
        const val MEDIA = "media"
        const val INBOX = "inbox"
        const val CALENDAR = "calendar"
        const val WEATHER = "weather"
        const val HA = "ha"
        const val LABEL = "label"
        const val LIVE = "live"
        const val VPN = "vpn"
        const val FLASH = "flash"
        const val ALARM = "alarm"
        const val SHORTCUT = "shortcut"
        const val LOGO = "logo"
        const val HALIGHTS = "halights"
        const val BRIGHT = "bright"
        const val HAHOME = "hahome"
        const val VOLUME = "volume"
        const val WIFI = "wifi"
        const val BT = "bt"
        const val AUTOBLOCK = "autoblock"
        const val BILLS = "bills"
        const val FLIPCLOCK = "flipclock"
        const val DESKCAL = "deskcal"
        const val CLEAN = "clean"
        const val MAIL = "mail"
        val CARDS = setOf(WIDGET, MEDIA, INBOX, CALENDAR, WEATHER, HA, HALIGHTS, BILLS)

        fun app(key: String) = Item(APP, key = key)

        fun fromJson(o: JSONObject): Item {
            val list = mutableListOf<String>()
            o.optJSONArray("apps")?.let { a -> for (i in 0 until a.length()) list.add(a.getString(i)) }
            return Item(
                type = o.getString("type"),
                key = if (o.has("key")) o.getString("key") else null,
                widgetId = o.optInt("widgetId", -1),
                title = if (o.has("title")) o.getString("title") else null,
                apps = list,
                x = o.optInt("x"), y = o.optInt("y"), w = o.optInt("w", 1), h = o.optInt("h", 1),
                style = if (o.has("style")) o.getString("style") else null,
                alpha = o.optInt("alpha", -1),
            )
        }
    }
}

class HomeLayout(
    val pages: MutableList<MutableList<Item>> = mutableListOf(),
    val dock: MutableList<Item?> = mutableListOf(),
    val feed: MutableList<Item> = mutableListOf(),
    val feed2: MutableList<Item> = mutableListOf(),
)

/** Saves layouts as JSON files. Cover and inner screens each get their own home layout. */
object Store {
    class DrawerFolder(var title: String, val apps: MutableList<String>)

    class DrawerData(
        val order: MutableList<String>,
        val hidden: MutableSet<String>,
        val tray: MutableList<String>,
        val folders: MutableMap<String, DrawerFolder> = LinkedHashMap(),
        val trayFolders: MutableMap<String, DrawerFolder> = LinkedHashMap(),
    )

    const val FOLDER_PREFIX = "folder:"
    const val TRAY_FOLDER_PREFIX = "tfolder:"

    private fun folderMap(o: JSONObject?): LinkedHashMap<String, DrawerFolder> {
        val out = LinkedHashMap<String, DrawerFolder>()
        if (o != null) for (id in o.keys()) {
            val fo = o.getJSONObject(id)
            out[id] = DrawerFolder(fo.optString("title", "Folder"), strings(fo.optJSONArray("apps")))
        }
        return out
    }

    private fun folderJson(m: Map<String, DrawerFolder>) = JSONObject().apply {
        m.forEach { (id, f) ->
            put(id, JSONObject().apply {
                put("title", f.title)
                put("apps", JSONArray().apply { f.apps.forEach { put(it) } })
            })
        }
    }

    private fun file(c: Context, name: String) = File(c.filesDir, name)

    private fun read(c: Context, name: String): JSONObject? = try {
        val f = file(c, name)
        if (f.exists()) JSONObject(f.readText()) else null
    } catch (e: Exception) {
        null
    }

    private fun write(c: Context, name: String, o: JSONObject) {
        val tmp = file(c, "$name.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file(c, name))
    }

    private fun strings(a: JSONArray?): MutableList<String> {
        val out = mutableListOf<String>()
        if (a != null) for (i in 0 until a.length()) out.add(a.getString(i))
        return out
    }

    private fun items(a: JSONArray?): MutableList<Item> {
        val out = mutableListOf<Item>()
        if (a != null) for (i in 0 until a.length()) out.add(Item.fromJson(a.getJSONObject(i)))
        return out
    }

    private fun homeName(profile: String) = "home_$profile.json"

    fun hasHome(c: Context, profile: String) = file(c, homeName(profile)).exists()

    fun loadHome(c: Context, profile: String): HomeLayout {
        val o = read(c, homeName(profile)) ?: return HomeLayout()
        val pages = mutableListOf<MutableList<Item>>()
        o.optJSONArray("pages")?.let { a -> for (i in 0 until a.length()) pages.add(items(a.optJSONArray(i))) }
        val dock = mutableListOf<Item?>()
        o.optJSONArray("dock")?.let { a ->
            for (i in 0 until a.length()) dock.add(if (a.isNull(i)) null else Item.fromJson(a.getJSONObject(i)))
        }
        return HomeLayout(pages, dock, items(o.optJSONArray("feed")), items(o.optJSONArray("feed2")))
    }

    fun saveHome(c: Context, profile: String, l: HomeLayout) {
        val o = JSONObject()
        o.put("pages", JSONArray().apply {
            l.pages.forEach { p -> put(JSONArray().apply { p.forEach { put(it.toJson()) } }) }
        })
        o.put("dock", JSONArray().apply { l.dock.forEach { put(it?.toJson() ?: JSONObject.NULL) } })
        o.put("feed", JSONArray().apply { l.feed.forEach { put(it.toJson()) } })
        o.put("feed2", JSONArray().apply { l.feed2.forEach { put(it.toJson()) } })
        write(c, homeName(profile), o)
    }

    fun loadDrawer(c: Context): DrawerData {
        val o = read(c, "drawer.json")
        return DrawerData(
            strings(o?.optJSONArray("order")),
            strings(o?.optJSONArray("hidden")).toMutableSet(),
            strings(o?.optJSONArray("tray")),
            folderMap(o?.optJSONObject("folders")),
            folderMap(o?.optJSONObject("trayFolders")),
        )
    }

    fun saveDrawer(c: Context, d: DrawerData) {
        val o = JSONObject()
        o.put("order", JSONArray().apply { d.order.forEach { put(it) } })
        o.put("hidden", JSONArray().apply { d.hidden.forEach { put(it) } })
        o.put("tray", JSONArray().apply { d.tray.forEach { put(it) } })
        o.put("folders", folderJson(d.folders))
        o.put("trayFolders", folderJson(d.trayFolders))
        write(c, "drawer.json", o)
    }
}
