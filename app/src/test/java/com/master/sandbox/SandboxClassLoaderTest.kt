package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.runtime.ClassLoaderFactory
import com.master.sandbox.core.runtime.ClassLoaderLoadOptions
import com.master.sandbox.core.runtime.ClassLoaderMode
import com.master.sandbox.core.runtime.SandboxClassLoader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxClassLoaderTest {

    private lateinit var context: Context
    private lateinit var spyFactory: RecordingClassLoaderFactory
    private lateinit var sandboxClassLoader: SandboxClassLoader

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanupTestDirs()
        spyFactory = RecordingClassLoaderFactory()
        sandboxClassLoader = SandboxClassLoader(context, spyFactory)
    }

    @After
    fun tearDown() {
        sandboxClassLoader.unloadAll(clearCache = true)
        cleanupTestDirs()
    }

    @Test
    fun resolveSlotDir_rejectsPathTraversalOutsideSandboxRoot() {
        var threw = false
        try {
            sandboxClassLoader.resolveSlotDir("../escape", 0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun loadSlot_dexFileMode_enforcesReadOnlyApksAndIncludesSplitsAndOatDir() {
        val pkg = "com.example.rts"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_0")
        val splitsDir = File(slotDir, "splits")
        splitsDir.mkdirs()

        val baseApk = File(slotDir, "base.apk")
        val splitApk = File(splitsDir, "split_assets.apk")
        createZipApk(baseApk, mapOf("classes.dex" to byteArrayOf(1, 2, 3), "classes2.dex" to byteArrayOf(4, 5)))
        createZipApk(splitApk, mapOf("classes.dex" to byteArrayOf(6, 7, 8)))

        baseApk.setWritable(true, false)
        splitApk.setWritable(true, false)

        val result = sandboxClassLoader.loadSlot(
            packageName = pkg,
            slotId = 0,
            options = ClassLoaderLoadOptions(mode = ClassLoaderMode.DEX_FILE)
        )
        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)

        val loaded = result.getOrThrow()
        assertEquals(ClassLoaderMode.DEX_FILE, loaded.modeUsed)
        assertEquals(3, loaded.dexCount)
        assertEquals(2, loaded.apkFiles.size)
        assertTrue(sandboxClassLoader.isReadOnlyEnforced(baseApk))
        assertTrue(sandboxClassLoader.isReadOnlyEnforced(splitApk))
        assertTrue(loaded.optimizedDir.exists())
        assertTrue(loaded.optimizedDir.canonicalPath.startsWith(context.codeCacheDir.canonicalPath))

        val call = spyFactory.dexCalls.single()
        assertEquals("${baseApk.canonicalPath}${File.pathSeparator}${splitApk.canonicalPath}", call.dexPath)
        assertEquals(loaded.optimizedDir.canonicalPath, call.optimizedDirectory)
    }

    @Test
    fun loadSlot_inMemoryMode_combinesSplitDexBuffersAndReusesOrReloadsCleanly() {
        val pkg = "com.example.rpg"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_1")
        val splitsDir = File(slotDir, "splits")
        splitsDir.mkdirs()

        createZipApk(File(slotDir, "base.apk"), mapOf("classes.dex" to byteArrayOf(10, 11)))
        createZipApk(File(splitsDir, "split_config.arm64_v8a.apk"), mapOf("classes.dex" to byteArrayOf(12, 13, 14)))

        val first = sandboxClassLoader.loadSlot(
            packageName = pkg,
            slotId = 1,
            options = ClassLoaderLoadOptions(mode = ClassLoaderMode.IN_MEMORY)
        ).getOrThrow()

        assertEquals(ClassLoaderMode.IN_MEMORY, first.modeUsed)
        assertEquals(2, first.dexCount)
        assertEquals(2, spyFactory.inMemoryCalls.single().bufferSizes.size)

        val cached = sandboxClassLoader.loadSlot(
            packageName = pkg,
            slotId = 1,
            options = ClassLoaderLoadOptions(mode = ClassLoaderMode.IN_MEMORY)
        ).getOrThrow()
        assertSame(first.classLoader, cached.classLoader)

        val reloaded = sandboxClassLoader.loadSlot(
            packageName = pkg,
            slotId = 1,
            options = ClassLoaderLoadOptions(mode = ClassLoaderMode.IN_MEMORY, forceReload = true)
        ).getOrThrow()
        assertNotSame(first.classLoader, reloaded.classLoader)
        assertTrue((first.classLoader as FakeCloseableClassLoader).closed)
        assertFalse((reloaded.classLoader as FakeCloseableClassLoader).closed)
    }

    @Test
    fun unloadSlot_closesLoaderAndClearsOptimizedCache() {
        val pkg = "com.example.cleanup"
        val slotDir = File(context.filesDir, "sandbox/$pkg/slot_0")
        slotDir.mkdirs()
        createZipApk(File(slotDir, "base.apk"), mapOf("classes.dex" to byteArrayOf(21, 22)))

        val loaded = sandboxClassLoader.loadSlot(pkg, 0).getOrThrow()
        assertTrue(loaded.optimizedDir.exists())

        val unloaded = sandboxClassLoader.unloadSlot(pkg, 0, clearCache = true)
        assertTrue(unloaded)
        assertTrue((loaded.classLoader as FakeCloseableClassLoader).closed)
        assertFalse(loaded.optimizedDir.exists())
        assertNull(sandboxClassLoader.getLoadedClassLoader(pkg, 0))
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

    private fun cleanupTestDirs() {
        File(context.filesDir, "sandbox").deleteRecursively()
        File(context.codeCacheDir, "sandbox_oat").deleteRecursively()
    }

    private class FakeCloseableClassLoader(parent: ClassLoader) : ClassLoader(parent), Closeable {
        var closed: Boolean = false
        override fun close() {
            closed = true
        }
    }

    private data class DexCall(val dexPath: String, val optimizedDirectory: String?, val librarySearchPath: String?)
    private data class InMemoryCall(val bufferSizes: List<Int>)

    private class RecordingClassLoaderFactory : ClassLoaderFactory {
        val dexCalls = mutableListOf<DexCall>()
        val inMemoryCalls = mutableListOf<InMemoryCall>()

        override fun createDexClassLoader(
            dexPath: String,
            optimizedDirectory: String?,
            librarySearchPath: String?,
            parent: ClassLoader
        ): ClassLoader {
            dexCalls += DexCall(dexPath, optimizedDirectory, librarySearchPath)
            return FakeCloseableClassLoader(parent)
        }

        override fun createInMemoryDexClassLoader(
            dexBuffers: Array<ByteBuffer>,
            parent: ClassLoader
        ): ClassLoader {
            inMemoryCalls += InMemoryCall(dexBuffers.map { it.remaining() })
            return FakeCloseableClassLoader(parent)
        }
    }
}
