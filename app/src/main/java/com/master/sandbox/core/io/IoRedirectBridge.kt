package com.master.sandbox.core.io

import android.content.Context
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.jni.NativeSandboxBridge
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

data class RedirectRuleEntry(
    val sourcePrefix: String,
    val targetPrefix: String
)

data class RedirectResolution(
    val inputPath: String,
    val resolvedPath: String,
    val redirected: Boolean,
    val blockedTraversal: Boolean,
    val errorReason: String? = null
)

data class IoRedirectStatus(
    val nativeLoaded: Boolean,
    val hooksInstalled: Boolean,
    val ruleCount: Int,
    val lookups: Long,
    val redirects: Long,
    val blockedTraversals: Long,
    val activeSlotKeys: Set<String>,
    val rules: List<RedirectRuleEntry>
)

class IoRedirectBridge(private val context: Context) {

    private val libraryLoadState: Result<Unit> = runCatching {
        System.loadLibrary(NativeSandboxBridge.NATIVE_LIB_NAME)
    }

    val isNativeLoaded: Boolean
        get() = libraryLoadState.isSuccess

    private val lock = Any()
    private val rulesList = CopyOnWriteArrayList<RedirectRuleEntry>()
    private val activeSlots = linkedSetOf<String>()
    private var fallbackHooksInstalled: Boolean = false
    private var fallbackLookups: Long = 0L
    private var fallbackRedirects: Long = 0L
    private var fallbackBlocked: Long = 0L

    private external fun nativeRegisterRule(sourcePrefix: String, targetPrefix: String): Boolean
    private external fun nativeUnregisterByTargetPrefix(targetPrefixPrefix: String): Int
    private external fun nativeClearRules()
    private external fun nativeResolvePathJson(inputPath: String): String
    private external fun nativeGetStatsJson(): String
    private external fun nativeInstallHooks(): Boolean
    private external fun nativeUninstallHooks(): Boolean

    fun slotRootFor(packageName: String, slotId: Int): File {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return File(
            File(File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME), cleanPkg),
            "slot_$slotId"
        ).canonicalFile
    }

    fun registerSlotRules(
        targetPackageName: String,
        slotId: Int,
        userId: Int = 0
    ): List<RedirectRuleEntry> {
        val cleanPkg = validatePackageName(targetPackageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        require(userId >= 0) { "userId must be >= 0, was $userId" }

        val slotRoot = slotRootFor(cleanPkg, slotId)
        val isolatedDataDir = File(slotRoot, "data").canonicalFile.path
        val isolatedExtDataDir = File(slotRoot, "ext_data").canonicalFile.path
        val isolatedObbDir = File(slotRoot, "obb").canonicalFile.path

        val candidates = buildList {
            add(RedirectRuleEntry("/data/data/$cleanPkg", isolatedDataDir))
            add(RedirectRuleEntry("/data/user/0/$cleanPkg", isolatedDataDir))
            if (userId != 0) {
                add(RedirectRuleEntry("/data/user/$userId/$cleanPkg", isolatedDataDir))
            }
            add(RedirectRuleEntry("/sdcard/Android/data/$cleanPkg", isolatedExtDataDir))
            add(RedirectRuleEntry("/storage/emulated/0/Android/data/$cleanPkg", isolatedExtDataDir))
            add(RedirectRuleEntry("/sdcard/Android/obb/$cleanPkg", isolatedObbDir))
            add(RedirectRuleEntry("/storage/emulated/0/Android/obb/$cleanPkg", isolatedObbDir))
        }

        synchronized(lock) {
            for (rule in candidates) {
                upsertMirrorRule(rule)
                if (isNativeLoaded) {
                    nativeRegisterRule(rule.sourcePrefix, rule.targetPrefix)
                }
            }
            activeSlots += "$cleanPkg#slot_$slotId"
        }
        return candidates
    }

    fun registerCustomRule(sourcePrefix: String, targetPrefix: String): Boolean {
        val normSrc = trimTrailingSlash(normalizeLexical(sourcePrefix).first)
        val normDst = trimTrailingSlash(normalizeLexical(targetPrefix).first)
        if (sourcePrefix.contains("..") || targetPrefix.contains("..") ||
            !normSrc.startsWith("/") || !normDst.startsWith("/")
        ) {
            return false
        }
        synchronized(lock) {
            upsertMirrorRule(RedirectRuleEntry(normSrc, normDst))
            if (isNativeLoaded) {
                return nativeRegisterRule(normSrc, normDst)
            }
            return true
        }
    }

    fun unregisterSlotRules(targetPackageName: String, slotId: Int): Boolean {
        val cleanPkg = validatePackageName(targetPackageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val slotPath = slotRootFor(cleanPkg, slotId).path

        synchronized(lock) {
            val before = rulesList.size
            val remaining = rulesList.filterNot { isUnderPrefix(it.targetPrefix, slotPath) }
            rulesList.clear()
            rulesList.addAll(remaining)
            activeSlots.remove("$cleanPkg#slot_$slotId")
            if (isNativeLoaded) {
                nativeUnregisterByTargetPrefix(slotPath)
            }
            return remaining.size < before
        }
    }

    fun clearAllRules() {
        synchronized(lock) {
            rulesList.clear()
            activeSlots.clear()
            if (isNativeLoaded) {
                nativeClearRules()
            }
        }
    }

    fun installPosixHooks(): Boolean {
        synchronized(lock) {
            fallbackHooksInstalled = true
            return if (isNativeLoaded) {
                nativeInstallHooks()
            } else {
                true
            }
        }
    }

    fun uninstallPosixHooks(): Boolean {
        synchronized(lock) {
            fallbackHooksInstalled = false
            return if (isNativeLoaded) {
                nativeUninstallHooks()
            } else {
                true
            }
        }
    }

    fun resolveRedirectedPath(inputPath: String): RedirectResolution {
        if (isNativeLoaded) {
            val json = JSONObject(nativeResolvePathJson(inputPath))
            return RedirectResolution(
                inputPath = inputPath,
                resolvedPath = json.optString("resolvedPath", ""),
                redirected = json.optBoolean("redirected", false),
                blockedTraversal = json.optBoolean("blockedTraversal", false),
                errorReason = json.optString("errorReason").takeIf { it.isNotEmpty() }
            )
        }
        return resolveInMirrorEngine(inputPath)
    }

    fun getStatus(): IoRedirectStatus {
        synchronized(lock) {
            if (isNativeLoaded) {
                val json = JSONObject(nativeGetStatsJson())
                return IoRedirectStatus(
                    nativeLoaded = true,
                    hooksInstalled = json.optBoolean("hooksInstalled", fallbackHooksInstalled),
                    ruleCount = json.optInt("ruleCount", rulesList.size),
                    lookups = json.optLong("lookups", 0L),
                    redirects = json.optLong("redirects", 0L),
                    blockedTraversals = json.optLong("blockedTraversals", 0L),
                    activeSlotKeys = activeSlots.toSet(),
                    rules = rulesList.toList()
                )
            }
            return IoRedirectStatus(
                nativeLoaded = false,
                hooksInstalled = fallbackHooksInstalled,
                ruleCount = rulesList.size,
                lookups = fallbackLookups,
                redirects = fallbackRedirects,
                blockedTraversals = fallbackBlocked,
                activeSlotKeys = activeSlots.toSet(),
                rules = rulesList.toList()
            )
        }
    }

    private fun resolveInMirrorEngine(inputPath: String): RedirectResolution {
        if (inputPath.isEmpty()) {
            return RedirectResolution(
                inputPath = inputPath,
                resolvedPath = "",
                redirected = false,
                blockedTraversal = false,
                errorReason = "Empty path"
            )
        }

        synchronized(lock) {
            fallbackLookups++
            val (normalizedRaw, escapedRoot) = normalizeLexical(inputPath)
            val normalized = trimTrailingSlash(normalizedRaw)

            val rawMatchedSource = rulesList
                .firstOrNull { isUnderPrefix(inputPath, it.sourcePrefix) }
                ?.sourcePrefix

            val hasDotDotEscape = inputPath.contains("..") && (
                escapedRoot ||
                    (rawMatchedSource != null && !isUnderPrefix(normalized, rawMatchedSource)) ||
                    (rawMatchedSource == null && escapedRoot)
                )

            if (escapedRoot || hasDotDotEscape) {
                fallbackBlocked++
                return RedirectResolution(
                    inputPath = inputPath,
                    resolvedPath = "",
                    redirected = false,
                    blockedTraversal = true,
                    errorReason = "Blocked '..' path traversal outside sandbox confinement"
                )
            }

            for (rule in rulesList) {
                if (isUnderPrefix(normalized, rule.sourcePrefix)) {
                    val suffix = normalized.removePrefix(rule.sourcePrefix)
                    val combined = rule.targetPrefix + suffix
                    val (normTargetRaw, targetEscaped) = normalizeLexical(combined)
                    val finalTarget = trimTrailingSlash(normTargetRaw)
                    if (targetEscaped || !isUnderPrefix(finalTarget, rule.targetPrefix)) {
                        fallbackBlocked++
                        return RedirectResolution(
                            inputPath = inputPath,
                            resolvedPath = "",
                            redirected = false,
                            blockedTraversal = true,
                            errorReason = "Blocked resolved path escaping target slot directory"
                        )
                    }
                    fallbackRedirects++
                    return RedirectResolution(
                        inputPath = inputPath,
                        resolvedPath = finalTarget,
                        redirected = true,
                        blockedTraversal = false
                    )
                }
            }

            return RedirectResolution(
                inputPath = inputPath,
                resolvedPath = normalized,
                redirected = false,
                blockedTraversal = false
            )
        }
    }

    private fun upsertMirrorRule(entry: RedirectRuleEntry) {
        val updated = rulesList.filterNot { it.sourcePrefix == entry.sourcePrefix } + entry
        rulesList.clear()
        rulesList.addAll(updated.sortedByDescending { it.sourcePrefix.length })
    }

    private fun normalizeLexical(raw: String): Pair<String, Boolean> {
        if (raw.isEmpty()) return "" to false
        val isAbsolute = raw.startsWith("/")
        val segments = ArrayDeque<String>()
        var escapedRoot = false
        for (part in raw.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (segments.isEmpty()) {
                        escapedRoot = true
                    } else {
                        segments.removeLast()
                    }
                }
                else -> segments.addLast(part)
            }
        }
        val joined = if (segments.isEmpty()) {
            if (isAbsolute) "/" else "."
        } else {
            val prefix = if (isAbsolute) "/" else ""
            prefix + segments.joinToString("/")
        }
        return joined to escapedRoot
    }

    private fun trimTrailingSlash(path: String): String {
        return if (path.length > 1) path.trimEnd('/') else path
    }

    private fun isUnderPrefix(candidate: String, prefix: String): Boolean {
        if (prefix.isEmpty() || !candidate.startsWith(prefix)) return false
        return candidate.length == prefix.length || candidate[prefix.length] == '/'
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(
            clean.isNotEmpty() &&
                !clean.contains("/") &&
                !clean.contains("\\") &&
                !clean.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        return clean
    }
}
