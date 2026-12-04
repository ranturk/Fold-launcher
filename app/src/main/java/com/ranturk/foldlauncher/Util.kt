package com.ranturk.foldlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Parcelable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import java.io.File

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Int): Int = context.dp(v)

fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
}

class FrameHolder(val frame: FrameLayout) : RecyclerView.ViewHolder(frame) {
    companion object {
        fun create(ctx: Context): FrameHolder {
            val f = FrameLayout(ctx)
            f.layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
            return FrameHolder(f)
        }
    }
}

inline fun <reified T : Parcelable> Intent.parcelable(key: String): T? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, T::class.java)
    else @Suppress("DEPRECATION") (getParcelableExtra(key) as? T)

fun decodeSampled(f: File, targetH: Int): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, bounds)
    var s = 1
    while (bounds.outHeight / (s * 2) >= targetH) s *= 2
    BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
} catch (e: Throwable) {
    null
}

/** A heavily blurred copy made by shrinking the image twice; scaled back up it looks like frosted glass. */
fun frosted(src: Bitmap?): Bitmap? {
    if (src == null) return null
    return try {
        val a = Bitmap.createScaledBitmap(src, maxOf(1, src.width / 12), maxOf(1, src.height / 12), true)
        val b = Bitmap.createScaledBitmap(a, maxOf(1, a.width / 3), maxOf(1, a.height / 3), true)
        val c = Bitmap.createScaledBitmap(b, a.width, a.height, true)
        if (a !== c) a.recycle()
        if (b !== c) b.recycle()
        c
    } catch (e: Throwable) {
        null
    }
}
