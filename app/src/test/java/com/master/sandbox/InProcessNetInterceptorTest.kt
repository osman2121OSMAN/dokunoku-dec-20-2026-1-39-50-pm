package com.master.sandbox

import com.master.sandbox.core.net.BlockDecisionCallback
import com.master.sandbox.core.net.HttpInterceptorChain
import com.master.sandbox.core.net.InProcessNetInterceptor
import com.master.sandbox.core.net.NetAppPolicy
import com.master.sandbox.core.net.NetFilterDecision
import com.master.sandbox.core.net.NetFilterVerdict
import com.master.sandbox.core.net.NetInterceptedResponse
import com.master.sandbox.core.net.SandboxNetworkBlockedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URL

class InProcessNetInterceptorTest {

    private lateinit var interceptor: InProcessNetInterceptor

    @Before
    fun setUp() {
        interceptor = InProcessNetInterceptor()
    }

    @Test
    fun policyEvaluation_respectsOfflineOnlyAdBlockAndAllow() {
        val pkg = "com.game.policy"
        interceptor.addBlockedDomains(listOf("ads.custom-network.io"))

        // 1. adBlockEnabled=true, offlineOnly=false -> blocks ad & subdomain, allows CDN
        interceptor.setPolicy(NetAppPolicy(pkg, slotId = 0, adBlockEnabled = true, offlineOnly = false))
        assertEquals(
            NetFilterVerdict.BLOCK_AD,
            interceptor.evaluateUrlRequest("https://banner.ads.custom-network.io/v1", packageName = pkg, slotId = 0).verdict
        )
        assertEquals(
            NetFilterVerdict.BLOCK_AD,
            interceptor.evaluateUrlRequest("https://stats.doubleclick.net/collect", packageName = pkg, slotId = 0).verdict
        )
        assertEquals(
            NetFilterVerdict.ALLOW,
            interceptor.evaluateUrlRequest("https://cdn.game-assets.org/patch.pak", packageName = pkg, slotId = 0).verdict
        )

        // 2. offlineOnly=true -> blocks everything including clean CDN
        interceptor.setPolicy(NetAppPolicy(pkg, slotId = 0, adBlockEnabled = true, offlineOnly = true))
        assertEquals(
            NetFilterVerdict.BLOCK_OFFLINE,
            interceptor.evaluateUrlRequest("https://cdn.game-assets.org/patch.pak", packageName = pkg, slotId = 0).verdict
        )

        // 3. adBlockEnabled=false, offlineOnly=false -> allows previously blocked ad host
        interceptor.setPolicy(NetAppPolicy(pkg, slotId = 0, adBlockEnabled = false, offlineOnly = false))
        assertEquals(
            NetFilterVerdict.ALLOW,
            interceptor.evaluateUrlRequest("https://banner.ads.custom-network.io/v1", packageName = pkg, slotId = 0).verdict
        )
    }

    @Test
    fun okHttpChainUrlAndSocketGuards_invokeCallbacksTrackCountersAndBlockSafely() {
        val pkg = "com.app.netguard"
        interceptor.setPolicy(NetAppPolicy(pkg, slotId = 1, adBlockEnabled = true, offlineOnly = false))

        val recorded = mutableListOf<NetFilterDecision>()
        val callback = BlockDecisionCallback { recorded += it }
        interceptor.addDecisionCallback(callback)

        // OkHttp interceptor chain test: blocked request must NOT call proceed()
        var proceededBlocked = false
        val blockedChain = object : HttpInterceptorChain {
            override val url: String = "https://googleadservices.com/pagead/conversion"
            override val method: String = "GET"
            override fun proceed(): NetInterceptedResponse {
                proceededBlocked = true
                return NetInterceptedResponse(true, NetFilterVerdict.ALLOW, 200, "OK")
            }
        }
        val blockedResp = interceptor.interceptOkHttpRequest(blockedChain, pkg, 1)
        assertFalse(proceededBlocked)
        assertFalse(blockedResp.allowed)
        assertEquals(NetFilterVerdict.BLOCK_AD, blockedResp.verdict)
        assertEquals(403, blockedResp.statusCode)

        // Allowed URL proceeds cleanly
        var proceededAllowed = false
        val allowedChain = object : HttpInterceptorChain {
            override val url: String = "https://api.clean-backend.dev/sync"
            override val method: String = "POST"
            override fun proceed(): NetInterceptedResponse {
                proceededAllowed = true
                return NetInterceptedResponse(true, NetFilterVerdict.ALLOW, 200, "OK")
            }
        }
        val okResp = interceptor.interceptOkHttpRequest(allowedChain, pkg, 1)
        assertTrue(proceededAllowed)
        assertTrue(okResp.allowed)

        // URL connection guard + Socket target guard throw SandboxNetworkBlockedException when blocked
        var urlBlocked = false
        try {
            interceptor.checkUrlConnection(URL("https://unityads.unity3d.com/init"), pkg, 1)
        } catch (ex: SandboxNetworkBlockedException) {
            urlBlocked = ex.decision.verdict == NetFilterVerdict.BLOCK_AD
        }
        assertTrue(urlBlocked)

        interceptor.setPolicy(NetAppPolicy(pkg, slotId = 1, adBlockEnabled = true, offlineOnly = true))
        var socketBlockedOffline = false
        try {
            interceptor.checkSocketTarget(InetSocketAddress.createUnresolved("1.1.1.1", 443), pkg, 1)
        } catch (ex: SandboxNetworkBlockedException) {
            socketBlockedOffline = ex.decision.verdict == NetFilterVerdict.BLOCK_OFFLINE
        }
        assertTrue(socketBlockedOffline)

        val counters = interceptor.getCounters()
        assertEquals(4L, counters.totalChecked)
        assertEquals(1L, counters.allowedCount)
        assertEquals(2L, counters.blockedAdCount)
        assertEquals(1L, counters.blockedOfflineCount)
        assertEquals(4, recorded.size)
    }
}
