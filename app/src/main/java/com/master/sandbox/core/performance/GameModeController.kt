package com.master.sandbox.core.performance

import android.content.ComponentCallbacks2
import com.master.sandbox.core.process.ProcessManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

fun interface BackgroundWorkController {
    fun onBackgroundWorkStateChanged(paused: Boolean, reason: String)
}

data class GameModeState(
    val isGameModeActive: Boolean = false,
    val activePackageName: String? = null,
    val activeSlotId: Int? = null,
    val backgroundTasksPaused: Boolean = false,
    val lastTrimLevelSent: Int? = null,
    val sleepingOtherProcessCount: Int = 0,
    val trimDispatchedCount: Long = 0L,
    val enteredCount: Long = 0L,
    val exitedCount: Long = 0L,
    val lastChangedAtMs: Long = 0L
)

class GameModeController(
    private val cachePool: SandboxCachePool,
    private val processManager: ProcessManager? = null,
    private val externalTrimDispatcher: ((Int) -> Unit)? = null
) {

    private val lock = Any()
    private val controllers = CopyOnWriteArrayList<BackgroundWorkController>()
    private val _state = MutableStateFlow(GameModeState())
    val state: StateFlow<GameModeState> = _state.asStateFlow()

    private val trimDispatchedCount = AtomicLong(0L)
    private val enteredCount = AtomicLong(0L)
    private val exitedCount = AtomicLong(0L)

    fun registerBackgroundController(controller: BackgroundWorkController) {
        controllers += controller
    }

    fun unregisterBackgroundController(controller: BackgroundWorkController) {
        controllers -= controller
    }

    fun shouldPauseBackgroundWork(): Boolean = _state.value.backgroundTasksPaused

    @Suppress("DEPRECATION")
    fun enterGameMode(
        packageName: String,
        slotId: Int,
        trimLevel: Int = ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
        sleepOtherProcesses: Boolean = true
    ): GameModeState {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }

        val updatedState = synchronized(lock) {
            cachePool.trimMemory(trimLevel)
            externalTrimDispatcher?.invoke(trimLevel)

            var sleptCount = 0
            if (sleepOtherProcesses && processManager != null) {
                val active = processManager.listActiveProcesses()
                for (proc in active) {
                    if (proc.packageName != cleanPkg || proc.slotId != slotId) {
                        if (processManager.markSleeping(proc.packageName, proc.slotId) != null) {
                            sleptCount++
                        }
                    }
                }
            }

            val next = GameModeState(
                isGameModeActive = true,
                activePackageName = cleanPkg,
                activeSlotId = slotId,
                backgroundTasksPaused = true,
                lastTrimLevelSent = trimLevel,
                sleepingOtherProcessCount = sleptCount,
                trimDispatchedCount = trimDispatchedCount.incrementAndGet(),
                enteredCount = enteredCount.incrementAndGet(),
                exitedCount = exitedCount.get(),
                lastChangedAtMs = System.currentTimeMillis()
            )
            _state.value = next
            next
        }

        val reason = "GameMode active for $cleanPkg#slot_$slotId"
        controllers.forEach { controller ->
            runCatching { controller.onBackgroundWorkStateChanged(paused = true, reason = reason) }
        }
        return updatedState
    }

    fun exitGameMode(wakeTargetOnly: Boolean = false): GameModeState {
        val updatedState = synchronized(lock) {
            val current = _state.value
            if (!current.isGameModeActive && !current.backgroundTasksPaused) {
                return current
            }

            if (wakeTargetOnly && current.activePackageName != null && current.activeSlotId != null) {
                processManager?.markActive(current.activePackageName, current.activeSlotId)
            }

            val next = GameModeState(
                isGameModeActive = false,
                activePackageName = null,
                activeSlotId = null,
                backgroundTasksPaused = false,
                lastTrimLevelSent = current.lastTrimLevelSent,
                sleepingOtherProcessCount = 0,
                trimDispatchedCount = trimDispatchedCount.get(),
                enteredCount = enteredCount.get(),
                exitedCount = exitedCount.incrementAndGet(),
                lastChangedAtMs = System.currentTimeMillis()
            )
            _state.value = next
            next
        }

        controllers.forEach { controller ->
            runCatching {
                controller.onBackgroundWorkStateChanged(
                    paused = false,
                    reason = "GameMode exited"
                )
            }
        }
        return updatedState
    }

    fun exitIfMatchingSlot(packageName: String, slotId: Int): Boolean {
        val current = _state.value
        if (current.isGameModeActive &&
            current.activePackageName == packageName.trim() &&
            current.activeSlotId == slotId
        ) {
            exitGameMode()
            return true
        }
        return false
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }
}
