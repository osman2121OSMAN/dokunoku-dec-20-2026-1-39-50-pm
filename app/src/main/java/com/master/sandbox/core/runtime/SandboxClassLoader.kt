package com.master.sandbox.core.runtime

import android.content.Context
import android.os.Build
import com.master.sandbox.core.importer.ApkImporter
import dalvik.system.DexClassLoader
import dalvik.system.InMemoryDexClassLoader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

enum class ClassLoaderMode {
    DEX_FILE,
    IN_MEMORY,
    AUTO
}

data class SlotClassLoaderKey(
    val packageName: String,
    val slotId: Int
)

data class ClassLoaderLoadOptions(
    val mode: ClassLoaderMode = ClassLoaderMode.AUTO,
    val parentClassLoader: ClassLoader = SandboxClassLoader::class.java.classLoader
        ?: ClassLoader.getSystemClassLoader(),
    val nativeLibraryDir: File? = null,
    val forceReload: Boolean = false
)

data class LoadedSlotClassLoader(
    val key: SlotClassLoaderKey,
    val slotDir: File,
    val optimizedDir: File,
    val apkFiles: List<File>,
    val nativeLibraryDirs: List<File>,
    val dexCount: Int,
    val modeUsed: ClassLoaderMode,
    val classLoader: ClassLoader,
    val loadedAtMs: Long
)

interface ClassLoaderFactory {
    fun createDexClassLoader(
        dexPath: String,
        optimizedDirectory: String?,
        librarySearchPath: String?,
        parent: ClassLoader
    ): ClassLoader

    fun createInMemoryDexClassLoader(
        dexBuffers: Array<ByteBuffer>,
        parent: ClassLoader
    ): ClassLoader
}

class DefaultClassLoaderFactory : ClassLoaderFactory {
    override fun createDexClassLoader(
        dexPath: String,
        optimizedDirectory: String?,
        librarySearchPath: String?,
        parent: ClassLoader
    ): ClassLoader {
        return DexClassLoader(dexPath, optimizedDirectory, librarySearchPath, parent)
    }

    override fun createInMemoryDexClassLoader(
        dexBuffers: Array<ByteBuffer>,
        parent: ClassLoader
    ): ClassLoader {
        require(dexBuffers.isNotEmpty()) { "At least one DEX ByteBuffer is required" }
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 -> {
                InMemoryDexClassLoader(dexBuffers, parent)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                if (dexBuffers.size == 1) {
                    InMemoryDexClassLoader(dexBuffers[0], parent)
                } else {
                    throw UnsupportedOperationException(
                        "Multi-DEX InMemoryDexClassLoader requires Android 8.1+ (API 27)"
                    )
                }
            }
            else -> {
                throw UnsupportedOperationException(
                    "InMemoryDexClassLoader requires Android 8.0+ (API 26)"
                )
            }
        }
    }
}

class SandboxClassLoader(
    private val context: Context,
    private val classLoaderFactory: ClassLoaderFactory = DefaultClassLoaderFactory()
) {

    private val lock = Any()
    private val loadedLoaders = ConcurrentHashMap<SlotClassLoaderKey, LoadedSlotClassLoader>()

    private val sandboxRootDir: File
        get() = File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).canonicalFile

    private val oatRootDir: File
        get() = File(context.codeCacheDir, OAT_ROOT_DIR_NAME).canonicalFile

    fun resolveSlotDir(packageName: String, slotId: Int): File {
        val safePkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val candidate = File(File(sandboxRootDir, safePkg), "$SLOT_PREFIX$slotId")
        return enforcePathConfinement(candidate, sandboxRootDir, "slot directory")
    }

    fun getOptimizedDir(packageName: String, slotId: Int): File {
        val safePkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val candidate = File(File(oatRootDir, safePkg), "$SLOT_PREFIX$slotId")
        return enforcePathConfinement(candidate, oatRootDir, "optimized dex cache directory")
    }

    fun collectSlotApks(packageName: String, slotId: Int): List<File> {
        val slotDir = resolveSlotDir(packageName, slotId)
        if (!slotDir.exists() || !slotDir.isDirectory) {
            throw IOException("Sandbox slot directory does not exist: ${slotDir.absolutePath}")
        }

        val baseApk = enforcePathConfinement(
            File(slotDir, ApkImporter.BASE_APK_FILENAME),
            slotDir,
            "base.apk"
        )
        if (!baseApk.exists() || !baseApk.isFile) {
            throw IOException("Missing base.apk in sandbox slot: ${baseApk.absolutePath}")
        }

        val splitsDir = enforcePathConfinement(
            File(slotDir, DIR_SPLITS),
            slotDir,
            "splits directory"
        )
        val splitApks = if (splitsDir.exists() && splitsDir.isDirectory) {
            splitsDir.listFiles()
                .orEmpty()
                .filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
                .sortedBy { it.name }
                .map { splitFile ->
                    enforcePathConfinement(splitFile, splitsDir, "split APK ${splitFile.name}")
                }
        } else {
            emptyList()
        }

        return listOf(baseApk) + splitApks
    }

    fun enforceReadOnlyApk(apkFile: File, expectedSlotDir: File) {
        val canonicalApk = enforcePathConfinement(apkFile, expectedSlotDir, "APK artifact")
        if (!canonicalApk.exists() || !canonicalApk.isFile) {
            throw IOException("APK artifact does not exist: ${canonicalApk.absolutePath}")
        }

        canonicalApk.setExecutable(false, false)
        canonicalApk.setWritable(false, false)
        canonicalApk.setReadable(true, false)
        canonicalApk.setReadOnly()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val readOnlyPerms = EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.OTHERS_READ
                )
                Files.setPosixFilePermissions(canonicalApk.toPath(), readOnlyPerms)
            }
        }

        if (!isReadOnlyEnforced(canonicalApk)) {
            throw SecurityException(
                "Android 14+ read-only DEX enforcement failed for ${canonicalApk.absolutePath}"
            )
        }
    }

    fun isReadOnlyEnforced(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val perms = runCatching { Files.getPosixFilePermissions(file.toPath()) }.getOrNull()
            if (perms != null) {
                val hasWriteBit = PosixFilePermission.OWNER_WRITE in perms ||
                    PosixFilePermission.GROUP_WRITE in perms ||
                    PosixFilePermission.OTHERS_WRITE in perms
                return !hasWriteBit
            }
        }
        return !file.canWrite()
    }

    fun extractDexBuffers(apkFiles: List<File>): List<ByteBuffer> {
        val buffers = mutableListOf<ByteBuffer>()
        for (apkFile in apkFiles) {
            ZipFile(apkFile).use { zip ->
                val dexEntries = zip.entries()
                    .asSequence()
                    .filter { !it.isDirectory && DEX_ENTRY_REGEX.matches(it.name) }
                    .sortedBy { dexEntrySortOrder(it.name) }
                    .toList()

                for (entry in dexEntries) {
                    zip.getInputStream(entry).use { input ->
                        val bytes = input.readBytes()
                        if (bytes.isNotEmpty()) {
                            buffers += ByteBuffer.wrap(bytes).asReadOnlyBuffer()
                        }
                    }
                }
            }
        }
        return buffers
    }

    fun countDexEntries(apkFiles: List<File>): Int {
        var total = 0
        for (apkFile in apkFiles) {
            ZipFile(apkFile).use { zip ->
                total += zip.entries()
                    .asSequence()
                    .count { !it.isDirectory && DEX_ENTRY_REGEX.matches(it.name) }
            }
        }
        return total
    }

    fun loadSlot(
        packageName: String,
        slotId: Int,
        options: ClassLoaderLoadOptions = ClassLoaderLoadOptions()
    ): Result<LoadedSlotClassLoader> = runCatching {
        val safePkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val key = SlotClassLoaderKey(safePkg, slotId)

        synchronized(lock) {
            val existing = loadedLoaders[key]
            if (existing != null && !options.forceReload) {
                return@synchronized existing
            }
            if (existing != null && options.forceReload) {
                loadedLoaders.remove(key)
                closeLoaderSafely(existing.classLoader)
            }

            val slotDir = resolveSlotDir(safePkg, slotId)
            val apkFiles = collectSlotApks(safePkg, slotId)
            apkFiles.forEach { apk ->
                enforceReadOnlyApk(apk, slotDir)
            }

            val nativeLibDirs = resolveNativeLibraryDirs(slotDir, options.nativeLibraryDir)
            val optimizedDir = getOptimizedDir(safePkg, slotId)
            if (!optimizedDir.exists() && !optimizedDir.mkdirs()) {
                throw IOException("Could not create optimized dex dir: ${optimizedDir.absolutePath}")
            }

            val dexBuffers = extractDexBuffers(apkFiles)
            val effectiveMode = resolveEffectiveMode(
                requested = options.mode,
                dexCount = dexBuffers.size,
                hasNativeLibs = nativeLibDirs.isNotEmpty()
            )

            val classLoader = when (effectiveMode) {
                ClassLoaderMode.IN_MEMORY -> {
                    if (dexBuffers.isEmpty()) {
                        throw IllegalStateException(
                            "No classes*.dex entries found inside slot APKs for $safePkg slot $slotId"
                        )
                    }
                    classLoaderFactory.createInMemoryDexClassLoader(
                        dexBuffers = dexBuffers.toTypedArray(),
                        parent = options.parentClassLoader
                    )
                }
                ClassLoaderMode.DEX_FILE -> {
                    val dexPath = apkFiles.joinToString(File.pathSeparator) { it.absolutePath }
                    val libSearchPath = nativeLibDirs
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(File.pathSeparator) { it.absolutePath }
                    classLoaderFactory.createDexClassLoader(
                        dexPath = dexPath,
                        optimizedDirectory = optimizedDir.absolutePath,
                        librarySearchPath = libSearchPath,
                        parent = options.parentClassLoader
                    )
                }
                ClassLoaderMode.AUTO -> {
                    error("AUTO mode must resolve to DEX_FILE or IN_MEMORY")
                }
            }

            val loaded = LoadedSlotClassLoader(
                key = key,
                slotDir = slotDir,
                optimizedDir = optimizedDir,
                apkFiles = apkFiles,
                nativeLibraryDirs = nativeLibDirs,
                dexCount = dexBuffers.size,
                modeUsed = effectiveMode,
                classLoader = classLoader,
                loadedAtMs = System.currentTimeMillis()
            )
            loadedLoaders[key] = loaded
            loaded
        }
    }

    fun getLoadedClassLoader(packageName: String, slotId: Int): LoadedSlotClassLoader? {
        val key = SlotClassLoaderKey(validatePackageName(packageName), slotId)
        return loadedLoaders[key]
    }

    fun listLoadedSlots(): List<LoadedSlotClassLoader> {
        return loadedLoaders.values.sortedWith(
            compareBy<LoadedSlotClassLoader> { it.key.packageName }.thenBy { it.key.slotId }
        )
    }

    fun unloadSlot(packageName: String, slotId: Int, clearCache: Boolean = false): Boolean {
        val safePkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val key = SlotClassLoaderKey(safePkg, slotId)
        var removed: LoadedSlotClassLoader?
        synchronized(lock) {
            removed = loadedLoaders.remove(key)
            removed?.let { closeLoaderSafely(it.classLoader) }
        }
        val cacheCleared = if (clearCache) {
            clearOptimizedCache(safePkg, slotId)
        } else {
            true
        }
        return (removed != null) || cacheCleared
    }

    fun unloadPackage(packageName: String, clearCache: Boolean = false): Int {
        val safePkg = validatePackageName(packageName)
        var count = 0
        synchronized(lock) {
            val keys = loadedLoaders.keys.filter { it.packageName == safePkg }
            for (key in keys) {
                val removed = loadedLoaders.remove(key)
                if (removed != null) {
                    closeLoaderSafely(removed.classLoader)
                    count++
                }
            }
        }
        if (clearCache) {
            val pkgOatDir = enforcePathConfinement(File(oatRootDir, safePkg), oatRootDir, "package oat dir")
            deleteDirectoryRecursively(pkgOatDir)
        }
        return count
    }

    fun unloadAll(clearCache: Boolean = false): Int {
        var count = 0
        synchronized(lock) {
            val snapshot = loadedLoaders.values.toList()
            loadedLoaders.clear()
            for (loaded in snapshot) {
                closeLoaderSafely(loaded.classLoader)
                count++
            }
        }
        if (clearCache) {
            clearAllOptimizedCaches()
        }
        return count
    }

    fun clearOptimizedCache(packageName: String, slotId: Int): Boolean {
        val optimizedDir = getOptimizedDir(packageName, slotId)
        val deleted = deleteDirectoryRecursively(optimizedDir)
        val pkgDir = optimizedDir.parentFile
        if (pkgDir != null && pkgDir.exists() && pkgDir.listFiles().isNullOrEmpty()) {
            pkgDir.delete()
        }
        return deleted
    }

    fun clearAllOptimizedCaches(): Boolean {
        return deleteDirectoryRecursively(oatRootDir)
    }

    private fun resolveEffectiveMode(
        requested: ClassLoaderMode,
        dexCount: Int,
        hasNativeLibs: Boolean
    ): ClassLoaderMode {
        return when (requested) {
            ClassLoaderMode.DEX_FILE -> ClassLoaderMode.DEX_FILE
            ClassLoaderMode.IN_MEMORY -> ClassLoaderMode.IN_MEMORY
            ClassLoaderMode.AUTO -> {
                val canUseMultiBufferInMemory = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 &&
                    dexCount > 0 &&
                    !hasNativeLibs
                val canUseSingleBufferInMemory = Build.VERSION.SDK_INT == Build.VERSION_CODES.O &&
                    dexCount == 1 &&
                    !hasNativeLibs
                if (canUseMultiBufferInMemory || canUseSingleBufferInMemory) {
                    ClassLoaderMode.IN_MEMORY
                } else {
                    ClassLoaderMode.DEX_FILE
                }
            }
        }
    }

    private fun resolveNativeLibraryDirs(slotDir: File, requestedNativeLibDir: File?): List<File> {
        val result = mutableListOf<File>()
        if (requestedNativeLibDir != null) {
            val confined = enforcePathConfinement(
                requestedNativeLibDir,
                slotDir,
                "nativeLibraryDir"
            )
            if (confined.exists() && confined.isDirectory) {
                result += confined
            }
        }
        val slotLibDir = enforcePathConfinement(File(slotDir, DIR_LIB_ARM64), slotDir, "slot arm64 lib dir")
        if (slotLibDir.exists() && slotLibDir.isDirectory && slotLibDir !in result) {
            result += slotLibDir
        }
        return result
    }

    private fun enforcePathConfinement(candidate: File, expectedRoot: File, label: String): File {
        val rootCanonical = expectedRoot.canonicalFile
        val candidateCanonical = candidate.canonicalFile
        val rootPath = rootCanonical.path.trimEnd(File.separatorChar)
        val candidatePath = candidateCanonical.path
        val isWithin = candidatePath == rootPath ||
            candidatePath.startsWith("$rootPath${File.separatorChar}")
        if (!isWithin) {
            throw SecurityException(
                "Path confinement violation for $label: $candidatePath escapes sandbox root $rootPath"
            )
        }
        return candidateCanonical
    }

    private fun validatePackageName(packageName: String): String {
        val trimmed = packageName.trim()
        require(
            trimmed.isNotEmpty() &&
                !trimmed.contains("/") &&
                !trimmed.contains("\\") &&
                !trimmed.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        return trimmed
    }

    private fun closeLoaderSafely(classLoader: ClassLoader) {
        if (classLoader is Closeable) {
            runCatching { classLoader.close() }
        }
    }

    private fun deleteDirectoryRecursively(dir: File): Boolean {
        if (!dir.exists()) return true
        val children = dir.listFiles()
        if (children != null) {
            for (child in children) {
                if (child.isDirectory) {
                    deleteDirectoryRecursively(child)
                } else {
                    child.setWritable(true, true)
                    child.delete()
                }
            }
        }
        dir.setWritable(true, true)
        return dir.delete()
    }

    private fun dexEntrySortOrder(name: String): Int {
        if (name == "classes.dex") return 1
        val numPart = name.removePrefix("classes").removeSuffix(".dex")
        return numPart.toIntOrNull() ?: Int.MAX_VALUE
    }

    companion object {
        private const val SLOT_PREFIX = "slot_"
        private const val DIR_SPLITS = "splits"
        private const val DIR_LIB_ARM64 = "lib/arm64-v8a"
        private const val OAT_ROOT_DIR_NAME = "sandbox_oat"
        private val DEX_ENTRY_REGEX = Regex("""classes(\d*)\.dex""")
    }
}
