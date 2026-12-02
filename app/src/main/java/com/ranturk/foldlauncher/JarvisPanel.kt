package com.ranturk.foldlauncher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Text chat with Jarvis, floating above the dock. */
class JarvisPanel(
    ctx: Context,
    private val onSend: (String) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(ctx) {

    private val messages = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(4), dp(14), dp(8))
    }
    private val scroll = ScrollView(ctx)
    private val input = EditText(ctx)
    private val status = TextView(ctx)
    private var thinkingBubble: View? = null

    init {
        isClickable = true
        elevation = dp(16).toFloat()
        background = GradientDrawable().apply {
            setColor(0xF20E1116.toInt())
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1), 0x335EEBFF)
        }
        clipToOutline = true

        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(10), dp(8))
        }
        val titles = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(ctx).apply {
            text = "J.A.R.V.I.S."
            textSize = 15f
            letterSpacing = 0.18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF5EEBFF.toInt())
        })
        status.textSize = 12f
        status.setTextColor(0x99FFFFFF.toInt())
        titles.addView(status)
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(0x99FFFFFF.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onClose() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        col.addView(header)

        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(messages)
        col.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(12))
        }
        input.hint = "Ask Jarvis…"
        input.textSize = 15f
        input.setTextColor(Color.WHITE)
        input.setHintTextColor(0x80FFFFFF.toInt())
        input.background = GradientDrawable().apply {
            setColor(0x1AFFFFFF)
            cornerRadius = dp(22).toFloat()
        }
        input.setPadding(dp(16), 0, dp(16), 0)
        input.setSingleLine(true)
        input.imeOptions = EditorInfo.IME_ACTION_SEND
        input.setOnEditorActionListener { _, _, _ -> send(); true }
        row.addView(input, LinearLayout.LayoutParams(0, dp(44), 1f))
        row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_send)
            imageTintList = ColorStateList.valueOf(0xFF0E1116.toInt())
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF5EEBFF.toInt()) }
            setPadding(dp(11), dp(11), dp(9), dp(11))
            setOnClickListener { send() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) })
        col.addView(row)

        addView(col, LayoutParams(MATCH, MATCH))
    }

    private fun send() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        onSend(t)
    }

    fun setStatus(s: String) {
        status.text = s
    }

    fun addMessage(text: String, fromUser: Boolean) {
        val bubble = TextView(context).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.1f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(if (fromUser) 0x405EEBFF else 0x1AFFFFFF, dp(18).toFloat())
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
        }
        messages.addView(bubble, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = dp(6)
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun setThinking(on: Boolean) {
        thinkingBubble?.let { messages.removeView(it) }
        thinkingBubble = null
        if (on) {
            val t = TextView(context).apply {
                text = "Thinking…"
                textSize = 14f
                setTypeface(typeface, Typeface.ITALIC)
                setTextColor(0x995EEBFF.toInt())
                setPadding(dp(14), dp(8), dp(14), dp(8))
            }
            messages.addView(t, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
            thinkingBubble = t
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    fun focusInput() {
        input.requestFocus()
        input.post {
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(windowToken, 0)
    }
}
