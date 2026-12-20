package com.master.sandbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.display.DisplayModeInfo
import com.master.sandbox.core.display.DisplayProfileManager
import com.master.sandbox.core.display.RefreshRatePreference
import com.master.sandbox.core.display.ScreenOrientationLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DisplayProfileManagerTest {

    private lateinit var context: Context
    private lateinit var manager: DisplayProfileManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = DisplayProfileManager(context)
        manager.clearAllProfiles()
    }

    @After
    fun tearDown() {
        manager.clearAllProfiles()
    }

    @Test
    fun profilesPersistAcrossInstancesAndMatch120And144HzModes() {
        val pkg = "com.fps.shooter"
        manager.setRefreshRate(pkg, RefreshRatePreference.HZ_144)
        manager.setImmersiveSticky(pkg, true)
        manager.setOrientationLock(pkg, ScreenOrientationLock.LANDSCAPE)

        // Re-create manager to verify SharedPreferences durability
        val reloaded = DisplayProfileManager(context)
        val profile = reloaded.getProfile(pkg)
        assertEquals(RefreshRatePreference.HZ_144, profile.preferredRefreshRate)
        assertTrue(profile.immersiveSticky)
        assertEquals(ScreenOrientationLock.LANDSCAPE, profile.orientationLock)
        assertEquals(1, reloaded.profilesFlow.value.size)

        val panelModes = listOf(
            DisplayModeInfo(1, 1440, 3168, 60f),
            DisplayModeInfo(2, 1440, 3168, 90f),
            DisplayModeInfo(3, 1440, 3168, 120f),
            DisplayModeInfo(4, 1440, 3168, 144f)
        )
        val mode144 = reloaded.selectBestDisplayMode(RefreshRatePreference.HZ_144, panelModes, 1440, 3168)
        assertNotNull(mode144)
        assertEquals(4, mode144!!.modeId)
        assertEquals(144f, mode144.refreshRateHz, 0.01f)

        val mode120 = reloaded.selectBestDisplayMode(RefreshRatePreference.HZ_120, panelModes, 1440, 3168)
        assertNotNull(mode120)
        assertEquals(3, mode120!!.modeId)

        // Graceful fallback to 120Hz when 144Hz requested on a 120Hz panel
        val panel120Max = panelModes.filter { it.refreshRateHz <= 120f }
        val fallback = reloaded.selectBestDisplayMode(RefreshRatePreference.HZ_144, panel120Max, 1440, 3168)
        assertEquals(3, fallback?.modeId)

        // AUTO yields null mode override (system default)
        assertNull(reloaded.selectBestDisplayMode(RefreshRatePreference.AUTO, panelModes, 1440, 3168))
    }

    @Test
    fun applyProfileToActivity_appliesOrientationImmersiveStickyAndRefreshRateWindowParams() {
        val pkg = "com.portrait.card"
        manager.setRefreshRate(pkg, RefreshRatePreference.HZ_120)
        manager.setImmersiveSticky(pkg, true)
        manager.setOrientationLock(pkg, ScreenOrientationLock.PORTRAIT)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val report = manager.applyProfileToActivity(activity, pkg)

        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, activity.requestedOrientation)
        assertEquals(ScreenOrientationLock.PORTRAIT, report.orientationLockApplied)
        assertTrue(report.immersiveStickyApplied)
        assertEquals(120f, activity.window.attributes.preferredRefreshRate, 0.1f)
    }
}
