package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.NativeLibrarySystemLoader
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NativeLibLoaderTest {

    private lateinit var context: Context
    private val loadedPaths = mutableListOf<String>()
    private lateinit var loader: NativeLibLoader

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "sandbox").deleteRecursively()
        loadedPaths.clear()
        loader = NativeLibLoader(
            context = context,
            systemLoader = object : NativeLibrarySystemLoader {
                override fun loadAbsolutePath(absolutePath: String) {
                    loadedPaths += absolutePath
                }
            }
        )
    }

    @After
    fun tearDown() {
        File(context.filesDir, "sandbox").deleteRecursively()
    }

    @Test
    fun extractAndPrepareSlotLibs_prefersArm64AndVerifies16KbAlignmentAndReadOnly() {
        val pkg = "com.game.arm64"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_0")
        val splitsDir = File(slotDir, "splits")
        splitsDir.mkdirs()

        createZipApk(
            File(slotDir, "base.apk"),
            mapOf("lib/armeabi-v7a/libengine.so" to createMinimalElf64(eMachine = 40, ptLoadAlign = 4096L))
        )
        createZipApk(
            File(splitsDir, "split_arm64.apk"),
            mapOf("lib/arm64-v8a/libengine.so" to createMinimalElf64(eMachine = 183, ptLoadAlign = 16_384L))
        )

        val report = loader.extractAndPrepareSlotLibs(pkg, 0).getOrThrow()
        assertEquals("arm64-v8a", report.selectedAbi)
        assertFalse(report.usedFallbackAbi)
        assertTrue(report.availableAbis.containsAll(listOf("arm64-v8a", "armeabi-v7a")))
        assertTrue(report.all16KbAligned)
        assertEquals(1, report.libraries.size)

        val lib = report.libraries.single()
        assertEquals("libengine.so", lib.libraryName)
        assertTrue(lib.readOnlyEnforced)
        assertTrue(lib.elfInspection.isValidElf)
        assertTrue(lib.elfInspection.is16KbAligned)
        assertEquals(16_384L, lib.elfInspection.minPtLoadAlignBytes)
        assertTrue(lib.extractedFile.canonicalPath.startsWith(slotDir.canonicalPath))
    }

    @Test
    fun extractAndPrepareSlotLibs_fallsBackWhenArm64MissingAndFlags4KbAlign() {
        val pkg = "com.legacy.v7a"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_1")
        slotDir.mkdirs()

        createZipApk(
            File(slotDir, "base.apk"),
            mapOf("lib/armeabi-v7a/liblegacy.so" to createMinimalElf64(eMachine = 40, ptLoadAlign = 4096L))
        )

        val report = loader.extractAndPrepareSlotLibs(pkg, 1).getOrThrow()
        assertEquals("armeabi-v7a", report.selectedAbi)
        assertTrue(report.usedFallbackAbi)
        assertFalse(report.all16KbAligned)
        assertTrue(report.warnings.isNotEmpty())
    }

    @Test
    fun extractAndPrepareSlotLibs_blocksZipSlipPathTraversal() {
        val pkg = "com.malicious.zipslip"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_0")
        slotDir.mkdirs()

        createZipApk(
            File(slotDir, "base.apk"),
            mapOf("lib/../../evil.so" to byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        )

        val result = loader.extractAndPrepareSlotLibs(pkg, 0)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
    }

    @Test
    fun loadSlotLibrary_invokesSystemLoaderWithConfinedReadOnlyPath() {
        val pkg = "com.game.load"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_0")
        slotDir.mkdirs()

        createZipApk(
            File(slotDir, "base.apk"),
            mapOf("lib/arm64-v8a/libphysics.so" to createMinimalElf64(eMachine = 183, ptLoadAlign = 16_384L))
        )

        val record = loader.loadSlotLibrary(pkg, 0, "libphysics.so").getOrThrow()
        assertEquals("libphysics.so", record.libraryName)
        assertEquals("arm64-v8a", record.abi)
        assertTrue(record.is16KbAligned)
        assertTrue(record.readOnlyEnforced)
        assertEquals(listOf(record.filePath), loadedPaths)
    }

    private fun createMinimalElf64(eMachine: Int, ptLoadAlign: Long): ByteArray {
        val totalSize = 120
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // e_ident: ELF magic + ELFCLASS64 (2) + ELFDATA2LSB (1) + EV_CURRENT (1)
        buf.put(0, 0x7F)
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2)
        buf.put(5, 1)
        buf.put(6, 1)
        // e_type = ET_DYN (3), e_machine, e_version = 1
        buf.putShort(16, 3)
        buf.putShort(18, eMachine.toShort())
        buf.putInt(20, 1)
        // e_phoff = 64, e_phentsize = 56, e_phnum = 1
        buf.putLong(32, 64L)
        buf.putShort(52, 64)
        buf.putShort(54, 56)
        buf.putShort(56, 1)
        // Program Header 0 at offset 64: p_type = PT_LOAD (1), p_align at +48 = offset 112
        buf.putInt(64, 1)
        buf.putLong(64 + 48, ptLoadAlign)
        return buf.array()
    }

    private fun createZipApk(target: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }
}
