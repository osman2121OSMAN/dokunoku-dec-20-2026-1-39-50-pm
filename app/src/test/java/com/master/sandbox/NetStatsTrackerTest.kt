package com.master.sandbox

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.gms.GmsBlockerProxy
import com.master.sandbox.core.net.BlocklistEngine
import com.master.sandbox.core.net.InProcessNetInterceptor
import com.master.sandbox.core.net.NetBlockBridge
import com.master.sandbox.core.net.NetFilterVerdict
import com.master.sandbox.core.net.NetStatsTracker
import com.master.sandbox.core.net.SandboxNetworkMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetStatsTrackerTest {

    private lateinit var context: Context
    private lateinit var netBlockBridge: NetBlockBridge
    private lateinit var blocklistEngine: BlocklistEngine
    private lateinit var netInterceptor: InProcessNetInterceptor
    private lateinit var gmsBlockerProxy: GmsBlockerProxy
    private lateinit var tracker: NetStatsTracker

    interface DummyBinder {
        fun bindService(intent: Intent, flags: Int): Boolean
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        netBlockBridge = NetBlockBridge()
        blocklistEngine = BlocklistEngine(context, netBlockBridge = netBlockBridge, autoLoadAssets = true)
        netInterceptor = InProcessNetInterceptor(netBlockBridge = netBlockBridge, blocklistEngine = blocklistEngine)
        gmsBlockerProxy = GmsBlockerProxy()
        tracker = NetStatsTracker(
            inProcessNetInterceptor = netInterceptor,
            gmsBlockerProxy = gmsBlockerProxy,
            netBlockBridge = netBlockBridge
        )
    }

    @After
    fun tearDown() {
        tracker.release()
    }

    @Test
    fun networkModesAndLiveStateFlowTrackAdsGmsAndOfflineBlocks() {
        val pkg = "com.tracker.game"
        val slotId = 0

        // 1. ADBLOCK_ONLY blocks ad domains & allows clean game traffic
        tracker.setNetworkMode(pkg, slotId, SandboxNetworkMode.ADBLOCK_ONLY, gmsBlockEnabled = true)
        assertEquals(SandboxNetworkMode.ADBLOCK_ONLY, tracker.getNetworkMode(pkg, slotId))

        assertEquals(
            NetFilterVerdict.BLOCK_AD,
            netInterceptor.evaluateUrlRequest("https://stats.doubleclick.net/beacon", packageName = pkg, slotId = slotId).verdict
        )
        assertEquals(
            NetFilterVerdict.ALLOW,
            netInterceptor.evaluateUrlRequest("https://cdn.example-game.org/data.json", packageName = pkg, slotId = slotId).verdict
        )

        // Simulate GMS call interception directly through GmsBlockerProxy listener
        val bindMethod = DummyBinder::class.java.getMethod("bindService", Intent::class.java, Int::class.javaPrimitiveType)
        gmsBlockerProxy.interceptCall(
            callerPackageName = pkg,
            slotId = slotId,
            serviceName = "activity",
            method = bindMethod,
            args = arrayOf(Intent().setPackage("com.google.android.gms"), 0)
        )

        val midSnapshot = tracker.statsFlow.value
        assertEquals(1L, midSnapshot.totalAdsBlocked)
        assertEquals(1L, midSnapshot.totalGmsBlocked)
        assertEquals(0L, midSnapshot.totalOfflineBlocked)
        assertEquals(1L, midSnapshot.totalAllowed)

        val slotMid = midSnapshot.statsFor(pkg, slotId)
        assertEquals(1L, slotMid.adsBlockedCount)
        assertEquals(1L, slotMid.gmsBlockedCount)
        assertEquals(2L, slotMid.totalBlockedCount)
        assertEquals(SandboxNetworkMode.ADBLOCK_ONLY, slotMid.mode)

        // 2. Switch to OFFLINE_ONLY -> clean URL is now blocked as BLOCK_OFFLINE
        tracker.setNetworkMode(pkg, slotId, SandboxNetworkMode.OFFLINE_ONLY)
        assertEquals(
            NetFilterVerdict.BLOCK_OFFLINE,
            netInterceptor.evaluateUrlRequest("https://cdn.example-game.org/data.json", packageName = pkg, slotId = slotId).verdict
        )

        // 3. Switch to OPEN -> ad domain is now allowed
        tracker.setNetworkMode(pkg, slotId, SandboxNetworkMode.OPEN)
        assertEquals(
            NetFilterVerdict.ALLOW,
            netInterceptor.evaluateUrlRequest("https://stats.doubleclick.net/beacon", packageName = pkg, slotId = slotId).verdict
        )

        val finalSnapshot = tracker.statsFlow.value
        assertEquals(1L, finalSnapshot.totalAdsBlocked)
        assertEquals(1L, finalSnapshot.totalGmsBlocked)
        assertEquals(1L, finalSnapshot.totalOfflineBlocked)
        assertEquals(2L, finalSnapshot.totalAllowed)
        assertEquals(3L, finalSnapshot.totalBlocked)
        assertEquals(SandboxNetworkMode.OPEN, finalSnapshot.statsFor(pkg, slotId).mode)
    }

    @Test
    fun modeFromFlagsMappingIsConsistent() {
        assertEquals(SandboxNetworkMode.OFFLINE_ONLY, SandboxNetworkMode.fromFlags(adBlockEnabled = false, offlineOnly = true))
        assertEquals(SandboxNetworkMode.OFFLINE_ONLY, SandboxNetworkMode.fromFlags(adBlockEnabled = true, offlineOnly = true))
        assertEquals(SandboxNetworkMode.ADBLOCK_ONLY, SandboxNetworkMode.fromFlags(adBlockEnabled = true, offlineOnly = false))
        assertEquals(SandboxNetworkMode.OPEN, SandboxNetworkMode.fromFlags(adBlockEnabled = false, offlineOnly = false))
    }
}
