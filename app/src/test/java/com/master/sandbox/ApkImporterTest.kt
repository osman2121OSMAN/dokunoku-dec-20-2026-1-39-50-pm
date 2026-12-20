package com.master.sandbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.ImportOptions
import com.master.sandbox.domain.model.ImportProgress
import com.master.sandbox.domain.model.ImportStage
import com.master.sandbox.domain.model.ImportedFileKind
import com.master.sandbox.domain.model.ScannedAppInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApkImporterTest {

    private lateinit var context: Context
    private lateinit var db: SandboxDatabase
    private lateinit var appRepository: SandboxAppRepository
    private lateinit var sourceDir: File
    private lateinit var importer: ApkImporter

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SandboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        appRepository = SandboxAppRepository(db.sandboxAppDao())
        importer = ApkImporter(context = context, sandboxAppRepository = appRepository)
        sourceDir = File(context.cacheDir, "importer_src_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        sourceDir.deleteRecursively()
        File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).deleteRecursively()
    }

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test
    fun importApp_copiesBaseSplitAndAccessibleObb_verifiesSha256_enforcesReadOnly_andPersistsToRoom() = runBlocking {
        val baseBytes = ByteArray(150_000) { (it % 251).toByte() }
        val splitBytes = ByteArray(90_000) { ((it * 3) % 241).toByte() }
        val obbBytes = ByteArray(60_000) { ((it * 7) % 239).toByte() }

        val baseFile = File(sourceDir, "base.apk").apply { writeBytes(baseBytes) }
        val splitFile = File(sourceDir, "split_config.arm64_v8a.apk").apply { writeBytes(splitBytes) }
        val obbFile = File(sourceDir, "main.101.com.test.game.obb").apply { writeBytes(obbBytes) }
        val missingObbPath = File(sourceDir, "inaccessible.obb").absolutePath

        val scanned = ScannedAppInfo(
            packageName = "com.test.game",
            appName = "Test Game",
            versionName = "3.0.1",
            versionCode = 301L,
            isSystemApp = false,
            isUpdatedSystemApp = false,
            isGame = true,
            categoryLabel = "GAME",
            baseApkPath = baseFile.absolutePath,
            splitApkPaths = listOf(splitFile.absolutePath),
            obbPaths = listOf(obbFile.absolutePath, missingObbPath),
            obbDirPath = sourceDir.absolutePath,
            iconCachePath = "/cache/app_icons/com.test.game.png",
            totalSizeBytes = (baseBytes.size + splitBytes.size + obbBytes.size).toLong(),
            targetSdkVersion = 36,
            minSdkVersion = 26,
            firstInstallTimeMs = 100L,
            lastUpdateTimeMs = 200L,
            nativeLibraryDir = null
        )

        val emissions = importer.importApp(
            appInfo = scanned,
            options = ImportOptions(
                slotId = 2,
                adBlockEnabled = true,
                gmsBlockEnabled = true,
                offlineOnly = false
            )
        ).toList()

        assertTrue(emissions.any { it.stage == ImportStage.PREPARING })
        assertTrue(emissions.any { it.stage == ImportStage.COPYING_BASE_APK })
        assertTrue(emissions.any { it.stage == ImportStage.COPYING_SPLIT_APKS })
        assertTrue(emissions.any { it.stage == ImportStage.COPYING_OBB })
        assertTrue(emissions.any { it.stage == ImportStage.VERIFYING_SHA256 })
        assertTrue(emissions.any { it.stage == ImportStage.REGISTERING_DB })

        val completed = emissions.last() as ImportProgress.Completed
        assertEquals(100, completed.percent)
        assertEquals(3, completed.importedFiles.size)

        val expectedSlotDir = File(context.filesDir, "sandbox/com.test.game/slot_2")
        assertEquals(expectedSlotDir.absolutePath, completed.sandboxDir)
        assertTrue(expectedSlotDir.exists())

        val copiedBase = File(expectedSlotDir, "base.apk")
        val copiedSplit = File(expectedSlotDir, "splits/split_config.arm64_v8a.apk")
        val copiedObb = File(expectedSlotDir, "obb/main.101.com.test.game.obb")

        assertTrue(copiedBase.exists())
        assertTrue(copiedSplit.exists())
        assertTrue(copiedObb.exists())

        // Android 14+ read-only APK check (POSIX mode bits without write permission)
        val basePerms = java.nio.file.Files.getPosixFilePermissions(copiedBase.toPath())
        val splitPerms = java.nio.file.Files.getPosixFilePermissions(copiedSplit.toPath())
        assertFalse(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE in basePerms)
        assertTrue(copiedBase.canRead())
        assertFalse(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE in splitPerms)
        assertTrue(copiedSplit.canRead())

        val baseRecord = completed.importedFiles.first { it.kind == ImportedFileKind.BASE_APK }
        val splitRecord = completed.importedFiles.first { it.kind == ImportedFileKind.SPLIT_APK }
        val obbRecord = completed.importedFiles.first { it.kind == ImportedFileKind.OBB }

        assertEquals(sha256Of(baseBytes), baseRecord.sha256)
        assertEquals(sha256Of(splitBytes), splitRecord.sha256)
        assertEquals(sha256Of(obbBytes), obbRecord.sha256)
        assertTrue(baseRecord.readOnly)
        assertTrue(splitRecord.readOnly)

        val stored = appRepository.getApp("com.test.game", 2)
        assertNotNull(stored)
        assertEquals(expectedSlotDir.absolutePath, stored!!.sandboxDir)
        assertEquals(completed.totalBytes, stored.totalSizeBytes)
        assertTrue(stored.adBlockEnabled)
        assertTrue(stored.gmsBlockEnabled)
        assertFalse(stored.offlineOnly)
    }

    @Test
    fun importApp_rollsBackCleanlyWhenBaseApkIsMissing() = runBlocking {
        val scanned = ScannedAppInfo(
            packageName = "com.test.broken",
            appName = "Broken App",
            versionName = "1.0",
            versionCode = 1L,
            isSystemApp = false,
            isUpdatedSystemApp = false,
            isGame = false,
            categoryLabel = "APP",
            baseApkPath = File(sourceDir, "does_not_exist.apk").absolutePath,
            splitApkPaths = emptyList(),
            obbPaths = emptyList(),
            obbDirPath = null,
            iconCachePath = null,
            totalSizeBytes = 0L,
            targetSdkVersion = 35,
            minSdkVersion = 24,
            firstInstallTimeMs = 0L,
            lastUpdateTimeMs = 0L,
            nativeLibraryDir = null
        )

        val emissions = importer.importApp(scanned, ImportOptions(slotId = 0)).toList()
        val failed = emissions.last() as ImportProgress.Failed
        assertTrue(failed.rolledBack)
        assertEquals(ImportStage.FAILED, failed.stage)

        val slotDir = File(context.filesDir, "sandbox/com.test.broken/slot_0")
        assertFalse(slotDir.exists())
        val pkgDir = File(context.filesDir, "sandbox/com.test.broken")
        assertTrue(pkgDir.listFiles()?.none { it.name.startsWith(".staging") } ?: true)
        assertNull(appRepository.getApp("com.test.broken", 0))
    }

    @Test
    fun importApp_rollsBackStagingAndLeavesNoPartialSlotOnCancellation() = runBlocking {
        val slowImporter = ApkImporter(
            context = context,
            sandboxAppRepository = appRepository,
            copyDelayPerChunkMs = 25L
        )
        val largeBytes = ByteArray(400_000) { (it % 199).toByte() }
        val baseFile = File(sourceDir, "large_base.apk").apply { writeBytes(largeBytes) }

        val scanned = ScannedAppInfo(
            packageName = "com.test.cancel",
            appName = "Cancel Test",
            versionName = "1.0",
            versionCode = 1L,
            isSystemApp = false,
            isUpdatedSystemApp = false,
            isGame = false,
            categoryLabel = "APP",
            baseApkPath = baseFile.absolutePath,
            splitApkPaths = emptyList(),
            obbPaths = emptyList(),
            obbDirPath = null,
            iconCachePath = null,
            totalSizeBytes = largeBytes.size.toLong(),
            targetSdkVersion = 36,
            minSdkVersion = 24,
            firstInstallTimeMs = 0L,
            lastUpdateTimeMs = 0L,
            nativeLibraryDir = null
        )

        var sawCancellation = false
        val job = launch {
            try {
                slowImporter.importApp(scanned, ImportOptions(slotId = 1)).collect { progress ->
                    if (progress.stage == ImportStage.COPYING_BASE_APK) {
                        throw CancellationException("User cancelled import")
                    }
                }
            } catch (e: CancellationException) {
                sawCancellation = true
            }
        }
        job.join()

        assertTrue(sawCancellation)
        val slotDir = File(context.filesDir, "sandbox/com.test.cancel/slot_1")
        assertFalse(slotDir.exists())
        val pkgDir = File(context.filesDir, "sandbox/com.test.cancel")
        assertTrue(pkgDir.listFiles()?.none { it.name.startsWith(".staging") } ?: true)
        assertNull(appRepository.getApp("com.test.cancel", 1))
    }
}
