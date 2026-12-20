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
import android.view.accessibility.AccessibilityWindowInfo
import com.example.core.NoiseFilter
import com.example.core.ReaderEvent
import com.example.core.SemanticNode
import com.example.core.TransitionType

/**
 * DokunOku Lite v1.5.0 — Gerçek sistem geneli tek dokunuşlu AccessibilityService.
 * - FLAG_REQUEST_TOUCH_EXPLORATION_MODE kesinlikle kapalı.
 * - TYPE_VIEW_CLICKED ile source?.refresh() taze koordinata yeşil odak kutusu çizer (boş düğümlere çizmez).
 * - Multi-window tarama (`windows` + `rootInActiveWindow`) ile Select-to-Speak ve Parmakla Tara tüm uygulamalarda çalışır.
 * - Rect.intersects + text/contentDescription/stateDescription birleştirme ile Mesajlar ve kısmi SMS balonları okunur.
 * - 700 ms akıllı düğüm + metin debounce ile Bluetooth vb. anahtarlar yalnızca 1 kez okunur.
 */
class SmartReaderAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var focusBox: FocusBoxOverlayController? = null
    private var liveCaption: LiveCaptionOverlayController? = null

    private var lastWindowPkg: String = ""
    private var lastWindowTitle: String = ""
    private var lastWindowTimeMs: Long = 0L

    private var lastTapRect: Rect? = null
    private var lastTapLabelKey: String = ""
    private var lastTapTimeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        SystemBridge.ensureInitialized(this)
        focusBox = FocusBoxOverlayController(this)
        liveCaption = LiveCaptionOverlayController(this)
        SystemBridge.attachAccessibilityService(this)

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

        if (NoiseFilter.isKeyboardOrImePackage(pkg)) return

        val source = runCatching { event.source }.getOrNull()
        try {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                    source?.refresh()

                    val semantic = extractSemanticNode(event, source, pkg, maxDepth = 5)
                    val combinedParts = listOfNotNull(
                        semantic.text?.takeIf { it.isNotBlank() },
                        semantic.contentDescription?.takeIf { it.isNotBlank() },
                        semantic.children.firstOrNull()?.text?.takeIf { it.isNotBlank() }
                    )
                    val labelCandidate = combinedParts.firstOrNull().orEmpty()

                    if (NoiseFilter.isActionModeToolbarLabel(
                            text = labelCandidate,
                            viewId = source?.viewIdResourceName,
                            className = source?.className?.toString() ?: event.className?.toString()
                        )
                    ) {
                        return
                    }

                    val now = System.currentTimeMillis()
                    val bounds = resolveCleanTapBounds(source)
                    val tapKey = "${pkg}|${labelCandidate.lowercase()}"
                    val isSameTapWindow = (now - lastTapTimeMs) < settings.debounceWindowMs &&
                        ((bounds != null && lastTapRect == bounds) ||
                            (labelCandidate.isNotBlank() && lastTapLabelKey == tapKey))

                    if (isSameTapWindow) return

                    lastTapTimeMs = now
                    if (labelCandidate.isNotBlank()) lastTapLabelKey = tapKey
                    if (bounds != null) lastTapRect = Rect(bounds)

                    if (labelCandidate.isNotBlank() && bounds != null) {
                        if (settings.greenFocusBoxEnabled) {
                            focusBox?.show(bounds, durationMs = settings.focusBoxDurationMs)
                        }
                        if (settings.clickSoundEnabled) {
                            SystemBridge.cuesManager?.playFocusTick()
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

                    val now = System.currentTimeMillis()
                    val isRepeatWindow = (title.equals(lastWindowTitle, ignoreCase = true) || pkg == lastWindowPkg) &&
                        (now - lastWindowTimeMs) < 2500L
                    if (isRepeatWindow) return

                    val transition = when {
                        pkg.contains("launcher") -> TransitionType.HOME
                        else -> TransitionType.APP_OPENED
                    }
                    lastWindowPkg = pkg
                    lastWindowTitle = title
                    lastWindowTimeMs = now
                    processor.dispatch(ReaderEvent.WindowTransition(title, transition, pkg))
                }

                AccessibilityEvent.TYPE_VIEW_SELECTED -> {
                    source?.refresh()
                    val label = event.text.joinToString(" ").trim()
                        .ifBlank { source?.contentDescription?.toString()?.trim().orEmpty() }
                    if (label.isBlank() || NoiseFilter.isActionModeToolbarLabel(label)) return

                    val now = System.currentTimeMillis()
                    val tapKey = "${pkg}|${label.lowercase()}"
                    if ((now - lastTapTimeMs) < settings.debounceWindowMs && lastTapLabelKey == tapKey) {
                        return
                    }

                    val state = buildStateLabel(source).orEmpty()
                    if (state.isNotBlank()) {
                        lastTapTimeMs = now
                        lastTapLabelKey = tapKey
                        processor.dispatch(ReaderEvent.SelectionChanged(label, state))
                    }
                }

                AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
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

    /**
     * Diyalog veya normal görünümlerde taze koordinat döndürür;
     * boş, çok küçük veya tüm ekranı kaplayan boş konteynerlere yeşil kutu çizilmesini önler.
     */
    private fun resolveCleanTapBounds(source: AccessibilityNodeInfo?): Rect? {
        if (source == null) return null
        val dm = resources.displayMetrics
        val rect = Rect()
        source.getBoundsInScreen(rect)
        if (!rect.isEmpty && rect.width() > 6 && rect.height() > 6 &&
            rect.right > 0 && rect.bottom > 0 &&
            !(rect.width() >= dm.widthPixels - 8 && rect.height() >= dm.heightPixels - 8)
        ) {
            return rect
        }
        // Eğer kök/kapsayıcı tüm ekran boyundaysa ilk etiketli alt öğenin taze koordinatını dene
        for (i in 0 until source.childCount) {
            val child = source.getChild(i) ?: continue
            try {
                child.refresh()
                val childRect = Rect()
                child.getBoundsInScreen(childRect)
                val label = extractCombinedLabel(child)
                if (label.isNotBlank() && !childRect.isEmpty &&
                    childRect.width() > 6 && childRect.height() > 6 &&
                    !(childRect.width() >= dm.widthPixels - 8 && childRect.height() >= dm.heightPixels - 8)
                ) {
                    return childRect
                }
            } finally {
                safeRecycle(child)
            }
        }
        return null
    }

    fun showFocusBox(rect: Rect, durationMs: Long = SystemBridge.settings.value.focusBoxDurationMs) {
        focusBox?.show(rect, durationMs = durationMs)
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

    /**
     * Kendi overlay pencerelerimizi ve klavyeyi atlayarak ekrandaki gerçek uygulama kök düğümlerini döndürür.
     */
    private fun collectCandidateRoots(
        filterRect: Rect? = null,
        pointX: Int? = null,
        pointY: Int? = null
    ): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val windowList = runCatching { windows }.getOrNull().orEmpty()
            .sortedByDescending { it.layer }

        for (win in windowList) {
            val type = win.type
            if (type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) {
                continue
            }
            val winBounds = Rect()
            win.getBoundsInScreen(winBounds)
            if (filterRect != null && !winBounds.isEmpty && !Rect.intersects(winBounds, filterRect)) {
                continue
            }
            if (pointX != null && pointY != null && !winBounds.isEmpty && !winBounds.contains(pointX, pointY)) {
                continue
            }
            val root = runCatching { win.root }.getOrNull() ?: continue
            val rootPkg = root.packageName?.toString().orEmpty()
            if (rootPkg == packageName || NoiseFilter.isKeyboardOrImePackage(rootPkg)) {
                safeRecycle(root)
                continue
            }
            root.refresh()
            roots.add(root)
        }

        if (roots.isEmpty()) {
            val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
            if (activeRoot != null) {
                val rootPkg = activeRoot.packageName?.toString().orEmpty()
                if (rootPkg != packageName && !NoiseFilter.isKeyboardOrImePackage(rootPkg)) {
                    activeRoot.refresh()
                    roots.add(activeRoot)
                } else {
                    safeRecycle(activeRoot)
                }
            }
        }
        return roots
    }

    fun findNodeTextAtPoint(x: Int, y: Int): Pair<String, Rect>? {
        val hit = findNodeForScanAtPoint(x, y) ?: return null
        return hit.spokenText to hit.bounds
    }

    /**
     * Parmakla Tara (Gezdirerek Oku) ve Seç-Dinle tek dokunuş için en küçük/spesifik düğümü bulur.
     */
    fun findNodeForScanAtPoint(x: Int, y: Int): ScannedNodeHit? {
        val roots = collectCandidateRoots(pointX = x, pointY = y)
        if (roots.isEmpty()) return null

        val dm = resources.displayMetrics
        val candidates = mutableListOf<ScanCandidate>()
        try {
            for (root in roots) {
                collectScanCandidatesAtPoint(root, x, y, dm.widthPixels, dm.heightPixels, candidates, 0)
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }

        val best = candidates.minWithOrNull(
            compareBy<ScanCandidate> { it.area }
                .thenByDescending { it.depth }
        ) ?: return null

        val key = "${best.pkg}|${best.bounds.flattenToString()}|${best.label.lowercase()}"
        return ScannedNodeHit(
            spokenText = best.label,
            bounds = best.bounds,
            uniqueKey = key
        )
    }

    private data class ScanCandidate(
        val label: String,
        val bounds: Rect,
        val pkg: String,
        val area: Long,
        val depth: Int
    )

    private fun collectScanCandidatesAtPoint(
        node: AccessibilityNodeInfo?,
        x: Int,
        y: Int,
        screenW: Int,
        screenH: Int,
        out: MutableList<ScanCandidate>,
        depth: Int
    ) {
        if (node == null || depth > 36) return
        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty || !rect.contains(x, y)) return

        val isWholeScreenWrapper = rect.width() >= screenW - 12 && rect.height() >= screenH - 12
        val label = extractCombinedLabel(node)
        if (label.isNotBlank() &&
            !isWholeScreenWrapper &&
            !NoiseFilter.isActionModeToolbarLabel(label, node.viewIdResourceName, node.className?.toString())
        ) {
            val area = rect.width().toLong().coerceAtLeast(1L) * rect.height().toLong().coerceAtLeast(1L)
            out.add(
                ScanCandidate(
                    label = label,
                    bounds = Rect(rect),
                    pkg = node.packageName?.toString().orEmpty(),
                    area = area,
                    depth = depth
                )
            )
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                collectScanCandidatesAtPoint(child, x, y, screenW, screenH, out, depth + 1)
            } finally {
                safeRecycle(child)
            }
        }
    }

    /**
     * Seç ve Dinle yeşil dikdörtgeni için:
     * Rect.intersects(target, rect) kullanarak kısmi seçilmiş uzun SMS balonlarını bile yakalar.
     */
    fun findNodeTextsInRect(selectionRect: Rect): List<Pair<String, Rect>> {
        val normalizedTarget = Rect(
            minOf(selectionRect.left, selectionRect.right),
            minOf(selectionRect.top, selectionRect.bottom),
            maxOf(selectionRect.left, selectionRect.right),
            maxOf(selectionRect.top, selectionRect.bottom)
        )
        if (normalizedTarget.width() < 2) normalizedTarget.right = normalizedTarget.left + 4
        if (normalizedTarget.height() < 2) normalizedTarget.bottom = normalizedTarget.top + 4

        val roots = collectCandidateRoots(filterRect = normalizedTarget)
        if (roots.isEmpty()) return emptyList()

        val dm = resources.displayMetrics
        val found = LinkedHashMap<String, Rect>()
        try {
            for (root in roots) {
                collectNodesInRect(root, normalizedTarget, dm.widthPixels, dm.heightPixels, found, 0)
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }

        return found.entries
            .sortedWith(compareBy({ it.value.top }, { it.value.left }))
            .map { it.key to it.value }
    }

    private fun collectNodesInRect(
        node: AccessibilityNodeInfo?,
        target: Rect,
        screenW: Int,
        screenH: Int,
        out: MutableMap<String, Rect>,
        depth: Int
    ): Boolean {
        if (node == null || depth > 36 || out.size >= 80) return false
        if (!node.isVisibleToUser) return false

        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty || !Rect.intersects(target, rect)) return false

        var childContributed = false
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                if (collectNodesInRect(child, target, screenW, screenH, out, depth + 1)) {
                    childContributed = true
                }
            } finally {
                safeRecycle(child)
            }
        }

        val isWholeScreenWrapper = rect.width() >= screenW - 12 && rect.height() >= screenH - 12
        if (isWholeScreenWrapper) return childContributed

        val ownPrimary = extractCombinedLabel(node)
        if (ownPrimary.isNotBlank() &&
            !NoiseFilter.isActionModeToolbarLabel(ownPrimary, node.viewIdResourceName, node.className?.toString())
        ) {
            // Alt düğüm metin eklemediyse veya bu düğümün kendi doğrudan metni varsa (ör. uzun SMS balonu) ekle
            val hasDirectText = !node.text.isNullOrBlank()
            if (!childContributed || hasDirectText || node.childCount == 0) {
                if (!out.containsKey(ownPrimary)) {
                    out[ownPrimary] = Rect(rect)
                    return true
                }
            }
        }
        return childContributed
    }

    fun collectActiveWindowTexts(): List<String> {
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) return emptyList()
        val lines = LinkedHashSet<String>()
        try {
            for (root in roots) {
                collectTextsRecursive(root, lines, 0)
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }
        return lines.toList()
    }

    private fun collectTextsRecursive(node: AccessibilityNodeInfo?, out: MutableSet<String>, depth: Int) {
        if (node == null || depth > 32 || out.size >= 80) return
        if (!node.isVisibleToUser) return
        val best = extractCombinedLabel(node)
        if (best.length >= 2 && !NoiseFilter.isActionModeToolbarLabel(best, node.viewIdResourceName, node.className?.toString())) {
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

    /**
     * node.text, node.contentDescription ve node.stateDescription alanlarını tekrarsız birleştirir.
     */
    private fun extractCombinedLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return "Şifre alanı"
        val parts = LinkedHashSet<String>()

        val t = node.text?.toString()?.trim().orEmpty()
        if (t.isNotBlank()) parts.add(t)

        val cd = node.contentDescription?.toString()?.trim().orEmpty()
        if (cd.isNotBlank() && parts.none { it.equals(cd, ignoreCase = true) || cd.contains(it, ignoreCase = true) }) {
            if (parts.any { it.contains(cd, ignoreCase = true) }) {
                // parts already contains a superset
            } else {
                parts.add(cd)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val sd = node.stateDescription?.toString()?.trim().orEmpty()
            if (sd.isNotBlank() && parts.none { it.contains(sd, ignoreCase = true) }) {
                parts.add(sd)
            }
        }

        if (parts.isEmpty() && node.isCheckable) {
            return if (node.isChecked) "Açık" else "Kapalı"
        }
        return parts.joinToString(". ")
    }

    private fun extractSemanticNode(
        event: AccessibilityEvent,
        source: AccessibilityNodeInfo?,
        pkg: String,
        maxDepth: Int
    ): SemanticNode {
        val viewId = source?.viewIdResourceName ?: "${pkg}_${event.className ?: "node"}"
        val eventText = event.text
            .mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }
            .distinct()
            .joinToString(". ")
            .takeIf { it.isNotBlank() }
        val desc = event.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: source?.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val directText = eventText ?: source?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val isPwd = event.isPassword || source?.isPassword == true
        val state = buildStateLabel(source)
        val (inCol, colIndex, colCount) = resolveCollectionMeta(source)

        // Mesajlar sohbet listesi gibi çoklu alt metin içeren satırlarda tüm alt etiketleri birleştir
        val resolvedChildText = if (directText == null && desc == null && source != null && !isPwd) {
            val collected = LinkedHashSet<String>()
            collectRowChildLabels(source, collected, 0, maxDepth)
            collected.take(6).joinToString(". ").takeIf { it.isNotBlank() }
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

    private fun collectRowChildLabels(
        node: AccessibilityNodeInfo,
        out: MutableSet<String>,
        depth: Int,
        maxDepth: Int
    ) {
        if (depth >= maxDepth || out.size >= 6) return
        for (i in 0 until node.childCount) {
            if (out.size >= 6) return
            val child = node.getChild(i) ?: continue
            try {
                if (child.isPassword) {
                    out.add("Şifre alanı")
                    continue
                }
                val label = extractCombinedLabel(child)
                if (label.isNotBlank() && !NoiseFilter.isActionModeToolbarLabel(label)) {
                    out.add(label)
                }
                collectRowChildLabels(child, out, depth + 1, maxDepth)
            } finally {
                safeRecycle(child)
            }
        }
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
