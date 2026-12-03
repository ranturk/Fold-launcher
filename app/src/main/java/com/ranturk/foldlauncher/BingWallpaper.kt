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
        return try {
            val images = JSONObject(get(BingWallpaper.API)).getJSONArray("images")
            val sp = Prefs.sp(c)
            val date = images.getJSONObject(0).optString("startdate")
            val force = inputData.getBoolean("force", false)
            if (!force && date == sp.getString("bing_date", null) && BingWallpaper.file(c, 0).exists()) {
                return Result.success()
            }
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
            if (Prefs.bool(c, "bing_lock", true)) {
                try {
                    val lock = BingWallpaper.file(c, 0, true).takeIf { it.exists() } ?: BingWallpaper.file(c, 0)
                    FileInputStream(lock).use {
                        WallpaperManager.getInstance(c).setStream(it, null, true, WallpaperManager.FLAG_LOCK)
                    }
                } catch (_: Exception) {
                }
            }
            sp.edit().putString("bing_date", date).putLong("bing_updated", System.currentTimeMillis()).apply()
            Result.success()
        } catch (e: IOException) {
            Result.retry()
        } catch (e: Exception) {
            Result.failure()
        }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun download(urls: List<String>, dest: File) {
        for (u in urls) {
            try {
                val conn = URL(u).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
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
