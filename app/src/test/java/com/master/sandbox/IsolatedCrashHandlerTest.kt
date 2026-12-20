package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.crash.IsolatedCrashHandler
import com.master.sandbox.core.crash.UncaughtHandlerInstaller
import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.AdapterHookReport
import com.master.sandbox.core.ipc.BinderHookAdapter
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.ipc.IpcHookTarget
import com.master.sandbox.core.jni.NativeSandboxBridge
import com.master.sandbox.core.lifecycle.SandboxLifecycleManager
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.SystemProcessAdapter
import com.master.sandbox.core.runtime.SandboxClassLoader
import com.master.sandbox.core.stub.StubRegistry
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxRepository
import com.master.sandbox.domain.model.LogSeverity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IsolatedCrashHandlerTest {

    private lateinit var context: Context
    private lateinit var repository: SandboxRepository
    private lateinit var stubRegistry: StubRegistry
    private lateinit var processManager: ProcessManager
    private lateinit var lifecycleManager: SandboxLifecycleManager
    private lateinit var crashHandler: IsolatedCrashHandler
    private var previousDefaultHandler: Thread.UncaughtExceptionHandler? = null
    private var currentInstalledHandler: Thread.UncaughtExceptionHandler? = null
    private var hostFallbackCalled: Boolean = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "sandbox").deleteRecursively()
        File(context.filesDir, "sandbox_crashes").deleteRecursively()

        val db = SandboxDatabase.getInstance(context)
        repository = SandboxRepository(db.sandboxDao(), NativeSandboxBridge())
        runBlocking { withTimeout(10_000L) { repository.clearLogs() } }

        stubRegistry = StubRegistry(context).apply { releaseAll() }
        processManager = ProcessManager(
            stubRegistry = stubRegistry,
            systemProcessAdapter = object : SystemProcessAdapter {
                override fun findPidForProcess(processName: String): Int = 7200
                override fun killProcessSafely(processName: String, pid: Int): Boolean = true
            }
        )
        val binderProxyManager = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            binderHookAdapter = object : BinderHookAdapter {
                override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport =
                    AdapterHookReport(setOf(IpcHookTarget.CONTEXT_IDENTITY), 0, false, emptyList())
                override fun uninstallSystemHooks(): Boolean = true
            }
        )
        val ioRedirectBridge = IoRedirectBridge(context).apply { clearAllRules() }
        val instrumentationHook = InstrumentationHook(stubRegistry)
        val sandboxClassLoader = SandboxClassLoader(context)

        lifecycleManager = SandboxLifecycleManager(
            processManager = processManager,
            sandboxClassLoader = sandboxClassLoader,
            binderProxyManager = binderProxyManager,
            ioRedirectBridge = ioRedirectBridge,
            instrumentationHook = instrumentationHook
        )

        hostFallbackCalled = false
        previousDefaultHandler = Thread.UncaughtExceptionHandler { _, _ -> hostFallbackCalled = true }
        currentInstalledHandler = previousDefaultHandler

        crashHandler = IsolatedCrashHandler(
            context = context,
            repository = repository,
            lifecycleManager = lifecycleManager,
            processManager = processManager,
            binderProxyManager = binderProxyManager,
            instrumentationHook = instrumentationHook,
            handlerInstaller = object : UncaughtHandlerInstaller {
                override fun getDefaultHandler(): Thread.UncaughtExceptionHandler? = currentInstalledHandler
                override fun setDefaultHandler(handler: Thread.UncaughtExceptionHandler?) {
                    currentInstalledHandler = handler
                }
            }
        )
    }

    @After
    fun tearDown() {
        crashHandler.uninstall()
        crashHandler.clearCrashHistoryAndFiles()
        lifecycleManager.terminateAllSandboxes()
        runBlocking { withTimeout(10_000L) { repository.clearLogs() } }
        File(context.filesDir, "sandbox").deleteRecursively()
    }

    @Test
    fun installAndUninstall_wrapsAndRestoresUncaughtHandlerSafely() {
        assertTrue(crashHandler.install())
        assertTrue(crashHandler.isInstalled())
        assertSame(crashHandler, currentInstalledHandler)

        assertTrue(crashHandler.uninstall())
        assertFalse(crashHandler.isInstalled())
        assertSame(previousDefaultHandler, currentInstalledHandler)
    }

    @Test
    fun uncaughtException_isolatesCrashWritesRoomAndFileAndTerminatesSlotOnly() {
        crashHandler.install()
        lifecycleManager.onSlotLaunched("com.crashing.game", slotId = 0).getOrThrow()
        assertEquals(1, processManager.listActiveProcesses().size)

        val sandboxThread = Thread("sandbox-render-thread")
        val crashError = IllegalStateException("Vulkan pipeline lost in slot")
        crashHandler.uncaughtException(sandboxThread, crashError)

        // Host handler must NOT be triggered for contained sandbox crashes.
        assertFalse(hostFallbackCalled)

        // Only problematic slot must be terminated & cleaned up.
        assertNull(processManager.getProcessRecord("com.crashing.game", 0))
        assertEquals(8, stubRegistry.freeProcessIndices().size)

        // Local crash file and in-memory history persisted.
        val report = crashHandler.recentCrashReports().single()
        assertTrue(report.containedInSandbox)
        assertTrue(report.slotTerminated)
        assertEquals("com.crashing.game", report.packageName)
        assertEquals(0, report.slotId)
        assertEquals("com.master.sandbox:p1", report.processName)
        assertTrue(report.stackTrace.contains("Vulkan pipeline lost in slot"))
        assertNotNull(report.reportFilePath)
        assertTrue(File(report.reportFilePath!!).exists())

        // Room sandbox_logs table contains the ERROR crash entry.
        val logs = runBlocking { withTimeout(10_000L) { repository.logsFlow.first() } }
        val crashLog = logs.firstOrNull { it.category == IsolatedCrashHandler.CRASH_LOG_CATEGORY }
        assertNotNull(crashLog)
        assertEquals(LogSeverity.ERROR, crashLog!!.severity)
        assertTrue(crashLog.title.contains("com.crashing.game"))
        assertTrue(crashLog.detail.contains("Vulkan pipeline lost in slot"))
    }
}
