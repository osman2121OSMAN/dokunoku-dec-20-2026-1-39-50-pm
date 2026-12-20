package com.example.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Ana iş parçacığını kilitlemeyen hafif asenkron erişilebilirlik olay işleyicisi.
 */
class EventProcessor(
    private val settingsProvider: () -> ReaderSettings,
    private val onSpeak: (text: String, flush: Boolean, isClick: Boolean) -> Unit,
    private val onCueOnly: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val eventChannel = Channel<ReaderEvent>(capacity = 32)

    val debounceFilter = EventDebounceFilter()
    val hierarchyResolver = NodeHierarchyResolver()
    val contentFilter = SmartContentFilter()

    private val _lastSpokenText = MutableStateFlow("Hazır — Tek dokunuşla okuma aktif")
    val lastSpokenText: StateFlow<String> = _lastSpokenText.asStateFlow()

    private val _processedCount = MutableStateFlow(0)
    val processedCount: StateFlow<Int> = _processedCount.asStateFlow()

    init {
        scope.launch {
            for (event in eventChannel) {
                processEvent(event)
            }
        }
    }

    fun dispatch(event: ReaderEvent) {
        eventChannel.trySend(event)
    }

    private fun processEvent(event: ReaderEvent) {
        val settings = settingsProvider()
        if (!settings.engineEnabled && event !is ReaderEvent.DirectAnnouncement) {
            return
        }

        when (event) {
            is ReaderEvent.ViewClicked -> {
                val resolved = hierarchyResolver.resolveLabel(event.node) { null }
                val result = contentFilter.formatNodeSpeech(event.node, resolved, settings)
                if (result.playClickCueOnly) {
                    onCueOnly()
                    return
                }
                if (!result.shouldSpeak || result.speech.isBlank()) return
                val nodeKey = "${event.node.packageName}|${resolved.text.lowercase()}"
                if (!debounceFilter.shouldAllow(result.speech, event.timestampMs, settings.debounceWindowMs, nodeKey = nodeKey)) {
                    return
                }
                emitSpeech(result.speech, flush = true, isClick = true)
            }

            is ReaderEvent.WindowTransition -> {
                if (!settings.announceWindowTransitions) return
                val speech = "${event.windowTitle}, ${event.transitionType.labelTr}"
                if (!debounceFilter.shouldAllow(speech, event.timestampMs, maxOf(settings.debounceWindowMs, 1500))) {
                    return
                }
                emitSpeech(speech, flush = true, isClick = false)
            }

            is ReaderEvent.Scrolled -> {
                // Default OFF per user request ("14 ila 28 arası, toplam 29" spam disabled)
                if (!settings.announceScrollPosition) return
                val speech = if (event.atBoundary) {
                    "Liste sınırı, ${event.totalItems} öğe"
                } else {
                    "${event.visibleStart}–${event.visibleEnd} arası, toplam ${event.totalItems}"
                }
                if (!debounceFilter.shouldAllow(speech, event.timestampMs, maxOf(settings.debounceWindowMs, 800))) {
                    return
                }
                emitSpeech(speech, flush = false, isClick = false)
            }

            is ReaderEvent.SelectionChanged -> {
                val speech = "${event.label}. ${event.selectedState}"
                val nodeKey = "|${event.label.trim().lowercase()}"
                if (!debounceFilter.shouldAllow(speech, event.timestampMs, settings.debounceWindowMs, nodeKey = nodeKey)) {
                    return
                }
                emitSpeech(speech, flush = true, isClick = true)
            }

            is ReaderEvent.DirectAnnouncement -> {
                emitSpeech(event.text, flush = event.flushQueue, isClick = false)
            }
        }
    }

    private fun emitSpeech(text: String, flush: Boolean, isClick: Boolean) {
        _lastSpokenText.value = text
        _processedCount.value += 1
        onSpeak(text, flush, isClick)
    }

    fun shutdown() {
        eventChannel.close()
        scope.cancel()
    }
}
