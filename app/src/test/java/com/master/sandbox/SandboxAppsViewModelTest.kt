package com.master.sandbox

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.scanner.AppScanner
import com.master.sandbox.core.slot.SlotManager
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.ScannedAppInfo
import com.master.sandbox.ui.ImportModalState
import com.master.sandbox.ui.SandboxAppsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxAppsViewModelTest {

    private lateinit var context: Context
    private lateinit var db: SandboxDatabase
    private lateinit var appRepository: SandboxAppRepository
    private lateinit var appScanner: AppScanner
    private lateinit var apkImporter: ApkImporter
    private lateinit var slotManager: SlotManager
    private lateinit var viewModel: SandboxAppsViewModel
    private lateinit var tempDir: File

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SandboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        appRepository = SandboxAppRepository(db.sandboxAppDao())
        tempDir = File(context.cacheDir, "vm_test_${System.nanoTime()}").apply { mkdirs() }
        appScanner = AppScanner(context = context, obbBaseDirProvider = { File(tempDir, "obb") })
        apkImporter = ApkImporter(context = context, sandboxAppRepository = appRepository)
        slotManager = SlotManager(context = context, sandboxAppRepository = appRepository)
        viewModel = SandboxAppsViewModel(
            appScanner = appScanner,
            apkImporter = apkImporter,
            slotManager = slotManager,
            appRepository = appRepository
        )

        val shadowPm = shadowOf(context.packageManager)
        val gameApk = File(tempDir, "game.apk").apply { writeBytes(ByteArray(24_000) { 0x11 }) }
        val sysApk = File(tempDir, "sys.apk").apply { writeBytes(ByteArray(12_000) { 0x22 }) }

        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = "com.demo.game"
                versionName = "1.0.0"
                longVersionCode = 1L
                applicationInfo = ApplicationInfo().apply {
                    packageName = "com.demo.game"
                    nonLocalizedLabel = "Demo Game"
                    sourceDir = gameApk.absolutePath
                    category = ApplicationInfo.CATEGORY_GAME
                    flags = 0
                }
            }
        )
        shadowPm.setApplicationIcon("com.demo.game", ColorDrawable(Color.BLUE))

        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = "com.android.sys"
                versionName = "16.0"
                longVersionCode = 16L
                applicationInfo = ApplicationInfo().apply {
                    packageName = "com.android.sys"
                    nonLocalizedLabel = "System Tool"
                    sourceDir = sysApk.absolutePath
                    flags = ApplicationInfo.FLAG_SYSTEM
                }
            }
        )
        shadowPm.setApplicationIcon("com.android.sys", ColorDrawable(Color.DKGRAY))
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
        File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).deleteRecursively()
        File(context.cacheDir, AppScanner.ICON_CACHE_DIR_NAME).deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun appPickerFilters_import_policy_clone_reset_delete_flow() = runBlocking {
        withTimeout(15_000L) {
            viewModel.openAppPicker()
            val afterScan = viewModel.uiState.first { !it.isScanningApps && it.scannedApps.isNotEmpty() }
            assertTrue(afterScan.scannedApps.any { it.packageName == "com.demo.game" })
            assertFalse(afterScan.scannedApps.any { it.packageName == "com.android.sys" })

            viewModel.toggleGamesOnly(true)
            viewModel.updatePickerSearchQuery("Demo")
            val filtered = viewModel.uiState.first { it.gamesOnlyFilter && it.pickerSearchQuery == "Demo" }
            assertEquals(1, filtered.scannedApps.size)

            val target = filtered.scannedApps.first()
            viewModel.startImport(
                app = target,
                adBlockEnabled = true,
                gmsBlockEnabled = true,
                offlineOnly = false
            )

            val importedState = viewModel.uiState.first {
                it.importModalState is ImportModalState.Hidden && it.sandboxApps.isNotEmpty()
            }
            val imported = importedState.sandboxApps.first()
            assertEquals("com.demo.game", imported.packageName)
            assertEquals(0, imported.slotId)
            assertTrue(imported.adBlockEnabled)
            assertTrue(imported.gmsBlockEnabled)
            assertFalse(imported.offlineOnly)

            viewModel.updatePolicyFlags(imported, adBlockEnabled = false, gmsBlockEnabled = true, offlineOnly = true)
            val policyUpdated = viewModel.uiState.first {
                it.sandboxApps.firstOrNull()?.offlineOnly == true
            }
            assertFalse(policyUpdated.sandboxApps.first().adBlockEnabled)

            viewModel.cloneSlot(policyUpdated.sandboxApps.first(), includeUserData = false)
            val clonedState = viewModel.uiState.first { it.sandboxApps.size == 2 }
            assertTrue(clonedState.sandboxApps.any { it.slotId == 1 })

            val slot0 = clonedState.sandboxApps.first { it.slotId == 0 }
            File(slot0.sandboxDir, "data/save.bin").writeBytes(ByteArray(512))
            viewModel.resetSlotData(slot0)
            viewModel.uiState.first { !File(slot0.sandboxDir, "data/save.bin").exists() && it.busySlotKey == null }

            viewModel.deleteSlot(slot0)
            val afterDelete = viewModel.uiState.first { it.sandboxApps.size == 1 }
            assertEquals(1, afterDelete.sandboxApps.first().slotId)
        }
    }

    @Test
    fun failedImport_exposesErrorModalAndRecoversOnRetry() = runBlocking {
        withTimeout(15_000L) {
            val missingApk = File(tempDir, "delayed_base.apk")
            val brokenScan = ScannedAppInfo(
                packageName = "com.demo.retry",
                appName = "Retry App",
                versionName = "2.0",
                versionCode = 20L,
                isSystemApp = false,
                isUpdatedSystemApp = false,
                isGame = false,
                categoryLabel = "APP",
                baseApkPath = missingApk.absolutePath,
                splitApkPaths = emptyList(),
                obbPaths = emptyList(),
                obbDirPath = null,
                iconCachePath = null,
                totalSizeBytes = 4096L,
                targetSdkVersion = 36,
                minSdkVersion = 24,
                firstInstallTimeMs = 0L,
                lastUpdateTimeMs = 0L,
                nativeLibraryDir = null
            )

            viewModel.startImport(brokenScan)
            val failedState = viewModel.uiState.first { it.importModalState is ImportModalState.Failed }
            assertNotNull(failedState.importModalState as ImportModalState.Failed)

            missingApk.writeBytes(ByteArray(4096) { 0x44 })
            viewModel.retryImport()

            val recovered = viewModel.uiState.first {
                it.importModalState is ImportModalState.Hidden &&
                    it.sandboxApps.any { app -> app.packageName == "com.demo.retry" }
            }
            assertEquals(1, recovered.sandboxApps.size)
        }
    }
}
