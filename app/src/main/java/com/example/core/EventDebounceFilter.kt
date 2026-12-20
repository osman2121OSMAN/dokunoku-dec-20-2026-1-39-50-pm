package com.example.core

import kotlinx.coroutines.delay

/**
 * Module 8 & Module 19: Akıllı tekrar önleme (400–800 ms debounce) ve duyuru gecikmesi (Reduce Delay).
 */
class EventDebounceFilter {
    private var lastAnnouncement: String = ""
    private var lastTimestampMs: Long = 0L

    @Synchronized
    fun shouldAllow(text: String, timestampMs: Long, windowMs: Int, forceBypass: Boolean = false): Boolean {
        val normalized = text.trim()
        if (normalized.isEmpty()) return false
        if (forceBypass) {
            lastAnnouncement = normalized
            lastTimestampMs = timestampMs
            return true
        }
        val clampedWindow = windowMs.coerceIn(200, 1500)
        val elapsed = timestampMs - lastTimestampMs
        if (normalized.equals(lastAnnouncement, ignoreCase = true) && elapsed in 0..clampedWindow) {
            return false
        }
        lastAnnouncement = normalized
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
        lastTimestampMs = 0L
    }
}
