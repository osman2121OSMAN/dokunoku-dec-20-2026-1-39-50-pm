package com.example.ui

import android.app.Application
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.TtsManager
import com.example.core.EventProcessor
import com.example.core.ReaderSettings
import com.example.hardware.DeviceTelemetry
import com.example.hardware.HyperOsOptimizer
import com.example.hardware.SystemPermissionSnapshot
import com.example.service.FloatingOverlayService
import com.example.service.SystemBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class AppTab(val label: String) {
    HOME("Ana Sayfa"),
    TTS("Ses"),
    DEVICE("Cihaz")
}

class DokunOkuViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    init {
        SystemBridge.ensureInitialized(appContext)
    }

    val ttsManager: TtsManager = SystemBridge.ttsManager!!
    val eventProcessor: EventProcessor = SystemBridge.eventProcessor!!
    private val settingsStore = SystemBridge.settingsDataStore!!

    val settings: StateFlow<ReaderSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, SystemBridge.settings.value)

    val accessibilityConnected: StateFlow<Boolean> = SystemBridge.accessibilityConnected
    val overlayRunning: StateFlow<Boolean> = SystemBridge.overlayRunning

    private val _selectedTab = MutableStateFlow(AppTab.HOME)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _permissions = MutableStateFlow(HyperOsOptimizer.readPermissionSnapshot(appContext))
    val permissions: StateFlow<SystemPermissionSnapshot> = _permissions.asStateFlow()

    private val _telemetry = MutableStateFlow(HyperOsOptimizer.readTelemetry(appContext))
    val telemetry: StateFlow<DeviceTelemetry> = _telemetry.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _showDisableDialog = MutableStateFlow(false)
    val showDisableDialog: StateFlow<Boolean> = _showDisableDialog.asStateFlow()

    init {
        refreshSystemStatus()
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
    }

    fun refreshSystemStatus() {
        _permissions.value = HyperOsOptimizer.readPermissionSnapshot(appContext)
        _telemetry.value = HyperOsOptimizer.readTelemetry(appContext)
    }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        viewModelScope.launch {
            val next = transform(settings.value)
            SystemBridge.updateSettingsCache(next)
            settingsStore.save(next)
        }
    }

    fun onMasterSwitchRequested(enabled: Boolean) {
        if (enabled) {
            enableEngine()
        } else {
            _showDisableDialog.value = true
        }
    }

    fun dismissDisableDialog() {
        _showDisableDialog.value = false
    }

    fun enableEngine() {
        updateSettings { it.copy(engineEnabled = true) }
        val snap = HyperOsOptimizer.readPermissionSnapshot(appContext)
        _permissions.value = snap
        if (snap.overlayGranted && settings.value.floatingBubbleEnabled) {
            FloatingOverlayService.start(appContext)
        }
        SystemBridge.speakDirect("DokunOku açık", flush = true)
        SystemBridge.showToastOnMain("DokunOku açık")
        _statusBanner.value = "DokunOku açık"
    }

    fun confirmDisableEngine() {
        _showDisableDialog.value = false
        updateSettings { it.copy(engineEnabled = false) }
        SystemBridge.onMasterDisableCleanup(appContext)
        _statusBanner.value = "DokunOku kapalı"
    }

    fun setSystemOverlayEnabled(enabled: Boolean) {
        updateSettings { it.copy(floatingBubbleEnabled = enabled) }
        if (enabled) {
            if (!Settings.canDrawOverlays(appContext)) {
                _statusBanner.value = "Önce 'Diğer uygulamaların üzerinde göster' iznini verin."
                HyperOsOptimizer.openOverlayPermissionSettings(appContext)
                return
            }
            FloatingOverlayService.start(appContext)
            _statusBanner.value = "Yüzen düğme başlatıldı."
        } else {
            FloatingOverlayService.stop(appContext)
            _statusBanner.value = "Yüzen düğme kapatıldı."
        }
    }

    fun startSelectToSpeakNow() {
        val snap = HyperOsOptimizer.readPermissionSnapshot(appContext)
        _permissions.value = snap
        if (!snap.overlayGranted) {
            _statusBanner.value = "Önce 'Diğer uygulamaların üzerinde göster' iznini verin."
            HyperOsOptimizer.openOverlayPermissionSettings(appContext)
            return
        }
        if (!snap.accessibilityEnabled) {
            _statusBanner.value = "Önce Erişilebilirlik iznini açın."
            HyperOsOptimizer.openAccessibilitySettings(appContext)
            return
        }
        FloatingOverlayService.startSelectToSpeak(appContext)
        _statusBanner.value = "Seç ve Dinle hazır — bir öğeye dokunun veya kutu sürükleyin."
    }

    fun startFingerScanNow() {
        val snap = HyperOsOptimizer.readPermissionSnapshot(appContext)
        _permissions.value = snap
        if (!snap.overlayGranted) {
            _statusBanner.value = "Önce 'Diğer uygulamaların üzerinde göster' iznini verin."
            HyperOsOptimizer.openOverlayPermissionSettings(appContext)
            return
        }
        if (!snap.accessibilityEnabled) {
            _statusBanner.value = "Önce Erişilebilirlik iznini açın."
            HyperOsOptimizer.openAccessibilitySettings(appContext)
            return
        }
        FloatingOverlayService.startFingerScan(appContext)
        _statusBanner.value = "Parmakla Tara açık — parmağınızı simge ve yazıların üzerinde gezdirin."
    }

    fun readCurrentScreen() {
        val lines = SystemBridge.readActiveScreen()
        _statusBanner.value = if (lines.isNotEmpty()) {
            "${lines.size} satır okundu."
        } else {
            "Aktif ekranda metin bulunamadı veya Erişilebilirlik kapalı."
        }
    }

    fun stopAllSpeech() {
        SystemBridge.stopAllSpeech()
        _statusBanner.value = "Konuşma durduruldu."
    }

    fun selectTtsEngine(packageName: String) {
        updateSettings { it.copy(selectedTtsEngine = packageName) }
        ttsManager.initEngine(packageName.ifBlank { null })
        _statusBanner.value = "TTS motoru güncelleniyor..."
    }

    fun selectLanguage(tag: String) {
        updateSettings { it.copy(languageTag = tag) }
        ttsManager.applyLanguage(tag)
        _statusBanner.value = "Dil seçildi: $tag"
    }

    fun resetTtsDefaults() {
        updateSettings {
            it.copy(
                selectedTtsEngine = "",
                selectedVoiceName = "",
                languageTag = "tr-TR",
                speechRate = 1.05f,
                speechPitch = 1.0f
            )
        }
        ttsManager.initEngine(null)
        ttsManager.applyLanguage("tr-TR")
        ttsManager.applyRateAndPitch(1.05f, 1.0f)
        _statusBanner.value = "Ses ayarları varsayılana sıfırlandı."
    }

    fun previewTts() {
        ttsManager.previewVoice(settings.value.selectedVoiceName.ifBlank { null })
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }
}
