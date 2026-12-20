package com.master.sandbox.core.gms

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

data class GmsBlockedCallRecord(
    val timestampMs: Long,
    val callerPackageName: String,
    val slotId: Int,
    val serviceName: String,
    val methodName: String,
    val targetPackage: String,
    val summary: String
)

data class GmsBlockStats(
    val totalCallsChecked: Long,
    val totalBlockedCalls: Long,
    val blockedByTargetPackage: Map<String, Long>,
    val recentBlockedCalls: List<GmsBlockedCallRecord>
)

data class GmsInterceptionOutcome(
    val blocked: Boolean,
    val targetPackage: String? = null,
    val syntheticReturnValue: Any? = null,
    val throwableToThrow: Throwable? = null,
    val reason: String = "Allowed"
)

fun interface GmsBlockedCallListener {
    fun onGmsCallBlocked(record: GmsBlockedCallRecord)
}

class GmsBlockerProxy(
    val compatibilityStub: GmsCompatibilityStub = GmsCompatibilityStub()
) {

    private val slotPolicies = ConcurrentHashMap<String, Boolean>()
    private val totalCallsChecked = AtomicLong(0L)
    private val totalBlockedCalls = AtomicLong(0L)
    private val blockedPerTarget = ConcurrentHashMap<String, AtomicLong>()
    private val recentRecords = CopyOnWriteArrayList<GmsBlockedCallRecord>()
    private val listeners = CopyOnWriteArrayList<GmsBlockedCallListener>()

    fun setSlotPolicy(packageName: String, slotId: Int, gmsBlockEnabled: Boolean) {
        slotPolicies[policyKey(packageName, slotId)] = gmsBlockEnabled
    }

    fun isGmsBlockEnabled(packageName: String, slotId: Int): Boolean {
        return slotPolicies[policyKey(packageName, slotId)] ?: false
    }

    fun removeSlotPolicy(packageName: String, slotId: Int) {
        slotPolicies.remove(policyKey(packageName, slotId))
    }

    fun addBlockedCallListener(listener: GmsBlockedCallListener) {
        listeners += listener
    }

    fun removeBlockedCallListener(listener: GmsBlockedCallListener) {
        listeners -= listener
    }

    fun interceptCall(
        callerPackageName: String,
        slotId: Int,
        serviceName: String,
        method: Method,
        args: Array<Any?>?
    ): GmsInterceptionOutcome {
        totalCallsChecked.incrementAndGet()
        if (!isGmsBlockEnabled(callerPackageName, slotId)) {
            return GmsInterceptionOutcome(blocked = false, reason = "gmsBlockEnabled=false")
        }

        val methodName = method.name
        val isCompatMethod = compatibilityStub.isCompatibilityStubMethod(methodName)
        if (methodName !in MONITORED_IPC_METHODS && !isCompatMethod) {
            return GmsInterceptionOutcome(blocked = false, reason = "Method not in GMS filter scope")
        }

        val detectedTarget = detectGmsTarget(methodName, args)
        if (detectedTarget == null && !isCompatMethod) {
            return GmsInterceptionOutcome(blocked = false, reason = "Target is not GMS/GSF/Vending")
        }

        val normalizedTarget = normalizePackageToken(
            detectedTarget ?: inferTargetFromCompatMethod(methodName)
        )
        totalBlockedCalls.incrementAndGet()
        blockedPerTarget.computeIfAbsent(normalizedTarget) { AtomicLong(0L) }.incrementAndGet()

        val (compatHandled, compatValue) = if (isCompatMethod) {
            compatibilityStub.resolveMethodStubValue(method)
        } else {
            false to null
        }

        val record = GmsBlockedCallRecord(
            timestampMs = System.currentTimeMillis(),
            callerPackageName = callerPackageName,
            slotId = slotId,
            serviceName = serviceName,
            methodName = methodName,
            targetPackage = normalizedTarget,
            summary = if (compatHandled) {
                "Stubbed $serviceName.$methodName -> $normalizedTarget for $callerPackageName (slot $slotId)"
            } else {
                "Blocked $serviceName.$methodName -> $normalizedTarget for $callerPackageName (slot $slotId)"
            }
        )
        recentRecords += record
        while (recentRecords.size > MAX_LOG_RECORDS) {
            runCatching { recentRecords.removeAt(0) }
        }
        listeners.forEach { listener ->
            runCatching { listener.onGmsCallBlocked(record) }
        }

        if (compatHandled) {
            return GmsInterceptionOutcome(
                blocked = true,
                targetPackage = normalizedTarget,
                syntheticReturnValue = compatValue,
                throwableToThrow = null,
                reason = record.summary
            )
        }

        val syntheticResult = buildSafeReturnOrThrowable(method, normalizedTarget)
        return GmsInterceptionOutcome(
            blocked = true,
            targetPackage = normalizedTarget,
            syntheticReturnValue = syntheticResult.first,
            throwableToThrow = syntheticResult.second,
            reason = record.summary
        )
    }

    private fun inferTargetFromCompatMethod(methodName: String): String {
        val lower = methodName.lowercase(Locale.ROOT)
        return when {
            lower.contains("billing") || lower.contains("purchase") || lower.contains("sku") ||
                lower.contains("product") || lower.contains("license") || lower.contains("buy") -> PKG_VENDING
            else -> PKG_GMS
        }
    }

    fun isGmsTargetPackage(packageOrAuthority: String?): Boolean {
        if (packageOrAuthority.isNullOrBlank()) return false
        val lower = packageOrAuthority.trim().lowercase(Locale.ROOT)
        return GMS_EXACT_PACKAGES.any { lower == it || lower.startsWith("$it.") }
    }

    fun getStats(): GmsBlockStats {
        val breakdown = blockedPerTarget.entries.associate { (pkg, count) -> pkg to count.get() }
        return GmsBlockStats(
            totalCallsChecked = totalCallsChecked.get(),
            totalBlockedCalls = totalBlockedCalls.get(),
            blockedByTargetPackage = breakdown,
            recentBlockedCalls = recentRecords.toList()
        )
    }

    fun resetStats() {
        totalCallsChecked.set(0L)
        totalBlockedCalls.set(0L)
        blockedPerTarget.clear()
        recentRecords.clear()
    }

    private fun detectGmsTarget(methodName: String, args: Array<Any?>?): String? {
        if (args == null) return null
        for (arg in args) {
            val detected = extractGmsTargetFromArg(methodName, arg)
            if (detected != null) return detected
        }
        return null
    }

    private fun extractGmsTargetFromArg(methodName: String, arg: Any?): String? {
        return when (arg) {
            is String -> {
                val trimmed = arg.trim()
                when {
                    isGmsTargetPackage(trimmed) -> trimmed
                    methodName in PERMISSION_METHODS && isGmsPermissionOrOp(trimmed) -> inferPackageFromPermission(trimmed)
                    methodName in SERVICE_OR_PROVIDER_METHODS && isGmsActionOrAuthority(trimmed) -> inferPackageFromActionOrAuthority(trimmed)
                    else -> null
                }
            }
            is Intent -> {
                val pkg = arg.`package`
                val compPkg = arg.component?.packageName
                val action = arg.action
                val dataAuthority = arg.data?.authority
                when {
                    isGmsTargetPackage(pkg) -> pkg
                    isGmsTargetPackage(compPkg) -> compPkg
                    isGmsActionOrAuthority(action) -> inferPackageFromActionOrAuthority(action!!)
                    isGmsActionOrAuthority(dataAuthority) -> inferPackageFromActionOrAuthority(dataAuthority!!)
                    else -> null
                }
            }
            is ComponentName -> {
                arg.packageName.takeIf { isGmsTargetPackage(it) }
            }
            is Uri -> {
                val authority = arg.authority
                when {
                    isGmsTargetPackage(authority) -> authority
                    isGmsActionOrAuthority(authority) -> inferPackageFromActionOrAuthority(authority!!)
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun isGmsPermissionOrOp(token: String): Boolean {
        val lower = token.lowercase(Locale.ROOT)
        return lower.startsWith("com.google.android.gms.") ||
            lower.startsWith("com.google.android.c2dm.") ||
            lower.startsWith("com.google.android.providers.gsf.") ||
            lower.startsWith("com.android.vending.")
    }

    private fun isGmsActionOrAuthority(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        val lower = token.lowercase(Locale.ROOT)
        return lower.contains("com.google.android.gms") ||
            lower.contains("com.google.android.gsf") ||
            lower.contains("com.android.vending") ||
            lower.contains("google.android.c2dm") ||
            lower.contains("inappbilling") ||
            lower.contains("play.billing")
    }

    private fun inferPackageFromPermission(perm: String): String {
        val lower = perm.lowercase(Locale.ROOT)
        return when {
            lower.contains("vending") -> PKG_VENDING
            lower.contains("gsf") -> PKG_GSF
            else -> PKG_GMS
        }
    }

    private fun inferPackageFromActionOrAuthority(token: String): String {
        val lower = token.lowercase(Locale.ROOT)
        return when {
            lower.contains("vending") || lower.contains("billing") -> PKG_VENDING
            lower.contains("gsf") -> PKG_GSF
            else -> PKG_GMS
        }
    }

    private fun normalizePackageToken(raw: String): String {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return when {
            lower == PKG_GMS || lower.startsWith("$PKG_GMS.") -> PKG_GMS
            lower == PKG_GSF || lower.startsWith("$PKG_GSF.") -> PKG_GSF
            lower == PKG_VENDING || lower.startsWith("$PKG_VENDING.") -> PKG_VENDING
            else -> lower
        }
    }

    private fun buildSafeReturnOrThrowable(method: Method, targetPkg: String): Pair<Any?, Throwable?> {
        val returnType = method.returnType
        val declaresNameNotFound = method.exceptionTypes.any {
            it.isAssignableFrom(PackageManager.NameNotFoundException::class.java)
        }

        if (method.name in PACKAGE_INFO_METHODS && declaresNameNotFound) {
            return null to PackageManager.NameNotFoundException("GMS blocked by Master Sandbox: $targetPkg")
        }

        val value: Any? = when (returnType) {
            Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> false
            Int::class.javaPrimitiveType, java.lang.Integer::class.java -> {
                if (method.name == "bindService" || method.name == "bindIsolatedService" || method.name == "bindServiceInstance") {
                    0
                } else {
                    PackageManager.PERMISSION_DENIED
                }
            }
            Long::class.javaPrimitiveType, java.lang.Long::class.java -> -1L
            Float::class.javaPrimitiveType, java.lang.Float::class.java -> 0f
            Double::class.javaPrimitiveType, java.lang.Double::class.java -> 0.0
            Void.TYPE -> null
            List::class.java -> emptyList<Any>()
            else -> null
        }
        return value to null
    }

    private fun policyKey(packageName: String, slotId: Int): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return "$clean#$slotId"
    }

    companion object {
        const val PKG_GMS = "com.google.android.gms"
        const val PKG_GSF = "com.google.android.gsf"
        const val PKG_VENDING = "com.android.vending"

        private const val MAX_LOG_RECORDS = 200

        private val GMS_EXACT_PACKAGES = setOf(
            PKG_GMS,
            PKG_GSF,
            PKG_VENDING
        )

        private val SERVICE_OR_PROVIDER_METHODS = setOf(
            "bindService",
            "bindIsolatedService",
            "bindServiceInstance",
            "startService",
            "resolveService",
            "resolveContentProvider",
            "getContentProvider",
            "queryIntentServices"
        )

        private val PACKAGE_INFO_METHODS = setOf(
            "getPackageInfo",
            "getApplicationInfo",
            "getPackageUid",
            "getApplicationEnabledSetting"
        )

        private val PERMISSION_METHODS = setOf(
            "checkPermission",
            "checkSelfPermission",
            "checkPackage",
            "noteOp",
            "checkOp"
        )

        private val MONITORED_IPC_METHODS = SERVICE_OR_PROVIDER_METHODS + PACKAGE_INFO_METHODS + PERMISSION_METHODS
    }
}
