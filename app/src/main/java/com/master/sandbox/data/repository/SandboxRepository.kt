package com.master.sandbox.data.repository

import com.master.sandbox.core.jni.NativeSandboxBridge
import com.master.sandbox.data.local.NativeBenchmarkEntity
import com.master.sandbox.data.local.SandboxDao
import com.master.sandbox.data.local.SandboxLogEntity
import com.master.sandbox.domain.model.BenchmarkResult
import com.master.sandbox.domain.model.DigestResult
import com.master.sandbox.domain.model.LogSeverity
import com.master.sandbox.domain.model.NativeBenchmarkRecord
import com.master.sandbox.domain.model.NativeSelfCheckItem
import com.master.sandbox.domain.model.RuntimeSnapshot
import com.master.sandbox.domain.model.SandboxLogRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SandboxRepository(
    private val dao: SandboxDao,
    private val nativeBridge: NativeSandboxBridge
) {

    val logsFlow: Flow<List<SandboxLogRecord>> =
        dao.observeAllLogs().map { list ->
            list.map { it.toDomain() }
        }

    val logCountFlow: Flow<Int> = dao.observeLogCount()

    val benchmarksFlow: Flow<List<NativeBenchmarkRecord>> =
        dao.observeRecentBenchmarks().map { list ->
            list.map { it.toDomain() }
        }

    val benchmarkCountFlow: Flow<Int> = dao.observeBenchmarkCount()

    suspend fun collectRuntimeSnapshot(): RuntimeSnapshot = withContext(Dispatchers.Default) {
        nativeBridge.getRuntimeSnapshot()
    }

    suspend fun executeSelfChecksAndLog(): Result<List<NativeSelfCheckItem>> =
        withContext(Dispatchers.Default) {
            val startNs = System.nanoTime()
            val result = nativeBridge.runSelfChecks()
            val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)

            result.onSuccess { checks ->
                val passedCount = checks.count { it.passed }
                val totalCount = checks.size
                val severity = if (passedCount == totalCount) LogSeverity.PASS else LogSeverity.WARN
                dao.insertLog(
                    SandboxLogEntity(
                        category = "SELF_CHECK",
                        title = "Native Self-Check: $passedCount/$totalCount passed",
                        detail = checks.joinToString(separator = " · ") {
                            "${it.label}=${if (it.passed) "OK" else "FAIL"}"
                        },
                        severity = severity.name,
                        nativeElapsedUs = elapsedUs,
                        createdAtMs = System.currentTimeMillis()
                    )
                )
            }.onFailure { error ->
                dao.insertLog(
                    SandboxLogEntity(
                        category = "SELF_CHECK",
                        title = "Native Self-Check unavailable",
                        detail = error.message ?: "Native library could not execute checks",
                        severity = LogSeverity.ERROR.name,
                        nativeElapsedUs = elapsedUs,
                        createdAtMs = System.currentTimeMillis()
                    )
                )
            }
            result
        }

    suspend fun computeDigest(payload: String): Result<DigestResult> =
        withContext(Dispatchers.Default) {
            nativeBridge.computeDigest(payload)
        }

    suspend fun runBenchmarkAndPersist(iterations: Int): Result<BenchmarkResult> =
        withContext(Dispatchers.Default) {
            val result = nativeBridge.runBenchmark(iterations)
            result.onSuccess { bench ->
                val now = System.currentTimeMillis()
                dao.insertBenchmark(
                    NativeBenchmarkEntity(
                        operation = "SplitMix64 Mix",
                        iterations = bench.iterations,
                        durationNs = bench.elapsedNs,
                        throughputMops = bench.throughputMops,
                        checksumHex = bench.checksumHex,
                        abi = bench.abi,
                        createdAtMs = now
                    )
                )
                dao.insertLog(
                    SandboxLogEntity(
                        category = "BENCHMARK",
                        title = "Native Benchmark (${bench.iterations} iters)",
                        detail = "Throughput ${String.format("%.2f", bench.throughputMops)} Mops/s · checksum 0x${bench.checksumHex} · ABI ${bench.abi}",
                        severity = LogSeverity.INFO.name,
                        nativeElapsedUs = (bench.elapsedNs / 1_000L).coerceAtLeast(1L),
                        createdAtMs = now
                    )
                )
            }.onFailure { error ->
                dao.insertLog(
                    SandboxLogEntity(
                        category = "BENCHMARK",
                        title = "Native Benchmark failed",
                        detail = error.message ?: "JNI benchmark call failed",
                        severity = LogSeverity.ERROR.name,
                        nativeElapsedUs = 0L,
                        createdAtMs = System.currentTimeMillis()
                    )
                )
            }
            result
        }

    suspend fun addLog(
        category: String,
        title: String,
        detail: String,
        severity: LogSeverity,
        nativeElapsedUs: Long = 0L
    ) {
        dao.insertLog(
            SandboxLogEntity(
                category = category.trim().ifEmpty { "MANUAL" },
                title = title.trim(),
                detail = detail.trim(),
                severity = severity.name,
                nativeElapsedUs = nativeElapsedUs,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteLog(id: Long) {
        dao.deleteLogById(id)
    }

    suspend fun clearLogs() {
        dao.clearAllLogs()
    }

    suspend fun clearBenchmarks() {
        dao.clearAllBenchmarks()
    }

    private fun SandboxLogEntity.toDomain() = SandboxLogRecord(
        id = id,
        category = category,
        title = title,
        detail = detail,
        severity = LogSeverity.fromString(severity),
        nativeElapsedUs = nativeElapsedUs,
        createdAtMs = createdAtMs
    )

    private fun NativeBenchmarkEntity.toDomain() = NativeBenchmarkRecord(
        id = id,
        operation = operation,
        iterations = iterations,
        durationNs = durationNs,
        throughputMops = throughputMops,
        checksumHex = checksumHex,
        abi = abi,
        createdAtMs = createdAtMs
    )
}
