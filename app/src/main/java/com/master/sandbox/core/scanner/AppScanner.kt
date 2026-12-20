package com.master.sandbox.core.scanner

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import androidx.core.content.pm.PackageInfoCompat
import com.master.sandbox.domain.model.ScannedAppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class AppScanner(
    private val context: Context,
    private val obbBaseDirProvider: () -> File? = { defaultObbBaseDir() }
) {

    private val packageManager: PackageManager = context.packageManager
    private val iconCacheDir: File
        get() = File(context.cacheDir, ICON_CACHE_DIR_NAME)

    suspend fun scanInstalledApps(
        includeSystemApps: Boolean = false,
        excludeSelf: Boolean = true,
        cacheIcons: Boolean = true
    ): List<ScannedAppInfo> = withContext(Dispatchers.IO) {
        val packages = queryInstalledPackages()
        val selfPackage = context.packageName

        packages.mapNotNull { packageInfo ->
            val appInfo = packageInfo.applicationInfo ?: return@mapNotNull null
            if (excludeSelf && packageInfo.packageName == selfPackage) {
                return@mapNotNull null
            }

            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (!includeSystemApps && isSystem && !isUpdatedSystem) {
                return@mapNotNull null
            }

            buildScannedAppInfo(
                packageInfo = packageInfo,
                appInfo = appInfo,
                isSystemApp = isSystem,
                isUpdatedSystemApp = isUpdatedSystem,
                cacheIcon = cacheIcons
            )
        }.sortedWith(
            compareByDescending<ScannedAppInfo> { it.isGame }
                .thenBy { it.appName.lowercase() }
                .thenBy { it.packageName }
        )
    }

    suspend fun scanGamesOnly(
        includeSystemApps: Boolean = false,
        excludeSelf: Boolean = true,
        cacheIcons: Boolean = true
    ): List<ScannedAppInfo> = scanInstalledApps(
        includeSystemApps = includeSystemApps,
        excludeSelf = excludeSelf,
        cacheIcons = cacheIcons
    ).filter { it.isGame }

    suspend fun scanPackage(
        packageName: String,
        cacheIcon: Boolean = true
    ): ScannedAppInfo? = withContext(Dispatchers.IO) {
        val packageInfo = querySinglePackage(packageName) ?: return@withContext null
        val appInfo = packageInfo.applicationInfo ?: return@withContext null
        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

        buildScannedAppInfo(
            packageInfo = packageInfo,
            appInfo = appInfo,
            isSystemApp = isSystem,
            isUpdatedSystemApp = isUpdatedSystem,
            cacheIcon = cacheIcon
        )
    }

    suspend fun clearIconCache(): Int = withContext(Dispatchers.IO) {
        val dir = iconCacheDir
        if (!dir.exists() || !dir.isDirectory) return@withContext 0
        var removedCount = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.delete()) {
                removedCount++
            }
        }
        removedCount
    }

    suspend fun getIconCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val dir = iconCacheDir
        if (!dir.exists() || !dir.isDirectory) return@withContext 0L
        dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    private fun buildScannedAppInfo(
        packageInfo: PackageInfo,
        appInfo: ApplicationInfo,
        isSystemApp: Boolean,
        isUpdatedSystemApp: Boolean,
        cacheIcon: Boolean
    ): ScannedAppInfo {
        val pkgName = packageInfo.packageName
        val label = runCatching {
            packageManager.getApplicationLabel(appInfo).toString().trim()
        }.getOrDefault(pkgName).ifEmpty { pkgName }

        val versionName = packageInfo.versionName?.takeIf { it.isNotBlank() } ?: "unknown"
        val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)
        val isGame = detectIsGame(appInfo)
        val categoryLabel = resolveCategoryLabel(appInfo, isGame)

        val baseApkPath = appInfo.sourceDir.orEmpty()
        val splitApkPaths = appInfo.splitSourceDirs?.filter { it.isNotBlank() }?.sorted().orEmpty()

        val (obbDirPath, obbPaths) = discoverObbFiles(pkgName)
        val totalSizeBytes = computeTotalSizeBytes(baseApkPath, splitApkPaths, obbPaths)

        val iconPath = if (cacheIcon) {
            cacheAppIcon(pkgName, appInfo, packageInfo.lastUpdateTime)
        } else {
            existingCachedIconPath(pkgName)
        }

        return ScannedAppInfo(
            packageName = pkgName,
            appName = label,
            versionName = versionName,
            versionCode = versionCode,
            isSystemApp = isSystemApp,
            isUpdatedSystemApp = isUpdatedSystemApp,
            isGame = isGame,
            categoryLabel = categoryLabel,
            baseApkPath = baseApkPath,
            splitApkPaths = splitApkPaths,
            obbPaths = obbPaths,
            obbDirPath = obbDirPath,
            iconCachePath = iconPath,
            totalSizeBytes = totalSizeBytes,
            targetSdkVersion = appInfo.targetSdkVersion,
            minSdkVersion = appInfo.minSdkVersion,
            firstInstallTimeMs = packageInfo.firstInstallTime,
            lastUpdateTimeMs = packageInfo.lastUpdateTime,
            nativeLibraryDir = appInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }
        )
    }

    private fun queryInstalledPackages(): List<PackageInfo> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledPackages(0)
        }
    }.getOrDefault(emptyList())

    private fun querySinglePackage(packageName: String): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
    }.getOrNull()

    private fun detectIsGame(appInfo: ApplicationInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            appInfo.category == ApplicationInfo.CATEGORY_GAME
        ) {
            return true
        }
        @Suppress("DEPRECATION")
        return (appInfo.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    }

    private fun resolveCategoryLabel(appInfo: ApplicationInfo, isGame: Boolean): String {
        if (isGame) return "GAME"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return "APP"
        return when (appInfo.category) {
            ApplicationInfo.CATEGORY_AUDIO -> "AUDIO"
            ApplicationInfo.CATEGORY_VIDEO -> "VIDEO"
            ApplicationInfo.CATEGORY_IMAGE -> "IMAGE"
            ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL"
            ApplicationInfo.CATEGORY_NEWS -> "NEWS"
            ApplicationInfo.CATEGORY_MAPS -> "MAPS"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "PRODUCTIVITY"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "ACCESSIBILITY"
            else -> "APP"
        }
    }

    private fun discoverObbFiles(packageName: String): Pair<String?, List<String>> {
        val obbBase = obbBaseDirProvider() ?: return null to emptyList()
        val pkgObbDir = File(obbBase, packageName)
        return runCatching {
            if (!pkgObbDir.exists() || !pkgObbDir.isDirectory) {
                return@runCatching null to emptyList()
            }
            val files = pkgObbDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".obb", ignoreCase = true) }
                ?.map { it.absolutePath }
                ?.sorted()
                .orEmpty()
            pkgObbDir.absolutePath to files
        }.getOrDefault(null to emptyList())
    }

    private fun computeTotalSizeBytes(
        baseApkPath: String,
        splitApkPaths: List<String>,
        obbPaths: List<String>
    ): Long {
        var total = 0L
        if (baseApkPath.isNotBlank()) {
            total += safeFileLength(baseApkPath)
        }
        for (splitPath in splitApkPaths) {
            total += safeFileLength(splitPath)
        }
        for (obbPath in obbPaths) {
            total += safeFileLength(obbPath)
        }
        return total
    }

    private fun safeFileLength(path: String): Long = runCatching {
        val file = File(path)
        if (file.exists() && file.isFile) file.length().coerceAtLeast(0L) else 0L
    }.getOrDefault(0L)

    private fun existingCachedIconPath(packageName: String): String? {
        val file = iconFileFor(packageName)
        return if (file.exists() && file.isFile && file.length() > 0L) file.absolutePath else null
    }

    private fun cacheAppIcon(
        packageName: String,
        appInfo: ApplicationInfo,
        lastUpdateTimeMs: Long
    ): String? = runCatching {
        val dir = iconCacheDir
        if (!dir.exists() && !dir.mkdirs()) {
            return@runCatching null
        }
        val targetFile = iconFileFor(packageName)
        if (targetFile.exists() && targetFile.length() > 0L && targetFile.lastModified() >= lastUpdateTimeMs) {
            return@runCatching targetFile.absolutePath
        }

        val drawable = packageManager.getApplicationIcon(appInfo)
        val bitmap = drawableToBitmap(drawable, ICON_SIZE_PX)
        val tempFile = File(dir, "${targetFile.name}.tmp")

        FileOutputStream(tempFile).use { stream ->
            val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            stream.flush()
            if (!compressed) {
                tempFile.delete()
                return@runCatching null
            }
        }
        if (!bitmap.isRecycled && !(drawable is BitmapDrawable && drawable.bitmap === bitmap)) {
            bitmap.recycle()
        }

        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (tempFile.renameTo(targetFile)) {
            targetFile.absolutePath
        } else {
            tempFile.delete()
            null
        }
    }.getOrNull()

    private fun iconFileFor(packageName: String): File {
        val sanitized = packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(iconCacheDir, "$sanitized.png")
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable) {
            val source = drawable.bitmap
            if (source != null && source.width == sizePx && source.height == sizePx) {
                return source
            }
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    companion object {
        const val ICON_CACHE_DIR_NAME = "app_icons"
        const val ICON_SIZE_PX = 128

        private fun defaultObbBaseDir(): File? = runCatching {
            val extStorage = Environment.getExternalStorageDirectory()
            if (extStorage != null) File(extStorage, "Android/obb") else null
        }.getOrNull()
    }
}
