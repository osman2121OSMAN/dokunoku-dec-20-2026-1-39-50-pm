package com.master.sandbox

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.compat.CompatCheckStatus
import com.master.sandbox.core.display.RefreshRatePreference
import com.master.sandbox.core.display.ScreenOrientationLock
import com.master.sandbox.core.net.HttpInterceptorChain
import com.master.sandbox.core.net.NetAppPolicy
import com.master.sandbox.core.net.NetFilterVerdict
import com.master.sandbox.core.net.NetInterceptedResponse
import com.master.sandbox.core.net.SandboxNetworkMode
import com.master.sandbox.core.security.PinVerifyResult
import com.master.sandbox.core.security.SandboxPermissionCategory
import com.master.sandbox.core.security.SandboxPermissionMode
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Item 36 — Phased End-to-End Integration Suite covering:
 * 1. Simple APK lifecycle (read-only DEX guard, process allocation, permission matrix, snapshot backup/restore).
 * 2. Ad-supported app (BlocklistEngine, InProcessNetInterceptor, WebView 204 response, GMS stub, NetStatsTracker).
 * 3. Heavy Unity/Unreal game (16 KB ELF check, GameModeController, DisplayProfileManager, ThermalPowerMonitor,
 *    IsolatedCrashHandler containment, RecoveryManager Safe Mode, and VaultManager protection).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxEndToEndTest {

    private lateinit var context: Context
    private lateinit var container: SandboxContainer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        container = SandboxContainer(context)
        container.vaultManager.clearPinAndDisable()
        container.isolatedCrashHandler.clearCrashHistoryAndFiles()
    }

    @After
    fun tearDown() {
        container.ioRedirectBridge.clearAllRules()
        container.gameModeController.exitGameMode()
        container.processManager.terminateAll(forceKillOsProcess = false)
        container.netStatsTracker.resetAllCounters()
        container.isolatedCrashHandler.clearCrashHistoryAndFiles()
        container.vaultManager.clearPinAndDisable()
    }

    @Test
    fun simpleApkScenario_isolatesStoragePermissionsBackupAndReadOnlyDex() = runTest {
        val pkg = "com.e2e.simpleapp"
        val slotId = 0

        val slotDir = container.snapshotBackupManager.getSlotDirectory(pkg, slotId)
        val dataDir = File(slotDir, "data").apply { mkdirs() }
        val prefsDir = File(slotDir, "shared_prefs").apply { mkdirs() }
        File(dataDir, "state.json").writeText("""{"level":7}""")
        File(prefsDir, "prefs.xml").writeText("<map><string name=\"theme\">dark</string></map>")

        // Write dummy APK inside slot to verify Android 14+ 0444 read-only remediation
        val baseApk = File(slotDir, "base.apk")
        ZipOutputStream(FileOutputStream(baseApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
        }
        baseApk.setWritable(true, false)

        val compatBefore = container.apiCompatGuard.auditHostAndSlot(pkg, slotId, enforceReadOnlyFix = true)
        assertTrue(compatBefore.checks.any { it.status == CompatCheckStatus.PASS })
        assertTrue(container.sandboxClassLoader.isReadOnlyEnforced(baseApk))

        // Allocate isolated stub process
        val proc = container.processManager.allocateProcess(pkg, slotId, overridePid = 7001).getOrThrow()
        assertTrue(proc.processName.contains(":p"))

        // Configure permission matrix: Deny camera, mock empty location
        container.permissionSandboxManager.setPolicy(pkg, slotId, SandboxPermissionCategory.CAMERA, SandboxPermissionMode.DENY)
        container.permissionSandboxManager.setPolicy(pkg, slotId, SandboxPermissionCategory.LOCATION, SandboxPermissionMode.MOCK_EMPTY)
        val camDecision = container.permissionSandboxManager.evaluateCategory(pkg, slotId, SandboxPermissionCategory.CAMERA)
        val locDecision = container.permissionSandboxManager.evaluateCategory(pkg, slotId, SandboxPermissionCategory.LOCATION)
        assertEquals(PackageManager.PERMISSION_DENIED, camDecision.checkPermissionResult)
        assertEquals(0.0 to 0.0, locDecision.redactedCoordinates())

        // Snapshot backup -> mutate -> restore & verify SHA-256 integrity
        val backup = container.snapshotBackupManager.createSnapshot(pkg, slotId).getOrThrow()
        assertTrue(backup.archiveFile.exists())
        File(dataDir, "state.json").writeText("""{"level":999}""")

        val restore = container.snapshotBackupManager.restoreSnapshot(
            packageName = pkg,
            slotId = slotId,
            backupFile = backup.archiveFile,
            expectedArchiveSha256 = backup.archiveSha256
        ).getOrThrow()
        assertEquals(backup.archiveSha256, restore.archiveSha256)
        assertEquals("""{"level":7}""", File(dataDir, "state.json").readText())
    }

    @Test
    fun adSupportedAppScenario_blocksAdsWebViewAndGmsWithoutVpn() {
        val pkg = "com.e2e.adapp"
        val slotId = 1

        // Apply ADBLOCK_ONLY mode with GMS blocking enabled
        container.netStatsTracker.setNetworkMode(
            packageName = pkg,
            slotId = slotId,
            mode = SandboxNetworkMode.ADBLOCK_ONLY,
            gmsBlockEnabled = true
        )
        container.inProcessNetInterceptor.setPolicy(
            NetAppPolicy(packageName = pkg, slotId = slotId, adBlockEnabled = true, offlineOnly = false)
        )
        container.gmsBlockerProxy.setSlotPolicy(pkg, slotId, true)

        // OkHttp-style ad request must be blocked
        val adRes = container.inProcessNetInterceptor.interceptOkHttpRequest(
            chain = object : HttpInterceptorChain {
                override val url = "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"
                override val method = "GET"
                override fun proceed(): NetInterceptedResponse =
                    NetInterceptedResponse(true, NetFilterVerdict.ALLOW, 200, "ok")
            },
            packageName = pkg,
            slotId = slotId
        )
        assertFalse(adRes.allowed)
        assertEquals(NetFilterVerdict.BLOCK_AD, adRes.verdict)

        // Legitimate content request passes through
        val okRes = container.inProcessNetInterceptor.interceptOkHttpRequest(
            chain = object : HttpInterceptorChain {
                override val url = "https://example.com/api/content"
                override val method = "GET"
                override fun proceed(): NetInterceptedResponse =
                    NetInterceptedResponse(true, NetFilterVerdict.ALLOW, 200, "ok")
            },
            packageName = pkg,
            slotId = slotId
        )
        assertTrue(okRes.allowed)
        assertEquals(200, okRes.statusCode)

        // WebView ad request returns empty HTTP 204
        val wvResponse = container.adBlockWebViewInterceptor.shouldInterceptRequest(
            url = "https://googleads.g.doubleclick.net/mads/gma",
            isForMainFrame = false,
            packageName = pkg,
            slotId = slotId
        )
        assertNotNull(wvResponse)
        assertEquals(204, wvResponse!!.statusCode)

        // GMS stub returns safe fallback instead of crashing
        val gmsAvail = container.gmsCompatibilityStub.isGooglePlayServicesAvailable(context)
        assertEquals(0, gmsAvail.statusCode)
        val zeroAdId = container.gmsCompatibilityStub.getAdvertisingIdInfo(returnNullId = false)
        assertEquals("00000000-0000-0000-0000-000000000000", zeroAdId.id)

        // Live NetStatsTracker counters reflect blocked traffic
        val global = container.netStatsTracker.statsFlow.value
        assertTrue(global.totalAdsBlocked >= 2L)
    }

    @Test
    fun heavyUnityUnrealGameScenario_handles16KbElfGameModeCrashRecoveryAndVault() {
        val pkg = "com.e2e.unitygame"
        val slotId = 2

        // 1. Place synthetic 16 KB aligned ARM64 ELF .so inside slot native_libs
        val nativeDir = File(container.nativeLibLoader.getNativeLibsDir(pkg, slotId), "arm64-v8a").apply {
            mkdirs()
        }
        val libFile = File(nativeDir, "libunity.so")
        libFile.writeBytes(buildMinimalElf64WithPtLoadAlign(16_384L))
        val elfCheck = container.apiCompatGuard.check16KbElfAlignment(pkg, slotId)
        assertEquals(CompatCheckStatus.PASS, elfCheck.status)

        // 2. Display profile for high-refresh landscape gaming
        container.displayProfileManager.setRefreshRate(pkg, RefreshRatePreference.HZ_120)
        container.displayProfileManager.setImmersiveSticky(pkg, true)
        container.displayProfileManager.setOrientationLock(pkg, ScreenOrientationLock.LANDSCAPE)
        val savedProfile = container.displayProfileManager.getProfile(pkg)
        assertEquals(RefreshRatePreference.HZ_120, savedProfile.preferredRefreshRate)
        assertTrue(savedProfile.immersiveSticky)
        assertEquals(ScreenOrientationLock.LANDSCAPE, savedProfile.orientationLock)

        // 3. Process allocation + GameModeController + telemetry snapshots
        container.processManager.allocateProcess(pkg, slotId, overridePid = 8801).getOrThrow()
        val gm = container.gameModeController.enterGameMode(pkg, slotId)
        assertTrue(gm.isGameModeActive)
        val resources = container.resourceMonitor.sampleOnce()
        assertEquals(1, resources.processes.size)
        val thermal = container.thermalPowerMonitor.refreshNow()
        assertNotNull(thermal.recommendedProfile)

        // 4. Simulate game crash -> host stays alive, report recommends Safe Mode
        val crash = container.isolatedCrashHandler.handleSandboxCrash(
            throwable = UnsatisfiedLinkError("Simulated Unity native fault"),
            packageName = pkg,
            slotId = slotId
        )
        assertTrue(crash.containedInSandbox)
        val recoveryReport = container.recoveryManager.buildRecoveryReport(pkg, slotId)
        assertTrue(recoveryReport.safeModeRecommended)

        // 5. Launch in Safe Mode with optional hooks disabled
        val safeLaunch = container.recoveryManager.launchInSafeMode(pkg, slotId, overridePid = 8802).getOrThrow()
        assertTrue(safeLaunch.safeModeActive)
        assertTrue(container.recoveryManager.isSafeModeActive(pkg, slotId))

        // 6. Vault security lock end-to-end check
        assertTrue(container.vaultManager.setPin("4321", enableLock = true).isSuccess)
        container.vaultManager.lockVault()
        assertTrue(container.vaultManager.state.value.isLocked)
        assertEquals(PinVerifyResult.Success, container.vaultManager.verifyPin("4321"))
        assertFalse(container.vaultManager.state.value.isLocked)
    }

    private fun buildMinimalElf64WithPtLoadAlign(pAlign: Long): ByteArray {
        val buf = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        // ELF magic + 64-bit little-endian header
        buf.put(0, 0x7F.toByte())
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2.toByte()) // ELFCLASS64
        buf.put(5, 1.toByte()) // ELFDATA2LSB
        buf.put(6, 1.toByte()) // EV_CURRENT
        buf.putShort(16, 3.toShort()) // ET_DYN
        buf.putShort(18, 183.toShort()) // EM_AARCH64
        buf.putInt(20, 1) // EV_CURRENT
        buf.putLong(32, 64L) // e_phoff
        buf.putShort(52, 64.toShort()) // e_ehsize
        buf.putShort(54, 56.toShort()) // e_phentsize
        buf.putShort(56, 1.toShort()) // e_phnum

        // Program header at offset 64: PT_LOAD (1)
        buf.putInt(64, 1) // p_type = PT_LOAD
        buf.putInt(68, 5) // p_flags = PF_R | PF_X
        buf.putLong(112, pAlign) // p_align
        return buf.array()
    }
}
