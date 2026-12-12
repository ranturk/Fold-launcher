package com.ranturk.foldlauncher

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import android.content.ComponentName
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class SettingsActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartScreenCallback {
    private lateinit var titleView: android.widget.TextView
    private var containerId = 0

    /** A section was tapped: open its own page, like a phone maker's settings. */
    override fun onPreferenceStartScreen(caller: PreferenceFragmentCompat, pref: androidx.preference.PreferenceScreen): Boolean {
        val f = SettingsFragment().apply { arguments = Bundle().apply { putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key) } }
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out, android.R.anim.fade_in, android.R.anim.fade_out)
            .replace(containerId, f).addToBackStack(pref.title?.toString()).commit()
        return true
    }

    private fun updateTitle() {
        val n = supportFragmentManager.backStackEntryCount
        titleView.text = if (n == 0) "Settings" else supportFragmentManager.getBackStackEntryAt(n - 1).name ?: "Settings"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF13202B.toInt(), 0xFF0E1116.toInt(), 0xFF0E1116.toInt()),
            )
        }
        val header = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(12))
        }
        titleView = android.widget.TextView(this).apply {
            text = "Settings"
            textSize = 32f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(0xFFF2F5F8.toInt())
        }
        header.addView(titleView)
        header.addView(android.widget.TextView(this).apply {
            text = "Fold Launcher · build ${BuildConfig.VERSION_CODE}"
            textSize = 13f
            letterSpacing = 0.04f
            setTextColor(0xFF5EEBFF.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        root.addView(header)
        val container = android.widget.FrameLayout(this).apply { id = android.view.View.generateViewId() }
        containerId = container.id
        supportFragmentManager.addOnBackStackChangedListener { updateTitle() }
        root.addView(container, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(root)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(container.id, SettingsFragment())
                .commit()
        }
    }
}

/** Draws each settings section as one rounded glass card. */
private class CardDecoration(private val fragment: PreferenceFragmentCompat) : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
    private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = 0x14FFFFFF
    }

    private fun isHeader(rv: androidx.recyclerview.widget.RecyclerView, v: android.view.View): Boolean {
        val pos = rv.getChildAdapterPosition(v)
        if (pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) return false
        val adapter = rv.adapter as? androidx.preference.PreferenceGroupAdapter ?: return false
        return adapter.getItem(pos) is androidx.preference.PreferenceCategory
    }

    override fun getItemOffsets(out: android.graphics.Rect, v: android.view.View, rv: androidx.recyclerview.widget.RecyclerView, s: androidx.recyclerview.widget.RecyclerView.State) {
        val d = rv.resources.displayMetrics.density
        if (isHeader(rv, v)) out.set(0, (14 * d).toInt(), 0, 0) else out.set((16 * d).toInt(), 0, (16 * d).toInt(), 0)
    }

    override fun onDraw(c: android.graphics.Canvas, rv: androidx.recyclerview.widget.RecyclerView, s: androidx.recyclerview.widget.RecyclerView.State) {
        val d = rv.resources.displayMetrics.density
        stroke.strokeWidth = d
        var top = -1f
        var bottom = -1f
        fun flush() {
            if (top >= 0) {
                val r = android.graphics.RectF(16 * d, top, rv.width - 16 * d, bottom)
                c.drawRoundRect(r, 22 * d, 22 * d, paint)
                c.drawRoundRect(r, 22 * d, 22 * d, stroke)
            }
            top = -1f
        }
        for (i in 0 until rv.childCount) {
            val v = rv.getChildAt(i)
            if (isHeader(rv, v)) {
                flush()
            } else {
                if (top < 0) top = v.top + v.translationY
                bottom = v.bottom + v.translationY
            }
        }
        flush()
    }
}

class SettingsFragment : PreferenceFragmentCompat() {
    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setDivider(null)
        listView.addItemDecoration(CardDecoration(this))
        listView.clipToPadding = false
        listView.setPadding(0, 0, 0, (32 * resources.displayMetrics.density).toInt())
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)
        fun tidy(g: androidx.preference.PreferenceGroup) {
            for (i in 0 until g.preferenceCount) {
                val p = g.getPreference(i)
                // Section icons are tinted soft white; everything else lines up without icon space.
                p.icon?.mutate()?.setTint(0xFFBFE9F2.toInt())
                p.isIconSpaceReserved = p.icon != null
                if (p is androidx.preference.PreferenceGroup && p !is androidx.preference.PreferenceScreen) tidy(p)
                else if (p is androidx.preference.PreferenceScreen) p.isIconSpaceReserved = true
            }
        }
        tidy(preferenceScreen)
        click("default_launcher") { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        click("lock_service") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        click("refresh_wallpaper") {
            BingWallpaper.runNow(requireContext())
            Toast.makeText(requireContext(), "Getting today's Bing image…", Toast.LENGTH_SHORT).show()
        }
        click("check_update") { UpdateChecker.check(requireActivity(), true) }
        click("glass_sheet") {
            startActivity(Intent(requireContext(), LauncherActivity::class.java).putExtra("glass_sheet", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            requireActivity().finish()
        }
        click("widget_alpha_sheet") {
            startActivity(Intent(requireContext(), LauncherActivity::class.java).putExtra("widget_alpha_sheet", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            requireActivity().finish()
        }
        click("phone_care") { startActivity(Intent(requireContext(), PhoneCareActivity::class.java)) }
        click("hidden_apps") {
            startActivity(Intent(requireContext(), LauncherActivity::class.java).putExtra("hidden_apps", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            requireActivity().finish()
        }
        click("badge_access") {
            val cn = ComponentName(requireContext(), BadgeService::class.java)
            try {
                startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString())
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        findPreference<ListPreference>("icon_pack")?.let { lp ->
            val packs = IconPack.installed(requireContext())
            lp.entries = (listOf<CharSequence>("System icons") + packs.map { it.second }).toTypedArray()
            lp.entryValues = (listOf<CharSequence>("") + packs.map { it.first }).toTypedArray()
            if (packs.isEmpty()) lp.summary = "No icon packs installed. Get one from the Play Store."
        }
        findPreference<EditTextPreference>("ha_token")?.let { p ->
            p.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            p.setSummaryProvider { if ((it as EditTextPreference).text.isNullOrBlank()) "Not set" else "Saved" }
        }
        click("jarvis_test") {
            val ctx = requireContext().applicationContext
            Toast.makeText(ctx, "Testing…", Toast.LENGTH_SHORT).show()
            CoroutineScope(Dispatchers.Main).launch {
                val nano = withContext(Dispatchers.IO) { NanoBrain.status() }
                val ha = withContext(Dispatchers.IO) {
                    if (HomeAssistant.configured(ctx)) HomeAssistant.process(ctx, "What time is it?") else null
                }
                val ai = when (nano) {
                    "ready" -> "On-device AI: ready"
                    "downloading" -> "On-device AI: downloading, try again in a few minutes"
                    else -> "On-device AI: not available on this phone (Jarvis will use Home Assistant directly)"
                }
                val haLine = when {
                    ha == null -> "Home Assistant: not set up"
                    ha.error -> "Home Assistant: ${ha.speech}"
                    else -> "Home Assistant: connected. It said \"${ha.speech}\""
                }
                if (isAdded) {
                    android.app.AlertDialog.Builder(requireContext())
                        .setTitle("Jarvis test")
                        .setMessage("$ai\n\n$haLine")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
        findPreference<Preference>("version")?.summary = "Build ${BuildConfig.VERSION_CODE}"
        findPreference<Preference>("wp_daily_source")?.setOnPreferenceChangeListener { _, _ ->
            view?.post { BingWallpaper.runNow(requireContext()) }
            true
        }
        findPreference<Preference>("bing_enabled")?.setOnPreferenceChangeListener { _, _ ->
            view?.post { BingWallpaper.schedule(requireContext()) }
            true
        }
    }

    private fun click(key: String, f: () -> Unit) {
        findPreference<Preference>(key)?.setOnPreferenceClickListener { f(); true }
    }
}
