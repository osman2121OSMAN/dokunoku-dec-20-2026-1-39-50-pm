package com.example.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Videodaki TalkBack'in beğenilen ince yeşil odak kutusu —
 * ancak dokunmatiğe ve geri gitmeye ASLA engel olmayan güvenli overlay:
 * FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS.
 * Otomatik olarak 1.8 saniye sonra kaybolur ve servis kapatıldığında temizlenir.
 */
class FocusBoxOverlayController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var frameView: View? = null
    private var isAdded = false
    private var layoutParams: WindowManager.LayoutParams? = null

    private val autoHideRunnable = Runnable { hide() }

    fun show(bounds: Rect, durationMs: Long = AUTO_HIDE_MS) {
        if (bounds.width() <= 2 || bounds.height() <= 2) return
        mainHandler.post {
            showInternal(bounds, durationMs)
        }
    }

    private fun showInternal(bounds: Rect, durationMs: Long) {
        val pad = dp(3)
        val left = (bounds.left - pad).coerceAtLeast(0)
        val top = (bounds.top - pad).coerceAtLeast(0)
        val width = (bounds.width() + pad * 2).coerceAtLeast(dp(12))
        val height = (bounds.height() + pad * 2).coerceAtLeast(dp(12))

        if (frameView == null) {
            frameView = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(3), Color.parseColor("#4ADE80"))
                    cornerRadius = dp(8).toFloat()
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        val view = frameView ?: return
        val params = layoutParams ?: WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Dokunmatiğe, kaydırmaya ve geri (<) tuşuna ASLA engel olmaz:
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        params.x = left
        params.y = top
        params.width = width
        params.height = height
        layoutParams = params

        view.animate().cancel()
        view.alpha = 1f
        view.visibility = View.VISIBLE

        if (!isAdded) {
            val added = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)
            isAdded = added
        } else {
            runCatching {
                windowManager.updateViewLayout(view, params)
            }
        }

        mainHandler.removeCallbacks(autoHideRunnable)
        if (durationMs > 0L) {
            mainHandler.postDelayed(autoHideRunnable, durationMs.coerceIn(500L, 10000L))
        }
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(autoHideRunnable)
            val view = frameView ?: return@post
            if (isAdded) {
                view.animate().alpha(0f).setDuration(140L).withEndAction {
                    runCatching { windowManager.removeView(view) }
                    isAdded = false
                }.start()
            }
        }
    }

    fun destroy() {
        mainHandler.removeCallbacks(autoHideRunnable)
        val view = frameView
        if (view != null && isAdded) {
            view.animate().cancel()
            runCatching { windowManager.removeViewImmediate(view) }
        }
        isAdded = false
        frameView = null
        layoutParams = null
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    companion object {
        const val AUTO_HIDE_MS = 1800L
    }
}
