package com.master.sandbox

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.AdapterHookReport
import com.master.sandbox.core.ipc.BinderHookAdapter
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.ipc.IpcHookTarget
import com.master.sandbox.core.storage.StorageIsolator
import com.master.sandbox.core.stub.StubRegistry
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageIsolatorTest {

    private lateinit var context: Context
    private lateinit var ioRedirectBridge: IoRedirectBridge
    private lateinit var isolator: StorageIsolator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "sandbox").deleteRecursively()
        ioRedirectBridge = IoRedirectBridge(context)
        ioRedirectBridge.clearAllRules()
        isolator = StorageIsolator(context, ioRedirectBridge)
    }

    @After
    fun tearDown() {
        ioRedirectBridge.clearAllRules()
        File(context.filesDir, "sandbox").deleteRecursively()
    }

    @Test
    fun prepareSlotStorage_registersIoRulesAndConfinesAllSubdirectories() {
        val pkg = "com.isolated.game"
        val layout = isolator.prepareSlotStorage(pkg, slotId = 2)

        assertTrue(layout.slotRootDir.exists())
        assertTrue(layout.filesDir.exists())
        assertTrue(layout.cacheDir.exists())
        assertTrue(layout.codeCacheDir.exists())
        assertTrue(layout.noBackupFilesDir.exists())
        assertTrue(layout.sharedPrefsDir.exists())
        assertTrue(layout.databasesDir.exists())
        assertTrue(layout.externalFilesDir.exists())
        assertTrue(layout.obbDir.exists())

        assertTrue(layout.sharedPrefsDir.canonicalPath.startsWith(layout.slotRootDir.canonicalPath))
        assertTrue(layout.databasesDir.canonicalPath.startsWith(layout.slotRootDir.canonicalPath))
        assertTrue(ioRedirectBridge.getStatus().activeSlotKeys.contains("$pkg#slot_2"))
    }

    @Test
    fun resolveConfinedFile_andDbPrefsPaths_blockTraversalEscapes() {
        var threwRelative = false
        try {
            isolator.resolveConfinedFile("com.escape.app", 0, "data/../../../etc/passwd")
        } catch (_: SecurityException) {
            threwRelative = true
        }
        assertTrue(threwRelative)

        var threwDb = false
        try {
            isolator.getIsolatedDatabasePath("com.escape.app", 0, "../host.db")
        } catch (_: SecurityException) {
            threwDb = true
        }
        assertTrue(threwDb)

        var threwPrefs = false
        try {
            isolator.getIsolatedSharedPrefsFile("com.escape.app", 0, "../../host_prefs")
        } catch (_: SecurityException) {
            threwPrefs = true
        }
        assertTrue(threwPrefs)
    }

    @Test
    fun virtualContext_isolatesSharedPreferencesSqliteAndCacheInsideSlot() {
        val stubRegistry = StubRegistry(context)
        val noOpAdapter = object : BinderHookAdapter {
            override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport =
                AdapterHookReport(setOf(IpcHookTarget.CONTEXT_IDENTITY), 0, false, emptyList())

            override fun uninstallSystemHooks(): Boolean = true
        }
        val binderProxyManager = BinderProxyManager(
            context = context,
            stubRegistry = stubRegistry,
            binderHookAdapter = noOpAdapter,
            storageIsolator = isolator
        )

        val pkg = "com.clone.isolation"
        binderProxyManager.install(pkg, slotId = 0)
        val virtualContext = binderProxyManager.wrapContext(context)
        val slotLayout = isolator.getSlotStorage(pkg, 0)

        // 1. SharedPreferences strictly persisted inside slot shared_prefs XML
        val prefs = virtualContext.getSharedPreferences("player_cfg", Context.MODE_PRIVATE)
        assertTrue(
            prefs.edit()
                .putString("hero", "Valkyrie")
                .putInt("coins", 950)
                .putBoolean("sound", true)
                .commit()
        )
        val expectedXml = File(slotLayout.sharedPrefsDir, "player_cfg.xml")
        assertTrue(expectedXml.exists())

        // Fresh read from disk confirms persistence inside slot.
        val reopenedPrefs = StorageIsolator(context).openIsolatedSharedPreferences(pkg, 0, "player_cfg")
        assertEquals("Valkyrie", reopenedPrefs.getString("hero", null))
        assertEquals(950, reopenedPrefs.getInt("coins", 0))
        assertEquals(true, reopenedPrefs.getBoolean("sound", false))

        // 2. SQLite database strictly created inside slot databases dir
        val db = virtualContext.openOrCreateDatabase("inventory.db", Context.MODE_PRIVATE, null)
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS items (id INTEGER PRIMARY KEY, name TEXT)")
            val values = ContentValues().apply { put("name", "Shield") }
            db.insert("items", null, values)
            db.rawQuery("SELECT name FROM items", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Shield", cursor.getString(0))
            }
        } finally {
            db.close()
        }
        assertTrue(File(slotLayout.databasesDir, "inventory.db").exists())
        assertTrue(virtualContext.databaseList().contains("inventory.db"))

        // 3. Cache & noBackupFiles inside slot, immutable APK preserved on clearMutableStorage
        val markerApk = File(slotLayout.slotRootDir, "base.apk").apply { writeText("stub-apk") }
        val tempCache = File(virtualContext.cacheDir, "shader.bin").apply { writeText("cached") }
        assertTrue(tempCache.exists())
        assertTrue(virtualContext.noBackupFilesDir.canonicalPath.startsWith(slotLayout.slotRootDir.canonicalPath))

        assertTrue(isolator.clearMutableStorage(pkg, 0))
        assertFalse(tempCache.exists())
        assertFalse(expectedXml.exists())
        assertFalse(File(slotLayout.databasesDir, "inventory.db").exists())
        assertTrue(markerApk.exists())

        binderProxyManager.uninstall()
    }
}
