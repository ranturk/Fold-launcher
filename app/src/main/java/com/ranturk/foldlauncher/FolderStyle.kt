package com.ranturk.foldlauncher

import android.content.Context

/** Folder colour and transparency, shared by every folder. */
object FolderStyle {
    val COLORS = listOf(
        "Graphite" to 0x1A1E25,
        "Slate" to 0x39424E,
        "Midnight" to 0x0F1B33,
        "Ocean" to 0x0B3A4A,
        "Cyan" to 0x1FA3B8,
        "Violet" to 0x3B2A6B,
        "Forest" to 0x173D2A,
        "Rose" to 0x5A1F33,
        "Sky" to 0x2F80ED,
        "Teal" to 0x1E8C86,
        "Mint" to 0x2BB8A6,
        "Royal" to 0x4B3CC4,
        "Plum" to 0x6A2C70,
        "Coral" to 0xD9485F,
        "Sunset" to 0xE8744F,
        "Gold" to 0xC9952B,
        "Mocha" to 0x5C4033,
    )

    /** "Match the card": a folder opened from a folder card takes on that card's own gradient. */
    fun match(c: Context) = Prefs.sp(c).getBoolean("folder_match", false)

    /** Paints the open-folder panel: the card's gradient when matching, otherwise the chosen colour. */
    fun paint(c: Context, bg: android.graphics.drawable.GradientDrawable, design: String?) {
        val a = (opacity(c) * 255 / 100) shl 24
        if (match(c) && design != null) {
            val cols = CardArt.colors(design).map { (it and 0x00FFFFFF) or a }.toIntArray()
            bg.orientation = android.graphics.drawable.GradientDrawable.Orientation.TL_BR
            bg.colors = cols
        } else {
            bg.colors = null
            bg.setColor(cardColor(c))
        }
    }

    fun rgb(c: Context) = Prefs.sp(c).getInt("folder_color", 0x1A1E25)

    /** 20 (very see-through) to 100 (solid). */
    fun opacity(c: Context) = Prefs.sp(c).getInt("folder_opacity", 95).coerceIn(20, 100)

    fun cardColor(c: Context) = ((opacity(c) * 255 / 100) shl 24) or rgb(c)

    /** The small tile behind a folder icon on the home screen. */
    fun tileColor(c: Context): Int {
        val a = (opacity(c) * 255 / 100 * 0.7f).toInt().coerceIn(30, 255)
        val base = if (rgb(c) == 0x1A1E25) 0xFFFFFF else rgb(c)
        val alpha = if (base == 0xFFFFFF) (a * 0.45f).toInt() else a
        return (alpha shl 24) or base
    }
}
