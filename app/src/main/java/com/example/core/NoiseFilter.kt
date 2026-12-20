package com.example.core

import java.util.Locale

/**
 * Videodaki istenmeyen gürültü ve kendi kendine odaklanma sorunlarını engelleyen filtre:
 * - Klavye (IME) ve "Sağ el" / "Klavye" açıldı anonslarını bastırır.
 * - "Tümünü seç", "Kes", "Kopyala", "Yapıştır", "Daha fazla" araç çubuğu metinlerini engeller.
 * - DokunOku'nun kendi geçici pencere/toast olaylarını yoksayar.
 */
object NoiseFilter {

    private val IME_PACKAGE_MARKERS = listOf(
        "inputmethod",
        "gboard",
        "honeyboard",
        "miui.ime",
        "sogou",
        "swiftkey",
        "kika",
        "latin",
        "emoji",
        "voiceinput",
        ".ime"
    )

    private val SYSTEM_NOISE_PACKAGES = setOf(
        "com.android.systemui",
        "com.android.settings.intelligence",
        "com.miui.securitycenter.overlay",
        "com.miui.screenrecorder",
        "com.android.screenrecorder"
    )

    private val ACTION_MODE_TOOLBAR_LABELS = setOf(
        "tümünü seç",
        "select all",
        "kes",
        "cut",
        "kopyala",
        "copy",
        "yapıştır",
        "paste",
        "panoya kopyala",
        "otomatik doldur",
        "autofill",
        "daha fazla",
        "paylaş",
        "share",
        "sağ el",
        "sol el"
    )

    private val NOISY_WINDOW_TITLES = listOf(
        "klavye",
        "keyboard",
        "sağ el",
        "sol el",
        "araç çubuğu",
        "toolbar",
        "kişiselleştirme",
        "dokunoku",
        "daha fazla",
        "sistem arayüzü",
        "sistem kullanıcı arayüzü",
        "system ui",
        "bildirim gölgesi",
        "gezinti çubuğu",
        "durum çubuğu",
        "popupwindow",
        "seçim menüsü",
        "app finder",
        "uygulama bulucu",
        "kayıt durduruldu",
        "kayıt başladı",
        "ekran kaydı",
        "ekran kaydedici",
        "screen recorder",
        "screen recording",
        "ekran görüntüsü kaydedildi",
        "ekran görüntüsü alındı",
        "screenshot saved",
        "toast",
        "durum mesajı"
    )

    fun isKeyboardOrImePackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val p = packageName.lowercase(Locale.ROOT)
        return IME_PACKAGE_MARKERS.any { marker -> marker in p }
    }

    fun isNoisyWindowTransition(packageName: String, windowTitle: String, ownPackage: String): Boolean {
        if (packageName.isBlank() || windowTitle.isBlank()) return true
        if (packageName == ownPackage) return true
        if (isKeyboardOrImePackage(packageName)) return true
        if (packageName in SYSTEM_NOISE_PACKAGES) return true

        val lower = windowTitle.trim().lowercase(Locale.ROOT)
        if (lower in ACTION_MODE_TOOLBAR_LABELS) return true
        return NOISY_WINDOW_TITLES.any { marker -> marker in lower }
    }

    /**
     * v1.9.0 Pencere geçiş politikası:
     * - Varsayılan kapalıyken (announceEnabled = false) hiçbir "... Açıldı" anonsu yapılmaz.
     * - Açıkken aynı packageName içindeki alt ekran/Back dönüşleri susturulur.
     * - Farklı uygulama geçişlerinde minimum 5 saniye (cooldownMs) bekleme uygulanır.
     */
    fun shouldAnnounceWindowTransition(
        announceEnabled: Boolean,
        packageName: String,
        windowTitle: String,
        ownPackage: String,
        lastAnnouncedPackage: String,
        lastAnnouncedTimeMs: Long,
        nowMs: Long,
        cooldownMs: Long = SentenceSplitter.WINDOW_COOLDOWN_MS
    ): Boolean {
        if (!announceEnabled) return false
        if (isNoisyWindowTransition(packageName, windowTitle, ownPackage)) return false
        if (packageName == lastAnnouncedPackage) return false
        if (lastAnnouncedTimeMs > 0L && (nowMs - lastAnnouncedTimeMs) < cooldownMs) return false
        return true
    }

    fun isActionModeToolbarLabel(text: String, viewId: String? = null, className: String? = null): Boolean {
        val clean = text.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        if (clean in ACTION_MODE_TOOLBAR_LABELS) return true

        val idLower = viewId.orEmpty().lowercase(Locale.ROOT)
        if ("floating_toolbar" in idLower || "action_mode" in idLower || "selection_toolbar" in idLower) {
            return true
        }
        val clsLower = className.orEmpty().lowercase(Locale.ROOT)
        if ("floatingtoolbar" in clsLower || "actionmode" in clsLower) {
            return true
        }
        // Combined copy/paste strip e.g. "Tümünü seç Kes Kopyala"
        if (clean.contains("tümünü seç") && (clean.contains("kopyala") || clean.contains("kes"))) {
            return true
        }
        return false
    }
}
