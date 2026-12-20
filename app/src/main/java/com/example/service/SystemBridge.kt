package com.example.service

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.example.audio.HapticAndAudioCueManager
import com.example.audio.TtsManager
import com.example.core.EventProcessor
import com.example.core.ReaderEvent
import com.example.core.ReaderSettings
import com.example.data.SettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ScannedNodeHit(
    val spokenText: String,
    val bounds: Rect,
    val uniqueKey: String
)

/**
 * Hafif süreç içi köprü: SmartReaderAccessibilityService, FloatingOverlayService ve MainActivity arasında
 * tek TTS motoru, canlı alt yazı çubuğu, yeşil odak çerçevesi ve ayar akışını paylaşır.
 */
object SystemBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var initialized = false

    @Volatile
    var appContext: Context? = null
        private set

    var ttsManager: TtsManager? = null
        private set
    var cuesManager: HapticAndAudioCueManager? = null
        private set
    var eventProcessor: EventProcessor? = null
        private set
    var settingsDataStore: SettingsDataStore? = null
        private set

    private val _settings = MutableStateFlow(ReaderSettings())
    val settings: StateFlow<ReaderSettings> = _settings.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _overlayRunning = MutableStateFlow(false)
    val overlayRunning: StateFlow<Boolean> = _overlayRunning.asStateFlow()

    @Volatile
    private var accessibilityRef: SmartReaderAccessibilityService? = null

    @Volatile
    private var lastTapPointX: Int = -1

    @Volatile
    private var lastTapPointY: Int = -1

    @Volatile
    private var lastTapPointTimeMs: Long = 0L

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            appContext = app

            val store = SettingsDataStore(app)
            val tts = TtsManager(app)
            val cues = HapticAndAudioCueManager(app)

            settingsDataStore = store
            ttsManager = tts
            cuesManager = cues

            tts.setUtteranceCompleteListener {
                accessibilityRef?.scheduleLiveCaptionHide(LiveCaptionOverlayController.AFTER_SPEECH_HIDE_DELAY_MS)
            }

            eventProcessor = EventProcessor(
                settingsProvider = { _settings.value },
                onSpeak = { text, flush, isClick ->
                    val s = _settings.value
                    if (isClick && s.hapticsEnabled) {
                        cues.playTapHaptic()
                    }
                    if (s.liveCaptionEnabled) {
                        accessibilityRef?.showLiveCaption(text)
                    }
                    tts.speak(text, flush)
                },
                onCueOnly = {
                    val s = _settings.value
                    if (s.clickSoundEnabled) cues.playFocusTick()
                    if (s.hapticsEnabled) cues.playTapHaptic()
                }
            )

            scope.launch {
                store.settingsFlow.collect { loaded ->
                    _settings.value = loaded
                    tts.applyRateAndPitch(loaded.speechRate, loaded.speechPitch)
                    tts.applyLanguage(loaded.languageTag)
                    tts.setShortenUrlsEnabled(loaded.shortenUrlsInTts)
                    if (!loaded.liveCaptionEnabled) {
                        accessibilityRef?.hideLiveCaption()
                    }
                }
            }
            initialized = true
        }
    }

    fun updateSettingsCache(updated: ReaderSettings) {
        _settings.value = updated
        ttsManager?.applyRateAndPitch(updated.speechRate, updated.speechPitch)
        ttsManager?.applyLanguage(updated.languageTag)
        ttsManager?.setShortenUrlsEnabled(updated.shortenUrlsInTts)
        if (!updated.liveCaptionEnabled) accessibilityRef?.hideLiveCaption()
        if (!updated.greenFocusBoxEnabled) accessibilityRef?.hideFocusBox()
    }

    fun attachAccessibilityService(service: SmartReaderAccessibilityService) {
        accessibilityRef = service
        _accessibilityConnected.value = true
    }

    fun detachAccessibilityService(service: SmartReaderAccessibilityService) {
        if (accessibilityRef === service) {
            accessibilityRef = null
            _accessibilityConnected.value = false
        }
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
    }

    fun speakDirect(text: String, flush: Boolean = true) {
        eventProcessor?.dispatch(ReaderEvent.DirectAnnouncement(text, flushQueue = flush))
    }

    fun stopAllSpeech() {
        ttsManager?.stop()
    }

    fun readActiveScreen(): List<String> {
        val svc = accessibilityRef ?: return emptyList()
        val lines = svc.collectActiveWindowTexts()
        val message = if (lines.isNotEmpty()) {
            lines.take(35).joinToString(". ")
        } else {
            "Aktif ekranda okunabilir metin bulunamadı."
        }
        if (_settings.value.liveCaptionEnabled) {
            svc.showLiveCaption(message.take(140))
        }
        ttsManager?.speak(message, flush = true)
        return lines
    }

    fun performGlobalBack() = accessibilityRef?.performBack() ?: false
    fun performGlobalHome() = accessibilityRef?.performHome() ?: false
    fun performGlobalRecents() = accessibilityRef?.performRecents() ?: false

    fun dispatchTapAtPoint(x: Float, y: Float, onFinished: () -> Unit): Boolean {
        val svc = accessibilityRef ?: run {
            onFinished()
            return false
        }
        return svc.dispatchTapAt(x, y, onFinished)
    }

    fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 220L,
        onFinished: () -> Unit
    ): Boolean {
        val svc = accessibilityRef ?: run {
            onFinished()
            return false
        }
        return svc.dispatchSwipe(startX, startY, endX, endY, durationMs, onFinished)
    }

    fun dispatchSwipeWithFallback(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 210L,
        onFinished: () -> Unit
    ): Boolean {
        val svc = accessibilityRef ?: run {
            onFinished()
            return false
        }
        return svc.dispatchSwipeWithScrollFallback(startX, startY, endX, endY, durationMs, onFinished)
    }

    fun scrollByButton(forward: Boolean, onFinished: () -> Unit): Boolean {
        val svc = accessibilityRef ?: run {
            onFinished()
            return false
        }
        return svc.scrollByButton(forward, onFinished)
    }

    fun saveBubblePosition(x: Int, y: Int) {
        val updated = _settings.value.copy(bubblePosX = x, bubblePosY = y)
        _settings.value = updated
        val store = settingsDataStore ?: return
        scope.launch {
            store.saveBubblePosition(x, y)
        }
    }

    fun saveScanBarPosition(x: Int, y: Int) {
        val updated = _settings.value.copy(scanBarPosX = x, scanBarPosY = y)
        _settings.value = updated
        val store = settingsDataStore ?: return
        scope.launch {
            store.saveScanBarPosition(x, y)
        }
    }

    fun recordLastTapPoint(x: Int, y: Int) {
        lastTapPointX = x
        lastTapPointY = y
        lastTapPointTimeMs = System.currentTimeMillis()
    }

    fun consumeRecentTapPoint(maxAgeMs: Long = 700L): Pair<Int, Int>? {
        val now = System.currentTimeMillis()
        if (lastTapPointX < 0 || lastTapPointY < 0 || (now - lastTapPointTimeMs) > maxAgeMs) {
            return null
        }
        return lastTapPointX to lastTapPointY
    }

    fun invalidateScanCache() {
        accessibilityRef?.invalidateScanCache()
    }

    fun showFocusBox(rect: Rect, durationOverrideMs: Long? = null, generation: Long = -1L) {
        val s = _settings.value
        if (!s.greenFocusBoxEnabled || !s.engineEnabled) return
        val duration = durationOverrideMs ?: s.focusBoxDurationMs
        accessibilityRef?.showFocusBox(rect, duration, generation)
    }

    fun hideFocusBox() {
        accessibilityRef?.hideFocusBox()
    }

    fun hideFocusBoxImmediate() {
        accessibilityRef?.hideFocusBoxImmediate()
    }

    fun showLiveCaption(text: String) {
        if (!_settings.value.liveCaptionEnabled) return
        accessibilityRef?.showLiveCaption(text)
    }

    fun hideLiveCaption() {
        accessibilityRef?.hideLiveCaptionImmediate()
    }

    fun findNodeTextAtPoint(x: Int, y: Int): Pair<String, Rect>? =
        accessibilityRef?.findNodeTextAtPoint(x, y)

    fun findNodeForScanAtPoint(x: Int, y: Int): ScannedNodeHit? =
        accessibilityRef?.findNodeForScanAtPoint(x, y)

    fun findNodeTextsInRect(selectionRect: Rect): List<Pair<String, Rect>> =
        accessibilityRef?.findNodeTextsInRect(selectionRect).orEmpty()

    fun showToastOnMain(message: String) {
        val ctx = appContext ?: return
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show() }
        }
    }

    fun onMasterDisableCleanup(context: Context) {
        hideFocusBox()
        accessibilityRef?.hideLiveCaption()
        stopAllSpeech()
        FloatingOverlayService.stop(context)
        ttsManager?.speak("DokunOku kapalı", flush = true)
        showToastOnMain("DokunOku kapalı")
    }
}
