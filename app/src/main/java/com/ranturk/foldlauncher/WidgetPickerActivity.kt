package com.ranturk.foldlauncher

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.UserManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.ceil
import kotlin.math.max

/** Widget picker: one card per app; tap a card to see that app's widgets as previews. */
class WidgetPickerActivity : Activity() {
    private class Group(
        val label: String,
        val icon: Drawable?,
        val widgets: List<AppWidgetProviderInfo>,
        var expanded: Boolean = false,
    )

    private var all: List<Group> = emptyList()
    private var shown: List<Group> = emptyList()
    private val adapter = Adapter()
    private var previewCols = 2

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        previewCols = if (resources.configuration.smallestScreenWidthDp >= 600) 3 else 2

        val awm = AppWidgetManager.getInstance(this)
        val um = getSystemService(UserManager::class.java)!!
        all = um.userProfiles.flatMap { awm.getInstalledProvidersForProfile(it) }
            .groupBy { it.provider.packageName }
            .map { (pkg, list) ->
                Group(appLabel(pkg), appIcon(pkg), list.sortedBy { it.loadLabel(packageManager) ?: "" })
            }
            .sortedBy { it.label.lowercase() }
        shown = all

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SHEET)
        }
        root.addView(TextView(this).apply {
            text = "Widgets"
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            setPadding(dp(24), dp(28), dp(24), dp(2))
        })
        root.addView(TextView(this).apply {
            text = "Tap an app to see its widgets"
            textSize = 14f
            setTextColor(0x99FFFFFF.toInt())
            setPadding(dp(24), 0, dp(24), dp(16))
        })

        val search = EditText(this).apply {
            hint = "Search apps"
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(0x99FFFFFF.toInt())
            background = GradientDrawable().apply {
                setColor(0x1AFFFFFF)
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x1FFFFFFF)
            }
            val icon = getDrawable(R.drawable.ic_search)?.mutate()
            icon?.setTint(0x99FFFFFF.toInt())
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
            compoundDrawablePadding = dp(10)
            setPadding(dp(16), 0, dp(16), 0)
            setSingleLine(true)
            doAfterTextChanged { filter(it?.toString() ?: "") }
        }
        root.addView(search, LinearLayout.LayoutParams(MATCH, dp(44)).apply {
            setMargins(dp(16), 0, dp(16), dp(12))
        })

        val rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        rv.clipToPadding = false
        rv.setPadding(0, 0, 0, dp(24))
        root.addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(root)
    }

    private fun filter(q: String) {
        val t = q.trim().lowercase()
        shown = if (t.isEmpty()) all else all.filter { it.label.lowercase().contains(t) }
        if (t.isNotEmpty() && shown.size <= 2) shown.forEach { it.expanded = true }
        adapter.notifyDataSetChanged()
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun appIcon(pkg: String): Drawable? = try {
        packageManager.getApplicationIcon(pkg)
    } catch (e: Exception) {
        null
    }

    private fun pick(info: AppWidgetProviderInfo) {
        setResult(RESULT_OK, Intent().putExtra("provider", info.provider).putExtra("user", info.profile))
        finish()
    }

    private inner class Adapter : RecyclerView.Adapter<FrameHolder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameHolder {
            val h = FrameHolder.create(parent.context)
            h.frame.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            return h
        }

        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            holder.frame.removeAllViews()
            val g = shown[position]
            val card = card(g) {
                g.expanded = !g.expanded
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) notifyItemChanged(p)
            }
            holder.frame.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(16), dp(6), dp(16), dp(6))
            })
        }
    }

    private fun card(g: Group, toggle: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0x14FFFFFF, dp(22).toFloat())
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
            isClickable = true
            setOnClickListener { toggle() }
        }
        header.addView(ImageView(this).apply { setImageDrawable(g.icon) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
        }
        texts.addView(TextView(this).apply {
            text = g.label
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = if (g.widgets.size == 1) "1 widget" else "${g.widgets.size} widgets"
            textSize = 13f
            setTextColor(0x99FFFFFF.toInt())
        })
        header.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_expand)
            imageTintList = ColorStateList.valueOf(0x99FFFFFF.toInt())
            rotation = if (g.expanded) 180f else 0f
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        card.addView(header)

        if (g.expanded) {
            val grid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, dp(10), dp(12))
            }
            g.widgets.chunked(previewCols).forEach { chunk ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                chunk.forEach { info -> row.addView(tile(info), LinearLayout.LayoutParams(0, WRAP, 1f)) }
                repeat(previewCols - chunk.size) { row.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f)) }
                grid.addView(row)
            }
            card.addView(grid)
        }
        return card
    }

    private fun tile(info: AppWidgetProviderInfo): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(6), dp(6), dp(10))
            isClickable = true
            setOnClickListener { pick(info) }
        }
        val previewBox = FrameLayout(this).apply {
            background = rounded(0x0FFFFFFF, dp(16).toFloat())
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val preview = try {
            info.loadPreviewImage(this, 0) ?: info.loadIcon(this, 0)
        } catch (e: Exception) {
            null
        }
        previewBox.addView(ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(preview)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        tile.addView(previewBox, LinearLayout.LayoutParams(MATCH, dp(120)))

        tile.addView(TextView(this).apply {
            text = info.loadLabel(packageManager)
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        val d = resources.displayMetrics.density
        val w = if (info.targetCellWidth > 0) info.targetCellWidth else max(1, ceil(info.minWidth / d / 80f).toInt())
        val h = if (info.targetCellHeight > 0) info.targetCellHeight else max(1, ceil(info.minHeight / d / 80f).toInt())
        tile.addView(TextView(this).apply {
            text = "$w × $h"
            textSize = 12f
            setTextColor(0x80FFFFFF.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        return tile
    }

    companion object {
        private const val SHEET = 0xFF0E1116.toInt()
    }
}
