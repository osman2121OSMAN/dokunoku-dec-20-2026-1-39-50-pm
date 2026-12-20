package com.master.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.gms.GmsBlockedCallRecord
import com.master.sandbox.core.gms.GmsBlockerProxy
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GmsBlockerProxyTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry
    private lateinit var gmsBlockerProxy: GmsBlockerProxy
    private lateinit var binderProxyManager: BinderProxyManager

    interface FakeSystemService {
        fun bindService(intent: Intent, flags: Int): Boolean
        fun startService(intent: Intent): ComponentName?
        fun resolveService(intent: Intent, flags: Int): String?
        fun resolveContentProvider(authority: String, userId: Int): String?

        @Throws(PackageManager.NameNotFoundException::class)
        fun getPackageInfo(packageName: String, flags: Int): PackageInfo

        fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo?
        fun checkPermission(permission: String, packageName: String): Int
        fun queryUriProvider(uri: Uri): String?
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context)
        stubRegistry.releaseAll()
        File(context.filesDir, "sandbox").deleteRecursively()
        gmsBlockerProxy = GmsBlockerProxy()
        binderProxyManager = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            binderHookAdapter = FakeHookAdapter(),
            gmsBlockerProxy = gmsBlockerProxy
        )
    }

    @After
    fun tearDown() {
        binderProxyManager.uninstall()
        stubRegistry.releaseAll()
        File(context.filesDir, "sandbox").deleteRecursively()
    }

    @Test
    fun gmsBlockEnabled_blocksGmsGsfVendingViaBinderProxyAndTracksStats() {
        val osInvokedPackages = mutableListOf<String>()
        val realOsTarget = object : FakeSystemService {
            override fun bindService(intent: Intent, flags: Int): Boolean {
                osInvokedPackages += (intent.`package` ?: intent.component?.packageName ?: "unknown")
                return true
            }

            override fun startService(intent: Intent): ComponentName {
                val pkg = intent.`package` ?: "unknown"
                osInvokedPackages += pkg
                return ComponentName(pkg, "$pkg.RealService")
            }

            override fun resolveService(intent: Intent, flags: Int): String {
                val pkg = intent.`package` ?: "unknown"
                osInvokedPackages += pkg
                return "$pkg/.Service"
            }

            override fun resolveContentProvider(authority: String, userId: Int): String {
                osInvokedPackages += authority
                return "ProviderInfo($authority)"
            }

            override fun getPackageInfo(packageName: String, flags: Int): PackageInfo {
                osInvokedPackages += packageName
                return PackageInfo().apply { this.packageName = packageName }
            }

            override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo {
                osInvokedPackages += packageName
                return ApplicationInfo().apply { this.packageName = packageName }
            }

            override fun checkPermission(permission: String, packageName: String): Int {
                osInvokedPackages += "$permission@$packageName"
                return PackageManager.PERMISSION_GRANTED
            }

            override fun queryUriProvider(uri: Uri): String {
                osInvokedPackages += uri.toString()
                return "ok"
            }
        }

        val proxy = binderProxyManager.createServiceProxy(
            FakeSystemService::class.java,
            realOsTarget,
            "activity_and_package"
        )

        val blockedEvents = mutableListOf<GmsBlockedCallRecord>()
        gmsBlockerProxy.addBlockedCallListener { blockedEvents += it }

        // Install sandbox session with GMS blocking ENABLED for slot 1
        binderProxyManager.install(
            targetPackageName = "com.sandbox.game",
            slotId = 1,
            gmsBlockEnabled = true
        )

        // 1. com.google.android.gms bindService + getPackageInfo + getApplicationInfo
        val gmsBind = proxy.bindService(Intent("com.google.android.gms.ads.service.START").setPackage("com.google.android.gms"), 0)
        assertFalse(gmsBind)

        try {
            proxy.getPackageInfo("com.google.android.gms", 0)
            fail("Expected NameNotFoundException for blocked GMS getPackageInfo")
        } catch (ex: PackageManager.NameNotFoundException) {
            assertTrue(ex.message.orEmpty().contains("com.google.android.gms"))
        }

        assertNull(proxy.getApplicationInfo("com.google.android.gms", 0))

        // 2. com.google.android.gsf resolveContentProvider + startService
        assertNull(proxy.resolveContentProvider("com.google.android.gsf.gservices", 0))
        assertNull(proxy.startService(Intent().setComponent(ComponentName("com.google.android.gsf", "com.google.android.gsf.Service"))))

        // 3. com.android.vending resolveService + billing permission check
        assertNull(proxy.resolveService(Intent("com.android.vending.billing.InAppBillingService.BIND").setPackage("com.android.vending"), 0))
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            proxy.checkPermission("com.android.vending.BILLING", "com.sandbox.game")
        )

        // Underlying OS target MUST NOT have been called for any of the blocked GMS/GSF/Vending calls!
        assertTrue(osInvokedPackages.isEmpty())

        // Non-GMS calls MUST pass through untouched
        val legitInfo = proxy.getPackageInfo("com.clean.companion", 0)
        assertEquals("com.clean.companion", legitInfo.packageName)
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            proxy.checkPermission("android.permission.INTERNET", "com.sandbox.game")
        )
        assertEquals(2, osInvokedPackages.size)

        val stats = gmsBlockerProxy.getStats()
        assertEquals(7L, stats.totalBlockedCalls)
        assertEquals(3L, stats.blockedByTargetPackage[GmsBlockerProxy.PKG_GMS])
        assertEquals(2L, stats.blockedByTargetPackage[GmsBlockerProxy.PKG_GSF])
        assertEquals(2L, stats.blockedByTargetPackage[GmsBlockerProxy.PKG_VENDING])
        assertEquals(7, blockedEvents.size)
        assertTrue(binderProxyManager.getStatus().recentCalls.any { it.serviceName == "activity_and_package" && it.rewrittenResult })
    }

    @Test
    fun gmsBlockDisabled_allowsAllGmsCallsToPassThrough() {
        val target = object : FakeSystemService {
            override fun bindService(intent: Intent, flags: Int): Boolean = true
            override fun startService(intent: Intent): ComponentName = ComponentName("com.google.android.gms", "Real")
            override fun resolveService(intent: Intent, flags: Int): String = "resolved"
            override fun resolveContentProvider(authority: String, userId: Int): String = "provider"
            override fun getPackageInfo(packageName: String, flags: Int): PackageInfo =
                PackageInfo().apply { this.packageName = packageName }
            override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
                ApplicationInfo().apply { this.packageName = packageName }
            override fun checkPermission(permission: String, packageName: String): Int =
                PackageManager.PERMISSION_GRANTED
            override fun queryUriProvider(uri: Uri): String = "ok"
        }

        val proxy = binderProxyManager.createServiceProxy(
            FakeSystemService::class.java,
            target,
            "package"
        )

        binderProxyManager.install(
            targetPackageName = "com.sandbox.playuser",
            slotId = 0,
            gmsBlockEnabled = false
        )

        assertTrue(proxy.bindService(Intent().setPackage("com.google.android.gms"), 0))
        assertNotNull(proxy.resolveContentProvider("com.google.android.gsf.gservices", 0))
        assertEquals("com.android.vending", proxy.getPackageInfo("com.android.vending", 0).packageName)
        assertEquals(PackageManager.PERMISSION_GRANTED, proxy.checkPermission("com.android.vending.BILLING", "com.sandbox.playuser"))
        assertEquals(0L, gmsBlockerProxy.getStats().totalBlockedCalls)

        // Dynamic toggle ON enables blocking immediately for the active slot
        gmsBlockerProxy.setSlotPolicy("com.sandbox.playuser", 0, true)
        assertFalse(proxy.bindService(Intent().setPackage("com.google.android.gms"), 0))
        assertEquals(1L, gmsBlockerProxy.getStats().totalBlockedCalls)
    }

    private class FakeHookAdapter : BinderHookAdapter {
        override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport {
            return AdapterHookReport(
                hookedTargets = setOf(IpcHookTarget.PACKAGE_MANAGER, IpcHookTarget.ACTIVITY_MANAGER, IpcHookTarget.CONTEXT_IDENTITY),
                hookedServiceCount = 2,
                usingFallbackMode = false,
                warnings = emptyList()
            )
        }

        override fun uninstallSystemHooks(): Boolean = true
    }
}
