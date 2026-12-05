package com.ranturk.foldlauncher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.UserHandle
import android.util.SizeF
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Toast
import kotlin.math.abs

class LauncherWidgetHost(ctx: Context, id: Int) : AppWidgetHost(ctx, id) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView =
        LauncherWidgetView(context)
}

/** Widget view that still lets you long-press it (to move, resize or remove) without breaking its own taps. */
class LauncherWidgetView(ctx: Context) : AppWidgetHostView(ctx) {
    // Fill the card edge to edge; the card itself provides the spacing.
    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = super.setPadding(0, 0, 0, 0)

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var pressed = false
    private var longPressed = false
    private val checkLong = Runnable {
        if (pressed && parent != null) longPressed = performLongClick()
    }

    private var cancelled = false
    /** When set, a tap opens this instead of the widget's own action. */
    var tapOverride: (() -> Unit)? = null
    private var tapX = 0f
    private var tapY = 0f

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        handle(ev)
        tapOverride?.let { open ->
            // The widget's own buttons are bypassed; a quick tap opens the chosen app.
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { tapX = ev.x; tapY = ev.y }
                MotionEvent.ACTION_UP -> if (!longPressed && kotlin.math.abs(ev.x - tapX) < 24 && kotlin.math.abs(ev.y - tapY) < 24 &&
                    ev.eventTime - ev.downTime < 400) open()
            }
            return true
        }
        if (longPressed) {
            // After a long-press, take the touch away from the widget's own buttons and lists.
            if (!cancelled) {
                val c = MotionEvent.obtain(ev)
                c.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(c)
                c.recycle()
                cancelled = true
            }
            return true
        }
        cancelled = false
        return super.dispatchTouchEvent(ev) || true
    }

    private fun handle(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressed = false
                pressed = true
                downX = ev.x; downY = ev.y
                removeCallbacks(checkLong)
                postDelayed(checkLong, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) {
                pressed = false
                removeCallbacks(checkLong)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                removeCallbacks(checkLong)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val d = resources.displayMetrics.density
            post {
                try {
                    updateAppWidgetSize(Bundle(), listOf(SizeF(w / d, h / d)))
                } catch (_: Exception) {
                }
            }
        }
    }
}

/** Handles adding widgets: binding permission, the widget's setup screen, and caching views. */
class WidgetController(private val activity: Activity, private val place: (Int, Target) -> Unit) {
    data class Target(val feed: Boolean, val page: Int = 0, val cx: Int = -1, val cy: Int = -1, val right: Boolean = false)

    private val host get() = LauncherApp.instance.widgetHost
    val awm: AppWidgetManager = AppWidgetManager.getInstance(activity)
    private val views = HashMap<Int, AppWidgetHostView>()
    var pendingTarget: Target? = null
    private var pendingId = -1

    fun viewFor(id: Int): AppWidgetHostView? {
        views[id]?.let { return it }
        val info = awm.getAppWidgetInfo(id) ?: return null
        val v = host.createView(activity, id, info)
        views[id] = v
        return v
    }

    fun clearViews() {
        views.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        views.clear()
    }

    fun delete(id: Int) {
        views.remove(id)?.let { (it.parent as? ViewGroup)?.removeView(it) }
        host.deleteAppWidgetId(id)
    }

    fun begin(provider: ComponentName, user: UserHandle) {
        val id = host.allocateAppWidgetId()
        pendingId = id
        if (awm.bindAppWidgetIdIfAllowed(id, user, provider, null)) {
            onBound(id)
        } else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, user)
            activity.startActivityForResult(i, REQ_BIND)
        }
    }

    private fun onBound(id: Int) {
        val info = awm.getAppWidgetInfo(id)
        val needsConfig = info?.configure != null &&
            (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) == 0
        if (needsConfig) {
            try {
                host.startAppWidgetConfigureActivityForResult(activity, id, 0, REQ_CONFIG, null)
                return
            } catch (_: Exception) {
            }
        }
        finish(id)
    }

    private fun finish(id: Int) {
        val t = pendingTarget ?: Target(false)
        pendingTarget = null
        pendingId = -1
        place(id, t)
    }

    private fun cancel() {
        if (pendingId != -1) host.deleteAppWidgetId(pendingId)
        pendingId = -1
        pendingTarget = null
    }

    fun reconfigure(id: Int) {
        try {
            host.startAppWidgetConfigureActivityForResult(activity, id, 0, REQ_RECONFIG, null)
        } catch (e: Exception) {
            Toast.makeText(activity, "This widget has no settings", Toast.LENGTH_SHORT).show()
        }
    }

    fun handleResult(req: Int, res: Int): Boolean {
        when (req) {
            REQ_BIND -> {
                if (res == Activity.RESULT_OK && pendingId != -1) onBound(pendingId) else cancel()
                return true
            }
            REQ_CONFIG -> {
                if (res == Activity.RESULT_OK && pendingId != -1) finish(pendingId) else cancel()
                return true
            }
            REQ_RECONFIG -> return true
        }
        return false
    }

    companion object {
        const val REQ_BIND = 101
        const val REQ_CONFIG = 102
        const val REQ_RECONFIG = 103
        const val REQ_PICK = 104
    }
}
