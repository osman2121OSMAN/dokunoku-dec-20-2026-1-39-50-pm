package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.AdapterHookReport
import com.master.sandbox.core.ipc.BinderHookAdapter
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.ipc.IpcHookTarget
import com.master.sandbox.core.lifecycle.LifecycleActionType
import com.master.sandbox.core.lifecycle.SandboxLifecycleManager
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.SandboxProcessState
import com.master.sandbox.core.process.SystemProcessAdapter
import com.master.sandbox.core.runtime.ClassLoaderFactory
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.SandboxClassLoader
import com.master.sandbox.core.stub.StubRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxLifecycleManagerTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry
    private lateinit var processManager: ProcessManager
    private lateinit var sandboxClassLoader: SandboxClassLoader
    private lateinit var binderProxyManager: BinderProxyManager
    private lateinit var ioRedirectBridge: IoRedirectBridge
    private lateinit var instrumentationHook: InstrumentationHook
    private lateinit var nativeLibLoader: NativeLibLoader
    private lateinit var lifecycleManager: SandboxLifecycleManager
    private val createdLoaders = mutableListOf<TrackingCloseableClassLoader>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanupSandboxDirs()
        createdLoaders.clear()

        stubRegistry = StubRegistry(context).apply { releaseAll() }
        processManager = ProcessManager(
            stubRegistry = stubRegistry,
            systemProcessAdapter = object : SystemProcessAdapter {
                private var pidSeq = 6000
                override fun findPidForProcess(processName: String): Int = pidSeq++
                override fun killProcessSafely(processName: String, pid: Int): Boolean = true
            }
        )
        sandboxClassLoader = SandboxClassLoader(
            context = context,
            classLoaderFactory = object : ClassLoaderFactory {
                override fun createDexClassLoader(
                    dexPath: String,
                    optimizedDirectory: String?,
                    librarySearchPath: String?,
                    parent: ClassLoader
                ): ClassLoader = TrackingCloseableClassLoader(parent).also { createdLoaders += it }

                override fun createInMemoryDexClassLoader(
                    dexBuffers: Array<ByteBuffer>,
                    parent: ClassLoader
                ): ClassLoader = TrackingCloseableClassLoader(parent).also { createdLoaders += it }
            }
        )
        binderProxyManager = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            binderHookAdapter = object : BinderHookAdapter {
                override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport =
                    AdapterHookReport(setOf(IpcHookTarget.CONTEXT_IDENTITY), 0, false, emptyList())
                override fun uninstallSystemHooks(): Boolean = true
            }
        )
        ioRedirectBridge = IoRedirectBridge(context).apply { clearAllRules() }
        instrumentationHook = InstrumentationHook(stubRegistry)
        nativeLibLoader = NativeLibLoader(context)
        lifecycleManager = SandboxLifecycleManager(
            processManager = processManager,
            sandboxClassLoader = sandboxClassLoader,
            binderProxyManager = binderProxyManager,
            ioRedirectBridge = ioRedirectBridge,
            instrumentationHook = instrumentationHook,
            nativeLibLoader = nativeLibLoader
        )
    }

    @After
    fun tearDown() {
        lifecycleManager.terminateAllSandboxes(clearClassLoaderCache = true)
        cleanupSandboxDirs()
    }

    @Test
    fun onSlotLaunched_andOnAppBackgrounded_sleepsProcessWithoutWipingRules() {
        val pkg = "com.game.sleep"
        val processRecord = lifecycleManager.onSlotLaunched(pkg, slotId = 0).getOrThrow()

        assertEquals(SandboxProcessState.ACTIVE, processRecord.state)
        assertTrue(ioRedirectBridge.getStatus().activeSlotKeys.contains("$pkg#slot_0"))
        assertTrue(binderProxyManager.isInstalled())
        assertEquals(pkg, instrumentationHook.getActiveTargetContext()?.targetPackageName)

        val bgReport = lifecycleManager.onAppBackgrounded(pkg, slotId = 0, unloadClassLoader = false)
        assertEquals(LifecycleActionType.SLOT_BACKGROUND_SLEEP, bgReport.action)
        assertEquals(1, bgReport.sleepingProcessCount)
        assertEquals(SandboxProcessState.SLEEPING, processManager.getProcessRecord(pkg, 0)?.state)
        assertTrue(ioRedirectBridge.getStatus().activeSlotKeys.contains("$pkg#slot_0"))
    }

    @Test
    fun onUserExit_tearsDownClassLoaderOatCacheBinderProxyIoRulesAndProcess() {
        val pkg = "com.game.exit"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_0")
        slotDir.mkdirs()
        createDummyApk(File(slotDir, "base.apk"))

        val loaded = sandboxClassLoader.loadSlot(pkg, 0).getOrThrow()
        assertTrue(loaded.optimizedDir.exists())

        lifecycleManager.onSlotLaunched(pkg, slotId = 0).getOrThrow()
        val exitReport = lifecycleManager.onUserExit(pkg, slotId = 0, clearClassLoaderCache = true)

        assertEquals(LifecycleActionType.SLOT_USER_EXIT, exitReport.action)
        assertTrue(exitReport.releasedClassLoader)
        assertTrue(exitReport.clearedOatCache)
        assertTrue(exitReport.uninstalledBinderProxy)
        assertTrue(exitReport.unregisteredIoRules)
        assertTrue(exitReport.clearedInstrumentationTarget)
        assertEquals(1, exitReport.terminatedProcessCount)

        assertTrue(createdLoaders.single().closed)
        assertFalse(loaded.optimizedDir.exists())
        assertNull(sandboxClassLoader.getLoadedClassLoader(pkg, 0))
        assertFalse(binderProxyManager.isInstalled())
        assertNull(instrumentationHook.getActiveTargetContext())
        assertFalse(ioRedirectBridge.getStatus().hooksInstalled)
        assertNull(processManager.getProcessRecord(pkg, 0))
        assertEquals(8, stubRegistry.freeProcessIndices().size)
    }

    @Test
    fun terminateAllSandboxes_cleansMultipleRunningSlots() {
        lifecycleManager.onSlotLaunched("com.app.one", 0).getOrThrow()
        lifecycleManager.onSlotLaunched("com.app.two", 1).getOrThrow()
        assertEquals(2, processManager.listActiveProcesses().size)

        val report = lifecycleManager.terminateAllSandboxes(clearClassLoaderCache = true)
        assertEquals(LifecycleActionType.ALL_TERMINATED, report.action)
        assertEquals(2, report.terminatedProcessCount)
        assertNotNull(lifecycleManager.recentTransitions().lastOrNull())
        assertTrue(processManager.listActiveProcesses().isEmpty())
        assertEquals(0, ioRedirectBridge.getStatus().ruleCount)
        assertEquals(8, stubRegistry.freeProcessIndices().size)
    }

    private fun createDummyApk(target: File) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(1, 2, 3, 4))
            zos.closeEntry()
        }
    }

    private fun cleanupSandboxDirs() {
        File(context.filesDir, "sandbox").deleteRecursively()
        File(context.codeCacheDir, "sandbox_oat").deleteRecursively()
    }

    private class TrackingCloseableClassLoader(parent: ClassLoader) : ClassLoader(parent), Closeable {
        var closed: Boolean = false
        override fun close() {
            closed = true
        }
    }
}
