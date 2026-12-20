package com.master.sandbox.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SandboxAppDao {

    @Query("SELECT * FROM sandbox_apps ORDER BY lastLaunchedAt DESC, appName ASC")
    fun observeAllApps(): Flow<List<SandboxAppEntity>>

    @Query("SELECT * FROM sandbox_apps WHERE slotId = :slotId ORDER BY lastLaunchedAt DESC, appName ASC")
    fun observeAppsBySlot(slotId: Int): Flow<List<SandboxAppEntity>>

    @Query("SELECT * FROM sandbox_apps WHERE packageName = :packageName AND slotId = :slotId LIMIT 1")
    fun observeApp(packageName: String, slotId: Int): Flow<SandboxAppEntity?>

    @Query("SELECT COUNT(*) FROM sandbox_apps")
    fun observeAppCount(): Flow<Int>

    @Query(
        "SELECT * FROM sandbox_apps " +
            "WHERE appName LIKE '%' || :query || '%' OR packageName LIKE '%' || :query || '%' " +
            "ORDER BY lastLaunchedAt DESC, appName ASC"
    )
    fun searchApps(query: String): Flow<List<SandboxAppEntity>>

    @Query("SELECT * FROM sandbox_apps WHERE packageName = :packageName AND slotId = :slotId LIMIT 1")
    suspend fun getApp(packageName: String, slotId: Int): SandboxAppEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApp(entity: SandboxAppEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApps(entities: List<SandboxAppEntity>)

    @Update
    suspend fun updateApp(entity: SandboxAppEntity): Int

    @Query(
        "UPDATE sandbox_apps " +
            "SET adBlockEnabled = :adBlockEnabled, gmsBlockEnabled = :gmsBlockEnabled, offlineOnly = :offlineOnly " +
            "WHERE packageName = :packageName AND slotId = :slotId"
    )
    suspend fun updatePolicyFlags(
        packageName: String,
        slotId: Int,
        adBlockEnabled: Boolean,
        gmsBlockEnabled: Boolean,
        offlineOnly: Boolean
    ): Int

    @Query(
        "UPDATE sandbox_apps SET lastLaunchedAt = :launchedAt " +
            "WHERE packageName = :packageName AND slotId = :slotId"
    )
    suspend fun updateLastLaunchedAt(
        packageName: String,
        slotId: Int,
        launchedAt: Long
    ): Int

    @Query(
        "UPDATE sandbox_apps SET totalSizeBytes = :totalSizeBytes " +
            "WHERE packageName = :packageName AND slotId = :slotId"
    )
    suspend fun updateTotalSizeBytes(
        packageName: String,
        slotId: Int,
        totalSizeBytes: Long
    ): Int

    @Query("DELETE FROM sandbox_apps WHERE packageName = :packageName AND slotId = :slotId")
    suspend fun deleteApp(packageName: String, slotId: Int): Int

    @Query("DELETE FROM sandbox_apps WHERE slotId = :slotId")
    suspend fun deleteAppsBySlot(slotId: Int): Int

    @Query("DELETE FROM sandbox_apps")
    suspend fun clearAllApps()
}
