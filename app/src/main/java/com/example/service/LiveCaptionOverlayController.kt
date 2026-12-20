package com.example.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * Ekranın altında dokunmayı ASLA engellemeden (FLAG_NOT_TOUCHABLE)
 * yalnızca gerçek okuma sırasında görünen ve okuma bitince otomatik gizlenen canlı alt yazı çubuğu.
 */
class LiveCaptionOverlayController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var captionView: TextView? = null
    private var isAdded = false
    private var layoutParams: WindowManager.LayoutParams? = null

    private val autoHideRunnable = Runnable { hide() }

    fun show(text: String, durationMs: Long = MAX_FALLBACK_HIDE_MS) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        mainHandler.post { showInternal(clean, durationMs) }
    }

    fun scheduleHideAfterSpeech(delayMs: Long = AFTER_SPEECH_HIDE_DELAY_MS) {
        mainHandler.post {
            if (!isAdded) return@post
            mainHandler.removeCallbacks(autoHideRunnable)
            mainHandler.postDelayed(autoHideRunnable, delayMs.coerceIn(400L, 2500L))
        }
    }

    private fun showInternal(text: String, durationMs: Long) {
        if (captionView == null) {
            captionView = TextView(context).apply {
                setTextColor(Color.parseColor("#F8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.parseColor("#E60B1220"))
                    setStroke(dp(1), Color.parseColor("#4ADE80"))
                }
                elevation = dp(10).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        val view = captionView ?: return
        view.text = text

        val maxWidth = (context.resources.displayMetrics.widthPixels * 0.9f).toInt()
        val params = layoutParams ?: WindowManager.LayoutParams(
            maxWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            title = "DokunOku Overlay Caption"
        }
        layoutParams = params

        view.animate().cancel()
        view.alpha = 1f
        view.visibility = View.VISIBLE

        if (!isAdded) {
            isAdded = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)
        } else {
            runCatching { windowManager.updateViewLayout(view, params) }
        }

        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.postDelayed(autoHideRunnable, durationMs.coerceIn(1500L, 10000L))
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(autoHideRunnable)
            val view = captionView ?: return@post
            if (isAdded) {
                view.animate().alpha(0f).setDuration(150L).withEndAction {
                    runCatching { windowManager.removeView(view) }
                    isAdded = false
                }.start()
            }
        }
    }

    fun hideImmediate() {
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.post {
            val view = captionView ?: return@post
            view.animate().cancel()
            if (isAdded) {
                runCatching { windowManager.removeViewImmediate(view) }
                isAdded = false
            }
        }
    }

    fun destroy() {
        mainHandler.removeCallbacks(autoHideRunnable)
        val view = captionView
        if (view != null && isAdded) {
            view.animate().cancel()
            runCatching { windowManager.removeViewImmediate(view) }
        }
        isAdded = false
        captionView = null
        layoutParams = null
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    companion object {
        const val AFTER_SPEECH_HIDE_DELAY_MS = 900L
        const val MAX_FALLBACK_HIDE_MS = 7500L
    }
}
