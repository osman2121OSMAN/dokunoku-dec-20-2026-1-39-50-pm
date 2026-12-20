package com.master.sandbox

import com.master.sandbox.core.net.NetBlockBridge
import com.master.sandbox.core.net.NetFilterVerdict
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NetBlockBridgeTest {

    private lateinit var bridge: NetBlockBridge

    @Before
    fun setUp() {
        bridge = NetBlockBridge()
        bridge.clearBlockedDomains()
        bridge.clearBlockedIps()
        bridge.resetStats()
        bridge.setPolicy(adBlockEnabled = true, offlineOnly = false)
    }

    @After
    fun tearDown() {
        bridge.uninstallNetHooks()
        bridge.clearBlockedDomains()
        bridge.clearBlockedIps()
        bridge.resetStats()
    }

    @Test
    fun evaluateDomain_blocksExactAndSubdomainsWithoutFalseSubstringMatches() {
        val added = bridge.addBlockedDomains(listOf("Ads.Tracker.Net.", "metrics.sdk.io"))
        assertEquals(2, added)

        val exact = bridge.evaluateDomain("ads.tracker.net")
        assertTrue(exact.blocked)
        assertEquals(NetFilterVerdict.BLOCK_AD, exact.verdict)
        assertEquals("ads.tracker.net", exact.matchedRule)

        val sub = bridge.evaluateDomain("edge-02.ADS.tracker.net:443")
        assertTrue(sub.blocked)
        assertEquals(NetFilterVerdict.BLOCK_AD, sub.verdict)
        assertEquals("ads.tracker.net", sub.matchedRule)

        val lookalike = bridge.evaluateDomain("badads.tracker.net")
        assertFalse(lookalike.blocked)
        assertEquals(NetFilterVerdict.ALLOW, lookalike.verdict)

        val parentOnly = bridge.evaluateDomain("tracker.net")
        assertFalse(parentOnly.blocked)
        assertEquals(NetFilterVerdict.ALLOW, parentOnly.verdict)
    }

    @Test
    fun evaluateIp_matchesIpv4AndIpv6CidrAndExactRules() {
        assertTrue(bridge.addBlockedIpRule("203.0.113.0/24"))
        assertTrue(bridge.addBlockedIpRule("2001:db8:cafe::/48"))
        assertTrue(bridge.addBlockedIpRule("198.51.100.77"))

        assertTrue(bridge.evaluateIp("203.0.113.42").blocked)
        assertFalse(bridge.evaluateIp("203.0.114.42").blocked)

        assertTrue(bridge.evaluateIp("2001:db8:cafe:0012::9").blocked)
        assertFalse(bridge.evaluateIp("2001:db8:dead::1").blocked)

        assertTrue(bridge.evaluateIp("198.51.100.77").blocked)
        assertFalse(bridge.evaluateIp("198.51.100.78").blocked)
    }

    @Test
    fun offlineOnlyAndHookState_overrideAllowAndUpdateAtomicStats() {
        assertTrue(bridge.installNetHooks())
        assertTrue(bridge.getStats().hooksInstalled)

        bridge.setPolicy(adBlockEnabled = false, offlineOnly = true)
        val offlineDomain = bridge.evaluateDomain("clean.example.com")
        val offlineIp = bridge.evaluateIp("8.8.8.8")

        assertTrue(offlineDomain.blocked)
        assertEquals(NetFilterVerdict.BLOCK_OFFLINE, offlineDomain.verdict)
        assertTrue(offlineIp.blocked)
        assertEquals(NetFilterVerdict.BLOCK_OFFLINE, offlineIp.verdict)

        val stats = bridge.getStats()
        assertEquals(2L, stats.totalEvaluations)
        assertEquals(2L, stats.blockedOfflineCount)
        assertEquals(0L, stats.allowedCount)

        assertTrue(bridge.uninstallNetHooks())
        assertFalse(bridge.getStats().hooksInstalled)
    }
}
