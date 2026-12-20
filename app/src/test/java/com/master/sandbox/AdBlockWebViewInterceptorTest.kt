package com.master.sandbox

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.net.AdBlockWebViewInterceptor
import com.master.sandbox.core.net.BlocklistEngine
import com.master.sandbox.core.net.InProcessNetInterceptor
import com.master.sandbox.core.net.NetAppPolicy
import com.master.sandbox.core.net.NetBlockBridge
import com.master.sandbox.core.net.NetFilterVerdict
import com.master.sandbox.core.net.NetRequestChannel
import com.master.sandbox.core.net.WebViewBlockListener
import com.master.sandbox.core.net.WebViewBlockedEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdBlockWebViewInterceptorTest {

    private lateinit var context: Context
    private lateinit var blocklistEngine: BlocklistEngine
    private lateinit var inProcessNetInterceptor: InProcessNetInterceptor
    private lateinit var webViewInterceptor: AdBlockWebViewInterceptor

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val bridge = NetBlockBridge()
        blocklistEngine = BlocklistEngine(context, netBlockBridge = bridge, autoLoadAssets = true)
        inProcessNetInterceptor = InProcessNetInterceptor(
            netBlockBridge = bridge,
            blocklistEngine = blocklistEngine
        )
        webViewInterceptor = AdBlockWebViewInterceptor(
            inProcessNetInterceptor = inProcessNetInterceptor,
            blocklistEngine = blocklistEngine
        )
    }

    @Test
    fun shouldInterceptRequest_returnsEmpty204ForAdsAndNullForCleanAndLocalSchemes() {
        val pkg = "com.game.webview"
        val slotId = 0
        inProcessNetInterceptor.setPolicy(
            NetAppPolicy(pkg, slotId, adBlockEnabled = true, offlineOnly = false)
        )

        val events = mutableListOf<WebViewBlockedEvent>()
        webViewInterceptor.addBlockedListener(WebViewBlockListener { events += it })

        // Ad script request returns empty 204 WebResourceResponse immediately
        val adResponse = webViewInterceptor.shouldInterceptRequest(
            request = FakeWebResourceRequest("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"),
            packageName = pkg,
            slotId = slotId
        )
        assertNotNull(adResponse)
        assertEquals(204, adResponse!!.statusCode)
        assertEquals("text/plain", adResponse.mimeType)
        assertArrayEquals(ByteArray(0), adResponse.data.readBytes())
        assertEquals(NetFilterVerdict.BLOCK_AD.name, adResponse.responseHeaders["X-Master-Sandbox-Blocked"])

        // Clean game web page returns null (let WebView load normally)
        val cleanResponse = webViewInterceptor.shouldInterceptRequest(
            request = FakeWebResourceRequest("https://cdn.example-game.org/store/index.html", isMainFrame = true),
            packageName = pkg,
            slotId = slotId
        )
        assertNull(cleanResponse)

        // Inline / local schemes pass through untouched
        assertNull(webViewInterceptor.shouldInterceptRequest("about:blank", packageName = pkg, slotId = slotId))
        assertNull(webViewInterceptor.shouldInterceptRequest("data:text/html,<h1>Hi</h1>", packageName = pkg, slotId = slotId))

        // Verify listener + counters + InProcessNetInterceptor sync
        assertEquals(1, events.size)
        assertEquals("pagead2.googlesyndication.com", events.first().host)
        val wvStats = webViewInterceptor.getStats()
        assertEquals(4L, wvStats.totalRequests)
        assertEquals(3L, wvStats.allowedRequests)
        assertEquals(1L, wvStats.blockedAdRequests)
        assertEquals(0L, wvStats.blockedOfflineRequests)

        val netCounters = inProcessNetInterceptor.getCounters()
        assertEquals(2L, netCounters.totalChecked)
        assertEquals(1L, netCounters.blockedAdCount)
    }

    @Test
    fun shouldInterceptRequest_enforcesOfflineOnlyAdBlockToggleWhitelistAndDelegate() {
        val pkg = "com.game.policies"
        val slotId = 2

        // 1. offlineOnly blocks even clean web URLs, while about:blank stays allowed
        inProcessNetInterceptor.setPolicy(
            NetAppPolicy(pkg, slotId, adBlockEnabled = true, offlineOnly = true)
        )
        val offlineResp = webViewInterceptor.shouldInterceptRequest(
            FakeWebResourceRequest("https://cdn.example-game.org/patch.json"),
            packageName = pkg,
            slotId = slotId
        )
        assertNotNull(offlineResp)
        assertEquals(204, offlineResp!!.statusCode)
        assertEquals(NetFilterVerdict.BLOCK_OFFLINE.name, offlineResp.responseHeaders["X-Master-Sandbox-Blocked"])
        assertNull(webViewInterceptor.shouldInterceptRequest("about:blank", packageName = pkg, slotId = slotId))

        // 2. adBlockEnabled=false allows previously blocked ad scripts
        inProcessNetInterceptor.setPolicy(
            NetAppPolicy(pkg, slotId, adBlockEnabled = false, offlineOnly = false)
        )
        assertNull(
            webViewInterceptor.shouldInterceptRequest(
                FakeWebResourceRequest("https://ads.facebook.com/tr"),
                packageName = pkg,
                slotId = slotId
            )
        )

        // 3. Re-enable adBlock + whitelist override via createWebViewClient delegate
        inProcessNetInterceptor.setPolicy(
            NetAppPolicy(pkg, slotId, adBlockEnabled = true, offlineOnly = false)
        )
        blocklistEngine.addWhitelistDomain("safe.applovin.com")

        val delegateResponse = WebResourceResponse(
            "application/json",
            "UTF-8",
            200,
            "OK",
            emptyMap(),
            ByteArrayInputStream("{\"ok\":true}".toByteArray())
        )
        var delegateInvokedForSafe = false
        var delegateInvokedForBlocked = false
        val client = webViewInterceptor.createWebViewClient(
            packageName = pkg,
            slotId = slotId,
            delegate = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val host = request?.url?.host
                    if (host == "safe.applovin.com") {
                        delegateInvokedForSafe = true
                        return delegateResponse
                    }
                    delegateInvokedForBlocked = true
                    return null
                }
            }
        )

        val blocked = client.shouldInterceptRequest(null, FakeWebResourceRequest("https://rt.applovin.com/bid"))
        assertNotNull(blocked)
        assertEquals(204, blocked!!.statusCode)
        assertTrue(!delegateInvokedForBlocked)

        val allowedByWhitelist = client.shouldInterceptRequest(null, FakeWebResourceRequest("https://safe.applovin.com/sdk"))
        assertTrue(delegateInvokedForSafe)
        assertEquals(200, allowedByWhitelist?.statusCode)
    }

    private class FakeWebResourceRequest(
        private val rawUrl: String,
        private val isMainFrame: Boolean = false
    ) : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(rawUrl)
        override fun isForMainFrame(): Boolean = isMainFrame
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }
}
