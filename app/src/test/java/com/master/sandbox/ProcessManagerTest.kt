package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.process.PoolFullPolicy
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.SandboxProcessState
import com.master.sandbox.core.process.SystemProcessAdapter
import com.master.sandbox.core.stub.StubRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ProcessManagerTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry
    private val killedProcesses = mutableListOf<Pair<String, Int>>()
    private lateinit var processManager: ProcessManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context)
        stubRegistry.releaseAll()
        killedProcesses.clear()
        processManager = ProcessManager(
            stubRegistry = stubRegistry,
            systemProcessAdapter = object : SystemProcessAdapter {
                private var nextPid = 4100
                override fun findPidForProcess(processName: String): Int = nextPid++
                override fun killProcessSafely(processName: String, pid: Int): Boolean {
                    killedProcesses += processName to pid
                    return true
                }
            }
        )
    }

    @After
    fun tearDown() {
        processManager.terminateAll()
        stubRegistry.releaseAll()
    }

    @Test
    fun allocateProcess_tracksActiveSleepAndTerminateLifecycle() {
        val record = processManager.allocateProcess("com.demo.game", slotId = 0).getOrThrow()
        assertEquals("com.demo.game", record.packageName)
        assertEquals(0, record.slotId)
        assertEquals(1, record.processIndex)
        assertEquals("com.master.sandbox:p1", record.processName)
        assertEquals(4100, record.pid)
        assertEquals(SandboxProcessState.ACTIVE, record.state)

        val sleeping = processManager.markSleeping("com.demo.game", 0)
        assertEquals(SandboxProcessState.SLEEPING, sleeping?.state)

        val resumed = processManager.markActive("com.demo.game", 0)
        assertEquals(SandboxProcessState.ACTIVE, resumed?.state)

        assertTrue(processManager.terminateProcess("com.demo.game", 0))
        assertNull(processManager.getProcessRecord("com.demo.game", 0))
        assertEquals(listOf("com.master.sandbox:p1" to 4100), killedProcesses)
        assertEquals(8, processManager.availableProcessCount())
    }

    @Test
    fun allocateProcess_enforcesFailFastOrEvictsLruWhenPoolFull() {
        for (slot in 0 until StubRegistry.PROCESS_COUNT) {
            processManager.allocateProcess("com.pool.app", slot).getOrThrow()
        }
        assertTrue(processManager.isPoolFull())
        assertEquals(0, processManager.availableProcessCount())

        val failFastResult = processManager.allocateProcess(
            packageName = "com.overflow.app",
            slotId = 0,
            poolFullPolicy = PoolFullPolicy.FAIL_FAST
        )
        assertTrue(failFastResult.isFailure)

        // Keep slot 0 warm so slot 1 becomes LRU.
        Thread.sleep(5)
        processManager.markActive("com.pool.app", 0)

        val recycled = processManager.allocateProcess(
            packageName = "com.overflow.app",
            slotId = 0,
            poolFullPolicy = PoolFullPolicy.EVICT_LRU
        ).getOrThrow()

        assertEquals(2, recycled.processIndex)
        assertNull(processManager.getProcessRecord("com.pool.app", 1))
        assertNotNull(processManager.getProcessRecord("com.pool.app", 0))
        assertTrue(killedProcesses.any { it.first == "com.master.sandbox:p2" })
        assertTrue(
            processManager.recentTerminatedHistory().any {
                it.packageName == "com.pool.app" && it.slotId == 1 && it.state == SandboxProcessState.TERMINATED
            }
        )
    }
}
