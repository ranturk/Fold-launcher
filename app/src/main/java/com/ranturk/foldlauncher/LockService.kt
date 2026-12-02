package com.ranturk.foldlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** Only used to lock the screen on double-tap (and as a backup way to open notifications). */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    fun lock() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    companion object {
        var instance: LockService? = null
    }
}
