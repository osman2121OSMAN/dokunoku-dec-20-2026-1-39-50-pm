package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.core.NoiseFilter
import com.example.core.ReaderEvent
import com.example.core.SemanticNode
import com.example.core.TransitionType

/**
 * DokunOku Lite v1.4.0 — Gerçek sistem geneli tek dokunuşlu AccessibilityService.
 * - FLAG_REQUEST_TOUCH_EXPLORATION_MODE kesinlikle kapalı (geri tuşu ve tüm butonlar tek tıkla çalışır).
 * - Yeşil odak kutusu SADECE gerçek dokunuşta (TYPE_VIEW_CLICKED) source.refresh() ile taze koordinata çizilir.
 * - Klavye ve "Tümünü seç / Kes / Kopyala" araç çubuğuna ASLA kendi kendine fırlamaz.
 * - TYPE_VIEW_SCROLLED varsayılan olarak kapalıdır.
 * - Ekranın altında dokunmayı engellemeyen Canlı Alt Yazı çubuğu içerir.
 */
class SmartReaderAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var focusBox: FocusBoxOverlayController? = null
    private var liveCaption: LiveCaptionOverlayController? = null
    private var lastWindowPkg: String = ""
    private var lastTapRect: Rect? = null
    private var lastTapTimeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        SystemBridge.ensureInitialized(this)
        focusBox = FocusBoxOverlayController(this)
        liveCaption = LiveCaptionOverlayController(this)
        SystemBridge.attachAccessibilityService(this)

        // Çift tıklama / dokunma keşfi çalışma zamanında da kesinlikle kapalı kalır.
        runCatching {
            val info = serviceInfo
            if (info != null) {
                info.flags = info.flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE.inv()
                serviceInfo = info
            }
        }

        SystemBridge.showToastOnMain("DokunOku açık")
        mainHandler.postDelayed({
            if (SystemBridge.settings.value.liveCaptionEnabled) {
                liveCaption?.show("DokunOku açık")
            }
            SystemBridge.ttsManager?.speak("DokunOku açık", flush = true)
        }, 420L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val settings = SystemBridge.settings.value
        if (!settings.engineEnabled) return

        val pkg = event.packageName?.toString().orEmpty()
        val processor = SystemBridge.eventProcessor ?: return

        // Klavye / IME paketlerinden gelen olayları her zaman sessizce atla
        if (NoiseFilter.isKeyboardOrImePackage(pkg)) return

        val source = runCatching { event.source }.getOrNull()
        try {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                    // Taze ekran koordinatları için refresh() çağır
                    source?.refresh()

                    val semantic = extractSemanticNode(event, source, pkg, maxDepth = 4)
                    val labelCandidate = semantic.text.orEmpty().ifBlank { semantic.contentDescription.orEmpty() }

                    // "Tümünü seç / Kes / Kopyala / Yapıştır" gibi sistem araç çubuklarını atla
                    if (NoiseFilter.isActionModeToolbarLabel(
                            text = labelCandidate,
                            viewId = source?.viewIdResourceName,
                            className = source?.className?.toString() ?: event.className?.toString()
                        )
                    ) {
                        return
                    }

                    // Gerçek dokunuşta yeşil odak kutusunu çiz ve kısa "tık" sesi çal
                    if (source != null) {
                        val bounds = Rect()
                        source.getBoundsInScreen(bounds)
                        val now = System.currentTimeMillis()
                        val isDuplicateTap = lastTapRect == bounds && (now - lastTapTimeMs) < settings.debounceWindowMs
                        if (!bounds.isEmpty && bounds.width() > 4 && bounds.height() > 4 && !isDuplicateTap) {
                            lastTapRect = Rect(bounds)
                            lastTapTimeMs = now
                            if (settings.greenFocusBoxEnabled) {
                                focusBox?.show(bounds, durationMs = 1500L)
                            }
                            if (settings.clickSoundEnabled) {
                                SystemBridge.cuesManager?.playFocusTick()
                            }
                        }
                    }
                    processor.dispatch(ReaderEvent.ViewClicked(semantic))
                }

                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    if (!settings.announceWindowTransitions) return
                    val appLabel = resolveAppLabel(pkg)
                    val title = appLabel.ifBlank {
                        event.text.joinToString(" ").trim()
                    }
                    if (NoiseFilter.isNoisyWindowTransition(pkg, title, packageName)) return

                    if (pkg != lastWindowPkg) {
                        val transition = when {
                            pkg.contains("launcher") -> TransitionType.HOME
                            pkg.contains("systemui") && title.lowercase().contains("son") -> TransitionType.RECENTS
                            else -> TransitionType.APP_OPENED
                        }
                        lastWindowPkg = pkg
                        processor.dispatch(ReaderEvent.WindowTransition(title, transition, pkg))
                    }
                }

                AccessibilityEvent.TYPE_VIEW_SELECTED -> {
                    val label = event.text.joinToString(" ").trim()
                        .ifBlank { source?.contentDescription?.toString()?.trim().orEmpty() }
                    if (label.isBlank() || NoiseFilter.isActionModeToolbarLabel(label)) return
                    val state = when {
                        source?.isChecked == true -> "Açık"
                        source?.isCheckable == true -> "Kapalı"
                        source?.isSelected == true -> "Seçili"
                        else -> ""
                    }
                    if (state.isNotBlank()) {
                        processor.dispatch(ReaderEvent.SelectionChanged(label, state))
                    }
                }

                AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                    // Varsayılan KAPALI — kullanıcı açıkça açarsa çalışır
                    if (!settings.announceScrollPosition) return
                    val total = event.itemCount
                    val from = event.fromIndex
                    val to = event.toIndex
                    if (total > 0 && from >= 0 && to >= from) {
                        processor.dispatch(
                            ReaderEvent.Scrolled(
                                visibleStart = from + 1,
                                visibleEnd = (to + 1).coerceAtMost(total),
                                totalItems = total,
                                atBoundary = from == 0 || to >= total - 1
                            )
                        )
                    }
                }
            }
        } finally {
            safeRecycle(source)
        }
    }

    fun showFocusBox(rect: Rect) {
        focusBox?.show(rect, durationMs = 1500L)
    }

    fun hideFocusBox() {
        focusBox?.hide()
    }

    fun showLiveCaption(text: String) {
        liveCaption?.show(text)
    }

    fun hideLiveCaption() {
        liveCaption?.hide()
    }

    fun findNodeTextAtPoint(x: Int, y: Int): Pair<String, Rect>? {
        val root = rootInActiveWindow ?: return null
        val candidates = mutableListOf<Pair<String, Rect>>()
        try {
            collectNodesInPoint(root, x, y, candidates, 0)
        } finally {
            safeRecycle(root)
        }
        return candidates.minByOrNull { (_, r) -> r.width().toLong() * r.height().toLong() }
    }

    private fun collectNodesInPoint(
        node: AccessibilityNodeInfo?,
        x: Int,
        y: Int,
        out: MutableList<Pair<String, Rect>>,
        depth: Int
    ) {
        if (node == null || depth > 14) return
        if (!node.isVisibleToUser) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.contains(x, y)) return
        val label = extractBestLabel(node)
        if (label.isNotBlank() && !NoiseFilter.isActionModeToolbarLabel(label)) {
            out.add(label to Rect(rect))
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                collectNodesInPoint(child, x, y, out, depth + 1)
            } finally {
                safeRecycle(child)
            }
        }
    }

    fun findNodeTextsInRect(selectionRect: Rect): List<Pair<String, Rect>> {
        val root = rootInActiveWindow ?: return emptyList()
        val found = LinkedHashMap<String, Rect>()
        try {
            collectNodesInRect(root, selectionRect, found, 0)
        } finally {
            safeRecycle(root)
        }
        return found.entries
            .sortedWith(compareBy({ it.value.top }, { it.value.left }))
            .map { it.key to it.value }
    }

    private fun collectNodesInRect(
        node: AccessibilityNodeInfo?,
        target: Rect,
        out: MutableMap<String, Rect>,
        depth: Int
    ) {
        if (node == null || depth > 14 || out.size >= 50) return
        if (!node.isVisibleToUser) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!Rect.intersects(rect, target)) return

        val label = extractBestLabel(node)
        if (label.isNotBlank() && !NoiseFilter.isActionModeToolbarLabel(label) && node.childCount == 0) {
            out.putIfAbsent(label, Rect(rect))
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                collectNodesInRect(child, target, out, depth + 1)
            } finally {
                safeRecycle(child)
            }
        }
    }

    fun collectActiveWindowTexts(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val lines = LinkedHashSet<String>()
        try {
            collectTextsRecursive(root, lines, 0)
        } finally {
            safeRecycle(root)
        }
        return lines.toList()
    }

    private fun collectTextsRecursive(node: AccessibilityNodeInfo?, out: MutableSet<String>, depth: Int) {
        if (node == null || depth > 14 || out.size >= 60) return
        if (!node.isVisibleToUser) return
        val best = extractBestLabel(node)
        if (best.length >= 2 && !NoiseFilter.isActionModeToolbarLabel(best)) {
            out.add(best)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                collectTextsRecursive(child, out, depth + 1)
            } finally {
                safeRecycle(child)
            }
        }
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    private fun extractBestLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return "Şifre alanı"
        val t = node.text?.toString()?.trim().orEmpty()
        if (t.isNotBlank()) return t
        return node.contentDescription?.toString()?.trim().orEmpty()
    }

    private fun extractSemanticNode(
        event: AccessibilityEvent,
        source: AccessibilityNodeInfo?,
        pkg: String,
        maxDepth: Int
    ): SemanticNode {
        val viewId = source?.viewIdResourceName ?: "${pkg}_${event.className ?: "node"}"
        val eventText = event.text.joinToString(" ").trim().takeIf { it.isNotBlank() }
        val desc = event.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: source?.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val directText = eventText ?: source?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val isPwd = event.isPassword || source?.isPassword == true
        val state = buildStateLabel(source)
        val (inCol, colIndex, colCount) = resolveCollectionMeta(source)

        val resolvedChildText = if (directText == null && desc == null && source != null && !isPwd) {
            findChildText(source, 0, maxDepth)
        } else null

        val children = if (!resolvedChildText.isNullOrBlank()) {
            listOf(SemanticNode(id = "${viewId}_child", text = resolvedChildText))
        } else emptyList()

        return SemanticNode(
            id = viewId,
            text = directText,
            contentDescription = desc,
            roleLabel = roleLabelFromClass(source?.className?.toString() ?: event.className?.toString()),
            stateLabel = state,
            isPassword = isPwd,
            collectionIndex = colIndex,
            collectionCount = colCount,
            inCollection = inCol,
            children = children,
            packageName = pkg
        )
    }

    private fun resolveCollectionMeta(source: AccessibilityNodeInfo?): Triple<Boolean, Int?, Int?> {
        if (source == null) return Triple(false, null, null)
        var rowIndex: Int? = source.collectionItemInfo?.let { it.rowIndex + 1 }
        var rowCount: Int? = source.collectionInfo?.rowCount?.takeIf { it > 0 }
        var cursor: AccessibilityNodeInfo? = source.parent
        var depth = 0
        while (cursor != null && depth < 3) {
            if (rowIndex == null) cursor.collectionItemInfo?.let { rowIndex = it.rowIndex + 1 }
            if (rowCount == null) cursor.collectionInfo?.rowCount?.takeIf { it > 0 }?.let { rowCount = it }
            val next = cursor.parent
            safeRecycle(cursor)
            cursor = next
            depth++
        }
        safeRecycle(cursor)
        return Triple(rowIndex != null && rowCount != null, rowIndex, rowCount)
    }

    private fun findChildText(node: AccessibilityNodeInfo, depth: Int, maxDepth: Int): String? {
        if (depth >= maxDepth) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                if (child.isPassword) return "Şifre alanı"
                val t = child.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    ?: child.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                if (t != null) return t
                val nested = findChildText(child, depth + 1, maxDepth)
                if (nested != null) return nested
            } finally {
                safeRecycle(child)
            }
        }
        return null
    }

    private fun buildStateLabel(source: AccessibilityNodeInfo?): String? {
        if (source == null) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val sd = source.stateDescription?.toString()?.trim()
            if (!sd.isNullOrBlank()) return sd
        }
        if (source.isCheckable) return if (source.isChecked) "Açık" else "Kapalı"
        if (source.isSelected) return "Seçili"
        return null
    }

    private fun roleLabelFromClass(className: String?): String {
        val c = className.orEmpty().lowercase()
        return when {
            "switch" in c || "toggle" in c -> "Anahtar"
            "checkbox" in c -> "Onay Kutusu"
            "radiobutton" in c -> "Radyo Düğmesi"
            "button" in c -> "Düğme"
            else -> "Öğe"
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return ""
        return runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("")
    }

    @Suppress("DEPRECATION")
    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            runCatching { node.recycle() }
        }
    }

    override fun onInterrupt() {
        SystemBridge.stopAllSpeech()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        focusBox?.destroy()
        focusBox = null
        liveCaption?.destroy()
        liveCaption = null
        SystemBridge.ttsManager?.speak("DokunOku kapalı", flush = true)
        SystemBridge.showToastOnMain("DokunOku kapalı")
        SystemBridge.detachAccessibilityService(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        focusBox?.destroy()
        focusBox = null
        liveCaption?.destroy()
        liveCaption = null
        SystemBridge.detachAccessibilityService(this)
        super.onDestroy()
    }
}
