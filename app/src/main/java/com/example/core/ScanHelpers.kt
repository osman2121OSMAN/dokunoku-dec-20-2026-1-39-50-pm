package com.example.core

/**
 * DokunOku Lite v1.6.0 — Saf Kotlin (unit test edilebilir) Parmakla Tara ve Pencere Filtreleme yardımcıları.
 */
object ScanHelpers {
    const val SHORT_TAP_MAX_MOVE_PX = 18f
    const val SHORT_TAP_MAX_DURATION_MS = 250L

    /**
     * AccessibilityWindowInfo sabitleriyle uyumlu pencere tipi filtrelemesi.
     * - TYPE_APPLICATION = 1
     * - TYPE_INPUT_METHOD = 2
     * - TYPE_SYSTEM = 3
     * - TYPE_ACCESSIBILITY_OVERLAY = 4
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
     * Kendi paketimizi, erişilebilirlik overlay'lerini ve klavye (IME) pencerelerini dışlar;
     * yalnızca gerçek TYPE_APPLICATION pencerelerini (ve popup/diyalogları) kabul eder.
     */
    fun shouldInspectWindow(
        windowType: Int,
        windowPackage: String,
        ownPackage: String
    ): Boolean {
        if (windowType == WINDOW_TYPE_ACCESSIBILITY_OVERLAY) return false
        if (windowType == WINDOW_TYPE_INPUT_METHOD) return false
        if (windowType != WINDOW_TYPE_APPLICATION) return false
        if (windowPackage.isNotBlank() && windowPackage == ownPackage) return false
        if (NoiseFilter.isKeyboardOrImePackage(windowPackage)) return false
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
