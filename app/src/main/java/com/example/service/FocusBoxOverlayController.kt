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
import com.example.core.ScanHelpers
import java.util.concurrent.atomic.AtomicLong

/**
 * Güvenli ve donanım hızlandırmalı yeşil odak kutusu (TYPE_ACCESSIBILITY_OVERLAY):
 * - FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS.
 * - Generation/requestId kontrolü ile gecikmiş eski tarama sonuçları yeni kutuyu asla ezmez.
 * - hideImmediate() ile ekran geçişlerinde veya "Kapat"ta anında temizlenir.
 */
class FocusBoxOverlayController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val latestGeneration = AtomicLong(0L)

    private var frameView: View? = null
    private var isAdded = false
    private var layoutParams: WindowManager.LayoutParams? = null

    private val autoHideRunnable = Runnable { hide() }

    private fun statusBarHeightPx(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(28)
    }

    fun show(bounds: Rect, durationMs: Long = AUTO_HIDE_MS, generation: Long = -1L) {
        val dm = context.resources.displayMetrics
        if (!ScanHelpers.isValidFocusBoxBounds(
                left = bounds.left,
                top = bounds.top,
                right = bounds.right,
                bottom = bounds.bottom,
                screenWidth = dm.widthPixels,
                screenHeight = dm.heightPixels,
                statusBarHeightPx = statusBarHeightPx(),
                hasLabel = true
            )
        ) {
            return
        }

        val acceptedGen = if (generation >= 0L) {
            val prev = latestGeneration.get()
            if (generation < prev) return
            latestGeneration.set(generation)
            generation
        } else {
            latestGeneration.incrementAndGet()
        }

        val safeCopy = Rect(bounds)
        mainHandler.post {
            if (acceptedGen < latestGeneration.get()) return@post
            showInternal(safeCopy, durationMs)
        }
    }

    private fun showInternal(bounds: Rect, durationMs: Long) {
        val dm = context.resources.displayMetrics
        val minTop = statusBarHeightPx()
        val pad = dp(3)
        val left = (bounds.left - pad).coerceAtLeast(0)
        val top = (bounds.top - pad).coerceAtLeast(minTop)
        val maxW = (dm.widthPixels - left).coerceAtLeast(dp(12))
        val maxH = (dm.heightPixels - top).coerceAtLeast(dp(12))
        val width = (bounds.width() + pad * 2).coerceIn(dp(12), maxW)
        val height = (bounds.height() + pad * 2).coerceIn(dp(12), maxH)

        if (frameView == null) {
            frameView = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(3), Color.parseColor("#4ADE80"))
                    cornerRadius = dp(8).toFloat()
                }
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        val view = frameView ?: return
        val params = layoutParams ?: WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "DokunOku Overlay FocusBox"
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
            isAdded = runCatching {
                windowManager.addView(view, params)
                true
            }.getOrDefault(false)
        } else {
            runCatching {
                windowManager.updateViewLayout(view, params)
            }
            view.invalidate()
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
                view.animate().alpha(0f).setDuration(100L).withEndAction {
                    runCatching { windowManager.removeView(view) }
                    isAdded = false
                }.start()
            }
        }
    }

    fun hideImmediate() {
        latestGeneration.incrementAndGet()
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.post {
            val view = frameView ?: return@post
            view.animate().cancel()
            if (isAdded) {
                runCatching { windowManager.removeViewImmediate(view) }
                isAdded = false
            }
        }
    }

    fun destroy() {
        latestGeneration.incrementAndGet()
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
        const val AUTO_HIDE_MS = 2000L
    }
}
