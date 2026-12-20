package com.master.sandbox.core.runtime

import android.content.Context
import android.os.Build
import com.master.sandbox.core.importer.ApkImporter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet
import java.util.zip.ZipFile

data class ElfInspectionResult(
    val isValidElf: Boolean,
    val is64Bit: Boolean,
    val machineArch: String,
    val minPtLoadAlignBytes: Long,
    val is16KbAligned: Boolean,
    val ptLoadCount: Int,
    val note: String
)

data class ExtractedNativeLib(
    val libraryName: String,
    val abi: String,
    val sourceApk: File,
    val extractedFile: File,
    val sizeBytes: Long,
    val readOnlyEnforced: Boolean,
    val elfInspection: ElfInspectionResult
)

data class NativeLibExtractionReport(
    val packageName: String,
    val slotId: Int,
    val selectedAbi: String?,
    val usedFallbackAbi: Boolean,
    val availableAbis: Set<String>,
    val nativeLibsDir: File,
    val libraries: List<ExtractedNativeLib>,
    val all16KbAligned: Boolean,
    val warnings: List<String>
)

data class NativeLibLoadRecord(
    val libraryName: String,
    val abi: String,
    val filePath: String,
    val is16KbAligned: Boolean,
    val readOnlyEnforced: Boolean,
    val loadedAtMs: Long
)

interface NativeLibrarySystemLoader {
    fun loadAbsolutePath(absolutePath: String)
}

class AndroidSystemNativeLibraryLoader : NativeLibrarySystemLoader {
    @Suppress("UnsafeDynamicallyLoadedCode")
    override fun loadAbsolutePath(absolutePath: String) {
        System.load(absolutePath)
    }
}

class NativeLibLoader(
    private val context: Context,
    private val systemLoader: NativeLibrarySystemLoader = AndroidSystemNativeLibraryLoader()
) {

    private val sandboxRootDir: File
        get() = File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).canonicalFile

    fun resolveSlotDir(packageName: String, slotId: Int): File {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return enforcePathConfinement(
            candidate = File(File(sandboxRootDir, cleanPkg), "slot_$slotId"),
            expectedRoot = sandboxRootDir,
            label = "slot directory"
        )
    }

    fun getNativeLibsDir(packageName: String, slotId: Int, abi: String? = null): File {
        val slotDir = resolveSlotDir(packageName, slotId)
        val baseDir = enforcePathConfinement(
            candidate = File(slotDir, DIR_NATIVE_LIBS),
            expectedRoot = slotDir,
            label = "native_libs root"
        )
        if (abi == null) return baseDir
        val cleanAbi = abi.trim()
        require(cleanAbi.isNotEmpty() && !cleanAbi.contains("/") && !cleanAbi.contains("\\") && !cleanAbi.contains("..")) {
            "Invalid ABI name: $abi"
        }
        return enforcePathConfinement(
            candidate = File(baseDir, cleanAbi),
            expectedRoot = baseDir,
            label = "abi directory"
        )
    }

    fun extractAndPrepareSlotLibs(
        packageName: String,
        slotId: Int,
        preferredAbi: String = PRIMARY_ABI_ARM64,
        overwrite: Boolean = true
    ): Result<NativeLibExtractionReport> = runCatching {
        val cleanPkg = validatePackageName(packageName)
        val slotDir = resolveSlotDir(cleanPkg, slotId)
        if (!slotDir.exists() || !slotDir.isDirectory) {
            throw IOException("Sandbox slot does not exist: ${slotDir.absolutePath}")
        }

        val apkFiles = collectSlotApks(slotDir)
        val entriesByAbi = linkedMapOf<String, MutableList<Pair<File, String>>>()

        for (apk in apkFiles) {
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val rawName = entry.name
                    if (!rawName.startsWith("lib/")) continue

                    val parsed = validateAndParseLibEntryName(rawName) ?: continue
                    entriesByAbi.getOrPut(parsed.first) { mutableListOf() }.add(apk to rawName)
                }
            }
        }

        val availableAbis = entriesByAbi.keys.toSet()
        val nativeLibsRoot = getNativeLibsDir(cleanPkg, slotId)
        if (availableAbis.isEmpty()) {
            if (!nativeLibsRoot.exists()) nativeLibsRoot.mkdirs()
            return@runCatching NativeLibExtractionReport(
                packageName = cleanPkg,
                slotId = slotId,
                selectedAbi = null,
                usedFallbackAbi = false,
                availableAbis = emptySet(),
                nativeLibsDir = nativeLibsRoot,
                libraries = emptyList(),
                all16KbAligned = true,
                warnings = emptyList()
            )
        }

        val priorityOrder = buildList {
            add(preferredAbi)
            ABI_PRIORITY.forEach { if (it !in this) add(it) }
            availableAbis.sorted().forEach { if (it !in this) add(it) }
        }
        val selectedAbi = priorityOrder.firstOrNull { it in availableAbis }
            ?: throw IllegalStateException("No matching ABI found in $availableAbis")
        val usedFallbackAbi = selectedAbi != preferredAbi

        val warnings = mutableListOf<String>()
        if (usedFallbackAbi) {
            warnings += "Primary ABI '$preferredAbi' missing; fell back to '$selectedAbi' (available=$availableAbis)"
        }

        val targetAbiDir = getNativeLibsDir(cleanPkg, slotId, selectedAbi)
        if (!targetAbiDir.exists() && !targetAbiDir.mkdirs()) {
            throw IOException("Could not create native_libs ABI directory: ${targetAbiDir.absolutePath}")
        }

        val selectedEntries = entriesByAbi[selectedAbi].orEmpty()
        val extracted = mutableListOf<ExtractedNativeLib>()
        val seenNames = hashSetOf<String>()

        for ((apk, entryName) in selectedEntries) {
            val parsed = validateAndParseLibEntryName(entryName) ?: continue
            val libFileName = parsed.second
            if (!seenNames.add(libFileName)) {
                continue
            }

            val destFile = enforcePathConfinement(
                candidate = File(targetAbiDir, libFileName),
                expectedRoot = targetAbiDir,
                label = "extracted native library"
            )

            if (destFile.exists()) {
                if (overwrite) {
                    destFile.setWritable(true, true)
                    destFile.delete()
                } else {
                    enforceReadOnly(destFile, targetAbiDir)
                    val elf = inspectElfFile(destFile)
                    if (!elf.is16KbAligned) {
                        warnings += "$libFileName: ${elf.note}"
                    }
                    extracted += ExtractedNativeLib(
                        libraryName = libFileName,
                        abi = selectedAbi,
                        sourceApk = apk,
                        extractedFile = destFile,
                        sizeBytes = destFile.length(),
                        readOnlyEnforced = isReadOnlyEnforced(destFile),
                        elfInspection = elf
                    )
                    continue
                }
            }

            ZipFile(apk).use { zip ->
                val zipEntry = zip.getEntry(entryName)
                    ?: throw IOException("Missing zip entry $entryName inside ${apk.name}")
                zip.getInputStream(zipEntry).use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                        output.fd.sync()
                    }
                }
            }

            enforceReadOnly(destFile, targetAbiDir)
            val elf = inspectElfFile(destFile)
            if (!elf.isValidElf || !elf.is16KbAligned) {
                warnings += "$libFileName ($selectedAbi): ${elf.note}"
            }

            extracted += ExtractedNativeLib(
                libraryName = libFileName,
                abi = selectedAbi,
                sourceApk = apk,
                extractedFile = destFile,
                sizeBytes = destFile.length(),
                readOnlyEnforced = isReadOnlyEnforced(destFile),
                elfInspection = elf
            )
        }

        NativeLibExtractionReport(
            packageName = cleanPkg,
            slotId = slotId,
            selectedAbi = selectedAbi,
            usedFallbackAbi = usedFallbackAbi,
            availableAbis = availableAbis,
            nativeLibsDir = targetAbiDir,
            libraries = extracted,
            all16KbAligned = extracted.all { it.elfInspection.is16KbAligned },
            warnings = warnings
        )
    }

    fun loadSlotLibrary(
        packageName: String,
        slotId: Int,
        libraryFileName: String
    ): Result<NativeLibLoadRecord> = runCatching {
        val report = extractAndPrepareSlotLibs(packageName, slotId, overwrite = false).getOrThrow()
        val match = report.libraries.firstOrNull { it.libraryName == libraryFileName }
            ?: throw IOException("Library '$libraryFileName' not found in slot $slotId (${report.selectedAbi})")

        if (!match.readOnlyEnforced) {
            enforceReadOnly(match.extractedFile, report.nativeLibsDir)
        }

        systemLoader.loadAbsolutePath(match.extractedFile.canonicalPath)
        NativeLibLoadRecord(
            libraryName = match.libraryName,
            abi = match.abi,
            filePath = match.extractedFile.canonicalPath,
            is16KbAligned = match.elfInspection.is16KbAligned,
            readOnlyEnforced = isReadOnlyEnforced(match.extractedFile),
            loadedAtMs = System.currentTimeMillis()
        )
    }

    fun loadAllSlotLibraries(
        packageName: String,
        slotId: Int
    ): Result<List<NativeLibLoadRecord>> = runCatching {
        val report = extractAndPrepareSlotLibs(packageName, slotId, overwrite = false).getOrThrow()
        report.libraries.map { lib ->
            if (!lib.readOnlyEnforced) {
                enforceReadOnly(lib.extractedFile, report.nativeLibsDir)
            }
            systemLoader.loadAbsolutePath(lib.extractedFile.canonicalPath)
            NativeLibLoadRecord(
                libraryName = lib.libraryName,
                abi = lib.abi,
                filePath = lib.extractedFile.canonicalPath,
                is16KbAligned = lib.elfInspection.is16KbAligned,
                readOnlyEnforced = isReadOnlyEnforced(lib.extractedFile),
                loadedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun clearSlotNativeLibs(packageName: String, slotId: Int): Boolean {
        val nativeLibsDir = getNativeLibsDir(packageName, slotId)
        return deleteRecursively(nativeLibsDir)
    }

    fun inspectElfFile(file: File): ElfInspectionResult {
        if (!file.exists() || !file.isFile || file.length() < 52L) {
            return ElfInspectionResult(
                isValidElf = false,
                is64Bit = false,
                machineArch = "invalid",
                minPtLoadAlignBytes = 0L,
                is16KbAligned = false,
                ptLoadCount = 0,
                note = "File missing or smaller than minimum ELF header"
            )
        }

        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val ident = ByteArray(16)
                raf.readFully(ident)
                if (ident[0] != 0x7F.toByte() ||
                    ident[1] != 'E'.code.toByte() ||
                    ident[2] != 'L'.code.toByte() ||
                    ident[3] != 'F'.code.toByte()
                ) {
                    return@runCatching ElfInspectionResult(
                        isValidElf = false,
                        is64Bit = false,
                        machineArch = "non-elf",
                        minPtLoadAlignBytes = 0L,
                        is16KbAligned = false,
                        ptLoadCount = 0,
                        note = "Missing ELF magic header"
                    )
                }

                val is64Bit = ident[4].toInt() == 2
                val is32Bit = ident[4].toInt() == 1
                if (!is64Bit && !is32Bit) {
                    return@runCatching ElfInspectionResult(
                        isValidElf = false,
                        is64Bit = false,
                        machineArch = "unknown-class",
                        minPtLoadAlignBytes = 0L,
                        is16KbAligned = false,
                        ptLoadCount = 0,
                        note = "Unsupported ELF class ${ident[4]}"
                    )
                }

                val byteOrder = when (ident[5].toInt()) {
                    1 -> ByteOrder.LITTLE_ENDIAN
                    2 -> ByteOrder.BIG_ENDIAN
                    else -> ByteOrder.LITTLE_ENDIAN
                }

                val headerSize = if (is64Bit) 64 else 52
                if (file.length() < headerSize) {
                    return@runCatching ElfInspectionResult(
                        isValidElf = false,
                        is64Bit = is64Bit,
                        machineArch = "truncated",
                        minPtLoadAlignBytes = 0L,
                        is16KbAligned = false,
                        ptLoadCount = 0,
                        note = "Truncated ELF header"
                    )
                }

                val hdrBytes = ByteArray(headerSize)
                raf.seek(0L)
                raf.readFully(hdrBytes)
                val hdr = ByteBuffer.wrap(hdrBytes).order(byteOrder)

                val eMachine = hdr.getShort(18).toInt() and 0xFFFF
                val archName = when (eMachine) {
                    183 -> "AArch64 (arm64-v8a)"
                    40 -> "ARM (armeabi-v7a)"
                    62 -> "x86_64"
                    3 -> "x86"
                    else -> "e_machine=$eMachine"
                }

                val ePhoff: Long
                val ePhentSize: Int
                val ePhnum: Int
                if (is64Bit) {
                    ePhoff = hdr.getLong(32)
                    ePhentSize = hdr.getShort(54).toInt() and 0xFFFF
                    ePhnum = hdr.getShort(56).toInt() and 0xFFFF
                } else {
                    ePhoff = hdr.getInt(28).toLong() and 0xFFFFFFFFL
                    ePhentSize = hdr.getShort(42).toInt() and 0xFFFF
                    ePhnum = hdr.getShort(44).toInt() and 0xFFFF
                }

                val expectedPhdrMin = if (is64Bit) 56 else 32
                if (ePhoff <= 0L || ePhnum == 0 || ePhentSize < expectedPhdrMin ||
                    ePhoff + ePhentSize.toLong() * ePhnum > file.length()
                ) {
                    return@runCatching ElfInspectionResult(
                        isValidElf = true,
                        is64Bit = is64Bit,
                        machineArch = archName,
                        minPtLoadAlignBytes = 0L,
                        is16KbAligned = false,
                        ptLoadCount = 0,
                        note = "No readable PT_LOAD program headers found"
                    )
                }

                var minAlign = Long.MAX_VALUE
                var loadCount = 0
                val phdrBufBytes = ByteArray(ePhentSize)
                for (i in 0 until ePhnum) {
                    raf.seek(ePhoff + i.toLong() * ePhentSize)
                    raf.readFully(phdrBufBytes)
                    val ph = ByteBuffer.wrap(phdrBufBytes).order(byteOrder)
                    val pType = ph.getInt(0)
                    if (pType == PT_LOAD) {
                        loadCount++
                        val pAlign = if (is64Bit) {
                            ph.getLong(48)
                        } else {
                            ph.getInt(28).toLong() and 0xFFFFFFFFL
                        }
                        if (pAlign < minAlign) {
                            minAlign = pAlign
                        }
                    }
                }

                val resolvedMinAlign = if (loadCount == 0) 0L else minAlign
                val aligned16Kb = loadCount > 0 &&
                    resolvedMinAlign >= ELF_PAGE_SIZE_16KB &&
                    resolvedMinAlign % ELF_PAGE_SIZE_16KB == 0L

                val note = if (aligned16Kb) {
                    "16 KB ELF page-aligned (p_align=$resolvedMinAlign)"
                } else {
                    "Not 16 KB ELF aligned (p_align=$resolvedMinAlign < 16384)"
                }

                ElfInspectionResult(
                    isValidElf = true,
                    is64Bit = is64Bit,
                    machineArch = archName,
                    minPtLoadAlignBytes = resolvedMinAlign,
                    is16KbAligned = aligned16Kb,
                    ptLoadCount = loadCount,
                    note = note
                )
            }
        }.getOrElse { err ->
            ElfInspectionResult(
                isValidElf = false,
                is64Bit = false,
                machineArch = "error",
                minPtLoadAlignBytes = 0L,
                is16KbAligned = false,
                ptLoadCount = 0,
                note = "ELF inspection error: ${err.message}"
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

    private fun enforceReadOnly(file: File, expectedDir: File) {
        val canonical = enforcePathConfinement(file, expectedDir, "native library file")
        canonical.setWritable(false, false)
        canonical.setReadable(true, false)
        canonical.setReadOnly()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.OTHERS_READ
                )
                Files.setPosixFilePermissions(canonical.toPath(), perms)
            }
        }
        if (!isReadOnlyEnforced(canonical)) {
            throw SecurityException("Failed to enforce read-only permissions on ${canonical.absolutePath}")
        }
    }

    private fun collectSlotApks(slotDir: File): List<File> {
        val result = mutableListOf<File>()
        val baseApk = enforcePathConfinement(File(slotDir, ApkImporter.BASE_APK_FILENAME), slotDir, "base.apk")
        if (baseApk.exists() && baseApk.isFile) {
            result += baseApk
        }
        val splitsDir = enforcePathConfinement(File(slotDir, "splits"), slotDir, "splits dir")
        if (splitsDir.exists() && splitsDir.isDirectory) {
            splitsDir.listFiles()
                .orEmpty()
                .filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
                .sortedBy { it.name }
                .forEach { split ->
                    result += enforcePathConfinement(split, splitsDir, "split APK")
                }
        }
        if (result.isEmpty()) {
            throw IOException("No base or split APK found in slot: ${slotDir.absolutePath}")
        }
        return result
    }

    private fun validateAndParseLibEntryName(rawEntryName: String): Pair<String, String>? {
        if (rawEntryName.contains('\u0000') ||
            rawEntryName.contains('\\') ||
            rawEntryName.contains("..")
        ) {
            throw SecurityException("Blocked zip-slip / unsafe native library entry: $rawEntryName")
        }
        if (!rawEntryName.endsWith(".so")) {
            return null
        }
        val parts = rawEntryName.split('/')
        if (parts.size != 3 || parts[0] != "lib" || parts[1].isBlank()) {
            throw SecurityException("Invalid native library zip entry layout: $rawEntryName")
        }
        val abi = parts[1]
        val fileName = parts[2]
        if (abi == "." || fileName == "." || fileName.isBlank()) {
            throw SecurityException("Unsafe native library zip entry segment: $rawEntryName")
        }
        return abi to fileName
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
                "Zip-slip / path escape violation for $label: $candidatePath escapes $rootPath"
            )
        }
        return candidateCanonical
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(
            clean.isNotEmpty() &&
                !clean.contains("/") &&
                !clean.contains("\\") &&
                !clean.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    private fun deleteRecursively(dir: File): Boolean {
        if (!dir.exists()) return true
        val children = dir.listFiles()
        if (children != null) {
            for (child in children) {
                if (child.isDirectory) {
                    deleteRecursively(child)
                } else {
                    child.setWritable(true, true)
                    child.delete()
                }
            }
        }
        dir.setWritable(true, true)
        return dir.delete()
    }

    companion object {
        const val PRIMARY_ABI_ARM64 = "arm64-v8a"
        const val ELF_PAGE_SIZE_16KB = 16_384L
        private const val DIR_NATIVE_LIBS = "native_libs"
        private const val PT_LOAD = 1
        private const val COPY_BUFFER_BYTES = 64 * 1024

        val ABI_PRIORITY = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
}
