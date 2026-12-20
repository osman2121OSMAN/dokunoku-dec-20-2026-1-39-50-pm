package com.master.sandbox.core.performance

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import java.util.concurrent.atomic.AtomicLong

data class DexMetadataEntry(
    val packageName: String,
    val slotId: Int,
    val dexCount: Int,
    val apkPaths: List<String>,
    val totalDexBytes: Long,
    val latestModifiedMs: Long,
    val cachedAtMs: Long = System.currentTimeMillis()
) {
    val estimatedMemoryBytes: Int
        get() = (128 + apkPaths.sumOf { it.length * 2 + 16 }).coerceAtLeast(128)
}

data class CachedSoLibMeta(
    val libraryName: String,
    val abi: String,
    val filePath: String,
    val sizeBytes: Long,
    val is16KbAligned: Boolean
) {
    val estimatedMemoryBytes: Int
        get() = (64 + libraryName.length * 2 + abi.length * 2 + filePath.length * 2).coerceAtLeast(64)
}

data class SoMetadataEntry(
    val packageName: String,
    val slotId: Int,
    val selectedAbi: String?,
    val all16KbAligned: Boolean,
    val libraries: List<CachedSoLibMeta>,
    val cachedAtMs: Long = System.currentTimeMillis()
) {
    val estimatedMemoryBytes: Int
        get() = (128 + libraries.sumOf { it.estimatedMemoryBytes }).coerceAtLeast(128)
}

data class CachePartitionStats(
    val name: String,
    val entryCount: Int,
    val currentBytes: Long,
    val maxBytes: Long,
    val hits: Long,
    val misses: Long,
    val evictions: Long
) {
    val hitRatio: Double
        get() {
            val total = hits + misses
            return if (total == 0L) 0.0 else hits.toDouble() / total.toDouble()
        }
}

data class SandboxCacheStats(
    val hardwareProfile: String,
    val totalDeviceRamMb: Long,
    val highMemoryTier: Boolean,
    val dexMetadata: CachePartitionStats,
    val soMetadata: CachePartitionStats,
    val icons: CachePartitionStats
) {
    val totalHits: Long
        get() = dexMetadata.hits + soMetadata.hits + icons.hits

    val totalMisses: Long
        get() = dexMetadata.misses + soMetadata.misses + icons.misses

    val overallHitRatio: Double
        get() {
            val total = totalHits + totalMisses
            return if (total == 0L) 0.0 else totalHits.toDouble() / total.toDouble()
        }

    val totalCurrentBytes: Long
        get() = dexMetadata.currentBytes + soMetadata.currentBytes + icons.currentBytes

    val totalMaxBytes: Long
        get() = dexMetadata.maxBytes + soMetadata.maxBytes + icons.maxBytes
}

data class HardwareMemoryBudget(
    val profileLabel: String,
    val totalRamMb: Long,
    val isHighRamTier: Boolean,
    val iconCacheMaxBytes: Int,
    val dexMetaMaxBytes: Int,
    val soMetaMaxBytes: Int
)

class SandboxCachePool(
    context: Context,
    maxIconBytesOverride: Int? = null,
    maxDexMetaBytesOverride: Int? = null,
    maxSoMetaBytesOverride: Int? = null
) {

    val hardwareBudget: HardwareMemoryBudget = detectHardwareMemoryBudget(
        context = context,
        maxIconBytesOverride = maxIconBytesOverride,
        maxDexMetaBytesOverride = maxDexMetaBytesOverride,
        maxSoMetaBytesOverride = maxSoMetaBytesOverride
    )

    private val dexHits = AtomicLong(0L)
    private val dexMisses = AtomicLong(0L)
    private val dexEvictions = AtomicLong(0L)

    private val soHits = AtomicLong(0L)
    private val soMisses = AtomicLong(0L)
    private val soEvictions = AtomicLong(0L)

    private val iconHits = AtomicLong(0L)
    private val iconMisses = AtomicLong(0L)
    private val iconEvictions = AtomicLong(0L)

    private val dexCache = object : LruCache<String, DexMetadataEntry>(hardwareBudget.dexMetaMaxBytes) {
        override fun sizeOf(key: String, value: DexMetadataEntry): Int = value.estimatedMemoryBytes
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: DexMetadataEntry, newValue: DexMetadataEntry?) {
            if (evicted) dexEvictions.incrementAndGet()
        }
    }

    private val soCache = object : LruCache<String, SoMetadataEntry>(hardwareBudget.soMetaMaxBytes) {
        override fun sizeOf(key: String, value: SoMetadataEntry): Int = value.estimatedMemoryBytes
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: SoMetadataEntry, newValue: SoMetadataEntry?) {
            if (evicted) soEvictions.incrementAndGet()
        }
    }

    private val iconCache = object : LruCache<String, Bitmap>(hardwareBudget.iconCacheMaxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (evicted) iconEvictions.incrementAndGet()
        }
    }

    fun putDexMetadata(entry: DexMetadataEntry) {
        val key = slotKey(entry.packageName, entry.slotId)
        dexCache.put(key, entry)
    }

    fun getDexMetadata(packageName: String, slotId: Int): DexMetadataEntry? {
        val key = slotKey(packageName, slotId)
        val hit = dexCache.get(key)
        if (hit != null) {
            dexHits.incrementAndGet()
        } else {
            dexMisses.incrementAndGet()
        }
        return hit
    }

    fun putSoMetadata(entry: SoMetadataEntry) {
        val key = slotKey(entry.packageName, entry.slotId)
        soCache.put(key, entry)
    }

    fun getSoMetadata(packageName: String, slotId: Int): SoMetadataEntry? {
        val key = slotKey(packageName, slotId)
        val hit = soCache.get(key)
        if (hit != null) {
            soHits.incrementAndGet()
        } else {
            soMisses.incrementAndGet()
        }
        return hit
    }

    fun putIconBitmap(key: String, bitmap: Bitmap) {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty() || bitmap.isRecycled) return
        iconCache.put(cleanKey, bitmap)
    }

    fun getIconBitmap(key: String): Bitmap? {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty()) {
            iconMisses.incrementAndGet()
            return null
        }
        val bitmap = iconCache.get(cleanKey)
        if (bitmap != null && !bitmap.isRecycled) {
            iconHits.incrementAndGet()
            return bitmap
        }
        if (bitmap != null && bitmap.isRecycled) {
            iconCache.remove(cleanKey)
        }
        iconMisses.incrementAndGet()
        return null
    }

    fun invalidateSlot(packageName: String, slotId: Int) {
        val key = slotKey(packageName, slotId)
        dexCache.remove(key)
        soCache.remove(key)
    }

    fun invalidateIcon(key: String) {
        val cleanKey = key.trim()
        if (cleanKey.isNotEmpty()) {
            iconCache.remove(cleanKey)
        }
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                clearIcons()
                dexCache.trimToSize(hardwareBudget.dexMetaMaxBytes / 2)
                soCache.trimToSize(hardwareBudget.soMetaMaxBytes / 2)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                iconCache.trimToSize(hardwareBudget.iconCacheMaxBytes / 2)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                iconCache.trimToSize((hardwareBudget.iconCacheMaxBytes * 3) / 4)
            }
        }
    }

    fun clearIcons() {
        iconCache.evictAll()
    }

    fun clearAll() {
        dexCache.evictAll()
        soCache.evictAll()
        iconCache.evictAll()
    }

    fun resetMetrics() {
        dexHits.set(0L)
        dexMisses.set(0L)
        dexEvictions.set(0L)
        soHits.set(0L)
        soMisses.set(0L)
        soEvictions.set(0L)
        iconHits.set(0L)
        iconMisses.set(0L)
        iconEvictions.set(0L)
    }

    fun getStats(): SandboxCacheStats {
        return SandboxCacheStats(
            hardwareProfile = hardwareBudget.profileLabel,
            totalDeviceRamMb = hardwareBudget.totalRamMb,
            highMemoryTier = hardwareBudget.isHighRamTier,
            dexMetadata = CachePartitionStats(
                name = "dex_metadata",
                entryCount = dexCache.snapshot().size,
                currentBytes = dexCache.size().toLong(),
                maxBytes = dexCache.maxSize().toLong(),
                hits = dexHits.get(),
                misses = dexMisses.get(),
                evictions = dexEvictions.get()
            ),
            soMetadata = CachePartitionStats(
                name = "so_metadata",
                entryCount = soCache.snapshot().size,
                currentBytes = soCache.size().toLong(),
                maxBytes = soCache.maxSize().toLong(),
                hits = soHits.get(),
                misses = soMisses.get(),
                evictions = soEvictions.get()
            ),
            icons = CachePartitionStats(
                name = "icons",
                entryCount = iconCache.snapshot().size,
                currentBytes = iconCache.size().toLong(),
                maxBytes = iconCache.maxSize().toLong(),
                hits = iconHits.get(),
                misses = iconMisses.get(),
                evictions = iconEvictions.get()
            )
        )
    }

    private fun slotKey(packageName: String, slotId: Int): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return "$clean#$slotId"
    }

    companion object {
        private const val HIGH_RAM_THRESHOLD_MB = 8_192L
        private const val FLAGSHIP_ICON_BUDGET_BYTES = 48 * 1024 * 1024 // 48 MB on >= 8 GB RAM (Snapdragon 8 Elite tier)
        private const val STANDARD_ICON_BUDGET_BYTES = 16 * 1024 * 1024 // 16 MB standard tier
        private const val FLAGSHIP_META_BUDGET_BYTES = 8 * 1024 * 1024  // 8 MB metadata
        private const val STANDARD_META_BUDGET_BYTES = 2 * 1024 * 1024  // 2 MB metadata

        fun detectHardwareMemoryBudget(
            context: Context,
            maxIconBytesOverride: Int? = null,
            maxDexMetaBytesOverride: Int? = null,
            maxSoMetaBytesOverride: Int? = null
        ): HardwareMemoryBudget {
            val totalRamMb = readDeviceTotalRamMb(context)
            val heapMaxBytes = Runtime.getRuntime().maxMemory().coerceAtLeast(16L * 1024L * 1024L)
            val isHighRam = totalRamMb >= HIGH_RAM_THRESHOLD_MB
            val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MODEL.orEmpty()
            } else {
                ""
            }
            val isSnapdragon8Elite = socModel.contains("SM8750", ignoreCase = true) ||
                socModel.contains("Elite", ignoreCase = true) ||
                totalRamMb >= 11_000L

            val profileLabel = when {
                isSnapdragon8Elite -> "Flagship High-RAM / Snapdragon 8 Elite Tier (${totalRamMb} MB)"
                isHighRam -> "High-RAM ARM64 Tier (${totalRamMb} MB)"
                else -> "Balanced ARM64 Tier (${totalRamMb} MB)"
            }

            // Cap automatic icon cache safely within a fraction of available JVM heap
            val safeHeapCap = (heapMaxBytes / 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                .coerceAtLeast(4 * 1024 * 1024)
            val defaultIconBudget = (if (isHighRam) FLAGSHIP_ICON_BUDGET_BYTES else STANDARD_ICON_BUDGET_BYTES)
                .coerceAtMost(safeHeapCap)
            val defaultMetaBudget = if (isHighRam) FLAGSHIP_META_BUDGET_BYTES else STANDARD_META_BUDGET_BYTES

            return HardwareMemoryBudget(
                profileLabel = profileLabel,
                totalRamMb = totalRamMb,
                isHighRamTier = isHighRam,
                iconCacheMaxBytes = (maxIconBytesOverride ?: defaultIconBudget).coerceAtLeast(1024),
                dexMetaMaxBytes = (maxDexMetaBytesOverride ?: defaultMetaBudget).coerceAtLeast(1024),
                soMetaMaxBytes = (maxSoMetaBytesOverride ?: defaultMetaBudget).coerceAtLeast(1024)
            )
        }

        private fun readDeviceTotalRamMb(context: Context): Long {
            return runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(memInfo)
                (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(512L)
            }.getOrDefault(4096L)
        }
    }
}
