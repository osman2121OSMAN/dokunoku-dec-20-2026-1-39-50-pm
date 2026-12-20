package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.core.MediaVolumeRatio
import com.example.core.TtsTextNormalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

data class TtsEngineInfo(val packageName: String, val label: String)
data class TtsVoiceInfo(val name: String, val localeTag: String, val quality: Int, val requiresNetwork: Boolean)

/**
 * Modules 21–24: Uygulama içi TTS motoru/sesi seçimi, konuşma hızı/perdesi/ses seviyesi bağı,
 * otomatik Audio Ducking ve Türkçe öncelikli çoklu dil hızlı geçişi.
 */
class TtsManager(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var initializedEnginePkg: String? = null
    private var duckingEnabled: Boolean = true
    private var currentVolumeRatio: Float = 1.0f
    private var currentRate: Float = 1.05f
    private var currentPitch: Float = 1.0f
    private var currentLocaleTag: String = "tr-TR"
    private var autoDetectLanguage: Boolean = true
    private var shortenUrlsEnabled: Boolean = true

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _availableEngines = MutableStateFlow<List<TtsEngineInfo>>(emptyList())
    val availableEngines: StateFlow<List<TtsEngineInfo>> = _availableEngines.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<TtsVoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<TtsVoiceInfo>> = _availableVoices.asStateFlow()

    private val _activeEngineLabel = MutableStateFlow("Sistem Varsayılanı")
    val activeEngineLabel: StateFlow<String> = _activeEngineLabel.asStateFlow()

    private val _activeVoiceName = MutableStateFlow("")
    val activeVoiceName: StateFlow<String> = _activeVoiceName.asStateFlow()

    private val _statusMessage = MutableStateFlow("TTS başlatılıyor...")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private var onUtteranceComplete: ((String) -> Unit)? = null

    init {
        initEngine(enginePackage = null)
    }

    fun setUtteranceCompleteListener(listener: (String) -> Unit) {
        onUtteranceComplete = listener
    }

    fun initEngine(enginePackage: String?) {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        _isReady.value = false
        initializedEnginePkg = enginePackage
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                configureInitializedTts()
            } else {
                _statusMessage.value = "TTS motoru başlatılamadı (kod: $status)"
                Log.w(TAG, "TTS init failed: $status")
            }
        }
        tts = if (!enginePackage.isNullOrBlank()) {
            TextToSpeech(context.applicationContext, listener, enginePackage)
        } else {
            TextToSpeech(context.applicationContext, listener)
        }
    }

    private fun configureInitializedTts() {
        val instance = tts ?: return
        val engines = runCatching {
            instance.engines.map { TtsEngineInfo(it.name, it.label.ifBlank { it.name }) }
        }.getOrDefault(emptyList())
        _availableEngines.value = engines
        val activePkg = initializedEnginePkg ?: runCatching { instance.defaultEngine }.getOrNull().orEmpty()
        _activeEngineLabel.value = engines.firstOrNull { it.packageName == activePkg }?.label ?: "Sistem Varsayılanı"

        instance.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        instance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isSpeaking.value = true
                if (duckingEnabled) requestDuckFocus()
            }

            override fun onDone(utteranceId: String?) {
                _isSpeaking.value = false
                abandonDuckFocus()
                if (utteranceId != null) onUtteranceComplete?.invoke(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                _isSpeaking.value = false
                abandonDuckFocus()
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                _isSpeaking.value = false
                abandonDuckFocus()
            }
        })

        val voices = runCatching {
            instance.voices?.sortedWith(
                compareByDescending<Voice> { it.locale.language == "tr" }
                    .thenBy { it.locale.toLanguageTag() }
                    .thenByDescending { it.quality }
            )?.take(40)?.map {
                TtsVoiceInfo(
                    name = it.name,
                    localeTag = it.locale.toLanguageTag(),
                    quality = it.quality,
                    requiresNetwork = it.isNetworkConnectionRequired
                )
            }.orEmpty()
        }.getOrDefault(emptyList())
        _availableVoices.value = voices

        applyLanguage(currentLocaleTag)
        applyRateAndPitch(currentRate, currentPitch)
        _isReady.value = true
        _statusMessage.value = "Hazır • ${voices.size} ses bulundu"
    }

    fun applyRateAndPitch(rate: Float, pitch: Float) {
        currentRate = rate.coerceIn(0.4f, 2.5f)
        currentPitch = pitch.coerceIn(0.5f, 2.0f)
        tts?.setSpeechRate(currentRate)
        tts?.setPitch(currentPitch)
    }

    fun applyVolumeRatio(ratio: MediaVolumeRatio) {
        currentVolumeRatio = (ratio.percent / 100f).coerceIn(0.25f, 1.0f)
    }

    fun setDuckingEnabled(enabled: Boolean) {
        duckingEnabled = enabled
    }

    fun setAutoDetectLanguage(enabled: Boolean) {
        autoDetectLanguage = enabled
    }

    fun setShortenUrlsEnabled(enabled: Boolean) {
        shortenUrlsEnabled = enabled
    }

    fun applyLanguage(languageTag: String) {
        currentLocaleTag = languageTag
        val locale = Locale.forLanguageTag(languageTag)
        val result = runCatching { tts?.setLanguage(locale) }.getOrNull()
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            _statusMessage.value = "$languageTag dili cihazda yüklü değil"
        }
    }

    fun selectVoice(voiceName: String) {
        val instance = tts ?: return
        val match = runCatching { instance.voices?.firstOrNull { it.name == voiceName } }.getOrNull()
        if (match != null) {
            instance.voice = match
            _activeVoiceName.value = match.name
            currentLocaleTag = match.locale.toLanguageTag()
        }
    }

    fun previewVoice(voiceName: String?) {
        if (!voiceName.isNullOrBlank()) selectVoice(voiceName)
        val sample = if (currentLocaleTag.startsWith("en")) {
            "Hello! DokunOku single-tap voice reading is active."
        } else if (currentLocaleTag.startsWith("de")) {
            "Hallo! DokunOku Vorlesen mit einem Tipp ist aktiv."
        } else {
            "Merhaba! DokunOku tek dokunuşlu sesli okuma aktif."
        }
        speak(sample, flush = true)
    }

    fun speak(
        text: String,
        flush: Boolean = true,
        utteranceId: String = UUID.randomUUID().toString()
    ): String {
        val rawClean = text.trim()
        if (rawClean.isEmpty() || !_isReady.value) return utteranceId
        val clean = TtsTextNormalizer.normalizeForSpeech(rawClean, shortenUrls = shortenUrlsEnabled)
        if (clean.isEmpty()) return utteranceId
        if (autoDetectLanguage) {
            maybeSwitchLocaleForText(clean)
        }
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolumeRatio)
        }
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(clean, queueMode, params, utteranceId)
        return utteranceId
    }

    private fun maybeSwitchLocaleForText(text: String) {
        val lower = text.lowercase(Locale.ROOT)
        val hasTurkishChars = lower.any { it in "ğüşiöçı" }
        if (hasTurkishChars && !currentLocaleTag.startsWith("tr")) {
            tts?.setLanguage(Locale.forLanguageTag("tr-TR"))
        } else if (!hasTurkishChars && lower.split(" ").count { it in ENGLISH_HINTS } >= 3) {
            tts?.setLanguage(Locale.US)
        } else {
            tts?.setLanguage(Locale.forLanguageTag(currentLocaleTag))
        }
    }

    fun stop() {
        runCatching { tts?.stop() }
        _isSpeaking.value = false
        abandonDuckFocus()
    }

    @Suppress("DEPRECATION")
    private fun requestDuckFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setWillPauseWhenDucked(false)
                    .build()
                audioFocusRequest = request
                audioManager.requestAudioFocus(request)
            } else {
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonDuckFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                audioManager.abandonAudioFocus(null)
            }
        }
    }

    fun release() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        _isReady.value = false
    }

    companion object {
        private const val TAG = "TtsManager"
        private val ENGLISH_HINTS = setOf("the", "and", "is", "are", "with", "for", "this", "that", "from", "your")
    }
}
