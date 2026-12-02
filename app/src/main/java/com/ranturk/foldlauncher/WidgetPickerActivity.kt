package com.ranturk.foldlauncher

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.UserManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.ceil
import kotlin.math.max

/** Lists every widget from every installed app, grouped by app. */
class WidgetPickerActivity : Activity() {
    private sealed class Row {
        class Header(val title: String) : Row()
        class Entry(val info: AppWidgetProviderInfo) : Row()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Add a widget"
        val awm = AppWidgetManager.getInstance(this)
        val um = getSystemService(UserManager::class.java)!!
        val providers = um.userProfiles.flatMap { awm.getInstalledProvidersForProfile(it) }
        val rows = ArrayList<Row>()
        providers.groupBy { it.provider.packageName }
            .map { (pkg, list) -> appLabel(pkg) to list }
            .sortedBy { it.first.lowercase() }
            .forEach { (label, list) ->
                rows.add(Row.Header(label))
                list.sortedBy { it.loadLabel(packageManager) ?: "" }.forEach { rows.add(Row.Entry(it)) }
            }
        val rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = Adapter(rows)
        setContentView(rv)
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private inner class Adapter(val rows: List<Row>) : RecyclerView.Adapter<FrameHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameHolder {
            val h = FrameHolder.create(parent.context)
            h.frame.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            return h
        }
        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            holder.frame.removeAllViews()
            when (val r = rows[position]) {
                is Row.Header -> holder.frame.addView(header(r.title))
                is Row.Entry -> holder.frame.addView(entry(r.info))
            }
        }
    }

    private fun header(title: String) = TextView(this).apply {
        text = title
        textSize = 14f
        setTextColor(0xFF5EEBFF.toInt())
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(20), dp(20), dp(20), dp(6))
    }

    private fun entry(info: AppWidgetProviderInfo): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
            isClickable = true
        }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val preview = try {
            info.loadPreviewImage(this, 0) ?: info.loadIcon(this, 0)
        } catch (e: Exception) {
            null
        }
        img.setImageDrawable(preview)
        row.addView(img, LinearLayout.LayoutParams(dp(110), dp(80)))

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = info.loadLabel(packageManager)
            textSize = 16f
            setTextColor(Color.WHITE)
        })
        val d = resources.displayMetrics.density
        val w = if (info.targetCellWidth > 0) info.targetCellWidth else max(1, ceil(info.minWidth / d / 80f).toInt())
        val h = if (info.targetCellHeight > 0) info.targetCellHeight else max(1, ceil(info.minHeight / d / 80f).toInt())
        texts.addView(TextView(this).apply {
            text = "$w × $h"
            textSize = 13f
            setTextColor(0xAAFFFFFF.toInt())
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.setOnClickListener {
            setResult(RESULT_OK, Intent().putExtra("provider", info.provider).putExtra("user", info.profile))
            finish()
        }
        return row
    }
}
