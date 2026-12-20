package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.backup.SnapshotBackupManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SnapshotBackupManagerTest {

    private lateinit var context: Context
    private lateinit var manager: SnapshotBackupManager
    private val pkg = "com.test.snapshot.game"
    private val slotId = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "sandbox").deleteRecursively()
        File(context.filesDir, "sandbox_backups").deleteRecursively()
        manager = SnapshotBackupManager(context)
    }

    @After
    fun tearDown() {
        File(context.filesDir, "sandbox").deleteRecursively()
        File(context.filesDir, "sandbox_backups").deleteRecursively()
    }

    @Test
    fun createVerifyAndRestoreSnapshot_roundTripsUserDataAtomically() = runTest {
        val slotDir = manager.getSlotDirectory(pkg, slotId)
        val saveFile = File(slotDir, "data/files/save_profile.dat").apply { parentFile?.mkdirs() }
        val prefsFile = File(slotDir, "data/shared_prefs/settings.xml").apply { parentFile?.mkdirs() }
        val dbFile = File(slotDir, "data/databases/player.db").apply { parentFile?.mkdirs() }
        val baseApk = File(slotDir, "base.apk").apply { parentFile?.mkdirs() }

        saveFile.writeText("level=42;coins=9000")
        prefsFile.writeText("<map><boolean name=\"muted\" value=\"true\"/></map>")
        dbFile.writeBytes(byteArrayOf(0x53, 0x51, 0x4C, 0x69, 0x74, 0x65))
        baseApk.writeText("READONLY_BASE_APK_MARKER")

        val backupResult = manager.createSnapshot(pkg, slotId).getOrThrow()
        assertTrue(backupResult.archiveFile.exists())
        assertEquals(3, backupResult.entryCount)
        assertTrue(backupResult.archiveSha256.length == 64)

        val verify = manager.verifyBackup(
            backupFile = backupResult.archiveFile,
            expectedArchiveSha256 = backupResult.archiveSha256
        ).getOrThrow()
        assertTrue(verify.manifestVerified)
        assertTrue(verify.archiveSha256Matched)
        assertEquals(3, verify.entryCount)

        // Mutate and wipe original data before restoring
        saveFile.writeText("corrupted_new_progress")
        prefsFile.delete()
        dbFile.delete()

        val restore = manager.restoreSnapshot(
            packageName = pkg,
            slotId = slotId,
            backupFile = backupResult.archiveFile,
            expectedArchiveSha256 = backupResult.archiveSha256
        ).getOrThrow()

        assertEquals(3, restore.restoredFileCount)
        assertFalse(restore.rolledBackOnFailure)
        assertEquals("level=42;coins=9000", saveFile.readText())
        assertEquals("<map><boolean name=\"muted\" value=\"true\"/></map>", prefsFile.readText())
        assertTrue(dbFile.exists())
        assertEquals("READONLY_BASE_APK_MARKER", baseApk.readText())
    }

    @Test
    fun restoreSnapshot_rejectsShaMismatchAndZipSlipWithoutDamagingExistingData() = runTest {
        val slotDir = manager.getSlotDirectory(pkg, slotId)
        val liveSave = File(slotDir, "data/files/live.txt").apply { parentFile?.mkdirs() }
        liveSave.writeText("ORIGINAL_SAFE_STATE")

        val backup = manager.createSnapshot(pkg, slotId).getOrThrow()

        // 1. Wrong expected SHA-256 fails fast
        val wrongHashResult = manager.restoreSnapshot(
            packageName = pkg,
            slotId = slotId,
            backupFile = backup.archiveFile,
            expectedArchiveSha256 = "0".repeat(64)
        )
        assertTrue(wrongHashResult.isFailure)
        assertEquals("ORIGINAL_SAFE_STATE", liveSave.readText())

        // 2. Malicious Zip-Slip archive is blocked cleanly and never touches disk
        val maliciousZip = File(context.cacheDir, "evil_zip_slip.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../outside_escape.txt"))
            zos.write("PWNED".toByteArray())
            zos.closeEntry()
        }
        val zipSlipResult = manager.restoreSnapshot(
            packageName = pkg,
            slotId = slotId,
            backupFile = maliciousZip,
            requireManifest = false
        )
        assertTrue(zipSlipResult.isFailure)
        assertEquals("ORIGINAL_SAFE_STATE", liveSave.readText())
        assertFalse(File(context.filesDir, "outside_escape.txt").exists())
        maliciousZip.delete()
    }
}
