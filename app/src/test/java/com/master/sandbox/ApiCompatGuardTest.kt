package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.compat.ApiCompatGuard
import com.master.sandbox.core.compat.CompatCheckCategory
import com.master.sandbox.core.compat.CompatCheckStatus
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.SandboxClassLoader
import org.junit.After
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApiCompatGuardTest {

    private lateinit var context: Context
    private lateinit var classLoader: SandboxClassLoader
    private lateinit var nativeLibLoader: NativeLibLoader
    private lateinit var guard: ApiCompatGuard

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).deleteRecursively()
        classLoader = SandboxClassLoader(context)
        nativeLibLoader = NativeLibLoader(context)
        guard = ApiCompatGuard(context, classLoader, nativeLibLoader)
    }

    @After
    fun tearDown() {
        File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).deleteRecursively()
    }

    @Test
    fun auditHostAndCompliantSlot_reportsPassAcrossAllChecks() {
        val pkg = "com.compat.clean"
        val slotId = 0
        val slotDir = classLoader.resolveSlotDir(pkg, slotId).apply { mkdirs() }
        val baseApk = File(slotDir, ApkImporter.BASE_APK_FILENAME)
        createDummyApk(baseApk)
        classLoader.enforceReadOnlyApk(baseApk, slotDir)

        val abiDir = nativeLibLoader.getNativeLibsDir(pkg, slotId, "arm64-v8a").apply { mkdirs() }
        writeMinimal64BitElf(File(abiDir, "libaligned.so"), ptLoadAlign = 16_384L)

        val report = guard.auditHostAndSlot(pkg, slotId, enforceReadOnlyFix = false)
        assertEquals(4, report.checks.size)
        assertEquals(CompatCheckStatus.PASS, report.overallStatus)
        assertTrue(report.isCompliant)
        assertNotNull(guard.lastReport.value)
    }

    @Test
    fun auditNonCompliantSlot_detectsWritableApkAnd4KbElfAndAutoFixesDcl() {
        val pkg = "com.compat.bad"
        val slotId = 2
        val slotDir = classLoader.resolveSlotDir(pkg, slotId).apply { mkdirs() }
        val baseApk = File(slotDir, ApkImporter.BASE_APK_FILENAME)
        createDummyApk(baseApk)
        baseApk.setWritable(true, true)

        val abiDir = nativeLibLoader.getNativeLibsDir(pkg, slotId, "arm64-v8a").apply { mkdirs() }
        writeMinimal64BitElf(File(abiDir, "liblegacy4k.so"), ptLoadAlign = 4_096L)

        val failingReport = guard.auditHostAndSlot(pkg, slotId, enforceReadOnlyFix = false)
        assertEquals(CompatCheckStatus.FAIL, failingReport.overallStatus)
        val dexCheck = failingReport.checks.first { it.category == CompatCheckCategory.READ_ONLY_DEX_DCL }
        val elfCheck = failingReport.checks.first { it.category == CompatCheckCategory.ELF_16KB_PAGE_ALIGNMENT }
        assertEquals(CompatCheckStatus.FAIL, dexCheck.status)
        assertEquals(CompatCheckStatus.FAIL, elfCheck.status)

        // Running with enforceReadOnlyFix=true remediates DCL 0444 permission automatically
        val fixedDexResult = guard.checkReadOnlyDexDcl(pkg, slotId, enforceReadOnlyFix = true)
        assertEquals(CompatCheckStatus.PASS, fixedDexResult.status)
        assertTrue(classLoader.isReadOnlyEnforced(baseApk))
    }

    private fun createDummyApk(file: File) {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A))
            zos.closeEntry()
        }
    }

    private fun writeMinimal64BitElf(file: File, ptLoadAlign: Long) {
        val buf = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0x7F.toByte())
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2.toByte()) // ELF64
        buf.put(5, 1.toByte()) // Little endian
        buf.putShort(18, 183.toShort()) // AArch64
        buf.putLong(32, 64L) // e_phoff
        buf.putShort(54, 56.toShort()) // e_phentsize
        buf.putShort(56, 1.toShort()) // e_phnum

        // Program header at offset 64: p_type=1 (PT_LOAD), p_align at +48
        buf.putInt(64, 1)
        buf.putLong(64 + 48, ptLoadAlign)
        file.writeBytes(buf.array())
    }
}
