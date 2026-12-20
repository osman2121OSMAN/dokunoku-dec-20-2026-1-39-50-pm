package com.master.sandbox.core.performance

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.master.sandbox.core.process.ProcessManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

data class RawProcessTelemetrySample(
    val pid: Int,
    val pssKb: Long,
    val rssKb: Long,
    val processCpuJiffies: Long,
    val totalSystemCpuJiffies: Long,
    val threadCount: Int
)

data class HostMemorySnapshot(
    val totalRamMb: Long,
    val availableRamMb: Long
)

data class ProcessResourceUsage(
    val packageName: String,
    val slotId: Int,
    val processName: String,
    val pid: Int,
    val pssKb: Long,
    val rssKb: Long,
    val pssMb: Double,
    val rssMb: Double,
    val estimatedCpuPercent: Double,
    val threadCount: Int,
    val sampledAtMs: Long
)

data class ResourceMonitorSnapshot(
    val processes: List<ProcessResourceUsage> = emptyList(),
    val totalPssMb: Double = 0.0,
    val totalRssMb: Double = 0.0,
    val totalEstimatedCpuPercent: Double = 0.0,
    val totalThreadCount: Int = 0,
    val hostAvailableRamMb: Long = 0L,
    val hostTotalRamMb: Long = 0L,
    val sampledAtMs: Long = 0L
)

interface ProcessTelemetryReader {
    fun readProcessSample(pid: Int): RawProcessTelemetrySample?
    fun readHostMemory(): HostMemorySnapshot
}

class AndroidProcessTelemetryReader(
    private val context: Context
) : ProcessTelemetryReader {

    private val pageSizeKb: Long by lazy {
        runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) / 1024L }
            .getOrDefault(4L)
            .coerceAtLeast(4L)
    }

    override fun readProcessSample(pid: Int): RawProcessTelemetrySample? {
        if (pid <= 0) return null

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        var pssKb = 0L
        if (am != null) {
            runCatching {
                val infos = am.getProcessMemoryInfo(intArrayOf(pid))
                if (infos.isNotEmpty()) {
                    pssKb = infos[0].totalPss.toLong().coerceAtLeast(0L)
                }
            }
        }

        val rssKb = readRssKbFromProc(pid, fallbackKb = pssKb)
        if (pssKb == 0L && rssKb > 0L) {
            pssKb = rssKb
        }
        val procJiffies = readProcessCpuJiffies(pid)
        val systemJiffies = readTotalSystemCpuJiffies()
        val threads = readThreadCount(pid)

        return RawProcessTelemetrySample(
            pid = pid,
            pssKb = pssKb,
            rssKb = rssKb,
            processCpuJiffies = procJiffies,
            totalSystemCpuJiffies = systemJiffies,
            threadCount = threads
        )
    }

    override fun readHostMemory(): HostMemorySnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        return runCatching {
            am?.getMemoryInfo(memInfo)
            HostMemorySnapshot(
                totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L),
                availableRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
            )
        }.getOrDefault(HostMemorySnapshot(0L, 0L))
    }

    private fun readRssKbFromProc(pid: Int, fallbackKb: Long): Long {
        val statmFile = File("/proc/$pid/statm")
        val statmRss = runCatching {
            if (!statmFile.exists() || !statmFile.canRead()) return@runCatching -1L
            val parts = statmFile.readText().trim().split(Regex("\\s+"))
            if (parts.size >= 2) {
                val pages = parts[1].toLongOrNull() ?: return@runCatching -1L
                (pages * pageSizeKb).coerceAtLeast(0L)
            } else {
                -1L
            }
        }.getOrDefault(-1L)
        if (statmRss >= 0L) return statmRss

        val statusFile = File("/proc/$pid/status")
        val vmRss = runCatching {
            if (!statusFile.exists() || !statusFile.canRead()) return@runCatching -1L
            statusFile.useLines { lines ->
                val line = lines.firstOrNull { it.startsWith("VmRSS:") } ?: return@useLines -1L
                val digits = line.substringAfter("VmRSS:").trim().substringBefore(' ')
                digits.toLongOrNull() ?: -1L
            }
        }.getOrDefault(-1L)
        return if (vmRss >= 0L) vmRss else fallbackKb
    }

    private fun readProcessCpuJiffies(pid: Int): Long {
        val statFile = File("/proc/$pid/stat")
        return runCatching {
            if (!statFile.exists() || !statFile.canRead()) return@runCatching 0L
            val line = statFile.readText().trim()
            val closeParen = line.lastIndexOf(')')
            if (closeParen < 0 || closeParen + 2 >= line.length) return@runCatching 0L
            val afterComm = line.substring(closeParen + 2).split(Regex("\\s+"))
            // Field 14 = utime (index 11 after state field[2]), Field 15 = stime (index 12)
            if (afterComm.size > 12) {
                val utime = afterComm[11].toLongOrNull() ?: 0L
                val stime = afterComm[12].toLongOrNull() ?: 0L
                (utime + stime).coerceAtLeast(0L)
            } else {
                0L
            }
        }.getOrDefault(0L)
    }

    private fun readTotalSystemCpuJiffies(): Long {
        val procStat = File("/proc/stat")
        return runCatching {
            if (!procStat.exists() || !procStat.canRead()) return@runCatching 0L
            procStat.useLines { lines ->
                val cpuLine = lines.firstOrNull { it.startsWith("cpu ") } ?: return@useLines 0L
                cpuLine.trim().split(Regex("\\s+"))
                    .drop(1)
                    .mapNotNull { it.toLongOrNull() }
                    .sum()
                    .coerceAtLeast(0L)
            }
        }.getOrDefault(0L)
    }

    private fun readThreadCount(pid: Int): Int {
        val statusFile = File("/proc/$pid/status")
        val statusThreads = runCatching {
            if (!statusFile.exists() || !statusFile.canRead()) return@runCatching -1
            statusFile.useLines { lines ->
                val line = lines.firstOrNull { it.startsWith("Threads:") } ?: return@useLines -1
                line.substringAfter("Threads:").trim().toIntOrNull() ?: -1
            }
        }.getOrDefault(-1)
        if (statusThreads > 0) return statusThreads

        val taskDir = File("/proc/$pid/task")
        val taskCount = runCatching {
            if (taskDir.exists() && taskDir.isDirectory) taskDir.list()?.size ?: -1 else -1
        }.getOrDefault(-1)
        if (taskCount > 0) return taskCount

        return if (pid == Process.myPid()) Thread.activeCount().coerceAtLeast(1) else 0
    }
}

class ResourceMonitor(
    context: Context,
    private val processManager: ProcessManager,
    private val telemetryReader: ProcessTelemetryReader = AndroidProcessTelemetryReader(context.applicationContext)
) {

    private data class CpuBaseline(
        val processCpuJiffies: Long,
        val totalSystemCpuJiffies: Long,
        val sampledAtMs: Long
    )

    private val lock = Any()
    private val previousSamples = ConcurrentHashMap<Int, CpuBaseline>()
    private val _snapshotFlow = MutableStateFlow(ResourceMonitorSnapshot())
    val snapshotFlow: StateFlow<ResourceMonitorSnapshot> = _snapshotFlow.asStateFlow()

    @Volatile
    private var monitorJob: Job? = null

    fun isMonitoring(): Boolean = monitorJob?.isActive == true

    fun startMonitoring(scope: CoroutineScope, intervalMs: Long = DEFAULT_INTERVAL_MS) {
        val safeInterval = intervalMs.coerceAtLeast(200L)
        synchronized(lock) {
            monitorJob?.cancel()
            monitorJob = scope.launch {
                while (isActive) {
                    sampleOnce()
                    delay(safeInterval)
                }
            }
        }
    }

    fun stopMonitoring() {
        synchronized(lock) {
            monitorJob?.cancel()
            monitorJob = null
        }
    }

    fun sampleOnce(): ResourceMonitorSnapshot {
        val now = System.currentTimeMillis()
        val activeRecords = processManager.listActiveProcesses()
        val livePids = activeRecords.mapNotNull { it.pid.takeIf { pid -> pid > 0 } }.toSet()
        previousSamples.keys.retainAll(livePids)

        val usages = mutableListOf<ProcessResourceUsage>()
        var totalPssKb = 0L
        var totalRssKb = 0L
        var totalCpuPct = 0.0
        var totalThreads = 0

        for (record in activeRecords) {
            val pid = record.pid
            if (pid <= 0) continue
            val sample = runCatching { telemetryReader.readProcessSample(pid) }.getOrNull() ?: continue
            val cpuPct = computeCpuPercent(pid, sample, now)
            val pssMb = roundTwoDecimals(sample.pssKb / 1024.0)
            val rssMb = roundTwoDecimals(sample.rssKb / 1024.0)

            usages += ProcessResourceUsage(
                packageName = record.packageName,
                slotId = record.slotId,
                processName = record.processName,
                pid = pid,
                pssKb = sample.pssKb,
                rssKb = sample.rssKb,
                pssMb = pssMb,
                rssMb = rssMb,
                estimatedCpuPercent = cpuPct,
                threadCount = sample.threadCount.coerceAtLeast(0),
                sampledAtMs = now
            )
            totalPssKb += sample.pssKb
            totalRssKb += sample.rssKb
            totalCpuPct += cpuPct
            totalThreads += sample.threadCount.coerceAtLeast(0)
        }

        val hostMem = runCatching { telemetryReader.readHostMemory() }
            .getOrDefault(HostMemorySnapshot(0L, 0L))

        val snapshot = ResourceMonitorSnapshot(
            processes = usages,
            totalPssMb = roundTwoDecimals(totalPssKb / 1024.0),
            totalRssMb = roundTwoDecimals(totalRssKb / 1024.0),
            totalEstimatedCpuPercent = roundTwoDecimals(totalCpuPct.coerceIn(0.0, 100.0)),
            totalThreadCount = totalThreads,
            hostAvailableRamMb = hostMem.availableRamMb,
            hostTotalRamMb = hostMem.totalRamMb,
            sampledAtMs = now
        )
        _snapshotFlow.value = snapshot
        return snapshot
    }

    fun clearBaselines() {
        previousSamples.clear()
        _snapshotFlow.value = ResourceMonitorSnapshot()
    }

    private fun computeCpuPercent(pid: Int, sample: RawProcessTelemetrySample, nowMs: Long): Double {
        val prev = previousSamples.put(
            pid,
            CpuBaseline(
                processCpuJiffies = sample.processCpuJiffies,
                totalSystemCpuJiffies = sample.totalSystemCpuJiffies,
                sampledAtMs = nowMs
            )
        ) ?: return 0.0

        val deltaProc = (sample.processCpuJiffies - prev.processCpuJiffies).coerceAtLeast(0L)
        val deltaSys = (sample.totalSystemCpuJiffies - prev.totalSystemCpuJiffies)
        if (deltaSys > 0L) {
            val pct = (deltaProc.toDouble() / deltaSys.toDouble()) * 100.0
            return roundTwoDecimals(pct.coerceIn(0.0, 100.0))
        }

        val deltaWallMs = (nowMs - prev.sampledAtMs).coerceAtLeast(1L)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val approxTotalTicks = (deltaWallMs / 10.0) * cores // Linux standard 100Hz USER_HZ fallback
        if (approxTotalTicks <= 0.0) return 0.0
        val pct = (deltaProc.toDouble() / approxTotalTicks) * 100.0
        return roundTwoDecimals(pct.coerceIn(0.0, 100.0))
    }

    private fun roundTwoDecimals(value: Double): Double {
        return (value * 100.0).roundToLong() / 100.0
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 2_000L
    }
}
