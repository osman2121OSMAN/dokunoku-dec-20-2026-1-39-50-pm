package com.master.sandbox

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.scanner.AppScanner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppScannerTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var obbRoot: File
    private lateinit var scanner: AppScanner

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "scanner_test_${System.nanoTime()}").apply { mkdirs() }
        obbRoot = File(tempRoot, "obb").apply { mkdirs() }
        scanner = AppScanner(context = context, obbBaseDirProvider = { obbRoot })

        val shadowPm = shadowOf(context.packageManager)

        // 1. User game with split APKs and OBB file
        val gamePkg = "com.test.arm64game"
        val gameBaseApk = File(tempRoot, "game_base.apk").apply { writeBytes(ByteArray(1200)) }
        val gameSplitApk = File(tempRoot, "game_split_arm64.apk").apply { writeBytes(ByteArray(800)) }
        val gameObbDir = File(obbRoot, gamePkg).apply { mkdirs() }
        val gameObbFile = File(gameObbDir, "main.10.com.test.arm64game.obb").apply { writeBytes(ByteArray(3000)) }

        val gameAppInfo = ApplicationInfo().apply {
            packageName = gamePkg
            name = "ARM64 Racer"
            nonLocalizedLabel = "ARM64 Racer"
            sourceDir = gameBaseApk.absolutePath
            splitSourceDirs = arrayOf(gameSplitApk.absolutePath)
            category = ApplicationInfo.CATEGORY_GAME
            targetSdkVersion = 36
            minSdkVersion = 29
            flags = 0
        }
        val gamePkgInfo = PackageInfo().apply {
            packageName = gamePkg
            versionName = "2.4.1"
            longVersionCode = 241L
            applicationInfo = gameAppInfo
            firstInstallTime = 1_000_000L
            lastUpdateTime = 2_000_000L
        }
        shadowPm.installPackage(gamePkgInfo)
        shadowPm.setApplicationIcon(gamePkg, ColorDrawable(Color.CYAN))
        assertTrue(gameObbFile.exists())

        // 2. Pure system app (should be hidden when includeSystemApps = false)
        val sysPkg = "com.android.testsystem"
        val sysApk = File(tempRoot, "sys.apk").apply { writeBytes(ByteArray(500)) }
        val sysAppInfo = ApplicationInfo().apply {
            packageName = sysPkg
            nonLocalizedLabel = "System Core"
            sourceDir = sysApk.absolutePath
            flags = ApplicationInfo.FLAG_SYSTEM
        }
        val sysPkgInfo = PackageInfo().apply {
            packageName = sysPkg
            versionName = "16.0"
            longVersionCode = 16L
            applicationInfo = sysAppInfo
        }
        shadowPm.installPackage(sysPkgInfo)
        shadowPm.setApplicationIcon(sysPkg, ColorDrawable(Color.GRAY))

        // 3. Regular user utility app
        val userPkg = "org.test.notes"
        val userApk = File(tempRoot, "notes.apk").apply { writeBytes(ByteArray(600)) }
        val userAppInfo = ApplicationInfo().apply {
            packageName = userPkg
            nonLocalizedLabel = "Quick Notes"
            sourceDir = userApk.absolutePath
            category = ApplicationInfo.CATEGORY_PRODUCTIVITY
            flags = 0
        }
        val userPkgInfo = PackageInfo().apply {
            packageName = userPkg
            versionName = "1.2.3"
            longVersionCode = 123L
            applicationInfo = userAppInfo
        }
        shadowPm.installPackage(userPkgInfo)
        shadowPm.setApplicationIcon(userPkg, ColorDrawable(Color.GREEN))
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
        File(context.cacheDir, AppScanner.ICON_CACHE_DIR_NAME).deleteRecursively()
    }

    @Test
    fun scanInstalledApps_filtersSystemAppsAndCachesPngIcons() = runBlocking {
        val userOnly = scanner.scanInstalledApps(includeSystemApps = false, excludeSelf = true, cacheIcons = true)
        assertTrue(userOnly.none { it.packageName == "com.android.testsystem" })
        assertTrue(userOnly.none { it.packageName == context.packageName })

        val game = userOnly.firstOrNull { it.packageName == "com.test.arm64game" }
        assertNotNull(game)
        game!!
        assertTrue(game.isGame)
        assertEquals("GAME", game.categoryLabel)
        assertEquals("2.4.1", game.versionName)
        assertEquals(241L, game.versionCode)
        assertEquals(1, game.splitApkPaths.size)
        assertEquals(1, game.obbPaths.size)
        assertEquals(5000L, game.totalSizeBytes)
        assertNotNull(game.iconCachePath)
        val iconFile = File(game.iconCachePath!!)
        assertTrue(iconFile.exists())
        assertTrue(iconFile.name.endsWith(".png"))
        assertTrue(iconFile.length() > 0L)

        // Verify PNG magic header bytes
        val header = iconFile.readBytes().take(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), header)

        // Verify mapper to Room SandboxApp model
        val sandboxApp = game.toSandboxApp(
            sandboxDir = "/data/sandbox/slot0/${game.packageName}",
            slotId = 0,
            adBlockEnabled = true,
            gmsBlockEnabled = true,
            offlineOnly = false
        )
        assertEquals(game.packageName, sandboxApp.packageName)
        assertEquals(game.iconCachePath, sandboxApp.iconPath)
        assertEquals(5000L, sandboxApp.totalSizeBytes)
    }

    @Test
    fun scanInstalledApps_includesSystemAppsWhenRequested() = runBlocking {
        val all = scanner.scanInstalledApps(includeSystemApps = true, excludeSelf = true, cacheIcons = false)
        assertTrue(all.any { it.packageName == "com.android.testsystem" && it.isSystemApp })
        assertFalse(all.any { it.packageName == context.packageName })
    }

    @Test
    fun scanGamesOnly_returnsOnlyGamesAndClearsIconCache() = runBlocking {
        val games = scanner.scanGamesOnly(includeSystemApps = false, cacheIcons = true)
        assertEquals(1, games.size)
        assertEquals("com.test.arm64game", games.first().packageName)
        assertTrue(scanner.getIconCacheSizeBytes() > 0L)

        val removed = scanner.clearIconCache()
        assertTrue(removed >= 1)
        assertEquals(0L, scanner.getIconCacheSizeBytes())
    }
}
