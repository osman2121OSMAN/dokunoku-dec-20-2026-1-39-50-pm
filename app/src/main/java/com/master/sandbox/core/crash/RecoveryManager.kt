package com.master.sandbox.core.crash

import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.lifecycle.SandboxLifecycleManager
import com.master.sandbox.core.performance.GameModeController
import com.master.sandbox.core.process.PoolFullPolicy
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.ProcessRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class RecoverySummaryReport(
    val packageName: String,
    val slotId: Int,
    val totalCrashCount: Int,
    val latestCrash: SandboxCrashReport?,
    val recentExceptions: List<String>,
    val crashLogFileCount: Int,
    val safeModeRecommended: Boolean,
    val safeModeActive: Boolean,
    val summaryText: String,
    val generatedAtMs: Long = System.currentTimeMillis()
)

data class SafeModeLaunchResult(
    val packageName: String,
    val slotId: Int,
    val processRecord: ProcessRecord?,
    val safeModeActive: Boolean,
    val disabledHooks: List<String>,
    val summary: String
)

class RecoveryManager(
    private val crashHandler: IsolatedCrashHandler,
    private val lifecycleManager: SandboxLifecycleManager,
    private val processManager: ProcessManager,
    private val ioRedirectBridge: IoRedirectBridge? = null,
    private val instrumentationHook: InstrumentationHook? = null,
    private val binderProxyManager: BinderProxyManager? = null,
    private val gameModeController: GameModeController? = null
) {

    private val safeModeSlots = ConcurrentHashMap.newKeySet<String>()
    private val _safeModeSlotsFlow = MutableStateFlow<Set<String>>(emptySet())
    val safeModeSlotsFlow: StateFlow<Set<String>> = _safeModeSlotsFlow.asStateFlow()

    private val _lastReports = MutableStateFlow<Map<String, RecoverySummaryReport>>(emptyMap())
    val lastReports: StateFlow<Map<String, RecoverySummaryReport>> = _lastReports.asStateFlow()

    fun isSafeModeActive(packageName: String, slotId: Int): Boolean {
        return slotKey(packageName, slotId) in safeModeSlots
    }

    fun buildRecoveryReport(packageName: String, slotId: Int): RecoverySummaryReport {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val key = slotKey(cleanPkg, slotId)

        val matchingCrashes = crashHandler.recentCrashReports()
            .filter { it.packageName == cleanPkg && it.slotId == slotId }
            .sortedByDescending { it.timestampMs }

        val safePkgForFile = cleanPkg.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val filePrefix = "crash_${safePkgForFile}_slot${slotId}_"
        val matchingFiles = crashHandler.listCrashReportFiles()
            .filter { it.name.startsWith(filePrefix) }

        val totalCrashCount = maxOf(matchingCrashes.size, matchingFiles.size)
        val latestCrash = matchingCrashes.firstOrNull()
        val exceptions = matchingCrashes
            .map { it.exceptionClass.substringAfterLast('.') }
            .distinct()
            .take(5)

        val safeModeRecommended = totalCrashCount > 0
        val safeModeActive = key in safeModeSlots

        val summaryText = when {
            latestCrash != null -> buildString {
                append("$totalCrashCount crash record(s) found for $cleanPkg (slot_$slotId). ")
                append("Latest: ${latestCrash.exceptionClass.substringAfterLast('.')}")
                if (latestCrash.message.isNotBlank()) {
                    append(": ${latestCrash.message.take(120)}")
                }
                append(". Recommended: launch in Safe Mode (extra hooks disabled).")
            }
            matchingFiles.isNotEmpty() ->
                "${matchingFiles.size} crash log file(s) found on disk for $cleanPkg (slot_$slotId). Safe Mode recommended."
            else ->
                "No crashes recorded for $cleanPkg (slot_$slotId). Standard sandbox launch ready."
        }

        val report = RecoverySummaryReport(
            packageName = cleanPkg,
            slotId = slotId,
            totalCrashCount = totalCrashCount,
            latestCrash = latestCrash,
            recentExceptions = exceptions,
            crashLogFileCount = matchingFiles.size,
            safeModeRecommended = safeModeRecommended,
            safeModeActive = safeModeActive,
            summaryText = summaryText
        )

        _lastReports.value = _lastReports.value.toMutableMap().apply {
            put(key, report)
        }
        return report
    }

    fun getAllCrashReportsSummary(): List<SandboxCrashReport> {
        return crashHandler.recentCrashReports().sortedByDescending { it.timestampMs }
    }

    fun launchInSafeMode(
        packageName: String,
        slotId: Int,
        poolFullPolicy: PoolFullPolicy = PoolFullPolicy.EVICT_LRU,
        overridePid: Int? = null
    ): Result<SafeModeLaunchResult> = runCatching {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val key = slotKey(cleanPkg, slotId)

        // Tear down extra optional hooks before starting cleanly in Safe Mode.
        val disabledHooks = mutableListOf<String>()
        ioRedirectBridge?.let {
            it.unregisterSlotRules(cleanPkg, slotId)
            it.uninstallPosixHooks()
            disabledHooks += "POSIX_IO_HOOKS"
        }
        instrumentationHook?.let {
            if (it.isInstalled()) it.uninstall()
            it.clearActiveTargetContext()
            disabledHooks += "INSTRUMENTATION_HOOK"
        }
        binderProxyManager?.let {
            val active = it.getActiveSession()
            if (active != null && active.virtualPackageName == cleanPkg && active.slotId == slotId) {
                it.uninstall()
            }
            disabledHooks += "BINDER_IPC_HOOKS"
        }
        gameModeController?.let {
            it.exitIfMatchingSlot(cleanPkg, slotId)
            disabledHooks += "GAME_MODE_THROTTLE"
        }

        val record = processManager.allocateProcess(
            packageName = cleanPkg,
            slotId = slotId,
            poolFullPolicy = poolFullPolicy,
            overridePid = overridePid
        ).getOrThrow()

        crashHandler.setActiveCrashContext(cleanPkg, slotId, record.processName)
        safeModeSlots += key
        _safeModeSlotsFlow.value = safeModeSlots.toSet()

        val result = SafeModeLaunchResult(
            packageName = cleanPkg,
            slotId = slotId,
            processRecord = record,
            safeModeActive = true,
            disabledHooks = disabledHooks,
            summary = "Safe Mode active on ${record.processName} (disabled: ${disabledHooks.joinToString(", ")})"
        )
        buildRecoveryReport(cleanPkg, slotId)
        result
    }

    fun exitSafeMode(packageName: String, slotId: Int) {
        val cleanPkg = validatePackageName(packageName)
        val key = slotKey(cleanPkg, slotId)
        if (safeModeSlots.remove(key)) {
            _safeModeSlotsFlow.value = safeModeSlots.toSet()
        }
        lifecycleManager.onUserExit(cleanPkg, slotId, clearClassLoaderCache = false)
        buildRecoveryReport(cleanPkg, slotId)
    }

    fun clearCrashHistory() {
        crashHandler.clearCrashHistoryAndFiles()
        _lastReports.value = emptyMap()
    }

    private fun slotKey(packageName: String, slotId: Int): String = "$packageName#$slotId"

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }
}
