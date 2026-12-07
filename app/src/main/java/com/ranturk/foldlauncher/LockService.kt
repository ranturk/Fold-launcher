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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    /** Watches the volume buttons to show the liquid volume pill. Never swallows the press. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && Prefs.bool(this, "volume_pill", true) &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            try { VolumeNudge.show(this, event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) } catch (_: Exception) {}
        }
        return false
    }
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        Blackout.hide()
        VolumeNudge.remove()
        instance = null
        return super.onUnbind(intent)
    }

    fun lock() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    companion object {
        var instance: LockService? = null
    }
}
