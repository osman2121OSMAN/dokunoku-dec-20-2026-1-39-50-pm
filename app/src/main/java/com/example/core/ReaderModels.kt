package com.example.core

/**
 * DokunOku Lite v1.4.0 çekirdek veri modelleri.
 */
enum class VerbosityProfile(val labelTr: String, val descTr: String) {
    HIGH("Yüksek", "Tüm durum ve liste konumları"),
    MEDIUM("Orta", "Metin, durum ve sıra"),
    LOW("Düşük", "Yalnızca ana metin"),
    CUSTOM("Özel", "Kullanıcı ayarına göre")
}

enum class UnlabeledIconPolicy(val labelTr: String) {
    SILENT("Sessiz geç"),
    CLICK_SOUND_ONLY("Yalnızca tıklama sesi"),
    ANNOUNCE_ROLE_POSITION("Konum ve rol söyle")
}

enum class SmartBrowseUnit(val labelTr: String) {
    HEADING("Başlık"),
    LINK("Bağlantı"),
    CONTROL("Kontrol"),
    PARAGRAPH("Paragraf"),
    WORD("Kelime")
}

enum class PasswordSpeakMode(val labelTr: String) {
    LABEL_ONLY("Sadece 'Şifre alanı'"),
    DOT_COUNT("Nokta sayısı"),
    SILENT("Sessiz")
}

enum class MediaVolumeRatio(val percent: Int, val label: String) {
    P25(25, "%25"),
    P50(50, "%50"),
    P75(75, "%75"),
    P100(100, "%100")
}

enum class EventPriority {
    LOW, NORMAL, HIGH, CRITICAL
}

enum class TransitionType(val labelTr: String) {
    APP_OPENED("Açıldı"),
    TAB_CHANGED("Sekme"),
    BACKGROUND("Arka plana alındı"),
    HOME("Ana ekran"),
    RECENTS("Son uygulamalar"),
    DIALOG_OPENED("Pencere açıldı")
}

data class SemanticNode(
    val id: String,
    val text: String? = null,
    val contentDescription: String? = null,
    val roleLabel: String = "Öğe",
    val stateLabel: String? = null,
    val hintText: String? = null,
    val isPassword: Boolean = false,
    val isLiveRegion: Boolean = false,
    val collectionIndex: Int? = null,
    val collectionCount: Int? = null,
    val inCollection: Boolean = false,
    val browseUnit: SmartBrowseUnit = SmartBrowseUnit.CONTROL,
    val parent: SemanticNode? = null,
    val children: List<SemanticNode> = emptyList(),
    val packageName: String = "com.aistudio.dokunoku.pfrxkt"
)

sealed interface ReaderEvent {
    val priority: EventPriority
    val timestampMs: Long

    data class ViewClicked(
        val node: SemanticNode,
        override val priority: EventPriority = EventPriority.HIGH,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : ReaderEvent

    data class WindowTransition(
        val windowTitle: String,
        val transitionType: TransitionType,
        val packageName: String = "com.aistudio.dokunoku.pfrxkt",
        override val priority: EventPriority = EventPriority.NORMAL,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : ReaderEvent

    data class Scrolled(
        val visibleStart: Int,
        val visibleEnd: Int,
        val totalItems: Int,
        val atBoundary: Boolean = false,
        override val priority: EventPriority = EventPriority.LOW,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : ReaderEvent

    data class SelectionChanged(
        val label: String,
        val selectedState: String,
        val role: String = "Anahtar",
        override val priority: EventPriority = EventPriority.HIGH,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : ReaderEvent

    data class DirectAnnouncement(
        val text: String,
        val flushQueue: Boolean = true,
        override val priority: EventPriority = EventPriority.CRITICAL,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : ReaderEvent
}

enum class FocusBoxDuration(val durationMs: Long, val labelTr: String) {
    ONE_SEC(1000L, "1 sn"),
    TWO_SEC(2000L, "2 sn"),
    FOUR_SEC(4000L, "4 sn"),
    UNTIL_NEXT_TAP(-1L, "Bir sonraki tıklamaya kadar");

    companion object {
        fun fromMs(ms: Long): FocusBoxDuration =
            entries.firstOrNull { it.durationMs == ms } ?: TWO_SEC
    }
}

data class ReaderSettings(
    val engineEnabled: Boolean = true,
    val optionalFocusModeEnabled: Boolean = false,
    // Videodaki istek: "14 ila 28 arası, toplam 29" varsayılan KAPALI
    val announceScrollPosition: Boolean = false,
    // v1.9.0: Normal kullanımda otomatik "... Açıldı" anonsları varsayılan KAPALI
    val announceWindowTransitions: Boolean = false,
    val announceCollectionIndex: Boolean = true,
    val announceElementRole: Boolean = false,
    val announceHints: Boolean = false,
    // v1.5.0: Tekrarlı anahtar/buton okumasını önlemek için varsayılan 700 ms
    val debounceWindowMs: Int = 700,
    val reduceDelayMs: Int = 0,
    val greenFocusBoxEnabled: Boolean = true,
    // v1.5.0: Varsayılan 2 sn (1 sn / 2 sn / 4 sn / Bir sonraki tıklamaya kadar)
    val focusBoxDurationMs: Long = FocusBoxDuration.TWO_SEC.durationMs,
    val clickSoundEnabled: Boolean = true,
    // Canlı alt yazı / konuşma çıktısı çubuğu (varsayılan AÇIK)
    val liveCaptionEnabled: Boolean = true,
    val unlabeledIconPolicy: UnlabeledIconPolicy = UnlabeledIconPolicy.SILENT,
    val verbosityProfile: VerbosityProfile = VerbosityProfile.MEDIUM,
    val passwordSpeakMode: PasswordSpeakMode = PasswordSpeakMode.LABEL_ONLY,
    val selectedTtsEngine: String = "",
    val selectedVoiceName: String = "",
    val speechRate: Float = 1.05f,
    val speechPitch: Float = 1.0f,
    val mediaVolumeRatio: MediaVolumeRatio = MediaVolumeRatio.P100,
    val audioDuckingEnabled: Boolean = true,
    val languageTag: String = "tr-TR",
    val autoDetectLanguage: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val floatingBubbleEnabled: Boolean = true,
    val bubblePosX: Int = -1,
    val bubblePosY: Int = -1,
    val scanBarPosX: Int = -1,
    val scanBarPosY: Int = -1,
    val stopSpeechOnHomeReturn: Boolean = true,
    val shortenUrlsInTts: Boolean = true,
    val sentenceBySentenceLongText: Boolean = true,
    val darkThemeEnabled: Boolean = true
)
