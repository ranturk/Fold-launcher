package com.ranturk.foldlauncher

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager

object Prefs {
    const val INNER = "inner"
    const val COVER = "cover"

    fun sp(c: Context): SharedPreferences = PreferenceManager.getDefaultSharedPreferences(c)
    fun bool(c: Context, key: String, def: Boolean) = sp(c).getBoolean(key, def)
    private fun int(c: Context, key: String, def: Int) = sp(c).getString(key, null)?.toIntOrNull() ?: def

    /** The inner (unfolded) screen is tablet-sized; the cover screen is phone-sized. */
    fun profile(c: Context) = if (c.resources.configuration.smallestScreenWidthDp >= 600) INNER else COVER
    private fun inner(c: Context) = profile(c) == INNER

    fun gridCols(c: Context) = int(c, "grid_cols_${profile(c)}", if (inner(c)) 6 else 4)
    fun gridRows(c: Context) = int(c, "grid_rows_${profile(c)}", if (inner(c)) 5 else 6)
    fun drawerCols(c: Context) = int(c, "drawer_cols_${profile(c)}", if (inner(c)) 6 else 4)
    fun drawerRows(c: Context) = int(c, "drawer_rows_${profile(c)}", if (inner(c)) 5 else 6)
    fun dockCount(c: Context) = int(c, "dock_count", 6)
    fun iconSizeDp(c: Context) = if (inner(c)) 56 else 48
}
