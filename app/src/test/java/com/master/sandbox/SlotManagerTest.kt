package com.master.sandbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.slot.SlotManager
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.ImportOptions
import com.master.sandbox.domain.model.ImportProgress
import com.master.sandbox.domain.model.ScannedAppInfo
import kotlinx.coroutines.flow.toList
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
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SlotManagerTest {

    private lateinit var context: Context
    private lateinit var db: SandboxDatabase
    private lateinit var appRepository: SandboxAppRepository
    private lateinit var importer: ApkImporter
    private lateinit var slotManager: SlotManager
    private lateinit var sourceDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SandboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        appRepository = SandboxAppRepository(db.sandboxAppDao())
        importer = ApkImporter(context, appRepository)
        slotManager = SlotManager(context, appRepository)
        sourceDir = File(context.cacheDir, "slot_mgr_src_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        sourceDir.deleteRecursively()
        File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).deleteRecursively()
    }

    private suspend fun importSampleApp(packageName: String, slotId: Int): File {
        val baseFile = File(sourceDir, "base.apk").apply { writeBytes(ByteArray(12_000) { 0x1A }) }
        val splitFile = File(sourceDir, "split_arm64.apk").apply { writeBytes(ByteArray(4_000) { 0x2B }) }
        val obbFile = File(sourceDir, "main.1.$packageName.obb").apply { writeBytes(ByteArray(8_000) { 0x3C }) }

        val scanned = ScannedAppInfo(
            packageName = packageName,
            appName = "Sample Game",
            versionName = "1.5.0",
            versionCode = 150L,
            isSystemApp = false,
            isUpdatedSystemApp = false,
            isGame = true,
            categoryLabel = "GAME",
            baseApkPath = baseFile.absolutePath,
            splitApkPaths = listOf(splitFile.absolutePath),
            obbPaths = listOf(obbFile.absolutePath),
            obbDirPath = sourceDir.absolutePath,
            iconCachePath = null,
            totalSizeBytes = 24_000L,
            targetSdkVersion = 36,
            minSdkVersion = 24,
            firstInstallTimeMs = 1L,
            lastUpdateTimeMs = 2L,
            nativeLibraryDir = null
        )

        val last = importer.importApp(scanned, ImportOptions(slotId = slotId)).toList().last()
        assertTrue(last is ImportProgress.Completed)
        return File((last as ImportProgress.Completed).sandboxDir)
    }

    @Test
    fun nextAvailableSlotId_andCreateEmptySlot_avoidCollisionsAcrossDiskAndRoom() = runBlocking {
        val pkg = "com.example.multi"
        assertEquals(0, slotManager.nextAvailableSlotId(pkg))

        val created0 = slotManager.createEmptySlot(
            packageName = pkg,
            appName = "Multi App",
            versionName = "1.0.0"
        ).getOrThrow()
        assertEquals(0, created0.slotId)
        assertTrue(File(created0.sandboxDir, "data").isDirectory)
        assertTrue(File(created0.sandboxDir, "cache").isDirectory)

        // Simulate an orphaned slot_1 folder on disk without Room entry
        File(slotManager.packageRootFor(pkg), "slot_1").mkdirs()
        assertEquals(2, slotManager.nextAvailableSlotId(pkg))

        val created2 = slotManager.createEmptySlot(
            packageName = pkg,
            appName = "Multi App",
            versionName = "1.0.0"
        ).getOrThrow()
        assertEquals(2, created2.slotId)
        assertEquals(listOf(0, 1, 2), slotManager.listDiskSlotIds(pkg))
    }

    @Test
    fun cloneSlot_preservesReadOnlyApkPermissions_recalculatesSize_andSupportsCleanClone() = runBlocking {
        val pkg = "com.example.cloneable"
        val slot0Dir = importSampleApp(pkg, slotId = 0)

        // Write simulated game runtime data in slot 0
        File(slot0Dir, "data/savegame.bin").writeBytes(ByteArray(2_500) { 0x55 })
        File(slot0Dir, "shared_prefs/settings.xml").apply {
            parentFile?.mkdirs()
            writeText("<map><boolean name=\"sound\" value=\"true\"/></map>")
        }

        // Clone WITH user data to slot 1
        val clonedWithData = slotManager.cloneSlot(
            packageName = pkg,
            sourceSlotId = 0,
            targetSlotId = 1,
            includeUserData = true,
            gmsBlockEnabled = true
        ).getOrThrow()

        assertEquals(1, clonedWithData.slotId)
        assertTrue(clonedWithData.gmsBlockEnabled)
        val slot1Dir = File(clonedWithData.sandboxDir)
        assertTrue(File(slot1Dir, "base.apk").exists())
        assertTrue(File(slot1Dir, "splits/split_arm64.apk").exists())
        assertTrue(File(slot1Dir, "obb/main.1.$pkg.obb").exists())
        assertTrue(File(slot1Dir, "data/savegame.bin").exists())
        assertTrue(File(slot1Dir, "shared_prefs/settings.xml").exists())

        // Verify 0444 / no-write POSIX permissions preserved on cloned APKs
        val clonedBasePerms = Files.getPosixFilePermissions(File(slot1Dir, "base.apk").toPath())
        val clonedSplitPerms = Files.getPosixFilePermissions(File(slot1Dir, "splits/split_arm64.apk").toPath())
        assertFalse(PosixFilePermission.OWNER_WRITE in clonedBasePerms)
        assertFalse(PosixFilePermission.OWNER_WRITE in clonedSplitPerms)

        val slot1Usage = slotManager.calculateSlotDiskUsage(pkg, 1).getOrThrow()
        assertEquals(slot1Usage.totalBytes, clonedWithData.totalSizeBytes)
        assertTrue(slot1Usage.userDataBytes >= 2_500L)

        // Clone WITHOUT user data to auto-assigned slot 2
        val clonedClean = slotManager.cloneSlot(
            packageName = pkg,
            sourceSlotId = 0,
            includeUserData = false
        ).getOrThrow()
        assertEquals(2, clonedClean.slotId)
        val slot2Dir = File(clonedClean.sandboxDir)
        assertTrue(File(slot2Dir, "base.apk").exists())
        assertFalse(File(slot2Dir, "data/savegame.bin").exists())
        assertFalse(File(slot2Dir, "shared_prefs/settings.xml").exists())
        assertEquals(0L, slotManager.calculateSlotDiskUsage(pkg, 2).getOrThrow().userDataBytes)
    }

    @Test
    fun resetSlotData_keepsApkSplitObbChecksum_andClearsDataCachePrefsDb() = runBlocking {
        val pkg = "com.example.resettable"
        val slot0Dir = importSampleApp(pkg, slotId = 0)

        File(slot0Dir, "data/profile.dat").writeBytes(ByteArray(1024))
        File(slot0Dir, "cache/shader.bin").writeBytes(ByteArray(2048))
        File(slot0Dir, "shared_prefs/user.xml").apply { parentFile?.mkdirs(); writeText("<map/>") }
        File(slot0Dir, "databases/game.db").apply { parentFile?.mkdirs(); writeBytes(ByteArray(512)) }

        val beforeUsage = slotManager.calculateSlotDiskUsage(pkg, 0, syncToRepository = true).getOrThrow()
        assertTrue(beforeUsage.userDataBytes >= 3584L)

        val afterUsage = slotManager.resetSlotData(pkg, 0).getOrThrow()
        assertEquals(0L, afterUsage.userDataBytes)
        assertEquals(beforeUsage.apkBytes, afterUsage.apkBytes)
        assertEquals(beforeUsage.obbBytes, afterUsage.obbBytes)

        assertTrue(File(slot0Dir, "base.apk").exists())
        assertTrue(File(slot0Dir, "splits/split_arm64.apk").exists())
        assertTrue(File(slot0Dir, "obb/main.1.$pkg.obb").exists())
        assertTrue(File(slot0Dir, "checksums.sha256").exists())
        assertTrue(File(slot0Dir, "data").isDirectory)
        assertTrue(File(slot0Dir, "cache").isDirectory)
        assertFalse(File(slot0Dir, "data/profile.dat").exists())
        assertFalse(File(slot0Dir, "cache/shader.bin").exists())
        assertFalse(File(slot0Dir, "shared_prefs").exists())
        assertFalse(File(slot0Dir, "databases").exists())

        val stored = appRepository.getApp(pkg, 0)
        assertNotNull(stored)
        assertEquals(afterUsage.totalBytes, stored!!.totalSizeBytes)
    }

    @Test
    fun deleteSlot_removesReadOnlyApksAndRoomRecord_andCloneFailureLeavesNoPartialDir() = runBlocking {
        val pkg = "com.example.deletable"
        val slot0Dir = importSampleApp(pkg, slotId = 0)
        assertTrue(slot0Dir.exists())
        assertNotNull(appRepository.getApp(pkg, 0))

        // Failed clone from non-existent slot 99 must fail cleanly without creating slot 1
        val failedClone = slotManager.cloneSlot(pkg, sourceSlotId = 99, targetSlotId = 1)
        assertTrue(failedClone.isFailure)
        assertFalse(File(slotManager.packageRootFor(pkg), "slot_1").exists())
        assertNull(appRepository.getApp(pkg, 1))

        val deleted = slotManager.deleteSlot(pkg, 0).getOrThrow()
        assertTrue(deleted)
        assertFalse(slot0Dir.exists())
        assertNull(appRepository.getApp(pkg, 0))
    }
}
