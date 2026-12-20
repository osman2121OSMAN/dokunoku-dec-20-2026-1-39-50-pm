package com.master.sandbox

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.SandboxApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxDatabaseTest {

    private lateinit var context: Context
    private lateinit var db: SandboxDatabase
    private lateinit var appRepository: SandboxAppRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SandboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        appRepository = SandboxAppRepository(db.sandboxAppDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun sandboxAppRepository_crudAndMultiSlotIsolation() = runBlocking {
        val slot0 = SandboxApp(
            packageName = "org.test.browser",
            appName = "Browser",
            versionName = "2.1.0",
            sandboxDir = "/data/sandbox/slot0/org.test.browser",
            iconPath = "/data/sandbox/icons/browser.png",
            totalSizeBytes = 10_485_760L,
            slotId = 0,
            adBlockEnabled = true,
            gmsBlockEnabled = false,
            offlineOnly = false,
            lastLaunchedAt = 1000L
        )
        val slot1 = slot0.copy(
            sandboxDir = "/data/sandbox/slot1/org.test.browser",
            slotId = 1,
            gmsBlockEnabled = true,
            offlineOnly = true,
            lastLaunchedAt = 2000L
        )

        appRepository.saveApps(listOf(slot0, slot1))
        assertEquals(2, appRepository.appCountFlow.first())

        val allApps = appRepository.allAppsFlow.first()
        assertEquals(1, allApps.first().slotId)
        assertEquals(0, allApps.last().slotId)

        val slot0Apps = appRepository.observeAppsBySlot(0).first()
        assertEquals(1, slot0Apps.size)
        assertEquals("/data/sandbox/slot0/org.test.browser", slot0Apps.first().sandboxDir)

        assertTrue(
            appRepository.updatePolicyFlags(
                packageName = "org.test.browser",
                slotId = 0,
                adBlockEnabled = false,
                gmsBlockEnabled = true,
                offlineOnly = true
            )
        )
        assertTrue(appRepository.markLaunched("org.test.browser", 0, launchedAtMs = 5000L))
        assertTrue(appRepository.updateTotalSize("org.test.browser", 0, totalSizeBytes = 25_000_000L))

        val updated = appRepository.getApp("org.test.browser", 0)
        assertNotNull(updated)
        assertEquals(false, updated!!.adBlockEnabled)
        assertEquals(true, updated.gmsBlockEnabled)
        assertEquals(true, updated.offlineOnly)
        assertEquals(5000L, updated.lastLaunchedAt)
        assertEquals(25_000_000L, updated.totalSizeBytes)
        assertEquals("/data/sandbox/icons/browser.png", updated.iconPath)

        val searchHits = appRepository.searchApps("browser").first()
        assertEquals(2, searchHits.size)
        assertEquals(0, searchHits.first().slotId)

        assertTrue(appRepository.deleteApp("org.test.browser", 0))
        assertNull(appRepository.getApp("org.test.browser", 0))
        assertNotNull(appRepository.getApp("org.test.browser", 1))

        assertEquals(1, appRepository.deleteAppsBySlot(1))
        assertEquals(0, appRepository.appCountFlow.first())
    }

    @Test
    fun migration1To2_createsSandboxAppsAndPreservesExistingLogs() = runBlocking {
        val dbName = "migration_test_sandbox.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create authentic v1 SQLite database matching SandboxDatabase v1 schema
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqlite ->
            sqlite.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sandbox_logs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `category` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `detail` TEXT NOT NULL,
                    `severity` TEXT NOT NULL,
                    `nativeElapsedUs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_sandbox_logs_createdAtMs` ON `sandbox_logs` (`createdAtMs`)"
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_sandbox_logs_severity` ON `sandbox_logs` (`severity`)"
            )
            sqlite.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `native_benchmarks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `operation` TEXT NOT NULL,
                    `iterations` INTEGER NOT NULL,
                    `durationNs` INTEGER NOT NULL,
                    `throughputMops` REAL NOT NULL,
                    `checksumHex` TEXT NOT NULL,
                    `abi` TEXT NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_native_benchmarks_createdAtMs` ON `native_benchmarks` (`createdAtMs`)"
            )
            sqlite.execSQL(
                """
                INSERT INTO `sandbox_logs` (`category`, `title`, `detail`, `severity`, `nativeElapsedUs`, `createdAtMs`)
                VALUES ('SELF_CHECK', 'v1 log', 'preserved across migration', 'PASS', 42, 123456)
                """.trimIndent()
            )
            sqlite.version = 1
        }

        val migratedDb = Room.databaseBuilder(context, SandboxDatabase::class.java, dbName)
            .addMigrations(SandboxDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        try {
            val preservedLogs = migratedDb.sandboxDao().observeAllLogs().first()
            assertEquals(1, preservedLogs.size)
            assertEquals("v1 log", preservedLogs.first().title)

            val repo = SandboxAppRepository(migratedDb.sandboxAppDao())
            repo.saveApp(
                SandboxApp(
                    packageName = "com.example.migrated",
                    appName = "Migrated App",
                    versionName = "1.0.0",
                    sandboxDir = "/data/sandbox/slot0/com.example.migrated",
                    iconPath = null,
                    totalSizeBytes = 1024L,
                    slotId = 0,
                    adBlockEnabled = true,
                    gmsBlockEnabled = true,
                    offlineOnly = false,
                    lastLaunchedAt = 999L
                )
            )
            val saved = repo.getApp("com.example.migrated", 0)
            assertNotNull(saved)
            assertEquals("Migrated App", saved!!.appName)
            assertNull(saved.iconPath)
            assertEquals(true, saved.gmsBlockEnabled)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
