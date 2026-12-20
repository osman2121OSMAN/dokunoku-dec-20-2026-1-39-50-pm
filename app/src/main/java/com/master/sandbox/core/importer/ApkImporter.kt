package com.master.sandbox.core.importer

import android.content.Context
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.ImportOptions
import com.master.sandbox.domain.model.ImportProgress
import com.master.sandbox.domain.model.ImportStage
import com.master.sandbox.domain.model.ImportedFileKind
import com.master.sandbox.domain.model.ImportedFileRecord
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.domain.model.ScannedAppInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

class ApkImporter(
    private val context: Context,
    private val sandboxAppRepository: SandboxAppRepository,
    private val copyDelayPerChunkMs: Long = 0L
) {

    private data class PlannedCopy(
        val kind: ImportedFileKind,
        val sourceFile: File,
        val relativeDestPath: String,
        val markReadOnly: Boolean
    )

    private val sandboxRootDir: File
        get() = File(context.filesDir, SANDBOX_ROOT_DIR_NAME)

    fun slotDirectoryFor(packageName: String, slotId: Int): File {
        val safePkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0" }
        return File(File(sandboxRootDir, safePkg), "slot_$slotId")
    }

    fun importApp(
        appInfo: ScannedAppInfo,
        options: ImportOptions = ImportOptions()
    ): Flow<ImportProgress> = flow {
        val safePkg = validatePackageName(appInfo.packageName)
        val packageRootDir = File(sandboxRootDir, safePkg)
        val finalSlotDir = File(packageRootDir, "slot_${options.slotId}")
        val stagingDir = File(packageRootDir, ".staging_slot_${options.slotId}_${System.nanoTime()}")
        var backupDir: File? = null
        var committedToFinalDir = false

        try {
            emit(
                ImportProgress.InProgress(
                    stage = ImportStage.PREPARING,
                    percent = 0,
                    bytesCopied = 0L,
                    totalBytes = 0L,
                    currentFile = appInfo.appName
                )
            )
            currentCoroutineContext().ensureActive()

            val plannedCopies = buildCopyPlan(appInfo)
            val totalBytes = plannedCopies.sumOf { it.sourceFile.length().coerceAtLeast(0L) }
                .coerceAtLeast(1L)

            if (!packageRootDir.exists() && !packageRootDir.mkdirs()) {
                throw IOException("Could not create package sandbox directory: ${packageRootDir.absolutePath}")
            }
            if (!stagingDir.mkdirs()) {
                throw IOException("Could not create staging slot directory: ${stagingDir.absolutePath}")
            }

            File(stagingDir, "data").mkdirs()
            File(stagingDir, "cache").mkdirs()

            var cumulativeCopied = 0L
            val copiedRecords = mutableListOf<Pair<PlannedCopy, String>>()

            for (item in plannedCopies) {
                currentCoroutineContext().ensureActive()
                val stage = when (item.kind) {
                    ImportedFileKind.BASE_APK -> ImportStage.COPYING_BASE_APK
                    ImportedFileKind.SPLIT_APK -> ImportStage.COPYING_SPLIT_APKS
                    ImportedFileKind.OBB -> ImportStage.COPYING_OBB
                }
                val destFile = File(stagingDir, item.relativeDestPath)
                destFile.parentFile?.mkdirs()

                val sourceSha256 = copyAndHashFile(
                    source = item.sourceFile,
                    dest = destFile,
                    stage = stage,
                    cumulativeBytesBeforeFile = cumulativeCopied,
                    totalBytes = totalBytes,
                    onProgress = { progress -> emit(progress) }
                )

                cumulativeCopied += item.sourceFile.length().coerceAtLeast(0L)

                if (item.markReadOnly) {
                    applyAndroid14ReadOnlyPermissions(destFile)
                }

                copiedRecords.add(item to sourceSha256)
            }

            // Verify every copied file on disk via independent SHA-256 read-back
            val importedFiles = mutableListOf<ImportedFileRecord>()
            val checksumManifestLines = mutableListOf<String>()

            for ((index, pair) in copiedRecords.withIndex()) {
                currentCoroutineContext().ensureActive()
                val (plan, expectedSha256) = pair
                val stagedFile = File(stagingDir, plan.relativeDestPath)

                val verifyPercent = 85 + (((index + 1) * 10) / copiedRecords.size.coerceAtLeast(1))
                emit(
                    ImportProgress.InProgress(
                        stage = ImportStage.VERIFYING_SHA256,
                        percent = verifyPercent.coerceIn(85, 95),
                        bytesCopied = cumulativeCopied,
                        totalBytes = totalBytes,
                        currentFile = stagedFile.name
                    )
                )

                val actualSha256 = computeFileSha256(stagedFile)
                if (!actualSha256.equals(expectedSha256, ignoreCase = false)) {
                    throw IOException(
                        "SHA-256 mismatch for ${plan.relativeDestPath}: expected=$expectedSha256 actual=$actualSha256"
                    )
                }

                val finalFilePath = File(finalSlotDir, plan.relativeDestPath).absolutePath
                val isReadOnly = isFileReadOnly(stagedFile)
                if (plan.markReadOnly && !isReadOnly) {
                    throw IOException("Failed to enforce read-only mode on ${stagedFile.name}")
                }

                importedFiles.add(
                    ImportedFileRecord(
                        kind = plan.kind,
                        sourcePath = plan.sourceFile.absolutePath,
                        destinationPath = finalFilePath,
                        sizeBytes = stagedFile.length(),
                        sha256 = actualSha256,
                        readOnly = isReadOnly
                    )
                )
                checksumManifestLines.add("$actualSha256  ${plan.relativeDestPath}")
            }

            val checksumFile = File(stagingDir, CHECKSUM_MANIFEST_NAME)
            checksumFile.writeText(checksumManifestLines.joinToString("\n") + "\n")
            checksumFile.setReadOnly()

            currentCoroutineContext().ensureActive()
            emit(
                ImportProgress.InProgress(
                    stage = ImportStage.REGISTERING_DB,
                    percent = 97,
                    bytesCopied = cumulativeCopied,
                    totalBytes = totalBytes,
                    currentFile = finalSlotDir.name
                )
            )

            // Atomic slot promotion with backup rollback safety
            if (finalSlotDir.exists()) {
                val backup = File(packageRootDir, ".backup_slot_${options.slotId}_${System.nanoTime()}")
                if (!finalSlotDir.renameTo(backup)) {
                    throw IOException("Could not prepare existing slot ${options.slotId} for atomic swap")
                }
                backupDir = backup
            }

            if (!stagingDir.renameTo(finalSlotDir)) {
                throw IOException("Could not promote staging directory to ${finalSlotDir.absolutePath}")
            }
            committedToFinalDir = true

            val sandboxApp = SandboxApp(
                packageName = safePkg,
                appName = appInfo.appName,
                versionName = appInfo.versionName,
                sandboxDir = finalSlotDir.absolutePath,
                iconPath = appInfo.iconCachePath,
                totalSizeBytes = cumulativeCopied,
                slotId = options.slotId,
                adBlockEnabled = options.adBlockEnabled,
                gmsBlockEnabled = options.gmsBlockEnabled,
                offlineOnly = options.offlineOnly,
                lastLaunchedAt = 0L
            )

            sandboxAppRepository.saveApp(sandboxApp)

            // Clean old backup only after DB transaction succeeds
            backupDir?.let { deleteDirectoryRecursively(it) }
            backupDir = null

            emit(
                ImportProgress.Completed(
                    sandboxApp = sandboxApp,
                    importedFiles = importedFiles,
                    sandboxDir = finalSlotDir.absolutePath,
                    bytesCopied = cumulativeCopied,
                    totalBytes = cumulativeCopied
                )
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                rollbackDirectories(
                    stagingDir = stagingDir,
                    finalSlotDir = finalSlotDir,
                    backupDir = backupDir,
                    committedToFinalDir = committedToFinalDir
                )
            }
            throw cancel
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                rollbackDirectories(
                    stagingDir = stagingDir,
                    finalSlotDir = finalSlotDir,
                    backupDir = backupDir,
                    committedToFinalDir = committedToFinalDir
                )
            }
            emit(
                ImportProgress.Failed(
                    errorMessage = t.message ?: "APK import failed",
                    cause = t,
                    rolledBack = true
                )
            )
        }
    }.flowOn(Dispatchers.IO)

    suspend fun deleteSlot(packageName: String, slotId: Int): Boolean = withContext(Dispatchers.IO) {
        val slotDir = slotDirectoryFor(packageName, slotId)
        val deletedFiles = if (slotDir.exists()) deleteDirectoryRecursively(slotDir) else true
        val deletedDb = sandboxAppRepository.deleteApp(packageName, slotId)
        deletedFiles || deletedDb
    }

    private fun buildCopyPlan(appInfo: ScannedAppInfo): List<PlannedCopy> {
        val basePath = appInfo.baseApkPath
        if (basePath.isBlank()) {
            throw IOException("Base APK path is empty for ${appInfo.packageName}")
        }
        val baseFile = File(basePath)
        if (!baseFile.exists() || !baseFile.isFile || !baseFile.canRead()) {
            throw IOException("Base APK is not readable: $basePath")
        }

        val plans = mutableListOf<PlannedCopy>()
        plans.add(
            PlannedCopy(
                kind = ImportedFileKind.BASE_APK,
                sourceFile = baseFile,
                relativeDestPath = BASE_APK_FILENAME,
                markReadOnly = true
            )
        )

        appInfo.splitApkPaths.forEachIndexed { index, splitPath ->
            val splitFile = File(splitPath)
            if (!splitFile.exists() || !splitFile.isFile || !splitFile.canRead()) {
                throw IOException("Split APK is not readable: $splitPath")
            }
            val safeName = sanitizeFileName(splitFile.name, fallback = "split_$index.apk")
            plans.add(
                PlannedCopy(
                    kind = ImportedFileKind.SPLIT_APK,
                    sourceFile = splitFile,
                    relativeDestPath = "splits/$safeName",
                    markReadOnly = true
                )
            )
        }

        // Only copy accessible OBB files (Scoped Storage may restrict some OBB dirs on Android 11+)
        appInfo.obbPaths.forEachIndexed { index, obbPath ->
            val obbFile = File(obbPath)
            if (obbFile.exists() && obbFile.isFile && obbFile.canRead()) {
                val safeName = sanitizeFileName(obbFile.name, fallback = "asset_$index.obb")
                plans.add(
                    PlannedCopy(
                        kind = ImportedFileKind.OBB,
                        sourceFile = obbFile,
                        relativeDestPath = "obb/$safeName",
                        markReadOnly = false
                    )
                )
            }
        }

        return plans
    }

    private suspend fun copyAndHashFile(
        source: File,
        dest: File,
        stage: ImportStage,
        cumulativeBytesBeforeFile: Long,
        totalBytes: Long,
        onProgress: suspend (ImportProgress.InProgress) -> Unit
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var fileBytesCopied = 0L
        var lastReportedPercent = -1

        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break

                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    fileBytesCopied += read

                    val globalCopied = cumulativeBytesBeforeFile + fileBytesCopied
                    // Scale copy stage across 0..85% leaving 85..100% for SHA-256 verification & DB commit
                    val percent = ((globalCopied * 85L) / totalBytes).toInt().coerceIn(0, 85)
                    if (percent != lastReportedPercent) {
                        lastReportedPercent = percent
                        onProgress(
                            ImportProgress.InProgress(
                                stage = stage,
                                percent = percent,
                                bytesCopied = globalCopied,
                                totalBytes = totalBytes,
                                currentFile = source.name
                            )
                        )
                    }

                    if (copyDelayPerChunkMs > 0L) {
                        kotlinx.coroutines.delay(copyDelayPerChunkMs)
                    }
                }
                output.flush()
                runCatching { output.fd.sync() }
            }
        }

        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }

    private suspend fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }

    private fun applyAndroid14ReadOnlyPermissions(file: File) {
        file.setExecutable(false, false)
        file.setWritable(false, false)
        file.setReadable(true, false)
        file.setReadOnly()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            runCatching {
                val perms = java.util.EnumSet.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                    java.nio.file.attribute.PosixFilePermission.OTHERS_READ
                )
                java.nio.file.Files.setPosixFilePermissions(file.toPath(), perms)
            }
        }
    }

    private fun isFileReadOnly(file: File): Boolean {
        if (!file.canRead()) return false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val posixNoWrite = runCatching {
                val perms = java.nio.file.Files.getPosixFilePermissions(file.toPath())
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE !in perms &&
                    java.nio.file.attribute.PosixFilePermission.GROUP_WRITE !in perms &&
                    java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE !in perms
            }.getOrNull()
            if (posixNoWrite != null) return posixNoWrite
        }
        return !file.canWrite()
    }

    private fun rollbackDirectories(
        stagingDir: File,
        finalSlotDir: File,
        backupDir: File?,
        committedToFinalDir: Boolean
    ) {
        if (stagingDir.exists()) {
            deleteDirectoryRecursively(stagingDir)
        }
        if (committedToFinalDir && finalSlotDir.exists()) {
            deleteDirectoryRecursively(finalSlotDir)
        }
        if (backupDir != null && backupDir.exists()) {
            if (!finalSlotDir.exists()) {
                backupDir.renameTo(finalSlotDir)
            } else {
                deleteDirectoryRecursively(backupDir)
            }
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
                    // Restore owner write permission so read-only APKs always unlink cleanly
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

    private fun sanitizeFileName(name: String, fallback: String): String {
        val clean = name.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('.')
        return clean.ifEmpty { fallback }
    }

    companion object {
        const val SANDBOX_ROOT_DIR_NAME = "sandbox"
        const val BASE_APK_FILENAME = "base.apk"
        const val CHECKSUM_MANIFEST_NAME = "checksums.sha256"
        private const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
