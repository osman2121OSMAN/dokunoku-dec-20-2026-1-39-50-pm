package com.example.core

/**
 * DokunOku Lite v1.8.0 — Saf Kotlin (unit test edilebilir) Parmakla Tara, Flick/Kaydırma,
 * Pencere Filtreleme ve Yeşil Odak Kutusu güvenlik yardımcıları.
 */
object ScanHelpers {
    const val SHORT_TAP_MAX_MOVE_PX = 18f
    const val SHORT_TAP_MAX_DURATION_MS = 250L
    const val TWO_FINGER_MIN_SWIPE_PX = 36f
    const val FLICK_MIN_VELOCITY_PX_PER_SEC = 350f
    const val FLICK_MIN_DISTANCE_PX = 60f
    const val FLICK_MAX_DURATION_MS = 650L

    enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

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
     * v1.9.1 Tek parmak doğal kaydırma algılayıcı:
     * Yavaş gezdirme (< 350 px/sn) = öğe/satır oku;
     * Doğal kaydırma (>= 60 px ve >= 350 px/sn) = alt uygulamaya scroll ilet.
     */
    fun isFlickGesture(
        distancePx: Float,
        durationMs: Long,
        velocityX: Float,
        velocityY: Float,
        minVelocityPxPerSec: Float = FLICK_MIN_VELOCITY_PX_PER_SEC,
        minDistancePx: Float = FLICK_MIN_DISTANCE_PX,
        maxDurationMs: Long = FLICK_MAX_DURATION_MS
    ): Boolean {
        if (durationMs !in 1..maxDurationMs) return false
        if (distancePx < minDistancePx) return false
        val speed = kotlin.math.hypot(velocityX.toDouble(), velocityY.toDouble()).toFloat()
        return speed >= minVelocityPxPerSec
    }

    /**
     * Parmak hareket vektöründen kaydırma yönünü belirler.
     * Parmak yukarı (dy < 0) -> içerik aşağı akar (DOWN / SCROLL_FORWARD).
     */
    fun classifySwipeDirection(dx: Float, dy: Float): ScrollDirection {
        return if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
            if (dy < 0f) ScrollDirection.DOWN else ScrollDirection.UP
        } else {
            if (dx < 0f) ScrollDirection.RIGHT else ScrollDirection.LEFT
        }
    }

    /**
     * ACTION_SCROLL_FORWARD (true) veya ACTION_SCROLL_BACKWARD (false) eşleşmesi.
     */
    fun isForwardScroll(direction: ScrollDirection): Boolean {
        return direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT
    }

    /**
     * Kısa ama hızlı bir flick'in HyperOS listelerinde/ana ekranda rahatça tetiklenmesi için
     * kaydırma bitiş noktasını güvenli ekran sınırları içinde uzatır.
     */
    fun computeExpandedSwipeEnd(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Float, Float> {
        val dx = endX - startX
        val dy = endY - startY
        val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist < 1f) return endX to endY

        val minTarget = if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
            screenHeight * 0.34f
        } else {
            screenWidth * 0.42f
        }
        val scale = if (dist < minTarget) minTarget / dist else 1f
        val margin = 28f
        val maxW = (screenWidth - margin).coerceAtLeast(margin + 1f)
        val maxH = (screenHeight - margin).coerceAtLeast(margin + 1f)
        val outX = (startX + dx * scale).coerceIn(margin, maxW)
        val outY = (startY + dy * scale).coerceIn(margin, maxH)
        return outX to outY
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
