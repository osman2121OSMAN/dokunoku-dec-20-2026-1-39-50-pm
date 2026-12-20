package com.master.sandbox.core.net

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

data class WebViewBlockedEvent(
    val packageName: String,
    val slotId: Int,
    val url: String,
    val host: String,
    val isForMainFrame: Boolean,
    val verdict: NetFilterVerdict,
    val matchedRule: String?,
    val reason: String,
    val timestampMs: Long
)

data class WebViewBlockStats(
    val totalRequests: Long,
    val allowedRequests: Long,
    val blockedAdRequests: Long,
    val blockedOfflineRequests: Long
) {
    val totalBlockedRequests: Long
        get() = blockedAdRequests + blockedOfflineRequests
}

fun interface WebViewBlockListener {
    fun onBlocked(event: WebViewBlockedEvent)
}

class AdBlockWebViewInterceptor(
    private val inProcessNetInterceptor: InProcessNetInterceptor,
    private val blocklistEngine: BlocklistEngine
) {

    private val listeners = CopyOnWriteArrayList<WebViewBlockListener>()
    private val totalRequests = AtomicLong(0L)
    private val allowedRequests = AtomicLong(0L)
    private val blockedAdRequests = AtomicLong(0L)
    private val blockedOfflineRequests = AtomicLong(0L)

    fun addBlockedListener(listener: WebViewBlockListener) {
        listeners += listener
    }

    fun removeBlockedListener(listener: WebViewBlockListener) {
        listeners -= listener
    }

    fun shouldInterceptRequest(
        request: WebResourceRequest?,
        packageName: String,
        slotId: Int
    ): WebResourceResponse? {
        if (request == null) return null
        val urlString = request.url?.toString().orEmpty()
        return shouldInterceptRequest(
            url = urlString,
            isForMainFrame = request.isForMainFrame,
            packageName = packageName,
            slotId = slotId
        )
    }

    fun shouldInterceptRequest(
        url: String?,
        isForMainFrame: Boolean = false,
        packageName: String,
        slotId: Int
    ): WebResourceResponse? {
        val rawUrl = url?.trim().orEmpty()
        totalRequests.incrementAndGet()
        if (rawUrl.isEmpty() || isLocalOrInlineScheme(rawUrl)) {
            allowedRequests.incrementAndGet()
            return null
        }

        val policy = inProcessNetInterceptor.getPolicy(packageName, slotId)
        val decision = inProcessNetInterceptor.evaluateUrlRequest(
            urlString = rawUrl,
            channel = NetRequestChannel.WEB_VIEW,
            packageName = packageName,
            slotId = slotId
        )

        val matchResult: BlocklistMatchResult? = if (inProcessNetInterceptor.blocklistEngine === blocklistEngine) {
            null
        } else {
            blocklistEngine.isBlocked(rawUrl)
        }

        val effectiveVerdict: NetFilterVerdict
        val effectiveReason: String
        when {
            policy.offlineOnly -> {
                effectiveVerdict = NetFilterVerdict.BLOCK_OFFLINE
                effectiveReason = decision.reason
            }
            policy.adBlockEnabled && (matchResult?.blocked == true || decision.verdict == NetFilterVerdict.BLOCK_AD) -> {
                effectiveVerdict = NetFilterVerdict.BLOCK_AD
                effectiveReason = matchResult?.matchedRule?.let { "Blocked WebView ad/tracker rule: $it" }
                    ?: decision.reason
            }
            else -> {
                effectiveVerdict = NetFilterVerdict.ALLOW
                effectiveReason = if (matchResult?.overriddenByWhitelist == true) {
                    "Allowed by whitelist (${matchResult.matchedWhitelistRule})"
                } else {
                    decision.reason
                }
            }
        }

        if (effectiveVerdict == NetFilterVerdict.ALLOW) {
            allowedRequests.incrementAndGet()
            return null
        }

        if (effectiveVerdict == NetFilterVerdict.BLOCK_OFFLINE) {
            blockedOfflineRequests.incrementAndGet()
        } else {
            blockedAdRequests.incrementAndGet()
        }

        val event = WebViewBlockedEvent(
            packageName = policy.packageName,
            slotId = policy.slotId,
            url = rawUrl,
            host = decision.host,
            isForMainFrame = isForMainFrame,
            verdict = effectiveVerdict,
            matchedRule = matchResult?.matchedRule,
            reason = effectiveReason,
            timestampMs = System.currentTimeMillis()
        )
        listeners.forEach { listener ->
            runCatching { listener.onBlocked(event) }
        }
        return createEmptyBlockedResponse(effectiveVerdict)
    }

    fun createWebViewClient(
        packageName: String,
        slotId: Int,
        delegate: WebViewClient? = null
    ): WebViewClient {
        return object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val blocked = shouldInterceptRequest(request, packageName, slotId)
                if (blocked != null) {
                    return blocked
                }
                return delegate?.shouldInterceptRequest(view, request)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldInterceptRequest(
                view: WebView?,
                url: String?
            ): WebResourceResponse? {
                val blocked = shouldInterceptRequest(url, isForMainFrame = false, packageName = packageName, slotId = slotId)
                if (blocked != null) {
                    return blocked
                }
                @Suppress("DEPRECATION")
                return delegate?.shouldInterceptRequest(view, url)
            }
        }
    }

    fun createEmptyBlockedResponse(verdict: NetFilterVerdict = NetFilterVerdict.BLOCK_AD): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            HTTP_NO_CONTENT,
            "No Content",
            mapOf(
                "Cache-Control" to "no-store",
                "X-Master-Sandbox-Blocked" to verdict.name
            ),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    fun getStats(): WebViewBlockStats {
        return WebViewBlockStats(
            totalRequests = totalRequests.get(),
            allowedRequests = allowedRequests.get(),
            blockedAdRequests = blockedAdRequests.get(),
            blockedOfflineRequests = blockedOfflineRequests.get()
        )
    }

    fun resetStats() {
        totalRequests.set(0L)
        allowedRequests.set(0L)
        blockedAdRequests.set(0L)
        blockedOfflineRequests.set(0L)
    }

    private fun isLocalOrInlineScheme(rawUrl: String): Boolean {
        val lower = rawUrl.lowercase(Locale.ROOT)
        return lower.startsWith("about:") ||
            lower.startsWith("data:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("file:///android_asset/") ||
            lower.startsWith("file:///android_res/")
    }

    companion object {
        const val HTTP_NO_CONTENT = 204
    }
}
