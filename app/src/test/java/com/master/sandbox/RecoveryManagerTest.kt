package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.crash.IsolatedCrashHandler
import com.master.sandbox.core.crash.RecoveryManager
import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.jni.NativeSandboxBridge
import com.master.sandbox.core.lifecycle.SandboxLifecycleManager
import com.master.sandbox.core.performance.GameModeController
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.SandboxClassLoader
import com.master.sandbox.core.storage.StorageIsolator
import com.master.sandbox.core.stub.StubRegistry
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecoveryManagerTest {

    private lateinit var context: Context
    private lateinit var db: SandboxDatabase
    private lateinit var crashHandler: IsolatedCrashHandler
    private lateinit var processManager: ProcessManager
    private lateinit var ioRedirectBridge: IoRedirectBridge
    private lateinit var instrumentationHook: InstrumentationHook
    private lateinit var binderProxyManager: BinderProxyManager
    private lateinit var gameModeController: GameModeController
    private lateinit var recoveryManager: RecoveryManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = SandboxDatabase.getInstance(context)
        val repo = SandboxRepository(db.sandboxDao(), NativeSandboxBridge())
        val stubRegistry = StubRegistry(context)
        processManager = ProcessManager(context, stubRegistry)
        val classLoader = SandboxClassLoader(context)
        val nativeLibLoader = NativeLibLoader(context)
        ioRedirectBridge = IoRedirectBridge(context)
        val storageIsolator = StorageIsolator(context, ioRedirectBridge)
        instrumentationHook = InstrumentationHook(stubRegistry)
        binderProxyManager = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            storageIsolator = storageIsolator
        )
        gameModeController = GameModeController(SandboxCachePool(context), processManager)
        val lifecycleManager = SandboxLifecycleManager(
            processManager = processManager,
            sandboxClassLoader = classLoader,
            binderProxyManager = binderProxyManager,
            ioRedirectBridge = ioRedirectBridge,
            instrumentationHook = instrumentationHook,
            nativeLibLoader = nativeLibLoader,
            gameModeController = gameModeController
        )
        crashHandler = IsolatedCrashHandler(
            context = context,
            repository = repo,
            lifecycleManager = lifecycleManager,
            processManager = processManager,
            binderProxyManager = binderProxyManager,
            instrumentationHook = instrumentationHook
        )
        recoveryManager = RecoveryManager(
            crashHandler = crashHandler,
            lifecycleManager = lifecycleManager,
            processManager = processManager,
            ioRedirectBridge = ioRedirectBridge,
            instrumentationHook = instrumentationHook,
            binderProxyManager = binderProxyManager,
            gameModeController = gameModeController
        )
        crashHandler.clearCrashHistoryAndFiles()
    }

    @After
    fun tearDown() {
        crashHandler.clearCrashHistoryAndFiles()
        ioRedirectBridge.clearAllRules()
        if (instrumentationHook.isInstalled()) instrumentationHook.uninstall()
        binderProxyManager.uninstall()
        gameModeController.exitGameMode()
        processManager.terminateAll(forceKillOsProcess = false)
    }

    @Test
    fun buildRecoveryReport_withNoCrashes_returnsStandardReadyReport() {
        val report = recoveryManager.buildRecoveryReport("com.test.clean", 0)
        assertEquals(0, report.totalCrashCount)
        assertFalse(report.safeModeRecommended)
        assertFalse(report.safeModeActive)
        assertTrue(report.summaryText.contains("No crashes recorded"))
    }

    @Test
    fun buildRecoveryReport_afterIsolatedCrash_recommendsSafeMode() {
        val pkg = "com.test.crashy"
        processManager.allocateProcess(pkg, 1, overridePid = 4100).getOrThrow()
        crashHandler.handleSandboxCrash(
            throwable = IllegalStateException("Boom in renderer"),
            packageName = pkg,
            slotId = 1
        )

        val report = recoveryManager.buildRecoveryReport(pkg, 1)
        assertTrue(report.totalCrashCount >= 1)
        assertTrue(report.safeModeRecommended)
        assertNotNull(report.latestCrash)
        assertTrue(report.recentExceptions.contains("IllegalStateException"))
        assertTrue(report.summaryText.contains("Safe Mode"))
    }

    @Test
    fun launchInSafeMode_disablesExtraHooksAndTracksStateUntilExit() {
        val pkg = "com.test.safemode"
        ioRedirectBridge.registerSlotRules(pkg, 2)
        gameModeController.enterGameMode(pkg, 2)

        val result = recoveryManager.launchInSafeMode(pkg, 2, overridePid = 5200).getOrThrow()
        assertTrue(result.safeModeActive)
        assertTrue(recoveryManager.isSafeModeActive(pkg, 2))
        assertTrue(result.disabledHooks.contains("POSIX_IO_HOOKS"))
        assertTrue(result.disabledHooks.contains("INSTRUMENTATION_HOOK"))
        assertTrue(result.disabledHooks.contains("BINDER_IPC_HOOKS"))
        assertTrue(result.disabledHooks.contains("GAME_MODE_THROTTLE"))
        assertFalse(gameModeController.state.value.isGameModeActive)

        recoveryManager.exitSafeMode(pkg, 2)
        assertFalse(recoveryManager.isSafeModeActive(pkg, 2))
    }

    @Test
    fun clearCrashHistory_clearsReportsAndFlow() {
        crashHandler.handleSandboxCrash(
            throwable = RuntimeException("sample crash"),
            packageName = "com.test.clear",
            slotId = 0
        )
        recoveryManager.buildRecoveryReport("com.test.clear", 0)
        assertTrue(recoveryManager.getAllCrashReportsSummary().isNotEmpty())

        recoveryManager.clearCrashHistory()
        assertTrue(recoveryManager.getAllCrashReportsSummary().isEmpty())
        assertTrue(recoveryManager.lastReports.value.isEmpty())
    }
}
