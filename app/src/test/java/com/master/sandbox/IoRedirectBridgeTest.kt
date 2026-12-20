package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.io.IoRedirectBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IoRedirectBridgeTest {

    private lateinit var context: Context
    private lateinit var bridge: IoRedirectBridge

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        bridge = IoRedirectBridge(context)
        bridge.clearAllRules()
    }

    @After
    fun tearDown() {
        bridge.uninstallPosixHooks()
        bridge.clearAllRules()
    }

    @Test
    fun registerSlotRules_mapsAllStandardInternalAndExternalPrefixes() {
        val pkg = "com.target.mmo"
        val rules = bridge.registerSlotRules(targetPackageName = pkg, slotId = 1)
        assertTrue(rules.size >= 6)

        val slotRoot = File(context.filesDir, "sandbox/$pkg/slot_1").canonicalFile
        val expectedData = File(slotRoot, "data").path
        val expectedExtData = File(slotRoot, "ext_data").path
        val expectedObb = File(slotRoot, "obb").path

        val resData = bridge.resolveRedirectedPath("/data/data/$pkg/shared_prefs/player.xml")
        assertTrue(resData.redirected)
        assertFalse(resData.blockedTraversal)
        assertEquals("$expectedData/shared_prefs/player.xml", resData.resolvedPath)

        val resUser0 = bridge.resolveRedirectedPath("/data/user/0/$pkg/databases/save.db")
        assertTrue(resUser0.redirected)
        assertEquals("$expectedData/databases/save.db", resUser0.resolvedPath)

        val resSdcardData = bridge.resolveRedirectedPath("/sdcard/Android/data/$pkg/files/dlc.bin")
        assertTrue(resSdcardData.redirected)
        assertEquals("$expectedExtData/files/dlc.bin", resSdcardData.resolvedPath)

        val resObb = bridge.resolveRedirectedPath("/sdcard/Android/obb/$pkg/main.101.$pkg.obb")
        assertTrue(resObb.redirected)
        assertEquals("$expectedObb/main.101.$pkg.obb", resObb.resolvedPath)
    }

    @Test
    fun resolveRedirectedPath_blocksDotDotTraversalEscapesAndCountsStats() {
        val pkg = "com.target.escape"
        bridge.registerSlotRules(targetPackageName = pkg, slotId = 0)

        val escape1 = bridge.resolveRedirectedPath("/data/data/$pkg/../../etc/passwd")
        assertFalse(escape1.redirected)
        assertTrue(escape1.blockedTraversal)
        assertEquals("", escape1.resolvedPath)

        val escape2 = bridge.resolveRedirectedPath("../../../system/build.prop")
        assertFalse(escape2.redirected)
        assertTrue(escape2.blockedTraversal)

        val status = bridge.getStatus()
        assertEquals(2L, status.blockedTraversals)
        assertEquals(2L, status.lookups)
        assertEquals(0L, status.redirects)
    }

    @Test
    fun installPosixHooks_andUnregisterSlotRules_cleanlyRollback() {
        assertTrue(bridge.installPosixHooks())
        assertTrue(bridge.getStatus().hooksInstalled)

        bridge.registerSlotRules("com.demo.alpha", slotId = 0)
        assertTrue(bridge.resolveRedirectedPath("/data/data/com.demo.alpha/files/cfg.json").redirected)

        assertTrue(bridge.unregisterSlotRules("com.demo.alpha", slotId = 0))
        val afterRemove = bridge.resolveRedirectedPath("/data/data/com.demo.alpha/files/cfg.json")
        assertFalse(afterRemove.redirected)

        assertTrue(bridge.uninstallPosixHooks())
        assertFalse(bridge.getStatus().hooksInstalled)
    }
}
