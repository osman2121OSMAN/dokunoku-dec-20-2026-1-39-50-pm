package com.master.sandbox.domain.model

data class ScannedAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val isSystemApp: Boolean,
    val isUpdatedSystemApp: Boolean,
    val isGame: Boolean,
    val categoryLabel: String,
    val baseApkPath: String,
    val splitApkPaths: List<String>,
    val obbPaths: List<String>,
    val obbDirPath: String?,
    val iconCachePath: String?,
    val totalSizeBytes: Long,
    val targetSdkVersion: Int,
    val minSdkVersion: Int,
    val firstInstallTimeMs: Long,
    val lastUpdateTimeMs: Long,
    val nativeLibraryDir: String?
) {
    fun toSandboxApp(
        sandboxDir: String,
        slotId: Int = 0,
        adBlockEnabled: Boolean = true,
        gmsBlockEnabled: Boolean = false,
        offlineOnly: Boolean = false,
        lastLaunchedAt: Long = 0L
    ): SandboxApp = SandboxApp(
        packageName = packageName,
        appName = appName,
        versionName = versionName,
        sandboxDir = sandboxDir,
        iconPath = iconCachePath,
        totalSizeBytes = totalSizeBytes,
        slotId = slotId,
        adBlockEnabled = adBlockEnabled,
        gmsBlockEnabled = gmsBlockEnabled,
        offlineOnly = offlineOnly,
        lastLaunchedAt = lastLaunchedAt
    )
}
