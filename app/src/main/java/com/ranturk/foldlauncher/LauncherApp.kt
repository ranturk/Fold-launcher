package com.ranturk.foldlauncher

import android.app.Application
import androidx.preference.PreferenceManager

class LauncherApp : Application() {
    lateinit var apps: AppRepository
        private set
    lateinit var widgetHost: LauncherWidgetHost
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        PreferenceManager.setDefaultValues(this, R.xml.preferences, false)
        val sp = Prefs.sp(this)
        if (!sp.getBoolean("migrated_v15", false)) {
            // Jarvis moves out of the dock (he can be placed as a home-screen item); a 7th app fills his spot.
            val e = sp.edit().putBoolean("orb_in_dock", false).putBoolean("migrated_v15", true)
            if (sp.getString("dock_count", "6") == "6") e.putString("dock_count", "7")
            e.apply()
        }
        if (!sp.getBoolean("migrated_v8", false)) {
            sp.edit()
                .putString("orb_action", "claude")
                .putString("drawer_cols_cover", "5")
                .putBoolean("migrated_v8", true)
                .apply()
        }
        apps = AppRepository(this)
        widgetHost = LauncherWidgetHost(this, HOST_ID)
        BingWallpaper.schedule(this)
    }

    companion object {
        const val HOST_ID = 1024
        lateinit var instance: LauncherApp
            private set
    }
}
