package com.master.sandbox.domain.model

enum class LogSeverity {
    INFO,
    PASS,
    WARN,
    ERROR;

    companion object {
        fun fromString(raw: String): LogSeverity =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: INFO
    }
}

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM;

    companion object {
        fun fromString(raw: String?): ThemeMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DARK
    }
}

data class RuntimeSnapshot(
    val nativeLoaded: Boolean,
    val engineVersion: String,
    val abi: String,
    val architecture: String,
    val cppStandard: String,
    val compiler: String,
    val kernelRelease: String,
    val pointerBits: Int,
    val pageSizeBytes: Long,
    val page16KbAligned: Boolean,
    val cpuCores: Int,
    val neonSupported: Boolean,
    val androidApiLevel: Int,
    val processId: Int,
    val rssMemoryKb: Long,
    val errorMessage: String? = null
)

data class NativeSelfCheckItem(
    val id: String,
    val label: String,
    val passed: Boolean,
    val detail: String
)

data class DigestResult(
    val inputPayload: String,
    val hexDigest: String,
    val inputBytes: Int,
    val elapsedNs: Long
)

data class BenchmarkResult(
    val iterations: Int,
    val elapsedNs: Long,
    val throughputMops: Double,
    val checksumHex: String,
    val abi: String
)

data class SandboxLogRecord(
    val id: Long,
    val category: String,
    val title: String,
    val detail: String,
    val severity: LogSeverity,
    val nativeElapsedUs: Long,
    val createdAtMs: Long
)

data class NativeBenchmarkRecord(
    val id: Long,
    val operation: String,
    val iterations: Int,
    val durationNs: Long,
    val throughputMops: Double,
    val checksumHex: String,
    val abi: String,
    val createdAtMs: Long
)

data class SandboxApp(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val sandboxDir: String,
    val iconPath: String? = null,
    val totalSizeBytes: Long = 0L,
    val slotId: Int = 0,
    val adBlockEnabled: Boolean = true,
    val gmsBlockEnabled: Boolean = false,
    val offlineOnly: Boolean = false,
    val lastLaunchedAt: Long = 0L
)

data class ArchitectureLayer(
    val title: String,
    val packageName: String,
    val techStack: String,
    val description: String
)
