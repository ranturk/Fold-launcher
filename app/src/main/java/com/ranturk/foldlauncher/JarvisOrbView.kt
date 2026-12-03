package com.ranturk.foldlauncher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient

/** The Jarvis "code globe" from Home Assistant, drawn by the same code in a transparent WebView. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class JarvisOrbView(ctx: Context, private val onTap: () -> Unit, private val onLongPress: () -> Unit) : WebView(ctx) {
    private var lastLong = 0L

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isHapticFeedbackEnabled = true
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.builtInZoomControls = false
        webViewClient = WebViewClient()
        addJavascriptInterface(Bridge(), "Orb")
        setOnLongClickListener {
            lastLong = SystemClock.uptimeMillis()
            onLongPress()
            true
        }
        contentDescription = "Jarvis"
        loadUrl("file:///android_asset/jarvis_orb.html")
    }

    private inner class Bridge {
        @JavascriptInterface
        fun tap() {
            post { if (SystemClock.uptimeMillis() - lastLong > 700) onTap() }
        }
    }

    fun setThinking(on: Boolean) {
        evaluateJavascript("window.setThinking && window.setThinking($on)", null)
    }
}
