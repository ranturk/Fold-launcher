package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** Used to lock the screen on double-tap, as a backup way to open notifications, and for the screen-off cover. */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        Blackout.hide()
        instance = null
        return super.onUnbind(intent)
    }

    fun lock() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    fun showBlackout() = Blackout.show(this)

    companion object {
        var instance: LockService? = null
    }
}
