package com.master.sandbox.domain.model

enum class ImportStage {
    PREPARING,
    COPYING_BASE_APK,
    COPYING_SPLIT_APKS,
    COPYING_OBB,
    VERIFYING_SHA256,
    REGISTERING_DB,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class ImportedFileKind {
    BASE_APK,
    SPLIT_APK,
    OBB
}

data class ImportOptions(
    val slotId: Int = 0,
    val adBlockEnabled: Boolean = true,
    val gmsBlockEnabled: Boolean = false,
    val offlineOnly: Boolean = false
) {
    init {
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
    }
}

data class ImportedFileRecord(
    val kind: ImportedFileKind,
    val sourcePath: String,
    val destinationPath: String,
    val sizeBytes: Long,
    val sha256: String,
    val readOnly: Boolean
)

sealed interface ImportProgress {
    val stage: ImportStage
    val percent: Int
    val bytesCopied: Long
    val totalBytes: Long
    val currentFile: String

    data class InProgress(
        override val stage: ImportStage,
        override val percent: Int,
        override val bytesCopied: Long,
        override val totalBytes: Long,
        override val currentFile: String
    ) : ImportProgress

    data class Completed(
        val sandboxApp: SandboxApp,
        val importedFiles: List<ImportedFileRecord>,
        val sandboxDir: String,
        override val bytesCopied: Long,
        override val totalBytes: Long,
        override val stage: ImportStage = ImportStage.COMPLETED,
        override val percent: Int = 100,
        override val currentFile: String = ""
    ) : ImportProgress

    data class Failed(
        val errorMessage: String,
        val cause: Throwable? = null,
        val rolledBack: Boolean = true,
        override val stage: ImportStage = ImportStage.FAILED,
        override val percent: Int = 0,
        override val bytesCopied: Long = 0L,
        override val totalBytes: Long = 0L,
        override val currentFile: String = ""
    ) : ImportProgress
}
