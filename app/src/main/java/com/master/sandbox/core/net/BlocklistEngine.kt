package com.master.sandbox.core.net

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

data class BlocklistMatchResult(
    val normalizedHost: String,
    val blocked: Boolean,
    val matchedRule: String? = null,
    val overriddenByWhitelist: Boolean = false,
    val matchedWhitelistRule: String? = null
)

data class BlocklistStats(
    val blockedRuleCount: Int,
    val whitelistRuleCount: Int,
    val assetEntriesLoaded: Int,
    val totalLookups: Long,
    val matchedBlockCount: Long,
    val whitelistBypassCount: Long
)

private class ReversedLabelTrieNode {
    val children: MutableMap<String, ReversedLabelTrieNode> = HashMap()
    var isTerminal: Boolean = false
    var ruleDomain: String? = null
}

private class ReversedLabelTrie {
    private val root = ReversedLabelTrieNode()

    fun insert(domain: String): Boolean {
        val labels = reversedLabels(domain)
        if (labels.isEmpty()) return false
        var node = root
        for (label in labels) {
            node = node.children.getOrPut(label) { ReversedLabelTrieNode() }
        }
        val wasTerminal = node.isTerminal
        node.isTerminal = true
        node.ruleDomain = domain
        return !wasTerminal
    }

    fun remove(domain: String): Boolean {
        val labels = reversedLabels(domain)
        if (labels.isEmpty()) return false
        return removeRecursive(root, labels, 0)
    }

    fun clear() {
        root.children.clear()
        root.isTerminal = false
        root.ruleDomain = null
    }

    fun matchAncestorOrExact(host: String): String? {
        val labels = reversedLabels(host)
        if (labels.isEmpty()) return null
        var node = root
        var lastMatchedRule: String? = null
        for (label in labels) {
            val next = node.children[label] ?: break
            node = next
            if (node.isTerminal) {
                lastMatchedRule = node.ruleDomain
            }
        }
        return lastMatchedRule
    }

    private fun removeRecursive(
        node: ReversedLabelTrieNode,
        labels: List<String>,
        depth: Int
    ): Boolean {
        if (depth == labels.size) {
            if (!node.isTerminal) return false
            node.isTerminal = false
            node.ruleDomain = null
            return true
        }
        val label = labels[depth]
        val child = node.children[label] ?: return false
        val removed = removeRecursive(child, labels, depth + 1)
        if (removed && !child.isTerminal && child.children.isEmpty()) {
            node.children.remove(label)
        }
        return removed
    }

    private fun reversedLabels(domain: String): List<String> {
        if (domain.isEmpty()) return emptyList()
        return domain.split('.').filter { it.isNotEmpty() }.asReversed()
    }
}

class BlocklistEngine(
    private val context: Context,
    private val netBlockBridge: NetBlockBridge? = null,
    autoLoadAssets: Boolean = true
) {

    private val lock = ReversedLock()
    private val blockedSet = ConcurrentHashMap.newKeySet<String>()
    private val whitelistedSet = ConcurrentHashMap.newKeySet<String>()
    private val blockedTrie = ReversedLabelTrie()
    private val whitelistTrie = ReversedLabelTrie()

    private val assetEntriesLoaded = AtomicInteger(0)
    private val totalLookups = AtomicLong(0L)
    private val matchedBlockCount = AtomicLong(0L)
    private val whitelistBypassCount = AtomicLong(0L)

    init {
        if (autoLoadAssets) {
            loadFromAssets()
        }
    }

    fun loadFromAssets(assetFileName: String = DEFAULT_ASSET_FILE): Int {
        val loadedDomains = runCatching {
            context.assets.open(assetFileName).use { inputStream ->
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).useLines { lines ->
                    lines.mapNotNull { rawLine ->
                        val stripped = rawLine.substringBefore('#').trim()
                        normalizeHost(stripped).takeIf { it.isNotEmpty() }
                    }.toList()
                }
            }
        }.getOrElse { emptyList() }

        val effectiveList = if (loadedDomains.isNotEmpty()) loadedDomains else FALLBACK_DOMAINS
        val added = addDomains(effectiveList)
        assetEntriesLoaded.set(effectiveList.size)
        return added
    }

    fun addDomain(domain: String): Boolean {
        val clean = normalizeHost(domain)
        if (clean.isEmpty()) return false
        val added = lock.write {
            val isNew = blockedSet.add(clean)
            if (isNew) {
                blockedTrie.insert(clean)
            }
            isNew
        }
        if (added && clean !in whitelistedSet) {
            netBlockBridge?.addBlockedDomains(listOf(clean))
        }
        return added
    }

    fun addDomains(domains: Collection<String>): Int {
        val normalized = domains.mapNotNull { normalizeHost(it).takeIf { host -> host.isNotEmpty() } }
        if (normalized.isEmpty()) return 0
        val newlyAdded = mutableListOf<String>()
        lock.write {
            for (host in normalized) {
                if (blockedSet.add(host)) {
                    blockedTrie.insert(host)
                    if (host !in whitelistedSet) {
                        newlyAdded += host
                    }
                }
            }
        }
        if (newlyAdded.isNotEmpty()) {
            netBlockBridge?.addBlockedDomains(newlyAdded)
        }
        return newlyAdded.size
    }

    fun removeDomain(domain: String): Boolean {
        val clean = normalizeHost(domain)
        if (clean.isEmpty()) return false
        val removed = lock.write {
            val existed = blockedSet.remove(clean)
            if (existed) {
                blockedTrie.remove(clean)
            }
            existed
        }
        if (removed) {
            syncToNativeBridge()
        }
        return removed
    }

    fun clearDomains() {
        lock.write {
            blockedSet.clear()
            blockedTrie.clear()
        }
        netBlockBridge?.clearBlockedDomains()
    }

    fun addWhitelistDomain(domain: String): Boolean {
        val clean = normalizeHost(domain)
        if (clean.isEmpty()) return false
        val added = lock.write {
            val isNew = whitelistedSet.add(clean)
            if (isNew) {
                whitelistTrie.insert(clean)
            }
            isNew
        }
        if (added) {
            syncToNativeBridge()
        }
        return added
    }

    fun addWhitelistDomains(domains: Collection<String>): Int {
        val normalized = domains.mapNotNull { normalizeHost(it).takeIf { host -> host.isNotEmpty() } }
        if (normalized.isEmpty()) return 0
        var count = 0
        lock.write {
            for (host in normalized) {
                if (whitelistedSet.add(host)) {
                    whitelistTrie.insert(host)
                    count++
                }
            }
        }
        if (count > 0) {
            syncToNativeBridge()
        }
        return count
    }

    fun removeWhitelistDomain(domain: String): Boolean {
        val clean = normalizeHost(domain)
        if (clean.isEmpty()) return false
        val removed = lock.write {
            val existed = whitelistedSet.remove(clean)
            if (existed) {
                whitelistTrie.remove(clean)
            }
            existed
        }
        if (removed) {
            syncToNativeBridge()
        }
        return removed
    }

    fun clearWhitelist() {
        lock.write {
            whitelistedSet.clear()
            whitelistTrie.clear()
        }
        syncToNativeBridge()
    }

    fun isBlocked(rawHostOrUrl: String): BlocklistMatchResult {
        val cleanHost = normalizeHost(rawHostOrUrl)
        totalLookups.incrementAndGet()
        if (cleanHost.isEmpty()) {
            return BlocklistMatchResult(normalizedHost = cleanHost, blocked = false)
        }

        return lock.read {
            val whitelistMatch = if (cleanHost in whitelistedSet) {
                cleanHost
            } else {
                whitelistTrie.matchAncestorOrExact(cleanHost)
            }

            val blockMatch = if (cleanHost in blockedSet) {
                cleanHost
            } else {
                blockedTrie.matchAncestorOrExact(cleanHost)
            }

            if (whitelistMatch != null) {
                if (blockMatch != null) {
                    whitelistBypassCount.incrementAndGet()
                }
                return@read BlocklistMatchResult(
                    normalizedHost = cleanHost,
                    blocked = false,
                    matchedRule = blockMatch,
                    overriddenByWhitelist = blockMatch != null,
                    matchedWhitelistRule = whitelistMatch
                )
            }

            if (blockMatch != null) {
                matchedBlockCount.incrementAndGet()
                return@read BlocklistMatchResult(
                    normalizedHost = cleanHost,
                    blocked = true,
                    matchedRule = blockMatch,
                    overriddenByWhitelist = false,
                    matchedWhitelistRule = null
                )
            }

            BlocklistMatchResult(
                normalizedHost = cleanHost,
                blocked = false
            )
        }
    }

    fun syncToNativeBridge() {
        val bridge = netBlockBridge ?: return
        val effectiveBlocked = lock.read {
            if (whitelistedSet.isEmpty()) {
                blockedSet.toList()
            } else {
                blockedSet.filter { host ->
                    host !in whitelistedSet && whitelistTrie.matchAncestorOrExact(host) == null
                }
            }
        }
        bridge.clearBlockedDomains()
        if (effectiveBlocked.isNotEmpty()) {
            bridge.addBlockedDomains(effectiveBlocked)
        }
    }

    fun listBlockedDomains(): Set<String> = lock.read { blockedSet.toSet() }

    fun listWhitelistedDomains(): Set<String> = lock.read { whitelistedSet.toSet() }

    fun getStats(): BlocklistStats {
        return lock.read {
            BlocklistStats(
                blockedRuleCount = blockedSet.size,
                whitelistRuleCount = whitelistedSet.size,
                assetEntriesLoaded = assetEntriesLoaded.get(),
                totalLookups = totalLookups.get(),
                matchedBlockCount = matchedBlockCount.get(),
                whitelistBypassCount = whitelistBypassCount.get()
            )
        }
    }

    fun resetCounters() {
        totalLookups.set(0L)
        matchedBlockCount.set(0L)
        whitelistBypassCount.set(0L)
    }

    fun normalizeHost(raw: String): String {
        var working = raw.trim().lowercase(Locale.ROOT)
        if (working.isEmpty()) return ""
        val schemeIdx = working.indexOf("://")
        if (schemeIdx >= 0) {
            working = working.substring(schemeIdx + 3)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringAfter('@')
        } else if (working.contains('/')) {
            working = working.substringBefore('/')
        }
        working = working.trimEnd('.')
        val noBrackets = if (working.startsWith("[") && working.endsWith("]")) {
            working.substring(1, working.length - 1)
        } else {
            working
        }
        val colonIdx = noBrackets.indexOf(':')
        return if (colonIdx > 0 && noBrackets.count { it == ':' } == 1) {
            noBrackets.substring(0, colonIdx)
        } else {
            noBrackets
        }
    }

    private class ReversedLock {
        private val rw = ReentrantReadWriteLock()
        inline fun <T> read(block: () -> T): T = rw.read(block)
        inline fun <T> write(block: () -> T): T = rw.write(block)
    }

    companion object {
        const val DEFAULT_ASSET_FILE = "adblock_domains.txt"

        private val FALLBACK_DOMAINS = listOf(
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
            "appsflyer.com",
            "ironsrc.com",
            "chartboost.com",
            "tapjoy.com"
        )
    }
}
