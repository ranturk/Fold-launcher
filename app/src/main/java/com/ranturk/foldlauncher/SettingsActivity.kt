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

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, SettingsFragment())
                .commit()
        }
    }
}

class SettingsFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)
        click("default_launcher") { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        click("lock_service") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        click("refresh_wallpaper") {
            BingWallpaper.runNow(requireContext())
            Toast.makeText(requireContext(), "Getting today's Bing image…", Toast.LENGTH_SHORT).show()
        }
        click("check_update") { UpdateChecker.check(requireActivity(), true) }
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
