package com.ranturk.foldlauncher

import android.app.WallpaperManager
import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.math.min

object BingWallpaper {
    const val API = "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=2&mkt=en-US"

    fun file(c: Context, idx: Int, portrait: Boolean = false) =
        File(c.filesDir, if (portrait) "bing_${idx}_p.jpg" else "bing_$idx.jpg")

    fun customFile(c: Context, profile: String) = File(c.filesDir, "custom_$profile.jpg")

    /**
     * The wallpaper for a screen: your own photo if you picked one; otherwise Bing's image.
     * The tall cover screen gets Bing's portrait version so it isn't cut down to a sliver.
     */
    fun fileFor(c: Context, profile: String): File? {
        if (Prefs.sp(c).getString("wp_source_$profile", "bing") == "photo") {
            customFile(c, profile).takeIf { it.exists() }?.let { return it }
        }
        val idx = if (profile == Prefs.COVER && Prefs.bool(c, "bing_different", false)) 1 else 0
        val options = if (profile == Prefs.COVER) {
            listOf(file(c, idx, true), file(c, idx), file(c, 0, true), file(c, 0))
        } else {
            listOf(file(c, idx), file(c, 0))
        }
        return options.firstOrNull { it.exists() }
    }

    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(c: Context) {
        val wm = WorkManager.getInstance(c)
        if (!Prefs.bool(c, "bing_enabled", true)) {
            wm.cancelUniqueWork("bing")
            return
        }
        wm.enqueueUniquePeriodicWork(
            "bing", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BingWorker>(6, TimeUnit.HOURS).setConstraints(constraints()).build(),
        )
        if (!file(c, 0).exists()) runNow(c)
    }

    fun runNow(c: Context) {
        WorkManager.getInstance(c).enqueueUniqueWork(
            "bing_now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BingWorker>()
                .setConstraints(constraints())
                .setInputData(workDataOf("force" to true))
                .build(),
        )
    }
}

class BingWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val c = applicationContext
        val sp = Prefs.sp(c)
        val force = inputData.getBoolean("force", false)
        val source = sp.getString("wp_daily_source", "bing") ?: "bing"
        return try {
            val key = when (source) {
                "wikimedia" -> fetchWikimedia(c, force)
                "nasa" -> try { fetchNasa(c, force) } catch (e: Exception) {
                    // Remember why, so Settings can say NASA didn't answer today.
                    sp.edit().putLong("nasa_failed", System.currentTimeMillis()).apply(); null
                } ?: if (unchangedNasa(c)) null else fetchBing(c, force)
                else -> fetchBing(c, force)
            } ?: return Result.success()
            if (Prefs.bool(c, "bing_lock", true)) {
                try {
                    val lock = BingWallpaper.file(c, 0, true).takeIf { it.exists() } ?: BingWallpaper.file(c, 0)
                    FileInputStream(lock).use {
                        WallpaperManager.getInstance(c).setStream(it, null, true, WallpaperManager.FLAG_LOCK)
                    }
                } catch (_: Exception) {
                }
            }
            sp.edit().putString("wp_key", key).putLong("bing_updated", System.currentTimeMillis()).apply()
            Result.success()
        } catch (e: IOException) {
            Result.retry()
        } catch (e: Exception) {
            Result.failure()
        }
    }

    private fun unchangedNasa(c: Context) = Prefs.sp(c).getString("wp_key", null) == "nasa-${today()}"

    private fun today() = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())

    private fun unchanged(c: Context, key: String, force: Boolean) =
        !force && key == Prefs.sp(c).getString("wp_key", null) && BingWallpaper.file(c, 0).exists()

    /** One image for every screen (no portrait version): clear the old portrait and "yesterday" copies. */
    private fun singleImage(c: Context) {
        BingWallpaper.file(c, 0, true).delete()
        BingWallpaper.file(c, 1).delete()
        BingWallpaper.file(c, 1, true).delete()
    }

    /** Returns the new image's key, or null if today's image is already saved. */
    private fun fetchBing(c: Context, force: Boolean): String? {
        val images = JSONObject(get(BingWallpaper.API)).getJSONArray("images")
        val key = "bing-" + images.getJSONObject(0).optString("startdate")
        if (unchanged(c, key, force)) return null
        for (i in 0 until min(2, images.length())) {
            val base = images.getJSONObject(i).getString("urlbase")
            download(
                listOf("https://www.bing.com${base}_UHD.jpg", "https://www.bing.com${base}_1920x1080.jpg"),
                BingWallpaper.file(c, i),
            )
            try {
                download(listOf("https://www.bing.com${base}_1080x1920.jpg"), BingWallpaper.file(c, i, true))
            } catch (_: IOException) {
            }
        }
        return key
    }

    /** Wikimedia Commons picture of the day. */
    private fun fetchWikimedia(c: Context, force: Boolean): String? {
        val d = today()
        val key = "wiki-$d"
        if (unchanged(c, key, force)) return null
        val url = "https://api.wikimedia.org/feed/v1/wikipedia/en/featured/${d.substring(0, 4)}/${d.substring(4, 6)}/${d.substring(6)}"
        val img = JSONObject(get(url)).optJSONObject("image") ?: throw IOException("No picture today")
        val original = img.optJSONObject("image")?.optString("source").orEmpty()
        val thumb = img.optJSONObject("thumbnail")?.optString("source").orEmpty()
        val big = if (thumb.contains("px-")) thumb.replace(Regex("/\\d+px-"), "/2560px-") else ""
        download(listOf(big, original).filter { it.startsWith("http") }, BingWallpaper.file(c, 0))
        singleImage(c)
        return key
    }

    /**
     * NASA Astronomy Picture of the Day. APOD moved to science.nasa.gov in late 2026 and the old
     * api.nasa.gov service stopped answering reliably, so we read the new site's feed first and only
     * then try the old API. Video days are skipped (we use the newest real picture). If both fail,
     * Bing fills in for the day.
     */
    private fun fetchNasa(c: Context, force: Boolean): String? {
        val key = "nasa-${today()}"
        if (unchanged(c, key, force)) return null
        val urls = try { nasaFromFeed() } catch (e: Exception) { emptyList() }.ifEmpty { nasaFromApi() }
        if (urls.isEmpty()) throw IOException("No NASA picture found")
        download(urls, BingWallpaper.file(c, 0))
        singleImage(c)
        return key
    }

    /** science.nasa.gov/feed/apod-basic: each item carries its picture in <apod:hdurl>. */
    private fun nasaFromFeed(): List<String> {
        val xml = get("https://science.nasa.gov/feed/apod-basic/")
        val pics = Regex("<apod:hdurl>\\s*(?:<!\\[CDATA\\[)?\\s*(https?://[^<\\]\\s]+)").findAll(xml)
            .map { it.groupValues[1].replace("&amp;", "&") }
            // Video days only have a small first-frame still; skip those.
            .filter { !it.contains("first_frame", true) && !it.contains(".mp4", true) && !it.contains(".gif", true) }
            .toList()
        val best = pics.firstOrNull() ?: return emptyList()
        // Ask NASA's image service for a size that's sharp on the Fold without being huge.
        val big = best.replace(Regex("w=\\d+&h=\\d+"), "w=2560&h=2560")
        return listOf(big, best).distinct()
    }

    private fun nasaFromApi(): List<String> {
        val start = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date(System.currentTimeMillis() - 8L * 24 * 3600_000))
        val arr = org.json.JSONArray(get("https://api.nasa.gov/planetary/apod?api_key=DEMO_KEY&thumbs=true&start_date=$start"))
        val o = (arr.length() - 1 downTo 0).map { arr.getJSONObject(it) }.firstOrNull { it.optString("media_type") == "image" }
            ?: return emptyList()
        // The regular-size picture first: the "HD" one can be enormous.
        return listOf(o.optString("url"), o.optString("hdurl")).filter { it.startsWith("http") }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "FoldLauncher/1.0 (personal Android launcher)")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun download(urls: List<String>, dest: File) {
        for (u in urls) {
            try {
                val conn = URL(u).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "FoldLauncher/1.0 (personal Android launcher)")
                if (conn.responseCode != 200) continue
                val tmp = File(dest.path + ".tmp")
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (tmp.length() > 0 && tmp.renameTo(dest)) return
            } catch (_: IOException) {
            }
        }
        throw IOException("Couldn't download wallpaper")
    }
}
