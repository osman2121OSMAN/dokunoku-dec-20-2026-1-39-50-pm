package com.master.sandbox.core.crash

import android.content.Context
import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.lifecycle.SandboxLifecycleManager
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.data.repository.SandboxRepository
import com.master.sandbox.domain.model.LogSeverity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

data class CrashTargetContext(
    val packageName: String,
    val slotId: Int,
    val processName: String
)

data class SandboxCrashReport(
    val crashId: String,
    val slotId: Int,
    val packageName: String,
    val processName: String,
    val threadName: String,
    val exceptionClass: String,
    val message: String,
    val stackTrace: String,
    val timestampMs: Long,
    val reportFilePath: String?,
    val containedInSandbox: Boolean,
    val slotTerminated: Boolean
)

interface UncaughtHandlerInstaller {
    fun getDefaultHandler(): Thread.UncaughtExceptionHandler?
    fun setDefaultHandler(handler: Thread.UncaughtExceptionHandler?)
}

class DefaultUncaughtHandlerInstaller : UncaughtHandlerInstaller {
    override fun getDefaultHandler(): Thread.UncaughtExceptionHandler? =
        Thread.getDefaultUncaughtExceptionHandler()

    override fun setDefaultHandler(handler: Thread.UncaughtExceptionHandler?) {
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }
}

class IsolatedCrashHandler(
    private val context: Context,
    private val repository: SandboxRepository,
    private val lifecycleManager: SandboxLifecycleManager,
    private val processManager: ProcessManager,
    private val binderProxyManager: BinderProxyManager,
    private val instrumentationHook: InstrumentationHook,
    private val handlerInstaller: UncaughtHandlerInstaller = DefaultUncaughtHandlerInstaller()
) : Thread.UncaughtExceptionHandler {

    private val lock = Any()
    private val crashHistory = CopyOnWriteArrayList<SandboxCrashReport>()

    @Volatile
    private var installedFlag: Boolean = false

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var explicitSlotContext: CrashTargetContext? = null

    @Volatile
    var delegateHostCrashesToPrevious: Boolean = true

    val crashReportsDir: File
        get() = File(context.filesDir, DIR_CRASH_REPORTS).canonicalFile

    fun isInstalled(): Boolean = installedFlag

    fun setActiveCrashContext(packageName: String, slotId: Int, processName: String? = null) {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val resolvedProc = processName
            ?: processManager.getProcessRecord(cleanPkg, slotId)?.processName
            ?: "${context.packageName}:slot_$slotId"
        explicitSlotContext = CrashTargetContext(
            packageName = cleanPkg,
            slotId = slotId,
            processName = resolvedProc
        )
    }

    fun clearActiveCrashContext() {
        explicitSlotContext = null
    }

    fun install(): Boolean {
        synchronized(lock) {
            if (installedFlag) return true
            val current = handlerInstaller.getDefaultHandler()
            if (current !== this) {
                previousHandler = current
                handlerInstaller.setDefaultHandler(this)
            }
            installedFlag = true
            return true
        }
    }

    fun uninstall(): Boolean {
        synchronized(lock) {
            if (!installedFlag) return true
            val current = handlerInstaller.getDefaultHandler()
            if (current === this) {
                handlerInstaller.setDefaultHandler(previousHandler)
            }
            previousHandler = null
            installedFlag = false
            return true
        }
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        val targetContext = resolveCrashTarget(thread, throwable)
        if (targetContext != null) {
            handleSandboxCrash(
                threadName = thread.name,
                throwable = throwable,
                packageName = targetContext.packageName,
                slotId = targetContext.slotId,
                processName = targetContext.processName
            )
            // Contained inside sandbox: host process stays alive and does not rethrow to OS handler.
            return
        }

        // Unmatched host crash: persist diagnostic trace without taking down if host containment is desired,
        // or forward to previous handler when delegateHostCrashesToPrevious is enabled.
        persistCrashToRoomAndFile(
            crashId = UUID.randomUUID().toString(),
            packageName = context.packageName,
            slotId = -1,
            processName = context.packageName,
            threadName = thread.name,
            throwable = throwable,
            containedInSandbox = false
        )
        if (delegateHostCrashesToPrevious) {
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun handleSandboxCrash(
        threadName: String = Thread.currentThread().name,
        throwable: Throwable,
        packageName: String,
        slotId: Int,
        processName: String? = null
    ): SandboxCrashReport {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val resolvedProcess = processName
            ?: processManager.getProcessRecord(cleanPkg, slotId)?.processName
            ?: binderProxyManager.getActiveSession()?.stubProcessName
            ?: "${context.packageName}:sandbox"

        val crashId = UUID.randomUUID().toString()
        val stackTrace = extractStackTrace(throwable)
        val now = System.currentTimeMillis()

        val reportFile = writeCrashReportFile(
            crashId = crashId,
            packageName = cleanPkg,
            slotId = slotId,
            processName = resolvedProcess,
            threadName = threadName,
            exceptionClass = throwable.javaClass.name,
            message = throwable.message ?: "(no message)",
            stackTrace = stackTrace,
            timestampMs = now
        )

        persistCrashToRoom(
            crashId = crashId,
            packageName = cleanPkg,
            slotId = slotId,
            processName = resolvedProcess,
            threadName = threadName,
            throwable = throwable,
            stackTrace = stackTrace,
            reportFilePath = reportFile?.absolutePath
        )

        val exitReport = runCatching {
            lifecycleManager.onUserExit(
                packageName = cleanPkg,
                slotId = slotId,
                clearClassLoaderCache = true
            )
        }.getOrNull()

        if (explicitSlotContext?.packageName == cleanPkg && explicitSlotContext?.slotId == slotId) {
            explicitSlotContext = null
        }

        val record = SandboxCrashReport(
            crashId = crashId,
            slotId = slotId,
            packageName = cleanPkg,
            processName = resolvedProcess,
            threadName = threadName,
            exceptionClass = throwable.javaClass.name,
            message = throwable.message ?: "",
            stackTrace = stackTrace,
            timestampMs = now,
            reportFilePath = reportFile?.absolutePath,
            containedInSandbox = true,
            slotTerminated = (exitReport?.terminatedProcessCount ?: 0) > 0 ||
                processManager.getProcessRecord(cleanPkg, slotId) == null
        )

        crashHistory += record
        while (crashHistory.size > MAX_HISTORY) {
            runCatching { crashHistory.removeAt(0) }
        }
        return record
    }

    fun recentCrashReports(limit: Int = MAX_HISTORY): List<SandboxCrashReport> {
        return crashHistory.takeLast(limit.coerceAtLeast(0))
    }

    fun listCrashReportFiles(): List<File> {
        val dir = crashReportsDir
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(".log") }
            .sortedByDescending { it.lastModified() }
    }

    fun clearCrashHistoryAndFiles() {
        crashHistory.clear()
        listCrashReportFiles().forEach { it.delete() }
    }

    private fun resolveCrashTarget(thread: Thread, throwable: Throwable): CrashTargetContext? {
        explicitSlotContext?.let { return it }

        val activeProcesses = processManager.listActiveProcesses()
        if (activeProcesses.size == 1) {
            val single = activeProcesses.first()
            return CrashTargetContext(single.packageName, single.slotId, single.processName)
        }

        binderProxyManager.getActiveSession()?.let { session ->
            return CrashTargetContext(
                packageName = session.virtualPackageName,
                slotId = session.slotId,
                processName = session.stubProcessName ?: "${context.packageName}:stub"
            )
        }

        instrumentationHook.getActiveTargetContext()?.let { target ->
            val procName = processManager.getProcessRecord(target.targetPackageName, target.slotId)?.processName
                ?: "${context.packageName}:sandbox"
            return CrashTargetContext(target.targetPackageName, target.slotId, procName)
        }

        val stack = extractStackTrace(throwable)
        val matched = activeProcesses.firstOrNull { proc ->
            stack.contains(proc.packageName) || thread.name.contains(proc.packageName)
        }
        if (matched != null) {
            return CrashTargetContext(matched.packageName, matched.slotId, matched.processName)
        }
        return null
    }

    private fun persistCrashToRoomAndFile(
        crashId: String,
        packageName: String,
        slotId: Int,
        processName: String,
        threadName: String,
        throwable: Throwable,
        containedInSandbox: Boolean
    ) {
        val trace = extractStackTrace(throwable)
        val reportFile = writeCrashReportFile(
            crashId = crashId,
            packageName = packageName,
            slotId = slotId,
            processName = processName,
            threadName = threadName,
            exceptionClass = throwable.javaClass.name,
            message = throwable.message ?: "",
            stackTrace = trace,
            timestampMs = System.currentTimeMillis()
        )
        persistCrashToRoom(
            crashId = crashId,
            packageName = packageName,
            slotId = slotId,
            processName = processName,
            threadName = threadName,
            throwable = throwable,
            stackTrace = trace,
            reportFilePath = reportFile?.absolutePath,
            contained = containedInSandbox
        )
    }

    private fun persistCrashToRoom(
        crashId: String,
        packageName: String,
        slotId: Int,
        processName: String,
        threadName: String,
        throwable: Throwable,
        stackTrace: String,
        reportFilePath: String?,
        contained: Boolean = true
    ) {
        val title = if (slotId >= 0) {
            "Isolated crash: $packageName (slot_$slotId)"
        } else {
            "Uncaught exception: $packageName"
        }
        val detail = buildString {
            append("id=").append(crashId)
            append(" · proc=").append(processName)
            append(" · thread=").append(threadName)
            append(" · contained=").append(contained)
            append(" · ex=").append(throwable.javaClass.simpleName)
            if (!throwable.message.isNullOrBlank()) {
                append(": ").append(throwable.message?.take(180))
            }
            if (!reportFilePath.isNullOrBlank()) {
                append(" · file=").append(File(reportFilePath).name)
            }
            append('\n')
            append(stackTrace.take(MAX_DB_TRACE_CHARS))
        }

        runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(ROOM_WRITE_TIMEOUT_MS) {
                    repository.addLog(
                        category = CRASH_LOG_CATEGORY,
                        title = title,
                        detail = detail,
                        severity = LogSeverity.ERROR,
                        nativeElapsedUs = 0L
                    )
                }
            }
        }
    }

    private fun writeCrashReportFile(
        crashId: String,
        packageName: String,
        slotId: Int,
        processName: String,
        threadName: String,
        exceptionClass: String,
        message: String,
        stackTrace: String,
        timestampMs: Long
    ): File? = runCatching {
        val dir = crashReportsDir
        if (!dir.exists()) dir.mkdirs()

        val safePkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val fileName = "crash_${safePkg}_slot${slotId}_$timestampMs.log"
        val outFile = File(dir, fileName).canonicalFile
        if (!outFile.path.startsWith("${dir.path}${File.separator}")) {
            throw SecurityException("Invalid crash log output path")
        }

        outFile.writeText(
            buildString {
                appendLine("crashId=$crashId")
                appendLine("timestampMs=$timestampMs")
                appendLine("packageName=$packageName")
                appendLine("slotId=$slotId")
                appendLine("processName=$processName")
                appendLine("threadName=$threadName")
                appendLine("exception=$exceptionClass: $message")
                appendLine("--- STACKTRACE ---")
                appendLine(stackTrace)
            }
        )

        val existing = listCrashReportFiles()
        if (existing.size > MAX_CRASH_FILES) {
            existing.drop(MAX_CRASH_FILES).forEach { it.delete() }
        }
        outFile
    }.getOrNull()

    private fun extractStackTrace(throwable: Throwable): String {
        val sw = StringWriter()
        PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
        return sw.toString()
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(
            clean.isNotEmpty() &&
                !clean.contains("/") &&
                !clean.contains("\\") &&
                !clean.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    companion object {
        const val CRASH_LOG_CATEGORY = "SANDBOX_CRASH"
        private const val DIR_CRASH_REPORTS = "sandbox_crashes"
        private const val MAX_HISTORY = 50
        private const val MAX_CRASH_FILES = 50
        private const val MAX_DB_TRACE_CHARS = 1_500
        private const val ROOM_WRITE_TIMEOUT_MS = 2_000L
    }
}
