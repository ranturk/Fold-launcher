package com.ranturk.foldlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Checks GitHub for a newer build and offers to download it. */
object UpdateChecker {
    private const val INTERVAL = 12 * 60 * 60 * 1000L

    fun maybeCheck(a: Activity) {
        if (!Prefs.bool(a, "update_check", true)) return
        val sp = Prefs.sp(a)
        val now = System.currentTimeMillis()
        if (now - sp.getLong("last_update_check", 0L) < INTERVAL) return
        sp.edit().putLong("last_update_check", now).apply()
        check(a, false)
    }

    fun check(a: Activity, manual: Boolean) {
        thread {
            try {
                val conn = URL("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
                    .openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val latest = o.optString("tag_name").removePrefix("v").toIntOrNull() ?: 0
                val assets = o.optJSONArray("assets")
                val url = if (assets != null && assets.length() > 0) {
                    assets.getJSONObject(0).optString("browser_download_url")
                } else {
                    o.optString("html_url")
                }
                a.runOnUiThread {
                    if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                    if (latest > BuildConfig.VERSION_CODE) {
                        AlertDialog.Builder(a)
                            .setTitle("Update available")
                            .setMessage("Build $latest is ready. You have build ${BuildConfig.VERSION_CODE}.")
                            .setPositiveButton("Download") { _, _ ->
                                a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                            .setNegativeButton("Later", null)
                            .show()
                    } else if (manual) {
                        Toast.makeText(a, "You're on the latest build", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                if (manual) a.runOnUiThread {
                    Toast.makeText(a, "Couldn't check for updates", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
