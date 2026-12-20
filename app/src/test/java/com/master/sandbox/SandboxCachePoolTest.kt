package com.master.sandbox

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.performance.CachedSoLibMeta
import com.master.sandbox.core.performance.DexMetadataEntry
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.performance.SoMetadataEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxCachePoolTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun lruCacheEnforcesByteLimitsTracksHitMissAndSupportsInvalidation() {
        // Small deterministic byte limits to verify LRU eviction cleanly
        // Each 16x16 ARGB_8888 bitmap uses 1024 bytes -> limit 2500 bytes holds max 2 icons
        val pool = SandboxCachePool(
            context = context,
            maxIconBytesOverride = 2_500,
            maxDexMetaBytesOverride = 2_048,
            maxSoMetaBytesOverride = 2_048
        )

        val bmp1 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val bmp2 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val bmp3 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

        pool.putIconBitmap("pkg1", bmp1)
        pool.putIconBitmap("pkg2", bmp2)
        // Touch pkg1 so pkg2 becomes least recently used
        assertNotNull(pool.getIconBitmap("pkg1"))
        // Adding pkg3 must evict pkg2 while keeping pkg1 and pkg3
        pool.putIconBitmap("pkg3", bmp3)

        assertNotNull(pool.getIconBitmap("pkg1"))
        assertNull(pool.getIconBitmap("pkg2"))
        assertNotNull(pool.getIconBitmap("pkg3"))

        // DEX metadata put/hit/miss & slot invalidation
        pool.putDexMetadata(
            DexMetadataEntry(
                packageName = "com.fast.game",
                slotId = 0,
                dexCount = 3,
                apkPaths = listOf("/sandbox/com.fast.game/slot_0/base.apk"),
                totalDexBytes = 4_000_000L,
                latestModifiedMs = 100L
            )
        )
        assertNotNull(pool.getDexMetadata("com.fast.game", 0))
        assertNull(pool.getDexMetadata("com.fast.game", 1))

        // SO metadata put/hit & slot invalidation
        pool.putSoMetadata(
            SoMetadataEntry(
                packageName = "com.fast.game",
                slotId = 0,
                selectedAbi = "arm64-v8a",
                all16KbAligned = true,
                libraries = listOf(
                    CachedSoLibMeta("libengine.so", "arm64-v8a", "/sandbox/libengine.so", 512_000L, true)
                )
            )
        )
        assertNotNull(pool.getSoMetadata("com.fast.game", 0))

        val statsBeforeInvalidate = pool.getStats()
        assertEquals(3L, statsBeforeInvalidate.icons.hits)
        assertEquals(1L, statsBeforeInvalidate.icons.misses)
        assertEquals(1L, statsBeforeInvalidate.icons.evictions)
        assertEquals(0.75, statsBeforeInvalidate.icons.hitRatio, 0.001)
        assertEquals(1L, statsBeforeInvalidate.dexMetadata.hits)
        assertEquals(1L, statsBeforeInvalidate.dexMetadata.misses)
        assertEquals(1L, statsBeforeInvalidate.soMetadata.hits)
        assertTrue(statsBeforeInvalidate.overallHitRatio > 0.6)

        // Slot invalidation clears both DEX & SO entries for that slot cleanly
        pool.invalidateSlot("com.fast.game", 0)
        assertNull(pool.getDexMetadata("com.fast.game", 0))
        assertNull(pool.getSoMetadata("com.fast.game", 0))

        // Clear removes remaining icons cleanly
        pool.clearAll()
        assertEquals(0L, pool.getStats().totalCurrentBytes)
    }

    @Test
    fun trimMemoryReducesOrClearsCacheOnPressure() {
        val pool = SandboxCachePool(context)
        val icon = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        pool.putIconBitmap("heavy_icon", icon)
        assertTrue(pool.getStats().icons.currentBytes > 0L)

        @Suppress("DEPRECATION")
        pool.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertEquals(0, pool.getStats().icons.entryCount)
        assertEquals(0L, pool.getStats().icons.currentBytes)
    }
}
