package com.master.sandbox.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sandbox_logs",
    indices = [
        Index(value = ["createdAtMs"]),
        Index(value = ["severity"])
    ]
)
data class SandboxLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val category: String,
    val title: String,
    val detail: String,
    val severity: String,
    val nativeElapsedUs: Long,
    val createdAtMs: Long
)

@Entity(
    tableName = "native_benchmarks",
    indices = [Index(value = ["createdAtMs"])]
)
data class NativeBenchmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val operation: String,
    val iterations: Int,
    val durationNs: Long,
    val throughputMops: Double,
    val checksumHex: String,
    val abi: String,
    val createdAtMs: Long
)

@Entity(
    tableName = "sandbox_apps",
    primaryKeys = ["packageName", "slotId"],
    indices = [
        Index(value = ["slotId"]),
        Index(value = ["lastLaunchedAt"])
    ]
)
data class SandboxAppEntity(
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
