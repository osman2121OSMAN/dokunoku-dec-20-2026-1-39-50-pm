package com.example.core

import kotlinx.coroutines.delay

/**
 * Tekrar önleme filtresi (varsayılan 700 ms).
 * Hem aynı konuşma metnini hem de aynı düğümden (ör. Açık/Kapalı anahtarı)
 * tek tıklamada arka arkaya gelen 2-3 erişilebilirlik olayını engeller.
 */
class EventDebounceFilter {
    private var lastAnnouncement: String = ""
    private var lastNodeKey: String = ""
    private var lastTimestampMs: Long = 0L

    @Synchronized
    fun shouldAllow(
        text: String,
        timestampMs: Long,
        windowMs: Int,
        forceBypass: Boolean = false,
        nodeKey: String? = null
    ): Boolean {
        val normalized = text.trim()
        if (normalized.isEmpty()) return false
        val cleanKey = nodeKey?.trim().orEmpty()
        if (forceBypass) {
            lastAnnouncement = normalized
            lastNodeKey = cleanKey
            lastTimestampMs = timestampMs
            return true
        }
        val clampedWindow = windowMs.coerceIn(200, 1500)
        val elapsed = timestampMs - lastTimestampMs
        if (elapsed in 0..clampedWindow) {
            if (normalized.equals(lastAnnouncement, ignoreCase = true)) {
                return false
            }
            if (cleanKey.isNotEmpty() && cleanKey == lastNodeKey) {
                return false
            }
        }
        lastAnnouncement = normalized
        lastNodeKey = cleanKey
        lastTimestampMs = timestampMs
        return true
    }

    suspend fun applyReduceDelay(reduceDelayMs: Int) {
        val safeDelay = reduceDelayMs.coerceIn(0, 600)
        if (safeDelay > 0) {
            delay(safeDelay.toLong())
        }
    }

    @Synchronized
    fun reset() {
        lastAnnouncement = ""
        lastNodeKey = ""
        lastTimestampMs = 0L
    }
}
