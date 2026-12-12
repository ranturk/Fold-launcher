package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** Used to lock the screen on double-tap, as a backup way to open notifications, and for the screen-off cover. */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try { PunchOverlay.start(this) } catch (_: Exception) {}
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        PunchOverlay.onConfig()
    }

    /** Tracks whether the launcher's home screen is in front, so the island can hide over other apps. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // The notification shade, keyboards and our own overlays don't change what's underneath.
        if (pkg == "com.android.systemui" || event.className?.toString()?.contains("InputMethod") == true) return
        if (pkg == packageName && event.className?.toString()?.startsWith("android.") == true) return
        PunchOverlay.setHome(pkg == packageName && event.className?.toString() == LauncherActivity::class.java.name)
    }

    /** Watches the volume buttons to show the liquid volume pill. Never swallows the press. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (!Prefs.bool(this, "volume_pill", true)) return false
        val am = getSystemService(android.media.AudioManager::class.java) ?: return false
        // Calls and ringing keep Samsung's own behaviour (and its slider).
        val busy = am.mode == android.media.AudioManager.MODE_IN_CALL || am.mode == android.media.AudioManager.MODE_IN_COMMUNICATION ||
            am.mode == android.media.AudioManager.MODE_RINGTONE
        if (busy) {
            if (event.action == KeyEvent.ACTION_DOWN) try { VolumeNudge.show(this, code == KeyEvent.KEYCODE_VOLUME_UP) } catch (_: Exception) {}
            return false
        }
        // Otherwise we change the volume ourselves with no system UI, so only our blob appears.
        // Holding the button keeps stepping (after a short pause), like the system does.
        val up = code == KeyEvent.KEYCODE_VOLUME_UP
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                if (!step(am, up)) return false
                handler.removeCallbacks(repeater)
                holdUp = up; holding = true
                handler.postDelayed(repeater, 420)
            }
            KeyEvent.ACTION_UP -> { holding = false; handler.removeCallbacks(repeater) }
        }
        return true
    }

    private var holding = false
    private var holdUp = true
    private val repeater = object : Runnable {
        override fun run() {
            if (!holding) return
            val am = getSystemService(android.media.AudioManager::class.java) ?: return
            step(am, holdUp)
            handler.postDelayed(this, 85)
        }
    }

    /** One volume step without the system slider; false if the system should handle it instead. */
    private fun step(am: android.media.AudioManager, up: Boolean): Boolean {
        val dir = if (up) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER
        val before = streams.associateWith { am.getStreamVolume(it) }
        try {
            am.adjustSuggestedStreamVolume(dir, android.media.AudioManager.USE_DEFAULT_STREAM_TYPE, 0)
        } catch (e: Exception) {
            // e.g. Do Not Disturb rules: let the system handle this press.
            return false
        }
        // Samsung may apply the change a moment later: look for whichever stream actually moved,
        // and fill the blob to that stream's level (media when nothing has moved yet).
        fun find() = streams.firstOrNull { am.getStreamVolume(it) != before[it] }
        find()?.let { lastStream = it }
        val guess = if (lastStream >= 0) lastStream else android.media.AudioManager.STREAM_MUSIC
        try { VolumeNudge.show(this, up, guess) } catch (_: Exception) {}
        for (delay in longArrayOf(40, 120, 260)) handler.postDelayed({
            find()?.let { s -> lastStream = s; try { VolumeNudge.update(this, s) } catch (_: Exception) {} }
        }, delay)
        return true
    }

    private val streams = listOf(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.STREAM_RING,
        android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.STREAM_ALARM)
    private var lastStream = -1
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        Blackout.hide()
        VolumeNudge.remove()
        PunchOverlay.stop()
        instance = null
        return super.onUnbind(intent)
    }

    fun lock() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    companion object {
        var instance: LockService? = null
    }
}
