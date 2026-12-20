package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.net.BlocklistEngine
import com.master.sandbox.core.net.NetBlockBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BlocklistEngineTest {

    private lateinit var context: Context
    private lateinit var netBlockBridge: NetBlockBridge
    private lateinit var engine: BlocklistEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        netBlockBridge = NetBlockBridge()
        engine = BlocklistEngine(
            context = context,
            netBlockBridge = netBlockBridge,
            autoLoadAssets = true
        )
    }

    @Test
    fun assetBlocklistLoadsAndMatchesReversedLabelTrieWithoutFalsePositives() {
        val stats = engine.getStats()
        assertTrue(stats.assetEntriesLoaded >= 25)
        assertTrue(stats.blockedRuleCount >= 25)

        // Exact & deep subdomain match via reversed-label Trie
        val exact = engine.isBlocked("doubleclick.net")
        assertTrue(exact.blocked)
        assertEquals("doubleclick.net", exact.matchedRule)

        val subdomain = engine.isBlocked("https://pixel.g.doubleclick.net:443/collect?v=1")
        assertTrue(subdomain.blocked)
        assertEquals("doubleclick.net", subdomain.matchedRule)

        assertTrue(engine.isBlocked("metrics.adserver.unityads.unity3d.com").blocked)
        assertTrue(engine.isBlocked("cdn.applovin.com").blocked)

        // Label boundary safety: suffix lookalikes must NOT match
        assertFalse(engine.isBlocked("notdoubleclick.net").blocked)
        assertFalse(engine.isBlocked("myapplovin.com").blocked)
        assertFalse(engine.isBlocked("api.legit-game.com").blocked)
    }

    @Test
    fun runtimeAddRemoveAndWhitelistSyncsWithNetBlockBridge() {
        assertTrue(engine.addDomain("telemetry.custom-sdk.org"))
        assertTrue(engine.isBlocked("edge.telemetry.custom-sdk.org").blocked)
        assertTrue(netBlockBridge.evaluateDomain("edge.telemetry.custom-sdk.org").blocked)

        // Exact/subdomain whitelist overrides block rule & updates NetBlockBridge
        assertTrue(engine.addWhitelistDomain("safe.doubleclick.net"))
        val safeMatch = engine.isBlocked("safe.doubleclick.net")
        assertFalse(safeMatch.blocked)
        assertTrue(safeMatch.overriddenByWhitelist)
        assertEquals("safe.doubleclick.net", safeMatch.matchedWhitelistRule)

        // Sibling subdomain stays blocked
        assertTrue(engine.isBlocked("stats.doubleclick.net").blocked)

        // Parent domain whitelist overrides entire subtree in both Kotlin Trie and native mirror
        assertTrue(engine.addWhitelistDomain("custom-sdk.org"))
        val treeAllowed = engine.isBlocked("edge.telemetry.custom-sdk.org")
        assertFalse(treeAllowed.blocked)
        assertTrue(treeAllowed.overriddenByWhitelist)
        assertFalse(netBlockBridge.evaluateDomain("edge.telemetry.custom-sdk.org").blocked)

        // Removing whitelist restores blocking cleanly
        assertTrue(engine.removeWhitelistDomain("custom-sdk.org"))
        assertTrue(engine.isBlocked("edge.telemetry.custom-sdk.org").blocked)
        assertTrue(netBlockBridge.evaluateDomain("edge.telemetry.custom-sdk.org").blocked)

        // Removing custom block domain unblocks it cleanly
        assertTrue(engine.removeDomain("telemetry.custom-sdk.org"))
        assertFalse(engine.isBlocked("edge.telemetry.custom-sdk.org").blocked)
    }
}
