package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.ipc.AdapterHookReport
import com.master.sandbox.core.ipc.BinderHookAdapter
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.ipc.IpcHookTarget
import com.master.sandbox.core.stub.StubRegistry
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
class BinderProxyManagerTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry

    interface FakePackageManagerService {
        fun getPackageName(): String
        fun getOpPackageName(): String
        fun checkPermission(permission: String, callingPackage: String): Int
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context)
        stubRegistry.releaseAll()
        File(context.filesDir, "sandbox").deleteRecursively()
    }

    @After
    fun tearDown() {
        stubRegistry.releaseAll()
        File(context.filesDir, "sandbox").deleteRecursively()
    }

    @Test
    fun createServiceProxy_spoofsIdentityAndRewritesCallingPackageArg() {
        val fakeAdapter = FakeBinderHookAdapter()
        val manager = BinderProxyManager(context, stubRegistry, fakeAdapter)

        var lastRecordedCallingPkg: String? = null
        val realOsTarget = object : FakePackageManagerService {
            override fun getPackageName(): String = context.packageName
            override fun getOpPackageName(): String = context.packageName
            override fun checkPermission(permission: String, callingPackage: String): Int {
                lastRecordedCallingPkg = callingPackage
                return if (callingPackage == context.packageName) 0 else -1
            }
        }

        val proxy = manager.createServiceProxy(
            FakePackageManagerService::class.java,
            realOsTarget,
            "package"
        )

        // Before session install, pass-through reports host identity.
        assertEquals("com.master.sandbox", proxy.getPackageName())

        val status = manager.install(targetPackageName = "com.cloned.game", slotId = 0)
        assertTrue(status.isInstalled)
        assertFalse(status.usingFallbackMode)
        assertEquals("com.cloned.game", status.activeSession?.virtualPackageName)
        assertEquals(1, status.activeSession?.stubProcessIndex)

        // Active virtual session spoofs returned package identity & rewrites outgoing package param.
        assertEquals("com.cloned.game", proxy.getPackageName())
        assertEquals("com.cloned.game", proxy.getOpPackageName())
        val permResult = proxy.checkPermission("android.permission.INTERNET", "com.cloned.game")
        assertEquals(0, permResult)
        assertEquals("com.master.sandbox", lastRecordedCallingPkg)
        assertTrue(manager.getStatus().recentCalls.any { it.methodName == "getPackageName" && it.rewrittenResult })

        // Uninstall restores pass-through behavior and triggers adapter rollback.
        assertTrue(manager.uninstall())
        assertTrue(fakeAdapter.uninstallCalled)
        assertFalse(manager.isInstalled())
        assertNull(manager.getActiveSession())
        assertEquals("com.master.sandbox", proxy.getPackageName())
    }

    @Test
    fun wrapContext_isolatesPackageIdentityAndSandboxDirectories() {
        val manager = BinderProxyManager(context, stubRegistry, FakeBinderHookAdapter())
        manager.install(targetPackageName = "org.isolated.app", slotId = 3)

        val virtualContext = manager.wrapContext(context)
        assertEquals("org.isolated.app", virtualContext.packageName)
        assertEquals("org.isolated.app", virtualContext.opPackageName)
        assertSame(virtualContext, virtualContext.applicationContext)

        val expectedPrefix = File(context.filesDir, "sandbox/org.isolated.app/slot_3").canonicalPath
        assertTrue(virtualContext.filesDir.canonicalPath.startsWith(expectedPrefix))
        assertTrue(virtualContext.cacheDir.canonicalPath.startsWith(expectedPrefix))
        assertTrue(virtualContext.dataDir.canonicalPath.startsWith(expectedPrefix))

        manager.uninstall()
        assertEquals("com.master.sandbox", virtualContext.packageName)
    }

    @Test
    fun defaultSystemAdapter_installAndUninstall_neverCrashesUnderRobolectric() {
        val manager = BinderProxyManager(context, stubRegistry)
        val status = manager.install(targetPackageName = "com.safe.fallback", slotId = 1)

        assertTrue(status.isInstalled)
        assertNotNull(status.activeSession)
        assertEquals("com.safe.fallback", status.activeSession?.virtualPackageName)
        assertTrue(IpcHookTarget.CONTEXT_IDENTITY in status.hookedTargets)

        manager.uninstall()
        assertFalse(manager.isInstalled())
    }

    private class FakeBinderHookAdapter : BinderHookAdapter {
        var installCalled = false
        var uninstallCalled = false

        override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport {
            installCalled = true
            return AdapterHookReport(
                hookedTargets = setOf(
                    IpcHookTarget.PACKAGE_MANAGER,
                    IpcHookTarget.ACTIVITY_MANAGER,
                    IpcHookTarget.CONTEXT_IDENTITY
                ),
                hookedServiceCount = 2,
                usingFallbackMode = false,
                warnings = emptyList()
            )
        }

        override fun uninstallSystemHooks(): Boolean {
            uninstallCalled = true
            return true
        }
    }
}
