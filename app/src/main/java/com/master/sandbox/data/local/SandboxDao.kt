package com.master.sandbox.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SandboxDao {

    @Query("SELECT * FROM sandbox_logs ORDER BY createdAtMs DESC, id DESC")
    fun observeAllLogs(): Flow<List<SandboxLogEntity>>

    @Query("SELECT COUNT(*) FROM sandbox_logs")
    fun observeLogCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(entity: SandboxLogEntity): Long

    @Query("DELETE FROM sandbox_logs WHERE id = :id")
    suspend fun deleteLogById(id: Long)

    @Query("DELETE FROM sandbox_logs")
    suspend fun clearAllLogs()

    @Query("SELECT * FROM native_benchmarks ORDER BY createdAtMs DESC, id DESC LIMIT 30")
    fun observeRecentBenchmarks(): Flow<List<NativeBenchmarkEntity>>

    @Query("SELECT COUNT(*) FROM native_benchmarks")
    fun observeBenchmarkCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBenchmark(entity: NativeBenchmarkEntity): Long

    @Query("DELETE FROM native_benchmarks")
    suspend fun clearAllBenchmarks()
}
