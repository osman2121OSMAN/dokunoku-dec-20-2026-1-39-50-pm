package com.master.sandbox

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.gms.GmsBlockerProxy
import com.master.sandbox.core.gms.GmsCompatibilityStub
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GmsCompatibilityStubTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry
    private lateinit var compatibilityStub: GmsCompatibilityStub
    private lateinit var gmsBlockerProxy: GmsBlockerProxy
    private lateinit var binderProxyManager: BinderProxyManager

    interface FakeGmsCompatTarget {
        fun isGooglePlayServicesAvailable(minApkVersion: Int): Int
        fun getAdvertisingId(): String
        fun isLimitAdTrackingEnabled(): Boolean
        fun isBillingSupported(apiVersion: Int, pkg: String, type: String): Int
        fun getPurchases(apiVersion: Int, pkg: String, type: String): Bundle
        fun launchBillingFlow(): Int
        fun checkLicense(nonce: Long, pkg: String): Int
        fun getLastSignedInAccount(): String?
        fun getCurrentPlayerId(): String
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context)
        stubRegistry.releaseAll()
        File(context.filesDir, "sandbox").deleteRecursively()
        compatibilityStub = GmsCompatibilityStub()
        gmsBlockerProxy = GmsBlockerProxy(compatibilityStub = compatibilityStub)
        binderProxyManager = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            binderHookAdapter = FakeAdapter(),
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
    fun standaloneCompatibilityStub_returnsSafeValuesAcrossCategories() {
        val avail = compatibilityStub.isGooglePlayServicesAvailable(context, 24000000)
        assertEquals(GmsCompatibilityStub.CONNECTION_SUCCESS, avail.statusCode)
        assertTrue(avail.isAvailable)

        val adZero = compatibilityStub.getAdvertisingIdInfo(returnNullId = false)
        assertEquals(GmsCompatibilityStub.ZERO_ADVERTISING_ID, adZero.id)
        assertTrue(adZero.isLimitAdTrackingEnabled)

        val adNull = compatibilityStub.getAdvertisingIdInfo(returnNullId = true)
        assertNull(adNull.nullableId)

        val billing = compatibilityStub.isBillingSupported()
        assertEquals(GmsCompatibilityStub.BILLING_OK, billing.responseCode)
        assertTrue(billing.isFeatureSupported)

        val purchases = compatibilityStub.queryPurchasesStub()
        assertEquals(GmsCompatibilityStub.BILLING_OK, purchases.responseCode)
        assertTrue(purchases.purchases.isEmpty())

        val license = compatibilityStub.checkLicenseStub()
        assertEquals(GmsCompatibilityStub.LICENSED, license.responseCode)
        assertTrue(license.allowExecution)

        val signIn = compatibilityStub.getSignInFallbackStub()
        assertFalse(signIn.signedIn)
        assertTrue(signIn.fallbackGuestMode)
        assertNull(signIn.accountEmail)

        val stats = compatibilityStub.getStats()
        assertEquals(7L, stats.totalStubResponses)
        assertEquals(1L, stats.availabilityChecksStubbed)
        assertEquals(2L, stats.adIdCallsStubbed)
        assertEquals(2L, stats.billingCallsStubbed)
        assertEquals(1L, stats.licensingCallsStubbed)
        assertEquals(1L, stats.signInCallsStubbed)
    }

    @Test
    fun binderProxyWithGmsBlockEnabled_preventsGameCrashViaStubbedGmsResponses() {
        var realOsCalls = 0
        val crashingRealTarget = object : FakeGmsCompatTarget {
            override fun isGooglePlayServicesAvailable(minApkVersion: Int): Int {
                realOsCalls++
                error("OS GMS unavailable")
            }

            override fun getAdvertisingId(): String {
                realOsCalls++
                error("OS AdId crash")
            }

            override fun isLimitAdTrackingEnabled(): Boolean {
                realOsCalls++
                return false
            }

            override fun isBillingSupported(apiVersion: Int, pkg: String, type: String): Int {
                realOsCalls++
                return -1
            }

            override fun getPurchases(apiVersion: Int, pkg: String, type: String): Bundle {
                realOsCalls++
                error("Play Billing NPE")
            }

            override fun launchBillingFlow(): Int {
                realOsCalls++
                error("Billing crash")
            }

            override fun checkLicense(nonce: Long, pkg: String): Int {
                realOsCalls++
                return 291
            }

            override fun getLastSignedInAccount(): String? {
                realOsCalls++
                error("Sign-In NPE")
            }

            override fun getCurrentPlayerId(): String {
                realOsCalls++
                error("Games crash")
            }
        }

        val proxy = binderProxyManager.createServiceProxy(
            FakeGmsCompatTarget::class.java,
            crashingRealTarget,
            "com.google.android.gms"
        )

        binderProxyManager.install(
            targetPackageName = "com.action.rpg",
            slotId = 0,
            gmsBlockEnabled = true
        )

        assertEquals(GmsCompatibilityStub.CONNECTION_SUCCESS, proxy.isGooglePlayServicesAvailable(12451000))
        assertEquals(GmsCompatibilityStub.ZERO_ADVERTISING_ID, proxy.getAdvertisingId())
        assertTrue(proxy.isLimitAdTrackingEnabled())
        assertEquals(GmsCompatibilityStub.BILLING_OK, proxy.isBillingSupported(10, "com.action.rpg", "inapp"))

        val bundle = proxy.getPurchases(10, "com.action.rpg", "inapp")
        assertNotNull(bundle)
        assertEquals(GmsCompatibilityStub.BILLING_OK, bundle.getInt("RESPONSE_CODE", -1))

        assertEquals(GmsCompatibilityStub.BILLING_USER_CANCELED, proxy.launchBillingFlow())
        assertEquals(GmsCompatibilityStub.LICENSED, proxy.checkLicense(99L, "com.action.rpg"))
        assertNull(proxy.getLastSignedInAccount())
        assertEquals("sandbox_guest_000", proxy.getCurrentPlayerId())

        assertEquals(0, realOsCalls)
        assertEquals(9L, gmsBlockerProxy.getStats().totalBlockedCalls)
        assertEquals(9L, compatibilityStub.getStats().totalStubResponses)
    }

    private class FakeAdapter : BinderHookAdapter {
        override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport {
            return AdapterHookReport(
                hookedTargets = setOf(IpcHookTarget.PACKAGE_MANAGER, IpcHookTarget.CONTEXT_IDENTITY),
                hookedServiceCount = 1,
                usingFallbackMode = false,
                warnings = emptyList()
            )
        }

        override fun uninstallSystemHooks(): Boolean = true
    }
}
