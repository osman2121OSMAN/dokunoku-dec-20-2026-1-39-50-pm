package com.master.sandbox.domain.model

data class SlotDiskUsage(
    val packageName: String,
    val slotId: Int,
    val slotDirPath: String,
    val apkBytes: Long,
    val obbBytes: Long,
    val userDataBytes: Long,
    val totalBytes: Long,
    val fileCount: Int
)
