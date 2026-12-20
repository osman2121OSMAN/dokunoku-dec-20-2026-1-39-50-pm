package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.core.NoiseFilter
import com.example.core.ReaderEvent
import com.example.core.ScanHelpers
import com.example.core.SemanticNode
import com.example.core.SentenceSplitter
import com.example.core.TransitionType

/**
 * DokunOku Lite v1.9.0 — Gerçek sistem geneli tek dokunuşlu AccessibilityService.
 * - FLAG_REQUEST_TOUCH_EXPLORATION_MODE kesinlikle kapalı.
 * - Varsayılan kapalı pencere anonsları + aynı uygulama alt ekran/Back bastırma + 5 sn cooldown.
 * - 150 ms değişmez düğüm ağacı önbelleği (185 Hz ekranlarda gecikmesiz tarama).
 * - Uzun metinlerde (>= 90 karakter veya >= 2 cümle) API 26+ karakter konumu + dikey oran yedekli cümle cümle okuma.
 */
class SmartReaderAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var focusBox: FocusBoxOverlayController? = null
    private var liveCaption: LiveCaptionOverlayController? = null

    private var lastAnnouncedWindowPkg: String = ""
    private var lastSeenActiveAppPkg: String = ""
    private var lastAnnouncedWindowTimeMs: Long = 0L

    private var lastTapRect: Rect? = null
    private var lastTapLabelKey: String = ""
    private var lastTapTimeMs: Long = 0L

    private data class CachedScanNode(
        val label: String,
        val bounds: Rect,
        val pkg: String,
        val area: Long,
        val depth: Int,
        val windowOrder: Int
    )

    @Volatile
    private var cachedScanNodes: List<CachedScanNode> = emptyList()

    @Volatile
    private var cacheCreatedAtMs: Long = 0L

    @Volatile
    private var cacheScreenW: Int = 0

    @Volatile
    private var cacheScreenH: Int = 0

    private val cacheLock = Any()

    override fun onServiceConnected() {
        super.onServiceConnected()
        SystemBridge.ensureInitialized(this)
        focusBox = FocusBoxOverlayController(this)
        liveCaption = LiveCaptionOverlayController(this)
        SystemBridge.attachAccessibilityService(this)

        runCatching {
            val info = serviceInfo
            if (info != null) {
                info.flags = (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE.inv()) or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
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

                    // Uzun metin bloklarında (Gemini, uzun SMS vb.) tek/çift dokunuşta tüm balonu okumak yerine cümle seç
                    val effectiveSemantic = if (settings.sentenceBySentenceLongText && labelCandidate.isNotBlank() &&
                        SentenceSplitter.isLongTextBlock(labelCandidate)
                    ) {
                        val recentTap = SystemBridge.consumeRecentTapPoint(750L)
                        val targetX = recentTap?.first ?: bounds?.centerX()
                        val targetY = recentTap?.second ?: bounds?.centerY()
                        val picked = if (source != null && bounds != null && targetX != null && targetY != null) {
                            resolveSentenceSliceForNode(source, labelCandidate, bounds, targetX, targetY)
                        } else {
                            SentenceSplitter.splitSentences(labelCandidate).firstOrNull()
                        }
                        if (picked != null) {
                            semantic.copy(
                                text = picked.text,
                                contentDescription = null,
                                children = emptyList()
                            )
                        } else semantic
                    } else {
                        semantic
                    }

                    val effectiveLabel = effectiveSemantic.text?.takeIf { it.isNotBlank() } ?: labelCandidate
                    val tapKey = "${pkg}|${effectiveLabel.lowercase()}"
                    val isSameTapWindow = (now - lastTapTimeMs) < settings.debounceWindowMs &&
                        ((bounds != null && lastTapRect == bounds && lastTapLabelKey == tapKey) ||
                            (effectiveLabel.isNotBlank() && lastTapLabelKey == tapKey))

                    if (isSameTapWindow) return

                    lastTapTimeMs = now
                    if (effectiveLabel.isNotBlank()) lastTapLabelKey = tapKey
                    if (bounds != null) lastTapRect = Rect(bounds)

                    if (effectiveLabel.isNotBlank() && bounds != null) {
                        if (settings.greenFocusBoxEnabled) {
                            focusBox?.show(bounds, durationMs = settings.focusBoxDurationMs)
                        }
                        if (settings.clickSoundEnabled) {
                            SystemBridge.cuesManager?.playFocusTick()
                        }
                    }

                    processor.dispatch(ReaderEvent.ViewClicked(effectiveSemantic))
                }

                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    val appLabel = resolveAppLabel(pkg)
                    val title = appLabel.ifBlank {
                        event.text.joinToString(" ").trim()
                    }
                    val isRealWindowSwitch = pkg.isNotBlank() && pkg != lastSeenActiveAppPkg &&
                        !NoiseFilter.isKeyboardOrImePackage(pkg) &&
                        pkg != "com.android.systemui"

                    // Pencere değiştiğinde tarama önbelleğini her zaman temizle
                    invalidateScanCache()

                    // Ekran/uygulama değiştiğinde eski yeşil odak kutusunu anında temizle
                    if (isRealWindowSwitch) {
                        lastSeenActiveAppPkg = pkg
                        focusBox?.hideImmediate()
                    }

                    // Ana ekrana dönüldüğünde önceki uygulamanın yarım kalan okumasını sustur
                    val isHomePackage = pkg.contains("launcher") || pkg == "com.miui.home" || pkg == "com.mi.android.globallauncher"
                    if (isRealWindowSwitch && isHomePackage && settings.stopSpeechOnHomeReturn) {
                        SystemBridge.stopAllSpeech()
                        liveCaption?.hideImmediate()
                    }

                    val now = System.currentTimeMillis()
                    if (!NoiseFilter.shouldAnnounceWindowTransition(
                            announceEnabled = settings.announceWindowTransitions,
                            packageName = pkg,
                            windowTitle = title,
                            ownPackage = packageName,
                            lastAnnouncedPackage = lastAnnouncedWindowPkg,
                            lastAnnouncedTimeMs = lastAnnouncedWindowTimeMs,
                            nowMs = now
                        )
                    ) {
                        return
                    }

                    val transition = if (isHomePackage) TransitionType.HOME else TransitionType.APP_OPENED
                    lastAnnouncedWindowPkg = pkg
                    lastAnnouncedWindowTimeMs = now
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
                    invalidateScanCache()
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

    private fun statusBarHeightPx(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 72
    }

    /**
     * Diyalog veya normal görünümlerde taze koordinat döndürür;
     * boş, çok küçük, status bar üstüne taşan veya tüm ekranı kaplayan konteynerlere yeşil kutu çizilmesini önler.
     */
    private fun resolveCleanTapBounds(source: AccessibilityNodeInfo?): Rect? {
        if (source == null) return null
        val dm = resources.displayMetrics
        val statusBarH = statusBarHeightPx()
        val rect = Rect()
        source.getBoundsInScreen(rect)
        if (ScanHelpers.isValidFocusBoxBounds(
                rect.left, rect.top, rect.right, rect.bottom,
                dm.widthPixels, dm.heightPixels, statusBarH, hasLabel = true
            )
        ) {
            return rect
        }
        for (i in 0 until source.childCount) {
            val child = source.getChild(i) ?: continue
            try {
                child.refresh()
                val childRect = Rect()
                child.getBoundsInScreen(childRect)
                val label = extractCombinedLabel(child)
                if (ScanHelpers.isValidFocusBoxBounds(
                        childRect.left, childRect.top, childRect.right, childRect.bottom,
                        dm.widthPixels, dm.heightPixels, statusBarH, hasLabel = label.isNotBlank()
                    )
                ) {
                    return childRect
                }
            } finally {
                safeRecycle(child)
            }
        }
        return null
    }

    fun invalidateScanCache() {
        synchronized(cacheLock) {
            cachedScanNodes = emptyList()
            cacheCreatedAtMs = 0L
        }
    }

    fun showFocusBox(
        rect: Rect,
        durationMs: Long = SystemBridge.settings.value.focusBoxDurationMs,
        generation: Long = -1L
    ) {
        focusBox?.show(rect, durationMs = durationMs, generation = generation)
    }

    fun hideFocusBox() {
        focusBox?.hide()
    }

    fun hideFocusBoxImmediate() {
        focusBox?.hideImmediate()
    }

    fun showLiveCaption(text: String) {
        liveCaption?.show(text)
    }

    fun scheduleLiveCaptionHide(delayMs: Long = LiveCaptionOverlayController.AFTER_SPEECH_HIDE_DELAY_MS) {
        liveCaption?.scheduleHideAfterSpeech(delayMs)
    }

    fun hideLiveCaption() {
        liveCaption?.hide()
    }

    fun hideLiveCaptionImmediate() {
        liveCaption?.hideImmediate()
    }

    /**
     * Kendi paketimizi, TYPE_ACCESSIBILITY_OVERLAY ve TYPE_INPUT_METHOD pencerelerini tamamen atlar.
     * `service.windows` listesini `layer` değerine göre yukarıdan aşağıya gezerek en üstteki gerçek
     * TYPE_APPLICATION penceresini (ve varsa üstündeki AlertDialog/popup pencerelerini) döndürür.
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
            val winType = win.type
            if (winType == ScanHelpers.WINDOW_TYPE_ACCESSIBILITY_OVERLAY ||
                winType == ScanHelpers.WINDOW_TYPE_INPUT_METHOD ||
                winType != ScanHelpers.WINDOW_TYPE_APPLICATION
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
            val winTitle = runCatching { win.title?.toString().orEmpty() }.getOrDefault("")
            if (!ScanHelpers.shouldInspectWindow(winType, rootPkg, packageName, winTitle)) {
                safeRecycle(root)
                continue
            }
            root.refresh()
            roots.add(root)
        }

        // Yedek: windows boşsa rootInActiveWindow kullan (overlay ve IME hariç, kendi MainActivity dâhil)
        if (roots.isEmpty()) {
            val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
            if (activeRoot != null) {
                val rootPkg = activeRoot.packageName?.toString().orEmpty()
                if (ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, rootPkg, packageName)) {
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
     * Parmakla Tara ve Seç-Dinle tek dokunuş için en küçük/spesifik düğümü bulur.
     * - 150 ms değişmez düğüm ağacı önbelleği sayesinde 185 Hz ekranlarda Main Thread/IPC kasmaz.
     * - Uzun metin bloklarında API 26+ EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY (yoksa dikey oran)
     *   ile yalnızca parmağın durduğu cümle/satırı seçip döndürür.
     */
    fun findNodeForScanAtPoint(x: Int, y: Int): ScannedNodeHit? {
        val dm = resources.displayMetrics
        val now = SystemClock.uptimeMillis()
        val snapshot = getOrBuildScanSnapshot(dm.widthPixels, dm.heightPixels, now)
        if (snapshot.isEmpty()) return null

        val best = snapshot
            .asSequence()
            .filter { it.bounds.contains(x, y) }
            .minWithOrNull(
                compareBy<CachedScanNode> { it.windowOrder }
                    .thenBy { it.area }
                    .thenByDescending { it.depth }
            ) ?: return null

        val settings = SystemBridge.settings.value
        if (settings.sentenceBySentenceLongText && SentenceSplitter.isLongTextBlock(best.label)) {
            val sentenceSlice = resolveSentenceAtPointFromLiveWindow(best, x, y)
                ?: SentenceSplitter.pickSentenceByVerticalFraction(
                    SentenceSplitter.splitSentences(best.label),
                    ((y - best.bounds.top).toFloat() / best.bounds.height().coerceAtLeast(1)).coerceIn(0f, 1f)
                )
            if (sentenceSlice != null) {
                val key = "${best.pkg}|${best.bounds.flattenToString()}|s${sentenceSlice.index}"
                return ScannedNodeHit(
                    spokenText = sentenceSlice.text,
                    bounds = best.bounds,
                    uniqueKey = key
                )
            }
        }

        val key = "${best.pkg}|${best.bounds.flattenToString()}|${best.label.lowercase()}"
        return ScannedNodeHit(
            spokenText = best.label,
            bounds = best.bounds,
            uniqueKey = key
        )
    }

    private fun getOrBuildScanSnapshot(screenW: Int, screenH: Int, nowUptimeMs: Long): List<CachedScanNode> {
        synchronized(cacheLock) {
            if (cachedScanNodes.isNotEmpty() &&
                cacheScreenW == screenW &&
                cacheScreenH == screenH &&
                (nowUptimeMs - cacheCreatedAtMs) < SCAN_CACHE_TTL_MS
            ) {
                return cachedScanNodes
            }
        }

        val roots = collectCandidateRoots()
        if (roots.isEmpty()) return emptyList()

        val built = mutableListOf<CachedScanNode>()
        val statusBarH = statusBarHeightPx()
        try {
            for ((winIndex, root) in roots.withIndex()) {
                val winNodes = mutableListOf<CachedScanNode>()
                collectSnapshotNodes(root, screenW, screenH, statusBarH, winIndex, winNodes, 0)
                if (winNodes.isNotEmpty()) {
                    built.addAll(winNodes)
                    // En üstteki gerçek TYPE_APPLICATION penceresi yeterlidir; alttakileri tarayıp yavaşlatma
                    break
                }
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }

        synchronized(cacheLock) {
            cachedScanNodes = built
            cacheCreatedAtMs = SystemClock.uptimeMillis()
            cacheScreenW = screenW
            cacheScreenH = screenH
        }
        return built
    }

    private fun collectSnapshotNodes(
        node: AccessibilityNodeInfo?,
        screenW: Int,
        screenH: Int,
        statusBarH: Int,
        windowOrder: Int,
        out: MutableList<CachedScanNode>,
        depth: Int
    ) {
        if (node == null || depth > 45 || out.size >= 420) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val isWholeScreenWrapper = !rect.isEmpty && rect.width() >= screenW - 12 && rect.height() >= screenH - 12

        if (!rect.isEmpty && !isWholeScreenWrapper && rect.bottom > statusBarH + 4 && rect.width() > 6 && rect.height() > 6) {
            val directLabel = extractCombinedLabel(node)
            if (directLabel.isNotBlank() &&
                !NoiseFilter.isActionModeToolbarLabel(directLabel, node.viewIdResourceName, node.className?.toString())
            ) {
                val area = rect.width().toLong().coerceAtLeast(1L) * rect.height().toLong().coerceAtLeast(1L)
                out.add(
                    CachedScanNode(
                        label = directLabel,
                        bounds = Rect(rect),
                        pkg = node.packageName?.toString().orEmpty(),
                        area = area,
                        depth = depth,
                        windowOrder = windowOrder
                    )
                )
            } else if (node.childCount in 1..6 && rect.height() <= (screenH * 0.22f).toInt()) {
                val rowLabels = LinkedHashSet<String>()
                collectRowChildLabels(node, rowLabels, 0, 3)
                val merged = rowLabels.take(4).joinToString(". ")
                if (merged.isNotBlank() &&
                    !NoiseFilter.isActionModeToolbarLabel(merged, node.viewIdResourceName, node.className?.toString())
                ) {
                    val area = rect.width().toLong().coerceAtLeast(1L) * rect.height().toLong().coerceAtLeast(1L) + 1000L
                    out.add(
                        CachedScanNode(
                            label = merged,
                            bounds = Rect(rect),
                            pkg = node.packageName?.toString().orEmpty(),
                            area = area,
                            depth = depth,
                            windowOrder = windowOrder
                        )
                    )
                }
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                collectSnapshotNodes(child, screenW, screenH, statusBarH, windowOrder, out, depth + 1)
            } finally {
                safeRecycle(child)
            }
        }
    }

    /**
     * Birincil: API 26+ EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY ile parmağa en yakın karakterin cümlesini bulur.
     * Yedek: Dikey oran ((y - rect.top) / rect.height()) ile metin dilimini eşler (Gemini / WebView / Compose).
     */
    private fun resolveSentenceAtPointFromLiveWindow(
        target: CachedScanNode,
        x: Int,
        y: Int
    ): SentenceSplitter.SentenceSlice? {
        val roots = collectCandidateRoots(pointX = x, pointY = y)
        try {
            for (root in roots) {
                val liveNode = findNodeMatchingBounds(root, target.bounds, 0)
                if (liveNode != null) {
                    try {
                        val slice = resolveSentenceSliceForNode(liveNode, target.label, target.bounds, x, y)
                        if (slice != null) return slice
                    } finally {
                        safeRecycle(liveNode)
                    }
                }
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }
        return null
    }

    private fun findNodeMatchingBounds(
        node: AccessibilityNodeInfo?,
        targetBounds: Rect,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 45) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect == targetBounds && extractCombinedLabel(node).isNotBlank()) {
            return node
        }
        if (!rect.isEmpty && !Rect.intersects(rect, targetBounds)) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findNodeMatchingBounds(child, targetBounds, depth + 1)
            if (match != null) {
                if (match !== child) safeRecycle(child)
                return match
            }
            safeRecycle(child)
        }
        return null
    }

    private fun resolveSentenceSliceForNode(
        node: AccessibilityNodeInfo,
        fullText: String,
        bounds: Rect,
        rawX: Int,
        rawY: Int
    ): SentenceSplitter.SentenceSlice? {
        val slices = SentenceSplitter.splitSentences(fullText)
        if (slices.isEmpty()) return null
        if (slices.size == 1) return slices[0]

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val textLen = fullText.length.coerceAtMost(2000)
            val extrasArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, textLen)
            }
            val refreshed = runCatching {
                node.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, extrasArgs)
            }.getOrDefault(false)

            if (refreshed) {
                val locations: Array<RectF>? = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        node.extras.getParcelableArray(
                            AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY,
                            RectF::class.java
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        node.extras.getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)
                            ?.filterIsInstance<RectF>()
                            ?.toTypedArray()
                    }
                }.getOrNull()

                if (!locations.isNullOrEmpty()) {
                    var bestIdx = -1
                    var bestDistSq = Float.MAX_VALUE
                    val px = rawX.toFloat()
                    val py = rawY.toFloat()
                    for (i in locations.indices) {
                        val r = locations[i] ?: continue
                        if (r.isEmpty) continue
                        val cx = r.centerX()
                        val cy = r.centerY()
                        // Dikey uzaklığı biraz daha ağır tart ki aynı satırdaki doğru cümleye yapışsın
                        val dx = px - cx
                        val dy = (py - cy) * 1.4f
                        val dSq = dx * dx + dy * dy
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq
                            bestIdx = i
                        }
                    }
                    if (bestIdx >= 0) {
                        SentenceSplitter.pickSentenceByCharIndex(slices, bestIdx)?.let { return it }
                    }
                }
            }
        }

        val fraction = ((rawY - bounds.top).toFloat() / bounds.height().coerceAtLeast(1)).coerceIn(0f, 1f)
        return SentenceSplitter.pickSentenceByVerticalFraction(slices, fraction)
    }

    /**
     * Seç ve Dinle yeşil dikdörtgeni için:
     * Yalnızca gerçek TYPE_APPLICATION penceresinde çizilen kutuya değen (`Rect.intersects`)
     * metinleri yukarıdan aşağıya (`rect.top`, sonra `rect.left`) sırasıyla döndürür.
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
        val rawItems = mutableListOf<ScanHelpers.IntersectedTextItem>()
        try {
            for (root in roots) {
                val winItems = mutableListOf<ScanHelpers.IntersectedTextItem>()
                collectNodesInRect(root, normalizedTarget, dm.widthPixels, dm.heightPixels, winItems, 0)
                if (winItems.isNotEmpty()) {
                    rawItems.addAll(winItems)
                    break
                }
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }

        return ScanHelpers.filterAndSortIntersecting(
            selectionLeft = normalizedTarget.left,
            selectionTop = normalizedTarget.top,
            selectionRight = normalizedTarget.right,
            selectionBottom = normalizedTarget.bottom,
            items = rawItems
        ).map { it.text to Rect(it.left, it.top, it.right, it.bottom) }
    }

    private fun collectNodesInRect(
        node: AccessibilityNodeInfo?,
        target: Rect,
        screenW: Int,
        screenH: Int,
        out: MutableList<ScanHelpers.IntersectedTextItem>,
        depth: Int
    ): Boolean {
        if (node == null || depth > 45 || out.size >= 120) return false

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val intersects = !rect.isEmpty && Rect.intersects(target, rect)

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

        if (!intersects) return childContributed

        val isWholeScreenWrapper = rect.width() >= screenW - 12 && rect.height() >= screenH - 12
        if (isWholeScreenWrapper) return childContributed

        val ownPrimary = extractCombinedLabel(node)
        if (ownPrimary.isNotBlank() &&
            !NoiseFilter.isActionModeToolbarLabel(ownPrimary, node.viewIdResourceName, node.className?.toString())
        ) {
            val hasDirectText = !node.text.isNullOrBlank()
            if (!childContributed || hasDirectText || node.childCount == 0) {
                out.add(
                    ScanHelpers.IntersectedTextItem(
                        text = ownPrimary,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom
                    )
                )
                return true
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
                if (lines.isNotEmpty()) break
            }
        } finally {
            roots.forEach { safeRecycle(it) }
        }
        return lines.toList()
    }

    private fun collectTextsRecursive(node: AccessibilityNodeInfo?, out: MutableSet<String>, depth: Int) {
        if (node == null || depth > 36 || out.size >= 80) return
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

    /**
     * Parmakla Tara modunda kısa tıklamayı alttaki uygulamaya/simgeye iletmek için
     * tam (rawX, rawY) koordinatına gerçek sistem dokunuşu gönderir.
     */
    fun dispatchTapAt(x: Float, y: Float, onFinished: () -> Unit): Boolean {
        invalidateScanCache()
        SystemBridge.recordLastTapPoint(x.toInt(), y.toInt())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onFinished()
            return false
        }
        val safeX = x.coerceAtLeast(1f)
        val safeY = y.coerceAtLeast(1f)
        val path = Path().apply { moveTo(safeX, safeY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 32L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.post(onFinished)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.post(onFinished)
            }
        }
        val dispatched = runCatching {
            dispatchGesture(gesture, callback, mainHandler)
        }.getOrDefault(false)
        if (!dispatched) {
            mainHandler.post(onFinished)
        }
        return dispatched
    }

    /**
     * Parmakla Tara açıkken 2 parmakla kaydırma hareketini alttaki ana ekran / listeye iletir.
     */
    fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 200L,
        onFinished: () -> Unit
    ): Boolean {
        invalidateScanCache()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onFinished()
            return false
        }
        val path = Path().apply {
            moveTo(startX.coerceAtLeast(1f), startY.coerceAtLeast(1f))
            lineTo(endX.coerceAtLeast(1f), endY.coerceAtLeast(1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(100L, 450L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.post(onFinished)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.post(onFinished)
            }
        }
        val dispatched = runCatching {
            dispatchGesture(gesture, callback, mainHandler)
        }.getOrDefault(false)
        if (!dispatched) {
            mainHandler.post(onFinished)
        }
        return dispatched
    }

    /**
     * Önce dispatchGesture ile gerçek kaydırmayı dener; HyperOS gesture'ı iptal ederse veya
     * false dönerse otomatik olarak o noktadaki scrollable AccessibilityNodeInfo üzerinde
     * ACTION_SCROLL_FORWARD / ACTION_SCROLL_BACKWARD çalıştırır.
     */
    fun dispatchSwipeWithScrollFallback(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 210L,
        onFinished: () -> Unit
    ): Boolean {
        val direction = ScanHelpers.classifySwipeDirection(endX - startX, endY - startY)
        val forward = ScanHelpers.isForwardScroll(direction)
        val dm = resources.displayMetrics
        val (targetEndX, targetEndY) = ScanHelpers.computeExpandedSwipeEnd(
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels
        )

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            val ok = performSmartScrollAt(startX.toInt(), startY.toInt(), forward)
            mainHandler.post(onFinished)
            return ok
        }

        val path = Path().apply {
            moveTo(startX.coerceAtLeast(1f), startY.coerceAtLeast(1f))
            lineTo(targetEndX.coerceAtLeast(1f), targetEndY.coerceAtLeast(1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(110L, 420L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.post(onFinished)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                performSmartScrollAt(startX.toInt(), startY.toInt(), forward)
                mainHandler.post(onFinished)
            }
        }
        val dispatched = runCatching {
            dispatchGesture(gesture, callback, mainHandler)
        }.getOrDefault(false)
        if (!dispatched) {
            val fallbackOk = performSmartScrollAt(startX.toInt(), startY.toInt(), forward)
            mainHandler.post(onFinished)
            return fallbackOk
        }
        return true
    }

    /**
     * Mini ▲ / ▼ düğmeleri için garantili kaydırma:
     * Önce doğrudan en iyi kaydırılabilir düğümde ACTION_SCROLL_FORWARD / BACKWARD çalıştırır
     * (uzun SMS ve listelerde anlık ve %100 güvenilir); bulunamazsa dispatchSwipe kullanır.
     */
    fun scrollByButton(forward: Boolean, onFinished: () -> Unit): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2
        val cy = dm.heightPixels / 2
        if (performSmartScrollAt(cx, cy, forward)) {
            mainHandler.post(onFinished)
            return true
        }
        val startY = if (forward) dm.heightPixels * 0.72f else dm.heightPixels * 0.30f
        val endY = if (forward) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f
        return dispatchSwipe(cx.toFloat(), startY, cx.toFloat(), endY, durationMs = 240L, onFinished = onFinished)
    }

    /**
     * Belirtilen (x, y) noktasında (yoksa penceredeki en büyük) kaydırılabilir düğümü bulup
     * ACTION_SCROLL_FORWARD / ACTION_SCROLL_BACKWARD uygular.
     */
    fun performSmartScrollAt(x: Int, y: Int, forward: Boolean): Boolean {
        val targetAction = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }

        val roots = collectCandidateRoots(pointX = x, pointY = y).ifEmpty { collectCandidateRoots() }
        if (roots.isEmpty()) return false

        try {
            val atPointMatches = mutableListOf<ScrollCandidate>()
            val anyMatches = mutableListOf<ScrollCandidate>()
            for ((winIndex, root) in roots.withIndex()) {
                collectScrollableCandidates(root, x, y, targetAction, winIndex, 0, atPointMatches, anyMatches)
                if (atPointMatches.isNotEmpty() || anyMatches.isNotEmpty()) break
            }

            // Nokta içindeki en küçük kaydırılabilir konteyner (ör. iç içe ViewPager/RecyclerView) önceliklidir.
            val ordered = atPointMatches.sortedWith(
                compareBy<ScrollCandidate> { it.windowOrder }.thenBy { it.area }.thenByDescending { it.depth }
            ) + anyMatches.sortedWith(
                compareBy<ScrollCandidate> { it.windowOrder }.thenByDescending { it.area }
            )

            for (candidate in ordered) {
                val ok = runCatching { candidate.node.performAction(targetAction) }.getOrDefault(false)
                if (ok) return true
            }
            return false
        } finally {
            roots.forEach { safeRecycle(it) }
        }
    }

    private data class ScrollCandidate(
        val node: AccessibilityNodeInfo,
        val area: Long,
        val depth: Int,
        val windowOrder: Int
    )

    private fun collectScrollableCandidates(
        node: AccessibilityNodeInfo?,
        x: Int,
        y: Int,
        targetAction: Int,
        windowOrder: Int,
        depth: Int,
        atPointOut: MutableList<ScrollCandidate>,
        anyOut: MutableList<ScrollCandidate>
    ) {
        if (node == null || depth > 45) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val hasAction = node.actionList.any { it.id == targetAction }
        if ((node.isScrollable || hasAction) && !rect.isEmpty) {
            val area = rect.width().toLong().coerceAtLeast(1L) * rect.height().toLong().coerceAtLeast(1L)
            val candidate = ScrollCandidate(node, area, depth, windowOrder)
            if (hasAction || node.isScrollable) {
                if (rect.contains(x, y)) {
                    atPointOut.add(candidate)
                } else {
                    anyOut.add(candidate)
                }
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectScrollableCandidates(child, x, y, targetAction, windowOrder, depth + 1, atPointOut, anyOut)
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
        invalidateScanCache()
        focusBox?.destroy()
        focusBox = null
        liveCaption?.destroy()
        liveCaption = null
        SystemBridge.detachAccessibilityService(this)
        super.onDestroy()
    }

    companion object {
        private const val SCAN_CACHE_TTL_MS = 150L
    }
}
