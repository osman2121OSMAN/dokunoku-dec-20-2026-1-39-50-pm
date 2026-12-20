package com.master.sandbox.core.net

import com.master.sandbox.core.jni.NativeSandboxBridge
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class NetEvaluateResult(
    val blocked: Boolean,
    val verdict: NetFilterVerdict,
    val normalizedTarget: String,
    val matchedRule: String? = null,
    val reason: String
)

data class NativeNetStats(
    val nativeLoaded: Boolean,
    val hooksInstalled: Boolean,
    val adBlockEnabled: Boolean,
    val offlineOnly: Boolean,
    val domainRuleCount: Long,
    val ipRuleCount: Long,
    val totalEvaluations: Long,
    val allowedCount: Long,
    val blockedAdCount: Long,
    val blockedOfflineCount: Long,
    val blockedIpCount: Long,
    val getaddrinfoCalls: Long,
    val connectCalls: Long
)

private data class MirrorCidrRule(
    val isV6: Boolean,
    val bytes: ByteArray,
    val prefixLength: Int,
    val rawPattern: String
)

class NetBlockBridge {

    private val libraryLoadState: Result<Unit> = runCatching {
        System.loadLibrary(NativeSandboxBridge.NATIVE_LIB_NAME)
    }

    val isNativeLoaded: Boolean
        get() = libraryLoadState.isSuccess

    private val adBlockEnabled = AtomicBoolean(true)
    private val offlineOnly = AtomicBoolean(false)
    private val hooksInstalled = AtomicBoolean(false)

    private val mirrorDomains = ConcurrentHashMap.newKeySet<String>()
    private val mirrorIpRules = CopyOnWriteArrayList<MirrorCidrRule>()

    private val totalEvaluations = AtomicLong(0L)
    private val allowedCount = AtomicLong(0L)
    private val blockedAdCount = AtomicLong(0L)
    private val blockedOfflineCount = AtomicLong(0L)
    private val blockedIpCount = AtomicLong(0L)

    private external fun nativeSetPolicy(adBlockEnabled: Boolean, offlineOnly: Boolean)
    private external fun nativeAddBlockedDomains(domains: Array<String>): Int
    private external fun nativeAddBlockedIpRule(ipOrCidr: String): Boolean
    private external fun nativeClearBlockedDomains()
    private external fun nativeClearBlockedIps()
    private external fun nativeEvaluateDomainJson(domain: String): String
    private external fun nativeEvaluateIpJson(ipAddress: String): String
    private external fun nativeInstallNetHooks(): Boolean
    private external fun nativeUninstallNetHooks(): Boolean
    private external fun nativeGetStatsJson(): String
    private external fun nativeResetStats()

    fun setPolicy(adBlockEnabled: Boolean, offlineOnly: Boolean) {
        this.adBlockEnabled.set(adBlockEnabled)
        this.offlineOnly.set(offlineOnly)
        if (isNativeLoaded) {
            nativeSetPolicy(adBlockEnabled, offlineOnly)
        }
    }

    fun addBlockedDomains(domains: Collection<String>): Int {
        val cleanList = domains
            .map { normalizeHost(it) }
            .filter { it.isNotEmpty() }
        if (cleanList.isEmpty()) return 0
        mirrorDomains.addAll(cleanList)
        return if (isNativeLoaded) {
            nativeAddBlockedDomains(cleanList.toTypedArray())
        } else {
            cleanList.size
        }
    }

    fun addBlockedIpRule(ipOrCidr: String): Boolean {
        val parsed = parseCidrRule(ipOrCidr) ?: return false
        mirrorIpRules += parsed
        return if (isNativeLoaded) {
            nativeAddBlockedIpRule(ipOrCidr.trim())
        } else {
            true
        }
    }

    fun clearBlockedDomains() {
        mirrorDomains.clear()
        if (isNativeLoaded) {
            nativeClearBlockedDomains()
        }
    }

    fun clearBlockedIps() {
        mirrorIpRules.clear()
        if (isNativeLoaded) {
            nativeClearBlockedIps()
        }
    }

    fun installNetHooks(): Boolean {
        hooksInstalled.set(true)
        return if (isNativeLoaded) {
            nativeInstallNetHooks()
        } else {
            true
        }
    }

    fun uninstallNetHooks(): Boolean {
        hooksInstalled.set(false)
        return if (isNativeLoaded) {
            nativeUninstallNetHooks()
        } else {
            true
        }
    }

    fun evaluateDomain(domain: String): NetEvaluateResult {
        if (isNativeLoaded) {
            return parseEvaluateJson(nativeEvaluateDomainJson(domain))
        }
        return evaluateDomainInMirror(domain)
    }

    fun evaluateIp(ipAddress: String): NetEvaluateResult {
        if (isNativeLoaded) {
            return parseEvaluateJson(nativeEvaluateIpJson(ipAddress))
        }
        return evaluateIpInMirror(ipAddress)
    }

    fun getStats(): NativeNetStats {
        if (isNativeLoaded) {
            val json = JSONObject(nativeGetStatsJson())
            return NativeNetStats(
                nativeLoaded = true,
                hooksInstalled = json.optBoolean("hooksInstalled", hooksInstalled.get()),
                adBlockEnabled = json.optBoolean("adBlockEnabled", adBlockEnabled.get()),
                offlineOnly = json.optBoolean("offlineOnly", offlineOnly.get()),
                domainRuleCount = json.optLong("domainRuleCount", mirrorDomains.size.toLong()),
                ipRuleCount = json.optLong("ipRuleCount", mirrorIpRules.size.toLong()),
                totalEvaluations = json.optLong("totalEvaluations", 0L),
                allowedCount = json.optLong("allowedCount", 0L),
                blockedAdCount = json.optLong("blockedAdCount", 0L),
                blockedOfflineCount = json.optLong("blockedOfflineCount", 0L),
                blockedIpCount = json.optLong("blockedIpCount", 0L),
                getaddrinfoCalls = json.optLong("getaddrinfoCalls", 0L),
                connectCalls = json.optLong("connectCalls", 0L)
            )
        }
        return NativeNetStats(
            nativeLoaded = false,
            hooksInstalled = hooksInstalled.get(),
            adBlockEnabled = adBlockEnabled.get(),
            offlineOnly = offlineOnly.get(),
            domainRuleCount = mirrorDomains.size.toLong(),
            ipRuleCount = mirrorIpRules.size.toLong(),
            totalEvaluations = totalEvaluations.get(),
            allowedCount = allowedCount.get(),
            blockedAdCount = blockedAdCount.get(),
            blockedOfflineCount = blockedOfflineCount.get(),
            blockedIpCount = blockedIpCount.get(),
            getaddrinfoCalls = 0L,
            connectCalls = 0L
        )
    }

    fun resetStats() {
        totalEvaluations.set(0L)
        allowedCount.set(0L)
        blockedAdCount.set(0L)
        blockedOfflineCount.set(0L)
        blockedIpCount.set(0L)
        if (isNativeLoaded) {
            nativeResetStats()
        }
    }

    private fun evaluateDomainInMirror(domain: String): NetEvaluateResult {
        val target = normalizeHost(domain)
        totalEvaluations.incrementAndGet()

        if (offlineOnly.get()) {
            blockedOfflineCount.incrementAndGet()
            return NetEvaluateResult(
                blocked = true,
                verdict = NetFilterVerdict.BLOCK_OFFLINE,
                normalizedTarget = target,
                reason = "offlineOnly mode active"
            )
        }

        if (target.isEmpty()) {
            allowedCount.incrementAndGet()
            return NetEvaluateResult(
                blocked = false,
                verdict = NetFilterVerdict.ALLOW,
                normalizedTarget = target,
                reason = "Empty domain target"
            )
        }

        if (adBlockEnabled.get()) {
            var cursor: String? = target
            while (!cursor.isNullOrEmpty()) {
                if (cursor in mirrorDomains) {
                    blockedAdCount.incrementAndGet()
                    return NetEvaluateResult(
                        blocked = true,
                        verdict = NetFilterVerdict.BLOCK_AD,
                        normalizedTarget = target,
                        matchedRule = cursor,
                        reason = "Matched blocked domain/subdomain rule"
                    )
                }
                val dotIdx = cursor.indexOf('.')
                cursor = if (dotIdx >= 0 && dotIdx + 1 < cursor.length) {
                    cursor.substring(dotIdx + 1)
                } else {
                    null
                }
            }

            val parsedTargetIp = parseNumericIpBytes(target)
            if (parsedTargetIp != null) {
                for (rule in mirrorIpRules) {
                    if (matchesCidrBytes(rule, parsedTargetIp.first, parsedTargetIp.second)) {
                        blockedAdCount.incrementAndGet()
                        blockedIpCount.incrementAndGet()
                        return NetEvaluateResult(
                            blocked = true,
                            verdict = NetFilterVerdict.BLOCK_AD,
                            normalizedTarget = target,
                            matchedRule = rule.rawPattern,
                            reason = "Matched blocked IP/CIDR rule"
                        )
                    }
                }
            }
        }

        allowedCount.incrementAndGet()
        return NetEvaluateResult(
            blocked = false,
            verdict = NetFilterVerdict.ALLOW,
            normalizedTarget = target,
            reason = "Allowed by native policy"
        )
    }

    private fun evaluateIpInMirror(ipAddress: String): NetEvaluateResult {
        val target = normalizeHost(ipAddress)
        totalEvaluations.incrementAndGet()

        if (offlineOnly.get()) {
            blockedOfflineCount.incrementAndGet()
            return NetEvaluateResult(
                blocked = true,
                verdict = NetFilterVerdict.BLOCK_OFFLINE,
                normalizedTarget = target,
                reason = "offlineOnly mode active"
            )
        }

        if (adBlockEnabled.get() && target.isNotEmpty()) {
            val parsedTarget = parseNumericIpBytes(target)
            if (parsedTarget != null) {
                for (rule in mirrorIpRules) {
                    if (matchesCidrBytes(rule, parsedTarget.first, parsedTarget.second)) {
                        blockedAdCount.incrementAndGet()
                        blockedIpCount.incrementAndGet()
                        return NetEvaluateResult(
                            blocked = true,
                            verdict = NetFilterVerdict.BLOCK_AD,
                            normalizedTarget = target,
                            matchedRule = rule.rawPattern,
                            reason = "Matched blocked IPv4/IPv6 CIDR rule"
                        )
                    }
                }
            }
        }

        allowedCount.incrementAndGet()
        return NetEvaluateResult(
            blocked = false,
            verdict = NetFilterVerdict.ALLOW,
            normalizedTarget = target,
            reason = "Allowed by native policy"
        )
    }

    private fun parseEvaluateJson(rawJson: String): NetEvaluateResult {
        val json = JSONObject(rawJson)
        val verdictName = json.optString("verdict", NetFilterVerdict.ALLOW.name)
        val verdict = NetFilterVerdict.entries.firstOrNull { it.name == verdictName }
            ?: NetFilterVerdict.ALLOW
        return NetEvaluateResult(
            blocked = json.optBoolean("blocked", false),
            verdict = verdict,
            normalizedTarget = json.optString("normalizedTarget", ""),
            matchedRule = json.optString("matchedRule").takeIf { it.isNotEmpty() },
            reason = json.optString("reason", "")
        )
    }

    private fun normalizeHost(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.ROOT).trimEnd('.')
        val noBrackets = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        val colonIdx = noBrackets.indexOf(':')
        return if (colonIdx > 0 && noBrackets.count { it == ':' } == 1) {
            noBrackets.substring(0, colonIdx)
        } else {
            noBrackets
        }
    }

    private fun parseCidrRule(rawPattern: String): MirrorCidrRule? {
        val trimmed = rawPattern.trim()
        if (trimmed.isEmpty()) return null
        val slashIndex = trimmed.indexOf('/')
        val ipPart = normalizeHost(
            if (slashIndex >= 0) trimmed.substring(0, slashIndex) else trimmed
        )
        val parsed = parseNumericIpBytes(ipPart) ?: return null
        val (isV6, bytes) = parsed
        val maxPrefix = if (isV6) 128 else 32
        val prefixLength = if (slashIndex >= 0) {
            val prefixStr = trimmed.substring(slashIndex + 1).trim()
            val num = prefixStr.toIntOrNull() ?: return null
            if (num !in 0..maxPrefix) return null
            num
        } else {
            maxPrefix
        }
        return MirrorCidrRule(
            isV6 = isV6,
            bytes = bytes,
            prefixLength = prefixLength,
            rawPattern = trimmed
        )
    }

    private fun parseNumericIpBytes(rawIp: String): Pair<Boolean, ByteArray>? {
        val clean = normalizeHost(rawIp)
        if (clean.isEmpty()) return null
        // Strict numeric IPv4/IPv6 check without DNS lookup: only digits/dots for IPv4 or colons/hex for IPv6.
        val looksNumericV4 = clean.all { it in '0'..'9' || it == '.' } && clean.contains('.')
        val looksNumericV6 = clean.contains(':') && clean.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }
        if (!looksNumericV4 && !looksNumericV6) return null

        val addr = runCatching { InetAddress.getByName(clean) }.getOrNull() ?: return null
        return when (addr) {
            is Inet4Address -> false to addr.address
            is Inet6Address -> true to addr.address
            else -> null
        }
    }

    private fun matchesCidrBytes(rule: MirrorCidrRule, isV6: Boolean, candidate: ByteArray): Boolean {
        if (rule.isV6 != isV6 || rule.bytes.size != candidate.size) return false
        val fullBytes = rule.prefixLength / 8
        val remBits = rule.prefixLength % 8
        for (i in 0 until fullBytes) {
            if (candidate[i] != rule.bytes[i]) return false
        }
        if (remBits > 0) {
            val mask = (0xFF shl (8 - remBits)) and 0xFF
            if ((candidate[fullBytes].toInt() and mask) != (rule.bytes[fullBytes].toInt() and mask)) {
                return false
            }
        }
        return true
    }
}
