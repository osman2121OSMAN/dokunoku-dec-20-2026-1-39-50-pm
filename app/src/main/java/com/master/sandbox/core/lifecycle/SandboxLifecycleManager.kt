package com.master.sandbox.core.lifecycle

import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.performance.GameModeController
import com.master.sandbox.core.process.PoolFullPolicy
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.ProcessRecord
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.SandboxClassLoader
import java.util.concurrent.CopyOnWriteArrayList

enum class LifecycleActionType {
    SLOT_LAUNCHED,
    SLOT_BACKGROUND_SLEEP,
    HOST_BACKGROUND_SLEEP,
    SLOT_USER_EXIT,
    ALL_TERMINATED
}

data class LifecycleTransitionReport(
    val action: LifecycleActionType,
    val packageName: String?,
    val slotId: Int?,
    val releasedClassLoader: Boolean,
    val clearedOatCache: Boolean,
    val uninstalledBinderProxy: Boolean,
    val unregisteredIoRules: Boolean,
    val clearedInstrumentationTarget: Boolean,
    val terminatedProcessCount: Int,
    val sleepingProcessCount: Int,
    val timestampMs: Long
)

class SandboxLifecycleManager(
    private val processManager: ProcessManager,
    private val sandboxClassLoader: SandboxClassLoader,
    private val binderProxyManager: BinderProxyManager,
    private val ioRedirectBridge: IoRedirectBridge,
    private val instrumentationHook: InstrumentationHook,
    private val nativeLibLoader: NativeLibLoader? = null,
    private val gameModeController: GameModeController? = null
) {

    private val lock = Any()
    private val transitions = CopyOnWriteArrayList<LifecycleTransitionReport>()

    fun onSlotLaunched(
        packageName: String,
        slotId: Int,
        poolFullPolicy: PoolFullPolicy = PoolFullPolicy.EVICT_LRU,
        overridePid: Int? = null
    ): Result<ProcessRecord> = synchronized(lock) {
        val allocResult = processManager.allocateProcess(
            packageName = packageName,
            slotId = slotId,
            poolFullPolicy = poolFullPolicy,
            overridePid = overridePid
        )
        allocResult.onSuccess { record ->
            ioRedirectBridge.registerSlotRules(record.packageName, record.slotId)
            ioRedirectBridge.installPosixHooks()
            binderProxyManager.install(
                targetPackageName = record.packageName,
                slotId = record.slotId,
                assignStubProcess = false
            )
            instrumentationHook.setActiveTargetContext(record.packageName, record.slotId)
            gameModeController?.enterGameMode(record.packageName, record.slotId)
            recordTransition(
                LifecycleTransitionReport(
                    action = LifecycleActionType.SLOT_LAUNCHED,
                    packageName = record.packageName,
                    slotId = record.slotId,
                    releasedClassLoader = false,
                    clearedOatCache = false,
                    uninstalledBinderProxy = false,
                    unregisteredIoRules = false,
                    clearedInstrumentationTarget = false,
                    terminatedProcessCount = 0,
                    sleepingProcessCount = 0,
                    timestampMs = System.currentTimeMillis()
                )
            )
        }
        allocResult
    }

    fun onAppBackgrounded(
        packageName: String,
        slotId: Int,
        unloadClassLoader: Boolean = false
    ): LifecycleTransitionReport = synchronized(lock) {
        val sleepingRecord = processManager.markSleeping(packageName, slotId)
        val releasedLoader = if (unloadClassLoader) {
            sandboxClassLoader.unloadSlot(packageName, slotId, clearCache = false)
        } else {
            false
        }

        val report = LifecycleTransitionReport(
            action = LifecycleActionType.SLOT_BACKGROUND_SLEEP,
            packageName = packageName,
            slotId = slotId,
            releasedClassLoader = releasedLoader,
            clearedOatCache = false,
            uninstalledBinderProxy = false,
            unregisteredIoRules = false,
            clearedInstrumentationTarget = false,
            terminatedProcessCount = 0,
            sleepingProcessCount = if (sleepingRecord != null) 1 else 0,
            timestampMs = System.currentTimeMillis()
        )
        recordTransition(report)
        report
    }

    fun onHostAppBackgrounded(unloadClassLoaders: Boolean = false): LifecycleTransitionReport =
        synchronized(lock) {
            val sleeping = processManager.markAllActiveAsSleeping()
            val unloadedCount = if (unloadClassLoaders) {
                sandboxClassLoader.unloadAll(clearCache = false)
            } else {
                0
            }

            val report = LifecycleTransitionReport(
                action = LifecycleActionType.HOST_BACKGROUND_SLEEP,
                packageName = null,
                slotId = null,
                releasedClassLoader = unloadedCount > 0,
                clearedOatCache = false,
                uninstalledBinderProxy = false,
                unregisteredIoRules = false,
                clearedInstrumentationTarget = false,
                terminatedProcessCount = 0,
                sleepingProcessCount = sleeping.size,
                timestampMs = System.currentTimeMillis()
            )
            recordTransition(report)
            report
        }

    fun onUserExit(
        packageName: String,
        slotId: Int,
        clearClassLoaderCache: Boolean = true,
        clearExtractedNativeLibs: Boolean = false
    ): LifecycleTransitionReport = synchronized(lock) {
        val releasedLoader = sandboxClassLoader.unloadSlot(
            packageName = packageName,
            slotId = slotId,
            clearCache = clearClassLoaderCache
        )

        if (clearExtractedNativeLibs) {
            nativeLibLoader?.clearSlotNativeLibs(packageName, slotId)
        }

        val activeBinderSession = binderProxyManager.getActiveSession()
        val uninstalledBinder = if (
            activeBinderSession != null &&
            activeBinderSession.virtualPackageName == packageName &&
            activeBinderSession.slotId == slotId
        ) {
            binderProxyManager.uninstall()
            true
        } else {
            false
        }

        val activeHookTarget = instrumentationHook.getActiveTargetContext()
        val clearedHookTarget = if (
            activeHookTarget != null &&
            activeHookTarget.targetPackageName == packageName &&
            activeHookTarget.slotId == slotId
        ) {
            instrumentationHook.clearActiveTargetContext()
            true
        } else {
            false
        }

        val unregisteredIo = ioRedirectBridge.unregisterSlotRules(packageName, slotId)
        val terminated = processManager.terminateProcess(
            packageName = packageName,
            slotId = slotId,
            forceKillOsProcess = true
        )
        gameModeController?.exitIfMatchingSlot(packageName, slotId)

        if (processManager.listActiveProcesses().isEmpty()) {
            ioRedirectBridge.uninstallPosixHooks()
            if (instrumentationHook.isInstalled()) {
                instrumentationHook.uninstall()
            }
        }

        val report = LifecycleTransitionReport(
            action = LifecycleActionType.SLOT_USER_EXIT,
            packageName = packageName,
            slotId = slotId,
            releasedClassLoader = releasedLoader,
            clearedOatCache = clearClassLoaderCache,
            uninstalledBinderProxy = uninstalledBinder,
            unregisteredIoRules = unregisteredIo,
            clearedInstrumentationTarget = clearedHookTarget,
            terminatedProcessCount = if (terminated) 1 else 0,
            sleepingProcessCount = 0,
            timestampMs = System.currentTimeMillis()
        )
        recordTransition(report)
        report
    }

    fun terminateAllSandboxes(clearClassLoaderCache: Boolean = true): LifecycleTransitionReport =
        synchronized(lock) {
            val unloadedCount = sandboxClassLoader.unloadAll(clearCache = clearClassLoaderCache)
            val wasBinderInstalled = binderProxyManager.isInstalled() || binderProxyManager.getActiveSession() != null
            if (wasBinderInstalled) {
                binderProxyManager.uninstall()
            }

            val hadHookTarget = instrumentationHook.getActiveTargetContext() != null
            instrumentationHook.clearActiveTargetContext()
            if (instrumentationHook.isInstalled()) {
                instrumentationHook.uninstall()
            }

            val hadRules = ioRedirectBridge.getStatus().ruleCount > 0
            ioRedirectBridge.clearAllRules()
            ioRedirectBridge.uninstallPosixHooks()

            val terminatedCount = processManager.terminateAll(forceKillOsProcess = true)
            gameModeController?.exitGameMode()

            val report = LifecycleTransitionReport(
                action = LifecycleActionType.ALL_TERMINATED,
                packageName = null,
                slotId = null,
                releasedClassLoader = unloadedCount > 0,
                clearedOatCache = clearClassLoaderCache,
                uninstalledBinderProxy = wasBinderInstalled,
                unregisteredIoRules = hadRules,
                clearedInstrumentationTarget = hadHookTarget,
                terminatedProcessCount = terminatedCount,
                sleepingProcessCount = 0,
                timestampMs = System.currentTimeMillis()
            )
            recordTransition(report)
            report
        }

    fun recentTransitions(): List<LifecycleTransitionReport> = transitions.toList()

    fun clearHistory() {
        transitions.clear()
    }

    private fun recordTransition(report: LifecycleTransitionReport) {
        transitions += report
        while (transitions.size > MAX_TRANSITIONS) {
            runCatching { transitions.removeAt(0) }
        }
    }

    companion object {
        private const val MAX_TRANSITIONS = 100
    }
}
