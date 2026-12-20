package com.example.core

/**
 * Module 1 & Module 20: Çift tıklamasız tek dokunuş mimarisi ve isteğe bağlı odak modu anahtarı.
 * FLAG_REQUEST_TOUCH_EXPLORATION_MODE varsayılan olarak KESİNLİKLE kapalıdır.
 */
class SingleTapPolicy {
    val touchExplorationFlagEnabled: Boolean = false

    fun shouldUseClassicFocusMode(settings: ReaderSettings): Boolean {
        return settings.optionalFocusModeEnabled
    }

    fun handleTap(
        settings: ReaderSettings,
        nodeId: String,
        currentFocusedNodeId: String?,
        onFocusOnly: () -> Unit,
        onExecuteAndSpeak: () -> Unit
    ) {
        if (!shouldUseClassicFocusMode(settings)) {
            // Single-tap mode: open/activate and speak immediately!
            onExecuteAndSpeak()
        } else {
            // Optional TalkBack-style focus mode: 1st tap focuses + announces, 2nd tap activates
            if (currentFocusedNodeId == nodeId) {
                onExecuteAndSpeak()
            } else {
                onFocusOnly()
            }
        }
    }

    fun statusSummary(settings: ReaderSettings): String =
        if (settings.optionalFocusModeEnabled) {
            "İsteğe bağlı odak modu açık (1. dokunuş odakla, 2. dokunuş çalıştır)"
        } else {
            "Tek dokunuş aktif • Çift tıklama ve dokunma keşfi kapalı"
        }
}
