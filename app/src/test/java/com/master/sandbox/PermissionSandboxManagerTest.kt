package com.master.sandbox

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.ipc.AdapterHookReport
import com.master.sandbox.core.ipc.BinderHookAdapter
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.ipc.IpcHookTarget
import com.master.sandbox.core.security.PermissionSandboxManager
import com.master.sandbox.core.security.SandboxPermissionCategory
import com.master.sandbox.core.security.SandboxPermissionMode
import com.master.sandbox.core.stub.StubRegistry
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
class PermissionSandboxManagerTest {

    private lateinit var context: Context
    private lateinit var manager: PermissionSandboxManager

    interface FakePermissionService {
        fun checkPermission(permission: String, callingPackage: String): Int
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = PermissionSandboxManager(context)
        manager.clearAll()
    }

    @After
    fun tearDown() {
        manager.clearAll()
    }

    @Test
    fun perSlotMatrixPersistsAndEvaluatesAllowDenyMockEmpty() {
        val pkg = "com.app.privacy"
        manager.setPolicy(pkg, 0, SandboxPermissionCategory.CAMERA, SandboxPermissionMode.MOCK_EMPTY)
        manager.setPolicy(pkg, 0, SandboxPermissionCategory.MICROPHONE, SandboxPermissionMode.DENY)
        manager.setPolicy(pkg, 0, SandboxPermissionCategory.LOCATION, SandboxPermissionMode.ALLOW)
        manager.setPolicy(pkg, 0, SandboxPermissionCategory.STORAGE, SandboxPermissionMode.MOCK_EMPTY)

        // Recreate manager to verify SharedPreferences persistence
        val reloaded = PermissionSandboxManager(context)
        val matrix = reloaded.getMatrix(pkg, 0)
        assertEquals(SandboxPermissionMode.MOCK_EMPTY, matrix.modeFor(SandboxPermissionCategory.CAMERA))
        assertEquals(SandboxPermissionMode.DENY, matrix.modeFor(SandboxPermissionCategory.MICROPHONE))
        assertEquals(SandboxPermissionMode.ALLOW, matrix.modeFor(SandboxPermissionCategory.LOCATION))
        assertEquals(SandboxPermissionMode.MOCK_EMPTY, matrix.modeFor(SandboxPermissionCategory.STORAGE))

        val camDecision = reloaded.evaluatePermission(pkg, 0, "android.permission.CAMERA")!!
        assertEquals(PackageManager.PERMISSION_GRANTED, camDecision.checkPermissionResult)
        assertTrue(camDecision.useMockEmptyPayload)
        assertFalse(camDecision.shouldDelegateToHost)
        assertEquals(0, camDecision.emptyCameraFrame()?.size)

        val micDecision = reloaded.evaluatePermission(pkg, 0, "android.permission.RECORD_AUDIO")!!
        assertEquals(PackageManager.PERMISSION_DENIED, micDecision.checkPermissionResult)
        assertFalse(micDecision.shouldDelegateToHost)

        val locDecision = reloaded.evaluatePermission(pkg, 0, "android.permission.ACCESS_FINE_LOCATION")!!
        assertEquals(PackageManager.PERMISSION_GRANTED, locDecision.checkPermissionResult)
        assertTrue(locDecision.shouldDelegateToHost)

        val storageDecision = reloaded.evaluatePermission(pkg, 0, "android.permission.READ_MEDIA_IMAGES")!!
        assertTrue(storageDecision.useMockEmptyPayload)
        assertEquals(emptyList<String>(), storageDecision.emptyStorageListing())

        val telemetry = reloaded.telemetry.value
        assertEquals(4L, telemetry.totalEvaluations)
        assertEquals(1L, telemetry.allowedCount)
        assertEquals(1L, telemetry.deniedCount)
        assertEquals(2L, telemetry.mockedEmptyCount)
    }

    @Test
    fun binderProxyEnforcesConfiguredPermissionMatrixWithoutCallingHost() {
        val stubRegistry = StubRegistry(context)
        val fakeAdapter = object : BinderHookAdapter {
            override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport {
                return AdapterHookReport(
                    hookedTargets = setOf(IpcHookTarget.PACKAGE_MANAGER),
                    hookedServiceCount = 1,
                    usingFallbackMode = false,
                    warnings = emptyList()
                )
            }

            override fun uninstallSystemHooks(): Boolean = true
        }
        val binderProxy = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            binderHookAdapter = fakeAdapter,
            permissionSandboxManager = manager
        )

        var hostDelegateCalls = 0
        val target = object : FakePermissionService {
            override fun checkPermission(permission: String, callingPackage: String): Int {
                hostDelegateCalls++
                return PackageManager.PERMISSION_GRANTED
            }
        }
        val proxy = binderProxy.createServiceProxy(FakePermissionService::class.java, target, "package")

        manager.setPolicy("com.cam.blocked", 0, SandboxPermissionCategory.CAMERA, SandboxPermissionMode.DENY)
        binderProxy.install("com.cam.blocked", 0)

        val result = proxy.checkPermission("android.permission.CAMERA", "com.cam.blocked")
        assertEquals(PackageManager.PERMISSION_DENIED, result)
        assertEquals(0, hostDelegateCalls)
        assertNotNull(SandboxPermissionCategory.fromAndroidPermission("android.permission.RECORD_AUDIO"))

        binderProxy.uninstall()
        stubRegistry.releaseAll()
    }
}
