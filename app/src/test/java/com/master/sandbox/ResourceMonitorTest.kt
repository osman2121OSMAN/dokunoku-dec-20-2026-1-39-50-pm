package com.master.sandbox

import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.performance.AndroidProcessTelemetryReader
import com.master.sandbox.core.performance.HostMemorySnapshot
import com.master.sandbox.core.performance.ProcessTelemetryReader
import com.master.sandbox.core.performance.RawProcessTelemetrySample
import com.master.sandbox.core.performance.ResourceMonitor
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.SystemProcessAdapter
import com.master.sandbox.core.stub.StubRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResourceMonitorTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry
    private lateinit var processManager: ProcessManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context).apply { releaseAll() }
        processManager = ProcessManager(stubRegistry, FakeProcessAdapter())
    }

    @After
    fun tearDown() {
        stubRegistry.releaseAll()
    }

    @Test
    fun sampleOnce_computesPssRssCpuDeltaAndThreadCountsIntoStateFlow() {
        processManager.allocateProcess("com.game.heavy", 0, overridePid = 4100)
        processManager.allocateProcess("com.game.light", 1, overridePid = 4200)

        var tick = 0
        val fakeReader = object : ProcessTelemetryReader {
            override fun readProcessSample(pid: Int): RawProcessTelemetrySample? {
                return when (pid) {
                    4100 -> if (tick == 0) {
                        RawProcessTelemetrySample(pid, pssKb = 102_400L, rssKb = 153_600L, processCpuJiffies = 100L, totalSystemCpuJiffies = 1_000L, threadCount = 18)
                    } else {
                        RawProcessTelemetrySample(pid, pssKb = 112_640L, rssKb = 163_840L, processCpuJiffies = 125L, totalSystemCpuJiffies = 1_100L, threadCount = 20)
                    }
                    4200 -> if (tick == 0) {
                        RawProcessTelemetrySample(pid, pssKb = 20_480L, rssKb = 30_720L, processCpuJiffies = 50L, totalSystemCpuJiffies = 1_000L, threadCount = 6)
                    } else {
                        RawProcessTelemetrySample(pid, pssKb = 20_480L, rssKb = 30_720L, processCpuJiffies = 55L, totalSystemCpuJiffies = 1_100L, threadCount = 6)
                    }
                    else -> null
                }
            }

            override fun readHostMemory(): HostMemorySnapshot {
                return HostMemorySnapshot(totalRamMb = 12_288L, availableRamMb = 6_400L)
            }
        }

        val monitor = ResourceMonitor(context, processManager, fakeReader)

        // First sample establishes CPU jiffies baseline
        val s1 = monitor.sampleOnce()
        assertEquals(2, s1.processes.size)
        assertEquals(120.0, s1.totalPssMb, 0.01)
        assertEquals(180.0, s1.totalRssMb, 0.01)
        assertEquals(24, s1.totalThreadCount)
        assertEquals(12_288L, s1.hostTotalRamMb)
        assertEquals(6_400L, s1.hostAvailableRamMb)

        // Second sample measures deltas: 25/100 = 25% + 5/100 = 5% -> 30% total
        tick = 1
        val s2 = monitor.sampleOnce()
        val heavy = s2.processes.first { it.pid == 4100 }
        val light = s2.processes.first { it.pid == 4200 }
        assertEquals(25.0, heavy.estimatedCpuPercent, 0.01)
        assertEquals(5.0, light.estimatedCpuPercent, 0.01)
        assertEquals(30.0, monitor.snapshotFlow.value.totalEstimatedCpuPercent, 0.01)
        assertEquals(130.0, monitor.snapshotFlow.value.totalPssMb, 0.01)
    }

    @Test
    fun androidTelemetryReader_readsOwnProcessSafelyWithoutCrash() {
        val realReader = AndroidProcessTelemetryReader(context)
        val jvmPid = java.lang.management.ManagementFactory.getRuntimeMXBean().name
            .substringBefore('@')
            .toIntOrNull()
            ?.takeIf { it > 0 } ?: 1
        val selfSample = realReader.readProcessSample(jvmPid)
        assertNotNull(selfSample)
        assertTrue(selfSample!!.threadCount >= 1)
        assertNullOrNonNegative(selfSample.pssKb)
        assertEquals(null, realReader.readProcessSample(-1))
    }

    private fun assertNullOrNonNegative(value: Long) {
        assertTrue(value >= 0L)
    }

    private class FakeProcessAdapter : SystemProcessAdapter {
        override fun findPidForProcess(processName: String): Int = -1
        override fun killProcessSafely(processName: String, pid: Int): Boolean = true
    }
}
