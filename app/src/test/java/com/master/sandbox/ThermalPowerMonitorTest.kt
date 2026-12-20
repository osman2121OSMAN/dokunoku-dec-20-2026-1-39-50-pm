package com.master.sandbox

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.display.RefreshRatePreference
import com.master.sandbox.core.performance.CachedSoLibMeta
import com.master.sandbox.core.performance.GameModeController
import com.master.sandbox.core.performance.PowerProfileRecommendation
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.performance.SoMetadataEntry
import com.master.sandbox.core.performance.ThermalHardwareReader
import com.master.sandbox.core.performance.ThermalPowerMonitor
import com.master.sandbox.core.performance.ThermalPowerReading
import com.master.sandbox.core.performance.ThermalSeverity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThermalPowerMonitorTest {

    private lateinit var context: Context
    private lateinit var cachePool: SandboxCachePool
    private lateinit var gameModeController: GameModeController
    private lateinit var fakeReader: FakeThermalReader

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cachePool = SandboxCachePool(context)
        gameModeController = GameModeController(cachePool = cachePool)
        fakeReader = FakeThermalReader()
    }

    @After
    fun tearDown() {
        cachePool.clearAll()
    }

    @Test
    fun evaluatesCoolModerateAndEmergencyThresholdsAndUpdatesStateFlow() {
        val monitor = ThermalPowerMonitor(
            context = context,
            hardwareReader = fakeReader,
            cachePool = cachePool,
            gameModeController = gameModeController
        )

        // 1. Nominal cool state -> PERFORMANCE + 120Hz
        fakeReader.nextReading = ThermalPowerReading(
            thermalStatusCode = PowerManager.THERMAL_STATUS_NONE,
            batteryTempCelsius = 29.5f,
            batteryLevelPercent = 84,
            isCharging = false,
            isPowerSaveMode = false
        )
        val cool = monitor.startMonitoring()
        assertTrue(cool.isMonitoring)
        assertEquals(ThermalSeverity.NONE, cool.severity)
        assertEquals(PowerProfileRecommendation.PERFORMANCE, cool.recommendedProfile)
        assertEquals(RefreshRatePreference.HZ_120, cool.suggestedRefreshRate)
        assertFalse(cool.shouldPauseBackgroundWork)
        assertFalse(cool.shouldTrimCaches)

        // 2. Warm/moderate thermal state -> THERMAL_THROTTLE + 60Hz + cache trim
        cachePool.putSoMetadata(
            SoMetadataEntry(
                packageName = "com.game.test",
                slotId = 0,
                selectedAbi = "arm64-v8a",
                all16KbAligned = true,
                libraries = listOf(
                    CachedSoLibMeta(
                        libraryName = "libunity.so",
                        abi = "arm64-v8a",
                        filePath = "/data/slot_0/libunity.so",
                        sizeBytes = 4096L,
                        is16KbAligned = true
                    )
                )
            )
        )
        val warm = monitor.evaluateReading(
            ThermalPowerReading(
                thermalStatusCode = PowerManager.THERMAL_STATUS_MODERATE,
                batteryTempCelsius = 41.2f,
                batteryLevelPercent = 65,
                isCharging = true,
                isPowerSaveMode = false
            )
        )
        assertEquals(ThermalSeverity.MODERATE, warm.severity)
        assertEquals(PowerProfileRecommendation.THERMAL_THROTTLE, warm.recommendedProfile)
        assertEquals(RefreshRatePreference.HZ_60, warm.suggestedRefreshRate)
        assertTrue(warm.shouldPauseBackgroundWork)
        assertTrue(warm.shouldTrimCaches)

        // 3. Critical thermal state -> EMERGENCY_COOLDOWN exits active game mode safely
        gameModeController.enterGameMode("com.game.test", 0, sleepOtherProcesses = false)
        assertTrue(gameModeController.state.value.isGameModeActive)

        val emergency = monitor.evaluateReading(
            ThermalPowerReading(
                thermalStatusCode = PowerManager.THERMAL_STATUS_CRITICAL,
                batteryTempCelsius = 46.8f,
                batteryLevelPercent = 30,
                isCharging = true,
                isPowerSaveMode = true
            )
        )
        assertEquals(ThermalSeverity.CRITICAL, emergency.severity)
        assertEquals(PowerProfileRecommendation.EMERGENCY_COOLDOWN, emergency.recommendedProfile)
        assertFalse(gameModeController.state.value.isGameModeActive)
        assertTrue(monitor.recentEvents().size >= 3)

        monitor.stopMonitoring()
        assertFalse(monitor.isMonitoring())
        assertFalse(monitor.snapshot.value.isMonitoring)
    }

    @Test
    fun androidReader_parsesBatteryStickyIntentSafely() {
        val container = SandboxContainer(context)
        assertNotNull(container.thermalPowerMonitor)

        val intent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_TEMPERATURE, 385)
            putExtra(BatteryManager.EXTRA_LEVEL, 50)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        }
        val reader = com.master.sandbox.core.performance.AndroidThermalHardwareReader(context)
        val parsed = reader.parseBatteryIntent(intent)
        assertEquals(38.5f, parsed.batteryTempCelsius, 0.01f)
        assertEquals(50, parsed.batteryLevelPercent)
        assertTrue(parsed.isCharging)
    }

    private class FakeThermalReader : ThermalHardwareReader {
        var nextReading = ThermalPowerReading()
        override fun readCurrent(): ThermalPowerReading = nextReading
        override fun parseBatteryIntent(intent: Intent?): ThermalPowerReading = nextReading
    }
}
