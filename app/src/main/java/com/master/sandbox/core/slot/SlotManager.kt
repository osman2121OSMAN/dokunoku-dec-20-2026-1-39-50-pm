package com.master.sandbox.core.slot

import android.content.Context
import android.os.Build
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.domain.model.SlotDiskUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet

class SlotManager(
    private val context: Context,
    private val sandboxAppRepository: SandboxAppRepository
) {

    private val sandboxRootDir: File
        get() = File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME)

    fun packageRootFor(packageName: String): File {
        val safePkg = validatePackageName(packageName)
        return File(sandboxRootDir, safePkg)
    }

    fun slotDirectoryFor(packageName: String, slotId: Int): File {
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return File(packageRootFor(packageName), "$SLOT_PREFIX$slotId")
    }

    suspend fun listDiskSlotIds(packageName: String): List<Int> = withContext(Dispatchers.IO) {
        val pkgDir = packageRootFor(packageName)
        if (!pkgDir.exists() || !pkgDir.isDirectory) return@withContext emptyList()
        pkgDir.listFiles()
            ?.mapNotNull { entry ->
                if (entry.isDirectory && entry.name.startsWith(SLOT_PREFIX)) {
                    entry.name.removePrefix(SLOT_PREFIX).toIntOrNull()?.takeIf { it >= 0 }
                } else {
                    null
                }
            }
            ?.sorted()
            .orEmpty()
    }

    suspend fun nextAvailableSlotId(packageName: String): Int = withContext(Dispatchers.IO) {
        val safePkg = validatePackageName(packageName)
        val dbSlotIds = sandboxAppRepository.allAppsFlow.first()
            .asSequence()
            .filter { it.packageName == safePkg }
            .map { it.slotId }
            .toSet()
        val diskSlotIds = listDiskSlotIds(safePkg).toSet()
        val used = dbSlotIds + diskSlotIds
        var candidate = 0
        while (candidate in used) {
            candidate++
        }
        candidate
    }

    suspend fun createEmptySlot(
        packageName: String,
        appName: String,
        versionName: String,
        slotId: Int? = null,
        iconPath: String? = null,
        adBlockEnabled: Boolean = true,
        gmsBlockEnabled: Boolean = false,
        offlineOnly: Boolean = false
    ): Result<SandboxApp> = withContext(Dispatchers.IO) {
        val safePkg = validatePackageName(packageName)
        val resolvedSlotId = slotId ?: nextAvailableSlotId(safePkg)
        require(resolvedSlotId >= 0) { "slotId must be >= 0, was $resolvedSlotId" }

        val pkgDir = packageRootFor(safePkg)
        val finalSlotDir = File(pkgDir, "$SLOT_PREFIX$resolvedSlotId")
        val stagingDir = File(pkgDir, ".staging_empty_${resolvedSlotId}_${System.nanoTime()}")
        var promoted = false

        try {
            currentCoroutineContext().ensureActive()
            if (finalSlotDir.exists() || sandboxAppRepository.getApp(safePkg, resolvedSlotId) != null) {
                throw IllegalStateException("Slot $resolvedSlotId already exists for $safePkg")
            }
            if (!pkgDir.exists() && !pkgDir.mkdirs()) {
                throw IOException("Could not create package root directory: ${pkgDir.absolutePath}")
            }
            if (!stagingDir.mkdirs()) {
                throw IOException("Could not create staging directory: ${stagingDir.absolutePath}")
            }

            prepareDefaultSubdirectories(stagingDir)

            currentCoroutineContext().ensureActive()
            if (!stagingDir.renameTo(finalSlotDir)) {
                throw IOException("Could not promote empty slot directory: ${finalSlotDir.absolutePath}")
            }
            promoted = true

            val sandboxApp = SandboxApp(
                packageName = safePkg,
                appName = appName.trim().ifEmpty { safePkg },
                versionName = versionName.trim().ifEmpty { "1.0" },
                sandboxDir = finalSlotDir.absolutePath,
                iconPath = iconPath,
                totalSizeBytes = 0L,
                slotId = resolvedSlotId,
                adBlockEnabled = adBlockEnabled,
                gmsBlockEnabled = gmsBlockEnabled,
                offlineOnly = offlineOnly,
                lastLaunchedAt = 0L
            )
            sandboxAppRepository.saveApp(sandboxApp)
            Result.success(sandboxApp)
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                deleteDirectoryRecursively(stagingDir)
                if (promoted) {
                    deleteDirectoryRecursively(finalSlotDir)
                }
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                deleteDirectoryRecursively(stagingDir)
                if (promoted) {
                    deleteDirectoryRecursively(finalSlotDir)
                }
            }
            Result.failure(t)
        }
    }

    suspend fun cloneSlot(
        packageName: String,
        sourceSlotId: Int,
        targetSlotId: Int? = null,
        includeUserData: Boolean = true,
        overwriteTarget: Boolean = false,
        adBlockEnabled: Boolean? = null,
        gmsBlockEnabled: Boolean? = null,
        offlineOnly: Boolean? = null
    ): Result<SandboxApp> = withContext(Dispatchers.IO) {
        val safePkg = validatePackageName(packageName)
        require(sourceSlotId >= 0) { "sourceSlotId must be >= 0" }
        val resolvedTargetId = targetSlotId ?: nextAvailableSlotId(safePkg)
        require(resolvedTargetId >= 0) { "targetSlotId must be >= 0" }
        require(sourceSlotId != resolvedTargetId) { "Source and target slotId must be different" }

        val pkgDir = packageRootFor(safePkg)
        val sourceDir = File(pkgDir, "$SLOT_PREFIX$sourceSlotId")
        val targetDir = File(pkgDir, "$SLOT_PREFIX$resolvedTargetId")
        val stagingDir = File(pkgDir, ".staging_clone_${resolvedTargetId}_${System.nanoTime()}")
        var backupDir: File? = null
        var committed = false

        try {
            currentCoroutineContext().ensureActive()
            if (!sourceDir.exists() || !sourceDir.isDirectory) {
                throw IOException("Source slot directory does not exist: ${sourceDir.absolutePath}")
            }
            val sourceApp = sandboxAppRepository.getApp(safePkg, sourceSlotId)
                ?: throw IllegalStateException("Source SandboxApp record not found for $safePkg slot $sourceSlotId")

            if (!overwriteTarget && (targetDir.exists() || sandboxAppRepository.getApp(safePkg, resolvedTargetId) != null)) {
                throw IllegalStateException("Target slot $resolvedTargetId already exists for $safePkg")
            }

            if (!stagingDir.mkdirs()) {
                throw IOException("Could not create clone staging directory: ${stagingDir.absolutePath}")
            }

            copySlotContents(
                sourceDir = sourceDir,
                destDir = stagingDir,
                includeUserData = includeUserData
            )
            prepareDefaultSubdirectories(stagingDir)

            currentCoroutineContext().ensureActive()
            if (targetDir.exists()) {
                val backup = File(pkgDir, ".backup_clone_${resolvedTargetId}_${System.nanoTime()}")
                if (!targetDir.renameTo(backup)) {
                    throw IOException("Could not backup existing target slot $resolvedTargetId")
                }
                backupDir = backup
            }

            if (!stagingDir.renameTo(targetDir)) {
                throw IOException("Could not promote cloned slot directory to ${targetDir.absolutePath}")
            }
            committed = true

            val recalculatedSize = computeSlotUsage(safePkg, resolvedTargetId, targetDir).totalBytes
            val clonedApp = sourceApp.copy(
                sandboxDir = targetDir.absolutePath,
                totalSizeBytes = recalculatedSize,
                slotId = resolvedTargetId,
                adBlockEnabled = adBlockEnabled ?: sourceApp.adBlockEnabled,
                gmsBlockEnabled = gmsBlockEnabled ?: sourceApp.gmsBlockEnabled,
                offlineOnly = offlineOnly ?: sourceApp.offlineOnly,
                lastLaunchedAt = 0L
            )

            sandboxAppRepository.saveApp(clonedApp)

            backupDir?.let { deleteDirectoryRecursively(it) }
            backupDir = null

            Result.success(clonedApp)
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                rollbackClone(
                    stagingDir = stagingDir,
                    targetDir = targetDir,
                    backupDir = backupDir,
                    committed = committed
                )
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                rollbackClone(
                    stagingDir = stagingDir,
                    targetDir = targetDir,
                    backupDir = backupDir,
                    committed = committed
                )
            }
            Result.failure(t)
        }
    }

    suspend fun resetSlotData(
        packageName: String,
        slotId: Int
    ): Result<SlotDiskUsage> = withContext(Dispatchers.IO) {
        val safePkg = validatePackageName(packageName)
        val slotDir = slotDirectoryFor(safePkg, slotId)
        val pkgDir = packageRootFor(safePkg)
        val resetBackupDir = File(pkgDir, ".reset_backup_${slotId}_${System.nanoTime()}")
        val movedEntries = mutableListOf<Pair<File, File>>()

        try {
            currentCoroutineContext().ensureActive()
            if (!slotDir.exists() || !slotDir.isDirectory) {
                throw IOException("Slot directory does not exist: ${slotDir.absolutePath}")
            }

            val children = slotDir.listFiles().orEmpty()
            val mutableEntries = children.filter { it.name !in IMMUTABLE_SLOT_ENTRIES }

            if (mutableEntries.isNotEmpty()) {
                if (!resetBackupDir.mkdirs()) {
                    throw IOException("Could not create reset backup directory: ${resetBackupDir.absolutePath}")
                }
                for (entry in mutableEntries) {
                    currentCoroutineContext().ensureActive()
                    val backupTarget = File(resetBackupDir, entry.name)
                    if (!entry.renameTo(backupTarget)) {
                        throw IOException("Could not stage mutable entry for reset: ${entry.name}")
                    }
                    movedEntries.add(entry to backupTarget)
                }
            }

            File(slotDir, DIR_DATA).mkdirs()
            File(slotDir, DIR_CACHE).mkdirs()

            val updatedUsage = computeSlotUsage(safePkg, slotId, slotDir)
            sandboxAppRepository.updateTotalSize(safePkg, slotId, updatedUsage.totalBytes)

            if (resetBackupDir.exists()) {
                deleteDirectoryRecursively(resetBackupDir)
            }
            Result.success(updatedUsage)
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                restoreResetEntries(movedEntries, resetBackupDir)
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                restoreResetEntries(movedEntries, resetBackupDir)
            }
            Result.failure(t)
        }
    }

    suspend fun deleteSlot(
        packageName: String,
        slotId: Int
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val safePkg = validatePackageName(packageName)
        val pkgDir = packageRootFor(safePkg)
        val slotDir = slotDirectoryFor(safePkg, slotId)
        val pendingDeleteDir = File(pkgDir, ".delete_pending_${slotId}_${System.nanoTime()}")
        var movedToPending = false

        try {
            currentCoroutineContext().ensureActive()
            if (slotDir.exists()) {
                if (!slotDir.renameTo(pendingDeleteDir)) {
                    throw IOException("Could not stage slot $slotId for atomic deletion")
                }
                movedToPending = true
            }

            val deletedRow = sandboxAppRepository.deleteApp(safePkg, slotId)
            val deletedFiles = if (movedToPending) {
                deleteDirectoryRecursively(pendingDeleteDir)
            } else {
                true
            }

            cleanupPackageRootIfEmpty(pkgDir)
            Result.success(deletedRow || (movedToPending && deletedFiles))
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                if (movedToPending && pendingDeleteDir.exists() && !slotDir.exists()) {
                    pendingDeleteDir.renameTo(slotDir)
                }
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                if (movedToPending && pendingDeleteDir.exists() && !slotDir.exists()) {
                    pendingDeleteDir.renameTo(slotDir)
                }
            }
            Result.failure(t)
        }
    }

    suspend fun calculateSlotDiskUsage(
        packageName: String,
        slotId: Int,
        syncToRepository: Boolean = false
    ): Result<SlotDiskUsage> = withContext(Dispatchers.IO) {
        runCatching {
            val safePkg = validatePackageName(packageName)
            val slotDir = slotDirectoryFor(safePkg, slotId)
            if (!slotDir.exists() || !slotDir.isDirectory) {
                throw IOException("Slot directory does not exist: ${slotDir.absolutePath}")
            }
            val usage = computeSlotUsage(safePkg, slotId, slotDir)
            if (syncToRepository) {
                sandboxAppRepository.updateTotalSize(safePkg, slotId, usage.totalBytes)
            }
            usage
        }
    }

    private fun prepareDefaultSubdirectories(slotDir: File) {
        File(slotDir, DIR_DATA).mkdirs()
        File(slotDir, DIR_CACHE).mkdirs()
        File(slotDir, DIR_SPLITS).mkdirs()
        File(slotDir, DIR_OBB).mkdirs()
    }

    private suspend fun copySlotContents(
        sourceDir: File,
        destDir: File,
        includeUserData: Boolean
    ) {
        val entries = sourceDir.listFiles().orEmpty()
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            if (!includeUserData && entry.name !in IMMUTABLE_SLOT_ENTRIES) {
                continue
            }
            val target = File(destDir, entry.name)
            if (entry.isDirectory) {
                if (!target.exists() && !target.mkdirs()) {
                    throw IOException("Could not create cloned directory: ${target.absolutePath}")
                }
                copyDirectoryRecursive(entry, target)
            } else if (entry.isFile) {
                copySingleFile(entry, target)
            }
        }
    }

    private suspend fun copyDirectoryRecursive(source: File, dest: File) {
        val children = source.listFiles().orEmpty()
        for (child in children) {
            currentCoroutineContext().ensureActive()
            val target = File(dest, child.name)
            if (child.isDirectory) {
                if (!target.exists() && !target.mkdirs()) {
                    throw IOException("Could not create directory: ${target.absolutePath}")
                }
                copyDirectoryRecursive(child, target)
            } else if (child.isFile) {
                copySingleFile(child, target)
            }
        }
    }

    private suspend fun copySingleFile(source: File, dest: File) {
        val shouldBeReadOnly = isImmutableApkOrChecksum(source) || isReadOnlyFile(source)
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
                runCatching { output.fd.sync() }
            }
        }

        if (shouldBeReadOnly) {
            applyReadOnlyPermissions(dest)
        }
    }

    private fun isImmutableApkOrChecksum(file: File): Boolean =
        file.name.endsWith(".apk", ignoreCase = true) ||
            file.name == ApkImporter.CHECKSUM_MANIFEST_NAME

    private fun isReadOnlyFile(file: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val posixNoWrite = runCatching {
                val perms = Files.getPosixFilePermissions(file.toPath())
                PosixFilePermission.OWNER_WRITE !in perms &&
                    PosixFilePermission.GROUP_WRITE !in perms &&
                    PosixFilePermission.OTHERS_WRITE !in perms
            }.getOrNull()
            if (posixNoWrite != null) return posixNoWrite
        }
        return !file.canWrite()
    }

    private fun applyReadOnlyPermissions(file: File) {
        file.setExecutable(false, false)
        file.setWritable(false, false)
        file.setReadable(true, false)
        file.setReadOnly()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.OTHERS_READ
                )
                Files.setPosixFilePermissions(file.toPath(), perms)
            }
        }
    }

    private fun computeSlotUsage(
        packageName: String,
        slotId: Int,
        slotDir: File
    ): SlotDiskUsage {
        var apkBytes = 0L
        var obbBytes = 0L
        var userDataBytes = 0L
        var fileCount = 0

        fun walk(dir: File, topLevelName: String?) {
            val children = dir.listFiles().orEmpty()
            for (child in children) {
                val bucket = topLevelName ?: child.name
                if (child.isDirectory) {
                    walk(child, bucket)
                } else if (child.isFile) {
                    val length = child.length().coerceAtLeast(0L)
                    fileCount++
                    when {
                        bucket == ApkImporter.BASE_APK_FILENAME || bucket == DIR_SPLITS -> apkBytes += length
                        bucket == DIR_OBB -> obbBytes += length
                        bucket == ApkImporter.CHECKSUM_MANIFEST_NAME -> apkBytes += length
                        else -> userDataBytes += length
                    }
                }
            }
        }

        walk(slotDir, null)

        return SlotDiskUsage(
            packageName = packageName,
            slotId = slotId,
            slotDirPath = slotDir.absolutePath,
            apkBytes = apkBytes,
            obbBytes = obbBytes,
            userDataBytes = userDataBytes,
            totalBytes = apkBytes + obbBytes + userDataBytes,
            fileCount = fileCount
        )
    }

    private fun rollbackClone(
        stagingDir: File,
        targetDir: File,
        backupDir: File?,
        committed: Boolean
    ) {
        if (stagingDir.exists()) {
            deleteDirectoryRecursively(stagingDir)
        }
        if (committed && targetDir.exists()) {
            deleteDirectoryRecursively(targetDir)
        }
        if (backupDir != null && backupDir.exists()) {
            if (!targetDir.exists()) {
                backupDir.renameTo(targetDir)
            } else {
                deleteDirectoryRecursively(backupDir)
            }
        }
    }

    private fun restoreResetEntries(
        movedEntries: List<Pair<File, File>>,
        resetBackupDir: File
    ) {
        for ((original, backup) in movedEntries.asReversed()) {
            if (backup.exists() && !original.exists()) {
                backup.renameTo(original)
            }
        }
        if (resetBackupDir.exists()) {
            deleteDirectoryRecursively(resetBackupDir)
        }
    }

    private fun cleanupPackageRootIfEmpty(pkgDir: File) {
        if (pkgDir.exists() && pkgDir.isDirectory && pkgDir.listFiles().isNullOrEmpty()) {
            pkgDir.delete()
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

    private fun validatePackageName(packageName: String): String {
        val trimmed = packageName.trim()
        require(trimmed.isNotEmpty() && !trimmed.contains("/") && !trimmed.contains("\\") && !trimmed.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return trimmed
    }

    companion object {
        private const val SLOT_PREFIX = "slot_"
        private const val DIR_DATA = "data"
        private const val DIR_CACHE = "cache"
        private const val DIR_SPLITS = "splits"
        private const val DIR_OBB = "obb"
        private const val COPY_BUFFER_BYTES = 64 * 1024

        private val IMMUTABLE_SLOT_ENTRIES = setOf(
            ApkImporter.BASE_APK_FILENAME,
            DIR_SPLITS,
            DIR_OBB,
            ApkImporter.CHECKSUM_MANIFEST_NAME
        )
    }
}
