package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.ScanHelpers
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * DokunOku Lite v1.8.0 — Hafif sistem geneli yüzen düğme:
 * - Kaydedilen konumda açılır (mavi = normal, yeşil = Tara modu).
 * - İnce, sürüklenebilir "Tara Açık | ▲ | ▼ | Kapat" çubuğu.
 * - Tek parmak yavaş gezdir: öğe oku; tek parmak hızlı flick: VelocityTracker + ACTION_SCROLL yedekli kaydırma.
 * - 1 parmak kısa tık (< 18 px, < 250 ms): Öğeyi açar ve Tara açık kalır.
 * - 2 parmak kaydır (pointerCount >= 2): Tara kapanmadan sayfa ve liste kaydırma.
 * - Seç ve Dinle: 45 ms hızlı overlay kaldırma sonrası Rect.intersects tarama.
 */
class FloatingOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuView: View? = null
    private var selectionOverlayView: View? = null
    private var selectionBarView: View? = null
    private var fingerScanOverlayView: View? = null
    private var fingerScanParams: WindowManager.LayoutParams? = null
    private var fingerScanBarView: View? = null
    private var isDispatchingGesture = false
    private val restoreScanTouchRunnable = Runnable { restoreFingerScanTouch() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SystemBridge.ensureInitialized(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForegroundSafely()

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        createBubbleOverlay()
        SystemBridge.setOverlayRunning(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_SELECT_TO_SPEAK -> {
                if (Settings.canDrawOverlays(this)) enterSelectToSpeakMode()
            }
            ACTION_START_FINGER_SCAN -> {
                if (Settings.canDrawOverlays(this)) enterFingerScanMode()
            }
        }
        return if (Settings.canDrawOverlays(this)) START_STICKY else {
            stopSelf()
            START_NOT_STICKY
        }
    }

    private fun startForegroundSafely() {
        val channelId = "dokunoku_overlay_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    getString(R.string.overlay_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply { setShowBadge(false) }
            )
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.overlay_notif_title))
            .setContentText(getString(R.string.overlay_notif_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleOverlay() {
        val sizePx = dp(50)
        val dm = resources.displayMetrics
        val saved = SystemBridge.settings.value
        val defaultX = dm.widthPixels - sizePx - dp(10)
        val defaultY = (dm.heightPixels * 0.45f).toInt()
        val initialX = if (saved.bubblePosX >= 0) saved.bubblePosX.coerceIn(0, dm.widthPixels - sizePx) else defaultX
        val initialY = if (saved.bubblePosY >= 0) saved.bubblePosY.coerceIn(dp(24), dm.heightPixels - sizePx - dp(32)) else defaultY

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            title = "DokunOku Overlay Bubble"
        }

        val container = FrameLayout(this).apply {
            background = buildBubbleDrawable(scanActive = false)
            elevation = dp(8).toFloat()
            contentDescription = "DokunOku yüzen Seç ve Dinle düğmesi"
        }

        val icon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            setColorFilter(Color.parseColor("#002330"))
            val pad = dp(12)
            setPadding(pad, pad, pad, pad)
        }
        container.addView(
            icon,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var isDragging = false

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        isDragging = true
                        params.x = (initX + dx).coerceIn(0, resources.displayMetrics.widthPixels - sizePx)
                        params.y = (initY + dy).coerceIn(dp(24), resources.displayMetrics.heightPixels - sizePx - dp(32))
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        when {
                            fingerScanOverlayView != null -> exitFingerScanMode()
                            selectionOverlayView != null -> exitSelectToSpeakMode()
                            menuView != null -> removeMenuOverlay()
                            else -> enterSelectToSpeakMode()
                        }
                    } else {
                        val screenW = resources.displayMetrics.widthPixels
                        params.x = if (params.x + sizePx / 2 < screenW / 2) dp(8) else screenW - sizePx - dp(8)
                        runCatching { windowManager.updateViewLayout(container, params) }
                        SystemBridge.saveBubblePosition(params.x, params.y)
                    }
                    true
                }
                else -> false
            }
        }

        container.setOnLongClickListener {
            exitFingerScanMode()
            exitSelectToSpeakMode()
            toggleMenuOverlay()
            true
        }

        bubbleParams = params
        bubbleView = container
        runCatching { windowManager.addView(container, params) }
    }

    private fun buildBubbleDrawable(scanActive: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        if (scanActive) {
            setColor(Color.parseColor("#22C55E"))
            setStroke(dp(2), Color.parseColor("#DCFCE7"))
        } else {
            setColor(Color.parseColor("#0EA5E9"))
            setStroke(dp(2), Color.parseColor("#A5F3FC"))
        }
    }

    private fun bringBubbleToFront() {
        val view = bubbleView ?: return
        val params = bubbleParams ?: return
        runCatching { windowManager.removeView(view) }
        runCatching { windowManager.addView(view, params) }
    }

    private fun enterSelectToSpeakMode() {
        exitFingerScanMode()
        removeMenuOverlay()
        if (selectionOverlayView != null) return

        val canvasView = SelectionRegionView(
            context = this,
            onTap = { x, y ->
                exitSelectToSpeakMode()
                mainHandler.postDelayed({
                    val hit = SystemBridge.findNodeTextAtPoint(x, y)
                    if (hit != null) {
                        SystemBridge.showFocusBox(hit.second)
                        if (SystemBridge.settings.value.clickSoundEnabled) {
                            SystemBridge.cuesManager?.playFocusTick()
                        }
                        SystemBridge.showLiveCaption(hit.first)
                        SystemBridge.ttsManager?.speak(hit.first, flush = true)
                    } else {
                        SystemBridge.showToastOnMain("Bu noktada okunabilir metin yok")
                    }
                }, 45L)
            },
            onDragSelect = { rect ->
                exitSelectToSpeakMode()
                mainHandler.postDelayed({
                    val items = SystemBridge.findNodeTextsInRect(rect)
                    if (items.isNotEmpty()) {
                        SystemBridge.showFocusBox(rect)
                        val combined = items.joinToString(". ") { it.first }
                        SystemBridge.showLiveCaption(combined.take(180))
                        SystemBridge.ttsManager?.speak(combined, flush = true)
                    } else {
                        SystemBridge.showToastOnMain("Seçilen alanda metin yok")
                    }
                }, 45L)
            }
        )

        val fullParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = "DokunOku Overlay Select"
        }

        val barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(42)
            title = "DokunOku Overlay Bar"
        }

        val controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#F00B1220"))
                setStroke(dp(1), Color.parseColor("#4ADE80"))
            }
            elevation = dp(14).toFloat()
        }

        fun addBarAction(label: String, bgHex: String, isLast: Boolean = false, onClick: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#F8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(48)
                ).apply {
                    if (!isLast) marginEnd = dp(5)
                }
                setOnClickListener { onClick() }
            }
            controlBar.addView(tv)
        }

        addBarAction("Tara", "#0369A1") { enterFingerScanMode() }
        addBarAction("Oynat", "#15803D") {
            exitSelectToSpeakMode()
            SystemBridge.readActiveScreen()
        }
        addBarAction("Menü", "#1B2A44") {
            exitSelectToSpeakMode()
            toggleMenuOverlay()
        }
        addBarAction("Kapat", "#7F1D1D", isLast = true) {
            exitSelectToSpeakMode()
            SystemBridge.hideFocusBoxImmediate()
        }

        selectionOverlayView = canvasView
        selectionBarView = controlBar
        runCatching {
            windowManager.addView(canvasView, fullParams)
            windowManager.addView(controlBar, barParams)
        }
        bringBubbleToFront()
    }

    private fun exitSelectToSpeakMode() {
        selectionBarView?.let { runCatching { windowManager.removeView(it) } }
        selectionBarView = null
        selectionOverlayView?.let { runCatching { windowManager.removeView(it) } }
        selectionOverlayView = null
    }

    /**
     * Parmakla Tara (Gezdirerek Oku) modu:
     * - 1 parmak gezdir: DokunOku'nun kendi MainActivity'si ve tüm uygulamalar dahil anlık okur.
     * - 1 parmak kısa tık (< 18 px, < 250 ms): Öğeyi açar ve Tara açık kalır.
     * - 2 parmak kaydır: Tara kapanmadan alttaki sayfa/listeyi kaydırır.
     * - İnce ve sürüklenebilir "Tara Açık | Kapat" çubuğu.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun enterFingerScanMode() {
        exitSelectToSpeakMode()
        removeMenuOverlay()
        if (fingerScanOverlayView != null) return

        val scanOverlay = FingerScanOverlayView(
            context = this,
            moveThresholdPx = dp(6).toFloat(),
            onScanHit = { hit ->
                SystemBridge.showFocusBox(hit.bounds)
                if (SystemBridge.settings.value.clickSoundEnabled) {
                    SystemBridge.cuesManager?.playFocusTick()
                }
                if (SystemBridge.settings.value.hapticsEnabled) {
                    SystemBridge.cuesManager?.playTapHaptic()
                }
                SystemBridge.showLiveCaption(hit.spokenText)
                SystemBridge.ttsManager?.speak(hit.spokenText, flush = true)
            },
            onShortTap = { rawX, rawY ->
                passThroughShortTap(rawX, rawY)
            },
            onFlickSwipe = { sx, sy, ex, ey ->
                passThroughFlickSwipe(sx, sy, ex, ey)
            },
            onTwoFingerSwipe = { sx, sy, ex, ey ->
                passThroughTwoFingerSwipe(sx, sy, ex, ey)
            }
        )

        val fullParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = "DokunOku Overlay Tara Açık"
        }

        val dm = resources.displayMetrics
        val barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels / 2) - dp(128)
            y = dp(40)
            title = "DokunOku Overlay Tara Açık Bar"
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(3), dp(4), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#E60B1220"))
                setStroke(dp(1.2f), Color.parseColor("#4ADE80"))
            }
            elevation = dp(14).toFloat()
        }

        val dragLabel = TextView(this).apply {
            text = "Tara Açık"
            setTextColor(Color.parseColor("#A7F3D0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(4), dp(10), dp(8), dp(10))
            contentDescription = "Tara Açık — sürükleyerek taşıyın"
        }

        var barInitX = 0
        var barInitY = 0
        var barTouchX = 0f
        var barTouchY = 0f
        dragLabel.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    barInitX = barParams.x
                    barInitY = barParams.y
                    barTouchX = event.rawX
                    barTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    barParams.x = (barInitX + (event.rawX - barTouchX).toInt()).coerceIn(0, dm.widthPixels - dp(236))
                    barParams.y = (barInitY + (event.rawY - barTouchY).toInt()).coerceIn(dp(20), dm.heightPixels - dp(60))
                    runCatching { windowManager.updateViewLayout(bar, barParams) }
                    true
                }
                else -> true
            }
        }

        fun makeMiniScrollBtn(symbol: String, description: String, forward: Boolean): TextView =
            TextView(this).apply {
                text = symbol
                setTextColor(Color.parseColor("#E0F2FE"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                contentDescription = description
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.parseColor("#0C4A6E"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener { triggerButtonScroll(forward = forward) }
            }

        val scrollUpBtn = makeMiniScrollBtn("▲", "Yukarı kaydır", forward = false)
        val scrollDownBtn = makeMiniScrollBtn("▼", "Aşağı kaydır", forward = true)

        val closeBtn = TextView(this).apply {
            text = "Kapat"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#7F1D1D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(40)
            )
            setOnClickListener { exitFingerScanMode() }
        }
        bar.addView(dragLabel)
        bar.addView(scrollUpBtn)
        bar.addView(scrollDownBtn)
        bar.addView(closeBtn)

        fingerScanParams = fullParams
        fingerScanOverlayView = scanOverlay
        fingerScanBarView = bar
        bubbleView?.background = buildBubbleDrawable(scanActive = true)
        runCatching {
            windowManager.addView(scanOverlay, fullParams)
            windowManager.addView(bar, barParams)
        }
        bringBubbleToFront()

        val msg = "Parmakla tarama açık"
        SystemBridge.showLiveCaption(msg)
        SystemBridge.ttsManager?.speak(msg, flush = true)
    }

    private fun passThroughShortTap(rawX: Float, rawY: Float) {
        val overlay = fingerScanOverlayView ?: return
        val params = fingerScanParams ?: return
        if (isDispatchingGesture) return
        isDispatchingGesture = true

        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { windowManager.updateViewLayout(overlay, params) }

        mainHandler.removeCallbacks(restoreScanTouchRunnable)
        // Hızlı ve güvenli zaman aşımı (320 ms)
        mainHandler.postDelayed(restoreScanTouchRunnable, 320L)

        mainHandler.postDelayed({
            SystemBridge.dispatchTapAtPoint(rawX, rawY) {
                mainHandler.postDelayed(restoreScanTouchRunnable, 60L)
            }
        }, 25L)
    }

    private fun passThroughFlickSwipe(startX: Float, startY: Float, endX: Float, endY: Float) {
        val overlay = fingerScanOverlayView ?: return
        val params = fingerScanParams ?: return
        if (isDispatchingGesture) return
        isDispatchingGesture = true

        SystemBridge.hideFocusBoxImmediate()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { windowManager.updateViewLayout(overlay, params) }

        mainHandler.removeCallbacks(restoreScanTouchRunnable)
        mainHandler.postDelayed(restoreScanTouchRunnable, 620L)

        mainHandler.postDelayed({
            SystemBridge.dispatchSwipeWithFallback(startX, startY, endX, endY, durationMs = 200L) {
                mainHandler.postDelayed(restoreScanTouchRunnable, 55L)
            }
        }, 20L)
    }

    private fun triggerButtonScroll(forward: Boolean) {
        val overlay = fingerScanOverlayView ?: return
        val params = fingerScanParams ?: return
        if (isDispatchingGesture) return
        isDispatchingGesture = true

        SystemBridge.hideFocusBoxImmediate()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { windowManager.updateViewLayout(overlay, params) }

        mainHandler.removeCallbacks(restoreScanTouchRunnable)
        mainHandler.postDelayed(restoreScanTouchRunnable, 520L)

        mainHandler.postDelayed({
            SystemBridge.scrollByButton(forward = forward) {
                mainHandler.postDelayed(restoreScanTouchRunnable, 55L)
            }
        }, 20L)
    }

    private fun passThroughTwoFingerSwipe(startX: Float, startY: Float, endX: Float, endY: Float) {
        val overlay = fingerScanOverlayView ?: return
        val params = fingerScanParams ?: return
        if (isDispatchingGesture) return
        isDispatchingGesture = true

        SystemBridge.hideFocusBoxImmediate()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { windowManager.updateViewLayout(overlay, params) }

        mainHandler.removeCallbacks(restoreScanTouchRunnable)
        mainHandler.postDelayed(restoreScanTouchRunnable, 620L)

        mainHandler.postDelayed({
            SystemBridge.dispatchSwipeWithFallback(startX, startY, endX, endY, durationMs = 220L) {
                mainHandler.postDelayed(restoreScanTouchRunnable, 60L)
            }
        }, 25L)
    }

    private fun restoreFingerScanTouch() {
        mainHandler.removeCallbacks(restoreScanTouchRunnable)
        isDispatchingGesture = false
        val overlay = fingerScanOverlayView ?: return
        val params = fingerScanParams ?: return
        if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { windowManager.updateViewLayout(overlay, params) }
        }
        bringBubbleToFront()
    }

    private fun exitFingerScanMode() {
        mainHandler.removeCallbacks(restoreScanTouchRunnable)
        isDispatchingGesture = false
        SystemBridge.hideFocusBoxImmediate()
        val wasActive = fingerScanOverlayView != null || fingerScanBarView != null
        fingerScanBarView?.let { runCatching { windowManager.removeView(it) } }
        fingerScanBarView = null
        fingerScanOverlayView?.let { runCatching { windowManager.removeView(it) } }
        fingerScanOverlayView = null
        fingerScanParams = null
        bubbleView?.background = buildBubbleDrawable(scanActive = false)
        if (wasActive) {
            SystemBridge.showToastOnMain("Normal tek dokunuş moduna dönüldü")
        }
    }

    private fun toggleMenuOverlay() {
        if (menuView != null) {
            removeMenuOverlay()
            return
        }
        val params = WindowManager.LayoutParams(
            dp(256),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            title = "DokunOku Overlay Menu"
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(14)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EE0B1220"))
                setStroke(dp(1), Color.parseColor("#22D3EE"))
            }
        }

        fun addBtn(label: String, bgHex: String, onClick: () -> Unit) {
            val btn = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#F1F5F9"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    removeMenuOverlay()
                    onClick()
                }
            }
            root.addView(btn)
        }

        addBtn("Parmakla Tara (Gezdir)", "#0369A1") { enterFingerScanMode() }
        addBtn("Seç ve Dinle", "#085F46") { enterSelectToSpeakMode() }
        addBtn("Ekranı Oku", "#0A4A5E") { SystemBridge.readActiveScreen() }
        addBtn("Sustur", "#5C1B2A") { SystemBridge.stopAllSpeech() }

        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
                bottomMargin = dp(8)
            }
        }
        listOf(
            "Geri" to { SystemBridge.performGlobalBack(); Unit },
            "Ana Ekran" to { SystemBridge.performGlobalHome(); Unit },
            "Son Uyg." to { SystemBridge.performGlobalRecents(); Unit }
        ).forEach { (lbl, action) ->
            val tv = TextView(this).apply {
                text = lbl
                setTextColor(Color.parseColor("#F1F5F9"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#1B2A44"))
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) }
                setOnClickListener {
                    removeMenuOverlay()
                    action()
                }
            }
            navRow.addView(tv)
        }
        root.addView(navRow)

        addBtn("DokunOku'yu Aç", "#083B2A") {
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
        }
        addBtn("Kapat", "#162238") {}

        menuView = root
        runCatching { windowManager.addView(root, params) }
    }

    private fun removeMenuOverlay() {
        menuView?.let { runCatching { windowManager.removeView(it) } }
        menuView = null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        exitFingerScanMode()
        exitSelectToSpeakMode()
        removeMenuOverlay()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView = null
        bubbleParams = null
        SystemBridge.setOverlayRunning(false)
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

    private class FingerScanOverlayView(
        context: Context,
        private val moveThresholdPx: Float,
        private val onScanHit: (ScannedNodeHit) -> Unit,
        private val onShortTap: (Float, Float) -> Unit,
        private val onFlickSwipe: (Float, Float, Float, Float) -> Unit,
        private val onTwoFingerSwipe: (Float, Float, Float, Float) -> Unit
    ) : View(context) {
        private var lastCheckTimeMs = 0L
        private var lastX = -100f
        private var lastY = -100f
        private var downRawX = 0f
        private var downRawY = 0f
        private var downTimeMs = 0L
        private var maxMoveDistancePx = 0f
        private var lastSpokenKey: String? = null
        private var velocityTracker: VelocityTracker? = null

        private var isTwoFingerGesture = false
        private var swipeStartX = 0f
        private var swipeStartY = 0f
        private var swipeEndX = 0f
        private var swipeEndY = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }

                    val now = System.currentTimeMillis()
                    isTwoFingerGesture = false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downTimeMs = now
                    maxMoveDistancePx = 0f
                    lastX = event.rawX
                    lastY = event.rawY
                    lastCheckTimeMs = now
                    probePoint(event.rawX.toInt(), event.rawY.toInt())
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    velocityTracker?.addMovement(event)
                    if (event.pointerCount >= 2 && !isTwoFingerGesture) {
                        isTwoFingerGesture = true
                        val (cx, cy) = pointerCentroid(event)
                        swipeStartX = cx
                        swipeStartY = cy
                        swipeEndX = cx
                        swipeEndY = cy
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    if (isTwoFingerGesture) {
                        if (event.pointerCount >= 2) {
                            val (cx, cy) = pointerCentroid(event)
                            swipeEndX = cx
                            swipeEndY = cy
                        }
                        return true
                    }
                    val now = System.currentTimeMillis()
                    val distFromDown = hypot(event.rawX - downRawX, event.rawY - downRawY)
                    if (distFromDown > maxMoveDistancePx) {
                        maxMoveDistancePx = distFromDown
                    }
                    val movedEnough = abs(event.rawX - lastX) >= moveThresholdPx ||
                        abs(event.rawY - lastY) >= moveThresholdPx
                    if (movedEnough && (now - lastCheckTimeMs) >= 40L) {
                        lastX = event.rawX
                        lastY = event.rawY
                        lastCheckTimeMs = now
                        probePoint(event.rawX.toInt(), event.rawY.toInt())
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    velocityTracker?.addMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    if (isTwoFingerGesture) {
                        isTwoFingerGesture = false
                        val dist = hypot(swipeEndX - swipeStartX, swipeEndY - swipeStartY)
                        if (ScanHelpers.isValidSwipeDistance(dist)) {
                            onTwoFingerSwipe(swipeStartX, swipeStartY, swipeEndX, swipeEndY)
                        }
                        return true
                    }

                    val elapsed = System.currentTimeMillis() - downTimeMs
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val distFromDown = hypot(dx, dy)
                    if (distFromDown > maxMoveDistancePx) {
                        maxMoveDistancePx = distFromDown
                    }
                    when {
                        ScanHelpers.isShortTapGesture(maxMoveDistancePx, elapsed) -> {
                            onShortTap(event.rawX, event.rawY)
                        }
                        ScanHelpers.isFlickGesture(distFromDown, elapsed, vx, vy) -> {
                            onFlickSwipe(downRawX, downRawY, event.rawX, event.rawY)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    isTwoFingerGesture = false
                    return true
                }
            }
            return true
        }

        override fun onDetachedFromWindow() {
            velocityTracker?.recycle()
            velocityTracker = null
            super.onDetachedFromWindow()
        }

        private fun pointerCentroid(event: MotionEvent): Pair<Float, Float> {
            val count = event.pointerCount.coerceAtLeast(1)
            var sx = 0f
            var sy = 0f
            for (i in 0 until count) {
                sx += event.getX(i)
                sy += event.getY(i)
            }
            return (sx / count) to (sy / count)
        }

        private fun probePoint(x: Int, y: Int) {
            val hit = SystemBridge.findNodeForScanAtPoint(x, y) ?: return
            if (hit.uniqueKey != lastSpokenKey) {
                lastSpokenKey = hit.uniqueKey
                onScanHit(hit)
            }
        }
    }

    private class SelectionRegionView(
        context: Context,
        private val onTap: (Int, Int) -> Unit,
        private val onDragSelect: (Rect) -> Unit
    ) : View(context) {
        private val scrimPaint = Paint().apply { color = Color.argb(42, 7, 12, 21) }
        private val fillPaint = Paint().apply { color = Color.argb(44, 74, 222, 128); style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4ADE80")
            style = Paint.Style.STROKE
            strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, resources.displayMetrics)
        }
        private var startX = 0f
        private var startY = 0f
        private var curX = 0f
        private var curY = 0f
        private var dragging = false
        private val threshold = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12f, resources.displayMetrics)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            if (dragging) {
                val rect = RectF(min(startX, curX), min(startY, curY), max(startX, curX), max(startY, curY))
                canvas.drawRoundRect(rect, 18f, 18f, fillPaint)
                canvas.drawRoundRect(rect, 18f, 18f, strokePaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX; startY = event.rawY
                    curX = event.rawX; curY = event.rawY
                    dragging = false; invalidate(); return true
                }
                MotionEvent.ACTION_MOVE -> {
                    curX = event.rawX; curY = event.rawY
                    if (!dragging && (abs(curX - startX) > threshold || abs(curY - startY) > threshold)) dragging = true
                    invalidate(); return true
                }
                MotionEvent.ACTION_UP -> {
                    curX = event.rawX; curY = event.rawY
                    if (dragging) {
                        onDragSelect(
                            Rect(
                                min(startX, curX).toInt(), min(startY, curY).toInt(),
                                max(startX, curX).toInt(), max(startY, curY).toInt()
                            )
                        )
                    } else {
                        onTap(curX.toInt(), curY.toInt())
                    }
                    dragging = false; invalidate(); return true
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; invalidate(); return true }
            }
            return super.onTouchEvent(event)
        }
    }

    companion object {
        private const val NOTIF_ID = 4102
        const val ACTION_STOP = "com.example.action.STOP_OVERLAY"
        const val ACTION_START_SELECT_TO_SPEAK = "com.example.action.START_SELECT_TO_SPEAK"
        const val ACTION_START_FINGER_SCAN = "com.example.action.START_FINGER_SCAN"

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun startSelectToSpeak(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java).apply { action = ACTION_START_SELECT_TO_SPEAK }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun startFingerScan(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java).apply { action = ACTION_START_FINGER_SCAN }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }
}
