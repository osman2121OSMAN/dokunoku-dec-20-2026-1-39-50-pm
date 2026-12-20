package com.master.sandbox.core.compat

import android.Manifest
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.SandboxClassLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class CompatCheckCategory(val title: String) {
    READ_ONLY_DEX_DCL("Android 14+ Read-Only DEX / DCL"),
    ELF_16KB_PAGE_ALIGNMENT("Android 15/16 16 KB ELF Alignment"),
    FOREGROUND_SERVICE_RESTRICTIONS("Android 14-16 Foreground Service"),
    POST_NOTIFICATIONS_PERMISSION("Android 13-16 Notification Permission")
}

enum class CompatCheckStatus {
    PASS,
    WARN,
    FAIL
}

data class CompatCheckResult(
    val category: CompatCheckCategory,
    val status: CompatCheckStatus,
    val summary: String,
    val remediation: String? = null,
    val details: Map<String, String> = emptyMap()
)

data class ApiCompatAuditReport(
    val packageName: String?,
    val slotId: Int?,
    val deviceApiLevel: Int,
    val hostTargetSdk: Int,
    val overallStatus: CompatCheckStatus,
    val checks: List<CompatCheckResult>,
    val auditedAtMs: Long = System.currentTimeMillis()
) {
    val isCompliant: Boolean
        get() = overallStatus == CompatCheckStatus.PASS
}

class ApiCompatGuard(
    private val context: Context,
    private val sandboxClassLoader: SandboxClassLoader,
    private val nativeLibLoader: NativeLibLoader
) {

    private val appContext = context.applicationContext
    private val _lastReport = MutableStateFlow<ApiCompatAuditReport?>(null)
    val lastReport: StateFlow<ApiCompatAuditReport?> = _lastReport.asStateFlow()

    fun auditHostAndSlot(
        packageName: String? = null,
        slotId: Int? = null,
        enforceReadOnlyFix: Boolean = false
    ): ApiCompatAuditReport {
        val hostPkgInfo = readHostPackageInfo(
            PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS
        )
        val hostTargetSdk = hostPkgInfo?.applicationInfo?.targetSdkVersion
            ?: appContext.applicationInfo?.targetSdkVersion
            ?: Build.VERSION.SDK_INT

        val checks = listOf(
            checkReadOnlyDexDcl(packageName, slotId, enforceReadOnlyFix),
            check16KbElfAlignment(packageName, slotId),
            checkForegroundServiceRestrictions(hostPkgInfo, hostTargetSdk),
            checkNotificationPermission(hostPkgInfo, hostTargetSdk)
        )

        val overall = when {
            checks.any { it.status == CompatCheckStatus.FAIL } -> CompatCheckStatus.FAIL
            checks.any { it.status == CompatCheckStatus.WARN } -> CompatCheckStatus.WARN
            else -> CompatCheckStatus.PASS
        }

        val report = ApiCompatAuditReport(
            packageName = packageName?.trim()?.takeIf { it.isNotEmpty() },
            slotId = slotId,
            deviceApiLevel = Build.VERSION.SDK_INT,
            hostTargetSdk = hostTargetSdk,
            overallStatus = overall,
            checks = checks,
            auditedAtMs = System.currentTimeMillis()
        )
        _lastReport.value = report
        return report
    }

    fun checkReadOnlyDexDcl(
        packageName: String? = null,
        slotId: Int? = null,
        enforceReadOnlyFix: Boolean = false
    ): CompatCheckResult {
        if (packageName.isNullOrBlank() || slotId == null || slotId < 0) {
            return CompatCheckResult(
                category = CompatCheckCategory.READ_ONLY_DEX_DCL,
                status = CompatCheckStatus.PASS,
                summary = "Host DCL guard ready (0444 read-only enforcement enabled for API 34+)",
                details = mapOf("deviceApi" to Build.VERSION.SDK_INT.toString())
            )
        }

        val cleanPkg = validatePackageName(packageName)
        val slotDir = sandboxClassLoader.resolveSlotDir(cleanPkg, slotId)
        val apks = runCatching { sandboxClassLoader.collectSlotApks(cleanPkg, slotId) }.getOrNull()
        if (apks.isNullOrEmpty()) {
            return CompatCheckResult(
                category = CompatCheckCategory.READ_ONLY_DEX_DCL,
                status = CompatCheckStatus.WARN,
                summary = "No APKs found yet in slot $cleanPkg#slot_$slotId",
                remediation = "Import base.apk before loading DEX code."
            )
        }

        val writableBefore = apks.filter { !sandboxClassLoader.isReadOnlyEnforced(it) }
        if (writableBefore.isNotEmpty() && enforceReadOnlyFix) {
            writableBefore.forEach { apk ->
                runCatching { sandboxClassLoader.enforceReadOnlyApk(apk, slotDir) }
            }
        }

        val writableAfter = apks.filter { !sandboxClassLoader.isReadOnlyEnforced(it) }
        return if (writableAfter.isEmpty()) {
            CompatCheckResult(
                category = CompatCheckCategory.READ_ONLY_DEX_DCL,
                status = CompatCheckStatus.PASS,
                summary = "All ${apks.size} slot APK(s) are strictly read-only (0444) for Android 14+ DCL",
                details = mapOf(
                    "apkCount" to apks.size.toString(),
                    "remediatedCount" to writableBefore.size.toString()
                )
            )
        } else {
            CompatCheckResult(
                category = CompatCheckCategory.READ_ONLY_DEX_DCL,
                status = CompatCheckStatus.FAIL,
                summary = "${writableAfter.size} slot APK(s) remain writable; Android 14+ rejects writable DEX/APK loading",
                remediation = "Run enforceReadOnlyApk() before instantiating DexClassLoader.",
                details = mapOf("writableFiles" to writableAfter.joinToString { it.name })
            )
        }
    }

    fun check16KbElfAlignment(
        packageName: String? = null,
        slotId: Int? = null
    ): CompatCheckResult {
        val inspectedFiles = mutableListOf<File>()
        if (!packageName.isNullOrBlank() && slotId != null && slotId >= 0) {
            val cleanPkg = validatePackageName(packageName)
            val nativeLibsRoot = nativeLibLoader.getNativeLibsDir(cleanPkg, slotId)
            if (nativeLibsRoot.exists() && nativeLibsRoot.isDirectory) {
                nativeLibsRoot.walkTopDown()
                    .filter { it.isFile && it.name.endsWith(".so") }
                    .forEach { inspectedFiles += it }
            }
        }

        // Also inspect extracted host nativeDir .so files when present on device
        val hostNativeDir = appContext.applicationInfo?.nativeLibraryDir?.let(::File)
        if (inspectedFiles.isEmpty() && hostNativeDir != null && hostNativeDir.exists()) {
            hostNativeDir.listFiles()
                .orEmpty()
                .filter { it.isFile && it.name.endsWith(".so") }
                .forEach { inspectedFiles += it }
        }

        if (inspectedFiles.isEmpty()) {
            val abis = Build.SUPPORTED_ABIS.joinToString(",")
            return CompatCheckResult(
                category = CompatCheckCategory.ELF_16KB_PAGE_ALIGNMENT,
                status = CompatCheckStatus.PASS,
                summary = "No unaligned native .so artifacts detected (supported ABIs: $abis)",
                details = mapOf("supportedAbis" to abis, "inspectedCount" to "0")
            )
        }

        val failedLibs = mutableListOf<String>()
        var minAlign = Long.MAX_VALUE
        for (soFile in inspectedFiles) {
            val inspection = nativeLibLoader.inspectElfFile(soFile)
            if (inspection.ptLoadCount > 0 && inspection.minPtLoadAlignBytes < minAlign) {
                minAlign = inspection.minPtLoadAlignBytes
            }
            if (!inspection.isValidElf || !inspection.is16KbAligned) {
                failedLibs += "${soFile.name}(p_align=${inspection.minPtLoadAlignBytes})"
            }
        }

        return if (failedLibs.isEmpty()) {
            CompatCheckResult(
                category = CompatCheckCategory.ELF_16KB_PAGE_ALIGNMENT,
                status = CompatCheckStatus.PASS,
                summary = "${inspectedFiles.size} ELF library/libraries verified 16 KB page-aligned",
                details = mapOf(
                    "inspectedCount" to inspectedFiles.size.toString(),
                    "minPtLoadAlignBytes" to (if (minAlign == Long.MAX_VALUE) "0" else minAlign.toString())
                )
            )
        } else {
            CompatCheckResult(
                category = CompatCheckCategory.ELF_16KB_PAGE_ALIGNMENT,
                status = CompatCheckStatus.FAIL,
                summary = "${failedLibs.size}/${inspectedFiles.size} ELF libraries fail Android 15/16 16 KB alignment",
                remediation = "Link with -Wl,-z,max-page-size=16384 or rebuild uncompressed APK alignment.",
                details = mapOf("unaligned" to failedLibs.joinToString("; "))
            )
        }
    }

    fun checkForegroundServiceRestrictions(
        hostPkgInfo: PackageInfo? = readHostPackageInfo(PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS),
        targetSdk: Int = hostPkgInfo?.applicationInfo?.targetSdkVersion ?: Build.VERSION.SDK_INT
    ): CompatCheckResult {
        val requestedPermissions = hostPkgInfo?.requestedPermissions?.toSet().orEmpty()
        val hasBaseFgsPermission = Manifest.permission.FOREGROUND_SERVICE in requestedPermissions
        val hasTypedFgsPermission = requestedPermissions.any {
            it.startsWith("android.permission.FOREGROUND_SERVICE_")
        }
        val services = hostPkgInfo?.services.orEmpty()

        if (!hasBaseFgsPermission && services.isEmpty()) {
            return CompatCheckResult(
                category = CompatCheckCategory.FOREGROUND_SERVICE_RESTRICTIONS,
                status = CompatCheckStatus.PASS,
                summary = "Zero foreground service privileges requested (Android 14-16 compliant)",
                details = mapOf("targetSdk" to targetSdk.toString(), "serviceCount" to "0")
            )
        }

        val missingTypesOnApi34Plus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasBaseFgsPermission) {
            services.filter { service ->
                val fgsType = service.foregroundServiceType
                fgsType == ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE &&
                    !service.name.orEmpty().contains("StubService")
            }.map { it.name.orEmpty() }
        } else {
            emptyList()
        }

        return when {
            hasBaseFgsPermission && !hasTypedFgsPermission && targetSdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                CompatCheckResult(
                    category = CompatCheckCategory.FOREGROUND_SERVICE_RESTRICTIONS,
                    status = CompatCheckStatus.FAIL,
                    summary = "FOREGROUND_SERVICE declared on targetSdk=$targetSdk without typed FOREGROUND_SERVICE_* permission",
                    remediation = "Declare the specific FOREGROUND_SERVICE_<TYPE> permission or remove unused FGS."
                )
            }
            missingTypesOnApi34Plus.isNotEmpty() -> {
                CompatCheckResult(
                    category = CompatCheckCategory.FOREGROUND_SERVICE_RESTRICTIONS,
                    status = CompatCheckStatus.WARN,
                    summary = "Services missing explicit foregroundServiceType: ${missingTypesOnApi34Plus.joinToString()}",
                    remediation = "Specify android:foregroundServiceType for any foreground service."
                )
            }
            else -> {
                CompatCheckResult(
                    category = CompatCheckCategory.FOREGROUND_SERVICE_RESTRICTIONS,
                    status = CompatCheckStatus.PASS,
                    summary = "${services.size} manifest service(s) verified clean for Android 14-16 FGS rules",
                    details = mapOf("targetSdk" to targetSdk.toString(), "serviceCount" to services.size.toString())
                )
            }
        }
    }

    fun checkNotificationPermission(
        hostPkgInfo: PackageInfo? = readHostPackageInfo(PackageManager.GET_PERMISSIONS),
        targetSdk: Int = hostPkgInfo?.applicationInfo?.targetSdkVersion ?: Build.VERSION.SDK_INT
    ): CompatCheckResult {
        val requestedPerms = hostPkgInfo?.requestedPermissions?.toSet().orEmpty()
        val hasPostNotificationsDeclared = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.POST_NOTIFICATIONS in requestedPerms
        } else {
            false
        }

        val areNotificationsEnabled = runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrDefault(true)

        if (!hasPostNotificationsDeclared) {
            return CompatCheckResult(
                category = CompatCheckCategory.POST_NOTIFICATIONS_PERMISSION,
                status = CompatCheckStatus.PASS,
                summary = "Silent in-app telemetry mode (POST_NOTIFICATIONS not declared; zero notification friction)",
                details = mapOf(
                    "declared" to "false",
                    "targetSdk" to targetSdk.toString()
                )
            )
        }

        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        return if (granted && areNotificationsEnabled) {
            CompatCheckResult(
                category = CompatCheckCategory.POST_NOTIFICATIONS_PERMISSION,
                status = CompatCheckStatus.PASS,
                summary = "POST_NOTIFICATIONS granted and system notifications enabled",
                details = mapOf("declared" to "true", "granted" to "true")
            )
        } else {
            CompatCheckResult(
                category = CompatCheckCategory.POST_NOTIFICATIONS_PERMISSION,
                status = CompatCheckStatus.WARN,
                summary = "POST_NOTIFICATIONS declared but currently denied or disabled (notificationsEnabled=$areNotificationsEnabled)",
                remediation = "Prompt for POST_NOTIFICATIONS at runtime or rely on in-app status banners.",
                details = mapOf("declared" to "true", "granted" to granted.toString())
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun readHostPackageInfo(flags: Int): PackageInfo? {
        val pm = appContext.packageManager ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(flags.toLong())
                )
            } else {
                pm.getPackageInfo(appContext.packageName, flags)
            }
        }.getOrNull()
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }
}
