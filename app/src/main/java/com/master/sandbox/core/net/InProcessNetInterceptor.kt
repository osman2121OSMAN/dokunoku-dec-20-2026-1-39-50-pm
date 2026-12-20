package com.master.sandbox.core.net

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

enum class NetFilterVerdict {
    ALLOW,
    BLOCK_AD,
    BLOCK_OFFLINE
}

enum class NetRequestChannel {
    OKHTTP_INTERCEPTOR,
    URL_CONNECTION,
    SOCKET,
    DNS_LOOKUP,
    WEB_VIEW
}

data class NetAppPolicy(
    val packageName: String,
    val slotId: Int,
    val adBlockEnabled: Boolean = true,
    val offlineOnly: Boolean = false
)

data class NetFilterDecision(
    val packageName: String,
    val slotId: Int,
    val channel: NetRequestChannel,
    val host: String,
    val port: Int,
    val url: String?,
    val verdict: NetFilterVerdict,
    val reason: String,
    val timestampMs: Long
)

data class NetInterceptedResponse(
    val allowed: Boolean,
    val verdict: NetFilterVerdict,
    val statusCode: Int,
    val reason: String
)

data class NetInterceptorCounters(
    val totalChecked: Long,
    val allowedCount: Long,
    val blockedAdCount: Long,
    val blockedOfflineCount: Long
)

fun interface BlockDecisionCallback {
    fun onDecision(decision: NetFilterDecision)
}

interface HttpInterceptorChain {
    val url: String
    val method: String
    fun proceed(): NetInterceptedResponse
}

class SandboxNetworkBlockedException(
    val decision: NetFilterDecision
) : IOException("Blocked by InProcessNetInterceptor (${decision.verdict}): ${decision.host} [${decision.reason}]")

class InProcessNetInterceptor(
    private val netBlockBridge: NetBlockBridge? = null,
    val blocklistEngine: BlocklistEngine? = null
) {

    private val policies = ConcurrentHashMap<String, NetAppPolicy>()
    private val blockedDomains = ConcurrentHashMap.newKeySet<String>().apply {
        addAll(DEFAULT_AD_DOMAINS)
    }
    private val callbacks = CopyOnWriteArrayList<BlockDecisionCallback>()

    private val totalChecked = AtomicLong(0L)
    private val allowedCount = AtomicLong(0L)
    private val blockedAdCount = AtomicLong(0L)
    private val blockedOfflineCount = AtomicLong(0L)

    fun setPolicy(policy: NetAppPolicy) {
        val key = policyKey(policy.packageName, policy.slotId)
        policies[key] = policy
    }

    fun getPolicy(packageName: String, slotId: Int): NetAppPolicy {
        return policies[policyKey(packageName, slotId)] ?: NetAppPolicy(
            packageName = packageName.trim(),
            slotId = slotId,
            adBlockEnabled = true,
            offlineOnly = false
        )
    }

    fun removePolicy(packageName: String, slotId: Int) {
        policies.remove(policyKey(packageName, slotId))
    }

    fun addBlockedDomains(domains: Collection<String>) {
        if (blocklistEngine != null) {
            blocklistEngine.addDomains(domains)
            return
        }
        val normalized = domains.mapNotNull { normalizeHost(it).takeIf { host -> host.isNotEmpty() } }
        blockedDomains.addAll(normalized)
        if (normalized.isNotEmpty()) {
            netBlockBridge?.addBlockedDomains(normalized)
        }
    }

    fun removeBlockedDomain(domain: String): Boolean {
        if (blocklistEngine != null) {
            return blocklistEngine.removeDomain(domain)
        }
        val clean = normalizeHost(domain)
        return blockedDomains.remove(clean)
    }

    fun clearBlockedDomains() {
        if (blocklistEngine != null) {
            blocklistEngine.clearDomains()
            return
        }
        blockedDomains.clear()
        netBlockBridge?.clearBlockedDomains()
    }

    fun listBlockedDomains(): Set<String> {
        return blocklistEngine?.listBlockedDomains() ?: blockedDomains.toSet()
    }

    fun addDecisionCallback(callback: BlockDecisionCallback) {
        callbacks += callback
    }

    fun removeDecisionCallback(callback: BlockDecisionCallback) {
        callbacks -= callback
    }

    fun interceptOkHttpRequest(
        chain: HttpInterceptorChain,
        packageName: String,
        slotId: Int
    ): NetInterceptedResponse {
        val decision = evaluateUrlRequest(
            urlString = chain.url,
            channel = NetRequestChannel.OKHTTP_INTERCEPTOR,
            packageName = packageName,
            slotId = slotId
        )
        return if (decision.verdict == NetFilterVerdict.ALLOW) {
            chain.proceed()
        } else {
            NetInterceptedResponse(
                allowed = false,
                verdict = decision.verdict,
                statusCode = HTTP_BLOCKED_STATUS,
                reason = decision.reason
            )
        }
    }

    fun checkUrlConnection(
        url: URL,
        packageName: String,
        slotId: Int
    ): NetFilterDecision {
        val decision = evaluateUrlRequest(
            urlString = url.toExternalForm(),
            channel = NetRequestChannel.URL_CONNECTION,
            packageName = packageName,
            slotId = slotId
        )
        if (decision.verdict != NetFilterVerdict.ALLOW) {
            throw SandboxNetworkBlockedException(decision)
        }
        return decision
    }

    @Throws(IOException::class)
    fun openFilteredConnection(
        url: URL,
        packageName: String,
        slotId: Int
    ): HttpURLConnection {
        checkUrlConnection(url, packageName, slotId)
        val conn = url.openConnection()
        if (conn is HttpURLConnection) {
            return conn
        }
        throw IOException("Expected HttpURLConnection for ${url.protocol}")
    }

    fun checkSocketTarget(
        host: String,
        port: Int,
        packageName: String,
        slotId: Int
    ): NetFilterDecision {
        val decision = evaluateHostRequest(
            host = host,
            port = port,
            url = null,
            channel = NetRequestChannel.SOCKET,
            packageName = packageName,
            slotId = slotId
        )
        if (decision.verdict != NetFilterVerdict.ALLOW) {
            throw SandboxNetworkBlockedException(decision)
        }
        return decision
    }

    fun checkSocketTarget(
        address: InetSocketAddress,
        packageName: String,
        slotId: Int
    ): NetFilterDecision {
        val host = address.hostString ?: address.address?.hostAddress.orEmpty()
        return checkSocketTarget(
            host = host,
            port = address.port,
            packageName = packageName,
            slotId = slotId
        )
    }

    @Throws(IOException::class)
    fun createValidatedUnconnectedSocket(
        host: String,
        port: Int,
        packageName: String,
        slotId: Int
    ): Socket {
        checkSocketTarget(host, port, packageName, slotId)
        return Socket()
    }

    fun evaluateHostRequest(
        host: String,
        port: Int = -1,
        url: String? = null,
        channel: NetRequestChannel = NetRequestChannel.OKHTTP_INTERCEPTOR,
        packageName: String,
        slotId: Int
    ): NetFilterDecision {
        val policy = getPolicy(packageName, slotId)
        val cleanHost = normalizeHost(host)
        totalChecked.incrementAndGet()

        val (verdict, reason) = when {
            policy.offlineOnly -> {
                blockedOfflineCount.incrementAndGet()
                NetFilterVerdict.BLOCK_OFFLINE to "offlineOnly policy active for ${policy.packageName} slot ${policy.slotId}"
            }
            policy.adBlockEnabled && matchesBlockedDomain(cleanHost) -> {
                blockedAdCount.incrementAndGet()
                NetFilterVerdict.BLOCK_AD to "Blocked ad/tracker host: $cleanHost"
            }
            else -> {
                allowedCount.incrementAndGet()
                NetFilterVerdict.ALLOW to "Allowed by in-process policy"
            }
        }

        val decision = NetFilterDecision(
            packageName = policy.packageName,
            slotId = policy.slotId,
            channel = channel,
            host = cleanHost,
            port = port,
            url = url,
            verdict = verdict,
            reason = reason,
            timestampMs = System.currentTimeMillis()
        )
        callbacks.forEach { callback ->
            runCatching { callback.onDecision(decision) }
        }
        return decision
    }

    fun evaluateUrlRequest(
        urlString: String,
        channel: NetRequestChannel = NetRequestChannel.URL_CONNECTION,
        packageName: String,
        slotId: Int
    ): NetFilterDecision {
        val parsed = runCatching { URL(urlString) }.getOrNull()
        val host = parsed?.host ?: extractHostFallback(urlString)
        val port = parsed?.let { if (it.port > 0) it.port else it.defaultPort } ?: -1
        return evaluateHostRequest(
            host = host,
            port = port,
            url = urlString,
            channel = channel,
            packageName = packageName,
            slotId = slotId
        )
    }

    fun getCounters(): NetInterceptorCounters {
        return NetInterceptorCounters(
            totalChecked = totalChecked.get(),
            allowedCount = allowedCount.get(),
            blockedAdCount = blockedAdCount.get(),
            blockedOfflineCount = blockedOfflineCount.get()
        )
    }

    fun resetCounters() {
        totalChecked.set(0L)
        allowedCount.set(0L)
        blockedAdCount.set(0L)
        blockedOfflineCount.set(0L)
    }

    private fun matchesBlockedDomain(host: String): Boolean {
        if (host.isEmpty()) return false
        if (blocklistEngine != null) {
            val match = blocklistEngine.isBlocked(host)
            if (match.overriddenByWhitelist) {
                return false
            }
            if (match.blocked) {
                return true
            }
        } else {
            var cursor: String? = host
            while (!cursor.isNullOrEmpty()) {
                if (cursor in blockedDomains) {
                    return true
                }
                val dotIndex = cursor.indexOf('.')
                cursor = if (dotIndex >= 0 && dotIndex + 1 < cursor.length) {
                    cursor.substring(dotIndex + 1)
                } else {
                    null
                }
            }
        }
        if (netBlockBridge != null) {
            val nativeRes = netBlockBridge.evaluateDomain(host)
            if (nativeRes.blocked) return true
        }
        return false
    }

    private fun policyKey(packageName: String, slotId: Int): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return "$clean#$slotId"
    }

    private fun normalizeHost(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.ROOT).trimEnd('.')
        val noBrackets = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        val colonIdx = noBrackets.indexOf(':')
        // Strip port if it's host:port rather than IPv6
        return if (colonIdx > 0 && noBrackets.count { it == ':' } == 1) {
            noBrackets.substring(0, colonIdx)
        } else {
            noBrackets
        }
    }

    private fun extractHostFallback(urlString: String): String {
        val afterScheme = urlString.substringAfter("://", urlString)
        val authority = afterScheme.substringBefore('/')
        return normalizeHost(authority)
    }

    companion object {
        const val HTTP_BLOCKED_STATUS = 403

        val DEFAULT_AD_DOMAINS: Set<String> = setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "google-analytics.com",
            "app-measurement.com",
            "ads.facebook.com",
            "an.facebook.com",
            "unityads.unity3d.com",
            "applovin.com",
            "vungle.com",
            "admob.com",
            "mopub.com",
            "adjust.com",
            "appsflyer.com"
        )
    }
}
