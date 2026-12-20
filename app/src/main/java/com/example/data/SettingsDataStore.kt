package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.FocusBoxDuration
import com.example.core.ReaderSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dokunOkuDataStore: DataStore<Preferences> by preferencesDataStore(name = "dokunoku_settings")

/**
 * Hafif DataStore<Preferences> ayar deposu.
 * Yüzen düğme konumunu ve v1.7.0 tercihlerini veri kaybı olmadan saklar.
 */
class SettingsDataStore(private val context: Context) {
    private object Keys {
        val ENGINE_ENABLED = booleanPreferencesKey("engine_enabled")
        val ANNOUNCE_SCROLL = booleanPreferencesKey("announce_scroll_lite")
        val ANNOUNCE_TRANSITIONS_V2 = booleanPreferencesKey("announce_window_transitions_v2")
        val ANNOUNCE_INDEX = booleanPreferencesKey("announce_index")
        val DEBOUNCE_MS = intPreferencesKey("debounce_ms_v2")
        val GREEN_FOCUS_BOX = booleanPreferencesKey("green_focus_box")
        val FOCUS_BOX_DURATION_MS = longPreferencesKey("focus_box_duration_ms")
        val CLICK_SOUND = booleanPreferencesKey("click_sound")
        val LIVE_CAPTION = booleanPreferencesKey("live_caption_enabled")
        val TTS_ENGINE = stringPreferencesKey("tts_engine")
        val TTS_VOICE = stringPreferencesKey("tts_voice")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val SPEECH_PITCH = floatPreferencesKey("speech_pitch")
        val LANG_TAG = stringPreferencesKey("lang_tag")
        val HAPTICS = booleanPreferencesKey("haptics")
        val FLOATING_BUBBLE = booleanPreferencesKey("floating_bubble")
        val BUBBLE_POS_X = intPreferencesKey("bubble_pos_x")
        val BUBBLE_POS_Y = intPreferencesKey("bubble_pos_y")
        val SCAN_BAR_POS_X = intPreferencesKey("scan_bar_pos_x")
        val SCAN_BAR_POS_Y = intPreferencesKey("scan_bar_pos_y")
        val STOP_SPEECH_ON_HOME = booleanPreferencesKey("stop_speech_on_home")
        val SHORTEN_URLS_TTS = booleanPreferencesKey("shorten_urls_in_tts")
        val SENTENCE_BY_SENTENCE = booleanPreferencesKey("sentence_by_sentence_long_text")
    }

    val settingsFlow: Flow<ReaderSettings> = context.dokunOkuDataStore.data.map { p ->
        ReaderSettings(
            engineEnabled = p[Keys.ENGINE_ENABLED] ?: true,
            announceScrollPosition = p[Keys.ANNOUNCE_SCROLL] ?: false,
            announceWindowTransitions = p[Keys.ANNOUNCE_TRANSITIONS_V2] ?: false,
            announceCollectionIndex = p[Keys.ANNOUNCE_INDEX] ?: true,
            debounceWindowMs = p[Keys.DEBOUNCE_MS] ?: 700,
            greenFocusBoxEnabled = p[Keys.GREEN_FOCUS_BOX] ?: true,
            focusBoxDurationMs = p[Keys.FOCUS_BOX_DURATION_MS] ?: FocusBoxDuration.TWO_SEC.durationMs,
            clickSoundEnabled = p[Keys.CLICK_SOUND] ?: true,
            liveCaptionEnabled = p[Keys.LIVE_CAPTION] ?: true,
            selectedTtsEngine = p[Keys.TTS_ENGINE] ?: "",
            selectedVoiceName = p[Keys.TTS_VOICE] ?: "",
            speechRate = p[Keys.SPEECH_RATE] ?: 1.05f,
            speechPitch = p[Keys.SPEECH_PITCH] ?: 1.0f,
            languageTag = p[Keys.LANG_TAG] ?: "tr-TR",
            hapticsEnabled = p[Keys.HAPTICS] ?: true,
            floatingBubbleEnabled = p[Keys.FLOATING_BUBBLE] ?: true,
            bubblePosX = p[Keys.BUBBLE_POS_X] ?: -1,
            bubblePosY = p[Keys.BUBBLE_POS_Y] ?: -1,
            scanBarPosX = p[Keys.SCAN_BAR_POS_X] ?: -1,
            scanBarPosY = p[Keys.SCAN_BAR_POS_Y] ?: -1,
            stopSpeechOnHomeReturn = p[Keys.STOP_SPEECH_ON_HOME] ?: true,
            shortenUrlsInTts = p[Keys.SHORTEN_URLS_TTS] ?: true,
            sentenceBySentenceLongText = p[Keys.SENTENCE_BY_SENTENCE] ?: true
        )
    }

    suspend fun save(settings: ReaderSettings) {
        context.dokunOkuDataStore.edit { p ->
            p[Keys.ENGINE_ENABLED] = settings.engineEnabled
            p[Keys.ANNOUNCE_SCROLL] = settings.announceScrollPosition
            p[Keys.ANNOUNCE_TRANSITIONS_V2] = settings.announceWindowTransitions
            p[Keys.ANNOUNCE_INDEX] = settings.announceCollectionIndex
            p[Keys.DEBOUNCE_MS] = settings.debounceWindowMs
            p[Keys.GREEN_FOCUS_BOX] = settings.greenFocusBoxEnabled
            p[Keys.FOCUS_BOX_DURATION_MS] = settings.focusBoxDurationMs
            p[Keys.CLICK_SOUND] = settings.clickSoundEnabled
            p[Keys.LIVE_CAPTION] = settings.liveCaptionEnabled
            p[Keys.TTS_ENGINE] = settings.selectedTtsEngine
            p[Keys.TTS_VOICE] = settings.selectedVoiceName
            p[Keys.SPEECH_RATE] = settings.speechRate
            p[Keys.SPEECH_PITCH] = settings.speechPitch
            p[Keys.LANG_TAG] = settings.languageTag
            p[Keys.HAPTICS] = settings.hapticsEnabled
            p[Keys.FLOATING_BUBBLE] = settings.floatingBubbleEnabled
            p[Keys.BUBBLE_POS_X] = settings.bubblePosX
            p[Keys.BUBBLE_POS_Y] = settings.bubblePosY
            p[Keys.SCAN_BAR_POS_X] = settings.scanBarPosX
            p[Keys.SCAN_BAR_POS_Y] = settings.scanBarPosY
            p[Keys.STOP_SPEECH_ON_HOME] = settings.stopSpeechOnHomeReturn
            p[Keys.SHORTEN_URLS_TTS] = settings.shortenUrlsInTts
            p[Keys.SENTENCE_BY_SENTENCE] = settings.sentenceBySentenceLongText
        }
    }

    suspend fun saveBubblePosition(x: Int, y: Int) {
        context.dokunOkuDataStore.edit { p ->
            p[Keys.BUBBLE_POS_X] = x
            p[Keys.BUBBLE_POS_Y] = y
        }
    }

    suspend fun saveScanBarPosition(x: Int, y: Int) {
        context.dokunOkuDataStore.edit { p ->
            p[Keys.SCAN_BAR_POS_X] = x
            p[Keys.SCAN_BAR_POS_Y] = y
        }
    }
}
