package com.master.sandbox

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.performance.BackgroundWorkController
import com.master.sandbox.core.performance.GameModeController
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.process.SandboxProcessState
import com.master.sandbox.core.process.SystemProcessAdapter
import com.master.sandbox.core.stub.StubRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GameModeControllerTest {

    private lateinit var context: Context
    private lateinit var cachePool: SandboxCachePool
    private lateinit var stubRegistry: StubRegistry
    private lateinit var processManager: ProcessManager
    private lateinit var controller: GameModeController

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cachePool = SandboxCachePool(context)
        stubRegistry = StubRegistry(context).apply { releaseAll() }
        processManager = ProcessManager(stubRegistry, FakeProcessAdapter())
        controller = GameModeController(cachePool = cachePool, processManager = processManager)
    }

    @After
    fun tearDown() {
        stubRegistry.releaseAll()
        cachePool.clearAll()
    }

    @Test
    fun enterAndExitGameMode_pausesBackgroundWorkTrimsMemoryAndSleepsOtherSlots() {
        cachePool.putIconBitmap("cached_app", Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        assertTrue(cachePool.getStats().icons.entryCount == 1)

        processManager.allocateProcess("com.fg.game", 0, overridePid = 1001)
        processManager.allocateProcess("com.bg.utility", 0, overridePid = 1002)

        val pauseHistory = mutableListOf<Boolean>()
        val bgHook = BackgroundWorkController { paused, _ -> pauseHistory += paused }
        controller.registerBackgroundController(bgHook)

        @Suppress("DEPRECATION")
        val entered = controller.enterGameMode(
            packageName = "com.fg.game",
            slotId = 0,
            trimLevel = ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        )

        assertTrue(entered.isGameModeActive)
        assertTrue(entered.backgroundTasksPaused)
        assertTrue(controller.shouldPauseBackgroundWork())
        assertEquals("com.fg.game", entered.activePackageName)
        assertEquals(0, entered.activeSlotId)
        assertEquals(1, entered.sleepingOtherProcessCount)
        assertEquals(1L, entered.trimDispatchedCount)
        assertEquals(0, cachePool.getStats().icons.entryCount)

        // Foreground target stays ACTIVE, unrelated slot goes SLEEPING
        assertEquals(SandboxProcessState.ACTIVE, processManager.getProcessRecord("com.fg.game", 0)?.state)
        assertEquals(SandboxProcessState.SLEEPING, processManager.getProcessRecord("com.bg.utility", 0)?.state)

        // Matching check avoids exiting when unrelated slot finishes
        assertFalse(controller.exitIfMatchingSlot("com.bg.utility", 0))
        assertTrue(controller.state.value.isGameModeActive)

        // Matching exit restores normal background operations
        assertTrue(controller.exitIfMatchingSlot("com.fg.game", 0))
        val exited = controller.state.value
        assertFalse(exited.isGameModeActive)
        assertFalse(exited.backgroundTasksPaused)
        assertFalse(controller.shouldPauseBackgroundWork())
        assertNull(exited.activePackageName)
        assertEquals(listOf(true, false), pauseHistory)
    }

    private class FakeProcessAdapter : SystemProcessAdapter {
        override fun findPidForProcess(processName: String): Int = -1
        override fun killProcessSafely(processName: String, pid: Int): Boolean = true
    }
}
