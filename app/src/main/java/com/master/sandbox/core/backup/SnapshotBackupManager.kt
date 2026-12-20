package com.master.sandbox.core.backup

import android.content.Context
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.slot.SlotManager
import com.master.sandbox.data.repository.SandboxAppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class SnapshotFileEntryMetadata(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String
)

data class SnapshotBackupManifest(
    val formatVersion: Int,
    val packageName: String,
    val slotId: Int,
    val createdAtMs: Long,
    val entryCount: Int,
    val uncompressedBytes: Long,
    val entries: List<SnapshotFileEntryMetadata>
)

data class SnapshotBackupResult(
    val packageName: String,
    val slotId: Int,
    val archiveFile: File,
    val archiveSizeBytes: Long,
    val archiveSha256: String,
    val entryCount: Int,
    val uncompressedBytes: Long,
    val createdAtMs: Long
)

data class SnapshotVerificationReport(
    val archiveFile: File,
    val packageName: String,
    val slotId: Int,
    val archiveSha256: String,
    val archiveSha256Matched: Boolean,
    val manifestVerified: Boolean,
    val entryCount: Int,
    val uncompressedBytes: Long,
    val verifiedEntries: List<SnapshotFileEntryMetadata>
)

data class SnapshotRestoreResult(
    val packageName: String,
    val slotId: Int,
    val archiveFile: File,
    val archiveSha256: String,
    val restoredFileCount: Int,
    val restoredBytes: Long,
    val slotTotalBytes: Long,
    val rolledBackOnFailure: Boolean = false
)

class SnapshotBackupManager(
    private val context: Context,
    private val slotManager: SlotManager? = null,
    private val sandboxAppRepository: SandboxAppRepository? = null,
    private val cachePool: SandboxCachePool? = null,
    private val maxRestoreUncompressedBytes: Long = DEFAULT_MAX_RESTORE_BYTES
) {

    private val sandboxRootDir: File
        get() = File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).canonicalFile

    private val backupsRootDir: File
        get() = File(context.filesDir, DIR_SANDBOX_BACKUPS).canonicalFile

    fun getSlotDirectory(packageName: String, slotId: Int): File {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val pkgDir = enforcePathConfinement(File(sandboxRootDir, cleanPkg), sandboxRootDir, "package root")
        return enforcePathConfinement(File(pkgDir, "slot_$slotId"), pkgDir, "slot root")
    }

    fun getDefaultBackupDirectory(packageName: String, slotId: Int): File {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val pkgBackup = enforcePathConfinement(File(backupsRootDir, cleanPkg), backupsRootDir, "backup package dir")
        return enforcePathConfinement(File(pkgBackup, "slot_$slotId"), pkgBackup, "backup slot dir")
    }

    suspend fun createSnapshot(
        packageName: String,
        slotId: Int,
        destinationZip: File? = null
    ): Result<SnapshotBackupResult> = withContext(Dispatchers.IO) {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val slotDir = getSlotDirectory(cleanPkg, slotId)

        val now = System.currentTimeMillis()
        val finalArchive = destinationZip?.canonicalFile ?: run {
            val backupDir = getDefaultBackupDirectory(cleanPkg, slotId)
            enforcePathConfinement(
                File(backupDir, "snapshot_${cleanPkg}_slot${slotId}_$now.zip"),
                backupDir,
                "snapshot zip"
            )
        }
        val parentDir = finalArchive.parentFile
            ?: return@withContext Result.failure(IOException("Invalid backup archive parent path"))
        val stagingArchive = File(parentDir, ".staging_backup_${now}_${System.nanoTime()}.zip")

        try {
            currentCoroutineContext().ensureActive()
            if (!slotDir.exists() || !slotDir.isDirectory) {
                throw IOException("Slot directory does not exist: ${slotDir.absolutePath}")
            }
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException("Could not create backup directory: ${parentDir.absolutePath}")
            }

            val sourceRoots = BACKUP_TARGET_DIRS.mapNotNull { dirName ->
                val dir = enforcePathConfinement(File(slotDir, dirName), slotDir, dirName)
                if (dir.exists() && dir.isDirectory) dirName to dir else null
            }

            val entryMetadata = mutableListOf<SnapshotFileEntryMetadata>()
            var totalBytes = 0L

            ZipOutputStream(BufferedOutputStream(FileOutputStream(stagingArchive))).use { zos ->
                for ((bucketName, bucketDir) in sourceRoots) {
                    val collectedFiles = collectRegularFilesSorted(bucketDir, slotDir)
                    for (file in collectedFiles) {
                        currentCoroutineContext().ensureActive()
                        val relPath = slotDir.toPath().relativize(file.toPath()).toString()
                            .replace(File.separatorChar, '/')
                        val entry = ZipEntry(relPath).apply {
                            time = file.lastModified().coerceAtLeast(0L)
                        }
                        zos.putNextEntry(entry)
                        val digest = MessageDigest.getInstance("SHA-256")
                        var fileBytes = 0L
                        BufferedInputStream(FileInputStream(file)).use { input ->
                            val buffer = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                zos.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                fileBytes += read
                            }
                        }
                        zos.closeEntry()
                        totalBytes += fileBytes
                        entryMetadata += SnapshotFileEntryMetadata(
                            relativePath = relPath,
                            sizeBytes = fileBytes,
                            sha256 = digest.digest().toHexString()
                        )
                    }

                    // Preserve empty directory markers for top-level/nested empty dirs (e.g. data/shared_prefs)
                    val emptyDirs = collectEmptyDirsSorted(bucketDir, slotDir)
                    for (emptyDir in emptyDirs) {
                        val relDir = slotDir.toPath().relativize(emptyDir.toPath()).toString()
                            .replace(File.separatorChar, '/')
                            .trimEnd('/') + "/"
                        val dirEntry = ZipEntry(relDir)
                        zos.putNextEntry(dirEntry)
                        zos.closeEntry()
                    }
                }

                val manifest = SnapshotBackupManifest(
                    formatVersion = FORMAT_VERSION,
                    packageName = cleanPkg,
                    slotId = slotId,
                    createdAtMs = now,
                    entryCount = entryMetadata.size,
                    uncompressedBytes = totalBytes,
                    entries = entryMetadata
                )
                val manifestBytes = serializeManifest(manifest).toByteArray(Charsets.UTF_8)
                zos.putNextEntry(ZipEntry(MANIFEST_ENTRY_NAME))
                zos.write(manifestBytes)
                zos.closeEntry()
            }

            currentCoroutineContext().ensureActive()
            if (finalArchive.exists() && !finalArchive.delete()) {
                throw IOException("Could not replace existing archive: ${finalArchive.absolutePath}")
            }
            if (!stagingArchive.renameTo(finalArchive)) {
                stagingArchive.copyTo(finalArchive, overwrite = true)
                stagingArchive.delete()
            }

            val archiveSha256 = computeFileSha256(finalArchive)
            Result.success(
                SnapshotBackupResult(
                    packageName = cleanPkg,
                    slotId = slotId,
                    archiveFile = finalArchive,
                    archiveSizeBytes = finalArchive.length(),
                    archiveSha256 = archiveSha256,
                    entryCount = entryMetadata.size,
                    uncompressedBytes = totalBytes,
                    createdAtMs = now
                )
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                stagingArchive.delete()
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                stagingArchive.delete()
            }
            Result.failure(t)
        }
    }

    suspend fun verifyBackup(
        backupFile: File,
        expectedArchiveSha256: String? = null,
        requireManifest: Boolean = true
    ): Result<SnapshotVerificationReport> = withContext(Dispatchers.IO) {
        runCatching {
            val canonicalZip = backupFile.canonicalFile
            if (!canonicalZip.exists() || !canonicalZip.isFile) {
                throw IOException("Backup archive does not exist: ${canonicalZip.absolutePath}")
            }
            val actualArchiveSha = computeFileSha256(canonicalZip)
            val expectedClean = expectedArchiveSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (expectedClean != null && expectedClean != actualArchiveSha) {
                throw SecurityException(
                    "Snapshot archive SHA-256 mismatch: expected=$expectedClean actual=$actualArchiveSha"
                )
            }

            ZipFile(canonicalZip).use { zip ->
                val manifestEntry = zip.getEntry(MANIFEST_ENTRY_NAME)
                if (requireManifest && manifestEntry == null) {
                    throw SecurityException("Snapshot manifest '$MANIFEST_ENTRY_NAME' missing from archive")
                }

                val manifest = if (manifestEntry != null) {
                    zip.getInputStream(manifestEntry).use { input ->
                        parseManifest(input.readBytes().toString(Charsets.UTF_8))
                    }
                } else {
                    SnapshotBackupManifest(
                        formatVersion = FORMAT_VERSION,
                        packageName = "unknown",
                        slotId = -1,
                        createdAtMs = 0L,
                        entryCount = 0,
                        uncompressedBytes = 0L,
                        entries = emptyList()
                    )
                }

                val expectedByPath = manifest.entries.associateBy { it.relativePath }
                val seenPaths = hashSetOf<String>()
                val verifiedEntries = mutableListOf<SnapshotFileEntryMetadata>()
                var totalUncompressed = 0L

                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    currentCoroutineContext().ensureActive()
                    val entry = entries.nextElement()
                    val entryName = entry.name
                    if (entryName == MANIFEST_ENTRY_NAME) continue

                    val normalizedRel = validateArchiveEntryPath(entryName)
                    if (entry.isDirectory) continue

                    val digest = MessageDigest.getInstance("SHA-256")
                    var entryBytes = 0L
                    zip.getInputStream(entry).use { input ->
                        val buffer = ByteArray(IO_BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            entryBytes += read
                            totalUncompressed += read
                            if (totalUncompressed > maxRestoreUncompressedBytes) {
                                throw SecurityException(
                                    "Backup uncompressed size exceeds safety limit ($maxRestoreUncompressedBytes bytes)"
                                )
                            }
                            digest.update(buffer, 0, read)
                        }
                    }

                    val actualSha = digest.digest().toHexString()
                    if (requireManifest) {
                        val expectedMeta = expectedByPath[normalizedRel]
                            ?: throw SecurityException("Unexpected unlisted entry in archive: $normalizedRel")
                        if (expectedMeta.sizeBytes != entryBytes) {
                            throw SecurityException(
                                "Entry size mismatch for $normalizedRel: expected=${expectedMeta.sizeBytes}, actual=$entryBytes"
                            )
                        }
                        if (!expectedMeta.sha256.equals(actualSha, ignoreCase = true)) {
                            throw SecurityException(
                                "Entry SHA-256 mismatch for $normalizedRel: expected=${expectedMeta.sha256}, actual=$actualSha"
                            )
                        }
                    }

                    seenPaths += normalizedRel
                    verifiedEntries += SnapshotFileEntryMetadata(
                        relativePath = normalizedRel,
                        sizeBytes = entryBytes,
                        sha256 = actualSha
                    )
                }

                if (requireManifest && seenPaths.size != expectedByPath.size) {
                    val missing = expectedByPath.keys - seenPaths
                    throw SecurityException("Backup archive missing manifest entries: $missing")
                }

                SnapshotVerificationReport(
                    archiveFile = canonicalZip,
                    packageName = manifest.packageName,
                    slotId = manifest.slotId,
                    archiveSha256 = actualArchiveSha,
                    archiveSha256Matched = true,
                    manifestVerified = manifestEntry != null,
                    entryCount = verifiedEntries.size,
                    uncompressedBytes = totalUncompressed,
                    verifiedEntries = verifiedEntries
                )
            }
        }
    }

    suspend fun restoreSnapshot(
        packageName: String,
        slotId: Int,
        backupFile: File,
        expectedArchiveSha256: String? = null,
        requireManifest: Boolean = true,
        allowCrossSlotRestore: Boolean = false
    ): Result<SnapshotRestoreResult> = withContext(Dispatchers.IO) {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val slotDir = getSlotDirectory(cleanPkg, slotId)
        val pkgDir = slotDir.parentFile
            ?: return@withContext Result.failure(IOException("Invalid slot parent directory"))

        val stamp = "${slotId}_${System.nanoTime()}"
        val stagingDir = File(pkgDir, ".restore_staging_$stamp")
        val rollbackBackupDir = File(pkgDir, ".restore_backup_$stamp")
        val backedUpBuckets = mutableListOf<String>()
        val promotedBuckets = mutableListOf<String>()
        var rolledBack = false

        try {
            currentCoroutineContext().ensureActive()
            if (!slotDir.exists() || !slotDir.isDirectory) {
                throw IOException("Target slot directory does not exist: ${slotDir.absolutePath}")
            }

            val verification = verifyBackup(
                backupFile = backupFile,
                expectedArchiveSha256 = expectedArchiveSha256,
                requireManifest = requireManifest
            ).getOrThrow()

            if (!allowCrossSlotRestore && verification.manifestVerified) {
                if (verification.packageName != cleanPkg) {
                    throw SecurityException(
                        "Snapshot belongs to '${verification.packageName}', expected '$cleanPkg'"
                    )
                }
            }

            if (!stagingDir.mkdirs()) {
                throw IOException("Could not create restore staging dir: ${stagingDir.absolutePath}")
            }

            var restoredFiles = 0
            var restoredBytes = 0L

            ZipFile(verification.archiveFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    currentCoroutineContext().ensureActive()
                    val entry = entries.nextElement()
                    if (entry.name == MANIFEST_ENTRY_NAME) continue

                    val normalizedRel = validateArchiveEntryPath(entry.name)
                    val targetFile = enforcePathConfinement(
                        candidate = File(stagingDir, normalizedRel),
                        expectedRoot = stagingDir,
                        label = "restore entry"
                    )

                    if (entry.isDirectory) {
                        if (!targetFile.exists() && !targetFile.mkdirs()) {
                            throw IOException("Could not create staged directory: ${targetFile.absolutePath}")
                        }
                        continue
                    }

                    val parent = targetFile.parentFile
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw IOException("Could not create parent dir in staging: ${parent.absolutePath}")
                    }

                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(targetFile).use { output ->
                            val buffer = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                restoredBytes += read
                            }
                            output.flush()
                            runCatching { output.fd.sync() }
                        }
                    }
                    restoredFiles++
                }
            }

            // Ensure core mutable directories exist in staging so atomic swap yields a valid slot layout.
            File(stagingDir, "data").mkdirs()

            currentCoroutineContext().ensureActive()
            if (!rollbackBackupDir.mkdirs()) {
                throw IOException("Could not create rollback backup dir: ${rollbackBackupDir.absolutePath}")
            }

            for (bucket in BACKUP_TARGET_DIRS) {
                val existingBucket = enforcePathConfinement(File(slotDir, bucket), slotDir, bucket)
                if (existingBucket.exists()) {
                    val backupTarget = File(rollbackBackupDir, bucket)
                    if (!existingBucket.renameTo(backupTarget)) {
                        throw IOException("Could not stage existing '$bucket' for atomic restore")
                    }
                    backedUpBuckets += bucket
                }
            }

            for (bucket in BACKUP_TARGET_DIRS) {
                val stagedBucket = File(stagingDir, bucket)
                if (stagedBucket.exists()) {
                    val destBucket = enforcePathConfinement(File(slotDir, bucket), slotDir, bucket)
                    if (!stagedBucket.renameTo(destBucket)) {
                        throw IOException("Could not promote staged '$bucket' into slot directory")
                    }
                    promotedBuckets += bucket
                }
            }

            val finalUsage = slotManager?.calculateSlotDiskUsage(
                packageName = cleanPkg,
                slotId = slotId,
                syncToRepository = true
            )?.getOrNull()
            val slotTotalBytes = finalUsage?.totalBytes ?: computeDirectorySize(slotDir)
            if (finalUsage == null) {
                sandboxAppRepository?.updateTotalSize(cleanPkg, slotId, slotTotalBytes)
            }
            cachePool?.invalidateSlot(cleanPkg, slotId)

            deleteRecursively(stagingDir)
            deleteRecursively(rollbackBackupDir)

            Result.success(
                SnapshotRestoreResult(
                    packageName = cleanPkg,
                    slotId = slotId,
                    archiveFile = verification.archiveFile,
                    archiveSha256 = verification.archiveSha256,
                    restoredFileCount = restoredFiles,
                    restoredBytes = restoredBytes,
                    slotTotalBytes = slotTotalBytes,
                    rolledBackOnFailure = false
                )
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                rollbackRestore(slotDir, rollbackBackupDir, stagingDir, backedUpBuckets, promotedBuckets)
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                rolledBack = rollbackRestore(
                    slotDir,
                    rollbackBackupDir,
                    stagingDir,
                    backedUpBuckets,
                    promotedBuckets
                )
            }
            Result.failure(
                IOException("Snapshot restore failed (rolledBack=$rolledBack): ${t.message}", t)
            )
        }
    }

    suspend fun listBackups(packageName: String, slotId: Int): List<File> = withContext(Dispatchers.IO) {
        val dir = getDefaultBackupDirectory(packageName, slotId)
        if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
        dir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
    }

    suspend fun deleteBackup(archiveFile: File): Boolean = withContext(Dispatchers.IO) {
        val canonical = archiveFile.canonicalFile
        if (!canonical.exists()) return@withContext true
        canonical.setWritable(true, true)
        canonical.delete()
    }

    private fun rollbackRestore(
        slotDir: File,
        rollbackBackupDir: File,
        stagingDir: File,
        backedUpBuckets: List<String>,
        promotedBuckets: List<String>
    ): Boolean {
        var success = true
        for (bucket in promotedBuckets) {
            val destBucket = File(slotDir, bucket)
            if (destBucket.exists() && !deleteRecursively(destBucket)) {
                success = false
            }
        }
        for (bucket in backedUpBuckets) {
            val backupBucket = File(rollbackBackupDir, bucket)
            val originalBucket = File(slotDir, bucket)
            if (backupBucket.exists() && !originalBucket.exists()) {
                if (!backupBucket.renameTo(originalBucket)) {
                    success = false
                }
            }
        }
        deleteRecursively(stagingDir)
        deleteRecursively(rollbackBackupDir)
        return success && backedUpBuckets.isNotEmpty()
    }

    private fun validateArchiveEntryPath(rawEntryName: String): String {
        if (rawEntryName.isBlank() ||
            rawEntryName.contains('\u0000') ||
            rawEntryName.contains('\\') ||
            rawEntryName.startsWith("/")
        ) {
            throw SecurityException("Blocked unsafe ZIP entry path: $rawEntryName")
        }
        val clean = rawEntryName.trimEnd('/')
        val segments = clean.split('/')
        if (segments.any { it.isBlank() || it == "." || it == ".." }) {
            throw SecurityException("Zip-slip traversal segment detected in entry: $rawEntryName")
        }
        val topBucket = segments.firstOrNull()
        if (topBucket !in BACKUP_TARGET_DIRS) {
            throw SecurityException("ZIP entry escapes allowed user-data buckets: $rawEntryName")
        }
        return clean
    }

    private fun collectRegularFilesSorted(dir: File, slotDir: File): List<File> {
        val collected = mutableListOf<File>()
        fun walk(current: File) {
            val canonical = enforcePathConfinement(current, slotDir, "backup walk")
            val children = canonical.listFiles()?.sortedBy { it.name }.orEmpty()
            for (child in children) {
                if (child.isDirectory) {
                    walk(child)
                } else if (child.isFile) {
                    collected += child
                }
            }
        }
        walk(dir)
        return collected
    }

    private fun collectEmptyDirsSorted(dir: File, slotDir: File): List<File> {
        val emptyDirs = mutableListOf<File>()
        fun walk(current: File) {
            val canonical = enforcePathConfinement(current, slotDir, "backup empty dir")
            val children = canonical.listFiles()?.sortedBy { it.name }.orEmpty()
            if (children.isEmpty()) {
                emptyDirs += canonical
            } else {
                children.filter { it.isDirectory }.forEach { walk(it) }
            }
        }
        walk(dir)
        return emptyDirs
    }

    private fun serializeManifest(manifest: SnapshotBackupManifest): String {
        val entriesArray = JSONArray()
        manifest.entries.forEach { item ->
            entriesArray.put(
                JSONObject().apply {
                    put("path", item.relativePath)
                    put("sizeBytes", item.sizeBytes)
                    put("sha256", item.sha256)
                }
            )
        }
        return JSONObject().apply {
            put("formatVersion", manifest.formatVersion)
            put("packageName", manifest.packageName)
            put("slotId", manifest.slotId)
            put("createdAtMs", manifest.createdAtMs)
            put("entryCount", manifest.entryCount)
            put("uncompressedBytes", manifest.uncompressedBytes)
            put("entries", entriesArray)
        }.toString(2)
    }

    private fun parseManifest(rawJson: String): SnapshotBackupManifest {
        val json = JSONObject(rawJson)
        val arr = json.optJSONArray("entries") ?: JSONArray()
        val parsedEntries = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    SnapshotFileEntryMetadata(
                        relativePath = validateArchiveEntryPath(obj.getString("path")),
                        sizeBytes = obj.getLong("sizeBytes"),
                        sha256 = obj.getString("sha256")
                    )
                )
            }
        }
        return SnapshotBackupManifest(
            formatVersion = json.optInt("formatVersion", FORMAT_VERSION),
            packageName = json.getString("packageName"),
            slotId = json.getInt("slotId"),
            createdAtMs = json.optLong("createdAtMs", 0L),
            entryCount = json.optInt("entryCount", parsedEntries.size),
            uncompressedBytes = json.optLong("uncompressedBytes", 0L),
            entries = parsedEntries
        )
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buffer = ByteArray(IO_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexString()
    }

    private fun computeDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.listFiles().orEmpty().forEach { child ->
            total += if (child.isDirectory) computeDirectorySize(child) else child.length()
        }
        return total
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
                "Backup path confinement violation for $label: $candidatePath escapes $rootPath"
            )
        }
        return candidateCanonical
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    private fun deleteRecursively(dir: File): Boolean {
        if (!dir.exists()) return true
        dir.listFiles().orEmpty().forEach { child ->
            if (child.isDirectory) {
                deleteRecursively(child)
            } else {
                child.setWritable(true, true)
                child.delete()
            }
        }
        dir.setWritable(true, true)
        return dir.delete()
    }

    private fun ByteArray.toHexString(): String {
        val chars = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(chars)
    }

    companion object {
        private const val FORMAT_VERSION = 1
        private const val DIR_SANDBOX_BACKUPS = "sandbox_backups"
        private const val MANIFEST_ENTRY_NAME = "sandbox_snapshot_manifest.json"
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val DEFAULT_MAX_RESTORE_BYTES = 512L * 1024L * 1024L
        private val BACKUP_TARGET_DIRS = listOf("data", "shared_prefs", "databases")
    }
}
