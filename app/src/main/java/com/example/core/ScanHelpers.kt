package com.example.core

/**
 * DokunOku Lite v1.7.0 — Saf Kotlin (unit test edilebilir) Parmakla Tara, Pencere Filtreleme
 * ve Yeşil Odak Kutusu güvenlik yardımcıları.
 */
object ScanHelpers {
    const val SHORT_TAP_MAX_MOVE_PX = 18f
    const val SHORT_TAP_MAX_DURATION_MS = 250L
    const val TWO_FINGER_MIN_SWIPE_PX = 48f

    /**
     * AccessibilityWindowInfo sabitleriyle uyumlu pencere tipi sabitleri.
     * - TYPE_APPLICATION = 1
     * - TYPE_INPUT_METHOD = 2
     * - TYPE_SYSTEM = 3
     * - TYPE_ACCESSIBILITY_OVERLAY = 4
     * - TYPE_APPLICATION_OVERLAY (API 26+) = 2038 (TYPE_APPLICATION değildir, zaten elenir)
     */
    const val WINDOW_TYPE_APPLICATION = 1
    const val WINDOW_TYPE_INPUT_METHOD = 2
    const val WINDOW_TYPE_SYSTEM = 3
    const val WINDOW_TYPE_ACCESSIBILITY_OVERLAY = 4

    /**
     * Parmakla Tara katmanında kısa tıklama mı yoksa kaydırma/gezdirme mi yapıldığını belirler.
     */
    fun isShortTapGesture(
        maxMoveDistancePx: Float,
        durationMs: Long,
        maxMoveThresholdPx: Float = SHORT_TAP_MAX_MOVE_PX,
        maxDurationMs: Long = SHORT_TAP_MAX_DURATION_MS
    ): Boolean {
        return durationMs in 0..maxDurationMs && maxMoveDistancePx < maxMoveThresholdPx
    }

    /**
     * 2 parmakla kaydırma hareketinin gerçek bir sayfa/liste kaydırması olup olmadığını kontrol eder.
     */
    fun isValidSwipeDistance(distancePx: Float, minSwipePx: Float = TWO_FINGER_MIN_SWIPE_PX): Boolean {
        return distancePx >= minSwipePx
    }

    /**
     * v1.7.0: Kendi paket adımızdan yalnızca OVERLAY pencerelerini atlar;
     * DokunOku'nun kendi TYPE_APPLICATION penceresi (MainActivity) taramaya dâhil edilir!
     * Klavye (IME) ve erişilebilirlik overlay'leri her zaman atlanır.
     */
    fun shouldInspectWindow(
        windowType: Int,
        windowPackage: String,
        ownPackage: String,
        windowTitle: String = ""
    ): Boolean {
        if (windowType == WINDOW_TYPE_ACCESSIBILITY_OVERLAY) return false
        if (windowType == WINDOW_TYPE_INPUT_METHOD) return false
        if (windowType != WINDOW_TYPE_APPLICATION) return false
        if (NoiseFilter.isKeyboardOrImePackage(windowPackage)) return false

        // Kendi paketimizde yalnızca gerçek Activity (MainActivity) taranır; overlay başlığı taşıyanlar elenir.
        if (windowPackage.isNotBlank() && windowPackage == ownPackage) {
            val t = windowTitle.lowercase()
            if (t.contains("dokunoku overlay") || t.contains("tara açık") || t.contains("seç ve dinle overlay")) {
                return false
            }
        }
        return true
    }

    /**
     * Sağ üstte / status bar alanında veya boş düğümlerde yeşil kutu çizilmesini önler.
     */
    fun isValidFocusBoxBounds(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int,
        statusBarHeightPx: Int,
        hasLabel: Boolean = true
    ): Boolean {
        if (!hasLabel) return false
        val w = right - left
        val h = bottom - top
        if (w <= 6 || h <= 6) return false
        if (right <= 0 || bottom <= 0) return false
        if (screenWidth > 0 && left >= screenWidth) return false
        if (screenHeight > 0 && top >= screenHeight) return false
        // Status bar / çentik üst bandının tamamen içinde kalan kutuları çizme
        if (statusBarHeightPx > 0 && bottom <= statusBarHeightPx + 4) return false
        // Tüm ekranı kaplayan boş konteynerlere kutu çizme
        if (screenWidth > 0 && screenHeight > 0 && w >= screenWidth - 10 && h >= screenHeight - 10) return false
        return true
    }

    data class IntersectedTextItem(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    /**
     * Yalnızca çizilen seçim kutusuna değen (Rect.intersects) metinleri yukarıdan aşağıya,
     * aynı satırda soldan sağa sıralayıp tekrarsız döndürür.
     */
    fun filterAndSortIntersecting(
        selectionLeft: Int,
        selectionTop: Int,
        selectionRight: Int,
        selectionBottom: Int,
        items: List<IntersectedTextItem>
    ): List<IntersectedTextItem> {
        val selL = minOf(selectionLeft, selectionRight)
        val selT = minOf(selectionTop, selectionBottom)
        val selR = maxOf(selectionLeft, selectionRight)
        val selB = maxOf(selectionTop, selectionBottom)

        val seen = LinkedHashSet<String>()
        return items
            .filter { item ->
                item.text.isNotBlank() &&
                    item.left < selR &&
                    selL < item.right &&
                    item.top < selB &&
                    selT < item.bottom
            }
            .sortedWith(compareBy({ it.top }, { it.left }))
            .filter { item -> seen.add(item.text.trim()) }
    }
}
