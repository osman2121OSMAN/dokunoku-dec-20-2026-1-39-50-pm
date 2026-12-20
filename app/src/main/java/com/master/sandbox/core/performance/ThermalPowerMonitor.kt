package com.master.sandbox.core.performance

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.master.sandbox.core.display.RefreshRatePreference
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

enum class ThermalSeverity(val code: Int, val label: String) {
    NONE(0, "Normal"),
    LIGHT(1, "Light"),
    MODERATE(2, "Moderate"),
    SEVERE(3, "Severe"),
    CRITICAL(4, "Critical"),
    EMERGENCY(5, "Emergency"),
    SHUTDOWN(6, "Shutdown");

    companion object {
        fun fromPlatformStatus(status: Int): ThermalSeverity {
            return when (status) {
                PowerManager.THERMAL_STATUS_NONE -> NONE
                PowerManager.THERMAL_STATUS_LIGHT -> LIGHT
                PowerManager.THERMAL_STATUS_MODERATE -> MODERATE
                PowerManager.THERMAL_STATUS_SEVERE -> SEVERE
                PowerManager.THERMAL_STATUS_CRITICAL -> CRITICAL
                PowerManager.THERMAL_STATUS_EMERGENCY -> EMERGENCY
                PowerManager.THERMAL_STATUS_SHUTDOWN -> SHUTDOWN
                else -> if (status > PowerManager.THERMAL_STATUS_SHUTDOWN) SHUTDOWN else NONE
            }
        }
    }
}

enum class PowerProfileRecommendation(val label: String) {
    PERFORMANCE("Performance"),
    BALANCED("Balanced"),
    THERMAL_THROTTLE("Thermal Throttle"),
    EMERGENCY_COOLDOWN("Emergency Cooldown")
}

data class ThermalPowerReading(
    val thermalStatusCode: Int = PowerManager.THERMAL_STATUS_NONE,
    val batteryTempCelsius: Float = 30.0f,
    val batteryLevelPercent: Int = 100,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val thermalHeadroomSeconds: Float? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ThermalRecommendationEvent(
    val eventId: Long,
    val previousProfile: PowerProfileRecommendation?,
    val newProfile: PowerProfileRecommendation,
    val severity: ThermalSeverity,
    val batteryTempCelsius: Float,
    val suggestedRefreshRate: RefreshRatePreference,
    val reason: String,
    val timestampMs: Long
)

data class ThermalPowerSnapshot(
    val isMonitoring: Boolean = false,
    val severity: ThermalSeverity = ThermalSeverity.NONE,
    val recommendedProfile: PowerProfileRecommendation = PowerProfileRecommendation.PERFORMANCE,
    val suggestedRefreshRate: RefreshRatePreference = RefreshRatePreference.HZ_120,
    val shouldPauseBackgroundWork: Boolean = false,
    val shouldTrimCaches: Boolean = false,
    val batteryTempCelsius: Float = 30.0f,
    val batteryLevelPercent: Int = 100,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val thermalHeadroomSeconds: Float? = null,
    val adviceSummary: String = "Nominal thermal headroom",
    val totalRecommendationEvents: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis()
)

interface ThermalHardwareReader {
    fun readCurrent(): ThermalPowerReading
    fun parseBatteryIntent(intent: Intent?): ThermalPowerReading
}

class AndroidThermalHardwareReader(context: Context) : ThermalHardwareReader {
    private val appContext = context.applicationContext
    private val powerManager: PowerManager? =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    override fun readCurrent(): ThermalPowerReading {
        val batteryIntent = runCatching {
            ContextCompat.registerReceiver(
                appContext,
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.getOrNull()
        return parseBatteryIntent(batteryIntent)
    }

    override fun parseBatteryIntent(intent: Intent?): ThermalPowerReading {
        val pm = powerManager
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
            runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        } else {
            PowerManager.THERMAL_STATUS_NONE
        }

        val powerSave = pm?.let {
            runCatching { it.isPowerSaveMode }.getOrDefault(false)
        } ?: false

        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && pm != null) {
            runCatching {
                val value = pm.getThermalHeadroom(10)
                if (value.isNaN() || value < 0f) null else value
            }.getOrNull()
        } else {
            null
        }

        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempC = (tempTenths / 10.0f).coerceIn(-40.0f, 120.0f)

        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val levelPercent = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            100
        }

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged > 0

        return ThermalPowerReading(
            thermalStatusCode = thermalStatus,
            batteryTempCelsius = tempC,
            batteryLevelPercent = levelPercent,
            isCharging = charging,
            isPowerSaveMode = powerSave,
            thermalHeadroomSeconds = headroom,
            timestampMs = System.currentTimeMillis()
        )
    }
}

class ThermalPowerMonitor(
    context: Context,
    private val hardwareReader: ThermalHardwareReader = AndroidThermalHardwareReader(context),
    private val cachePool: SandboxCachePool? = null,
    private val gameModeController: GameModeController? = null
) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private val powerManager: PowerManager? =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val eventSequence = AtomicLong(0L)
    private val history = CopyOnWriteArrayList<ThermalRecommendationEvent>()

    private val _snapshot = MutableStateFlow(ThermalPowerSnapshot())
    val snapshot: StateFlow<ThermalPowerSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<ThermalRecommendationEvent>(
        replay = 8,
        extraBufferCapacity = 32
    )
    val events: SharedFlow<ThermalRecommendationEvent> = _events.asSharedFlow()

    @Volatile
    private var monitoring = false

    private var batteryReceiver: BroadcastReceiver? = null
    private var thermalListener: Any? = null

    fun isMonitoring(): Boolean = monitoring

    fun startMonitoring(): ThermalPowerSnapshot {
        synchronized(lock) {
            if (!monitoring) {
                registerPlatformCallbacksLocked()
                monitoring = true
            }
        }
        return refreshNow()
    }

    fun stopMonitoring() {
        synchronized(lock) {
            if (!monitoring) return
            monitoring = false
            batteryReceiver?.let { receiver ->
                runCatching { appContext.unregisterReceiver(receiver) }
            }
            batteryReceiver = null

            val pm = powerManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
                val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener
                if (listener != null) {
                    runCatching { pm.removeThermalStatusListener(listener) }
                }
            }
            thermalListener = null

            _snapshot.value = _snapshot.value.copy(
                isMonitoring = false,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun refreshNow(): ThermalPowerSnapshot {
        val reading = hardwareReader.readCurrent()
        return evaluateReading(reading)
    }

    @Suppress("DEPRECATION")
    fun evaluateReading(reading: ThermalPowerReading): ThermalPowerSnapshot {
        val severity = ThermalSeverity.fromPlatformStatus(reading.thermalStatusCode)
        val profile = computeRecommendedProfile(
            severity = severity,
            batteryTempC = reading.batteryTempCelsius,
            batteryLevel = reading.batteryLevelPercent,
            isCharging = reading.isCharging,
            isPowerSaveMode = reading.isPowerSaveMode
        )

        val suggestedRefreshRate = when (profile) {
            PowerProfileRecommendation.PERFORMANCE -> RefreshRatePreference.HZ_120
            PowerProfileRecommendation.BALANCED -> RefreshRatePreference.HZ_90
            PowerProfileRecommendation.THERMAL_THROTTLE -> RefreshRatePreference.HZ_60
            PowerProfileRecommendation.EMERGENCY_COOLDOWN -> RefreshRatePreference.HZ_60
        }

        val pauseBackground = profile == PowerProfileRecommendation.THERMAL_THROTTLE ||
            profile == PowerProfileRecommendation.EMERGENCY_COOLDOWN
        val trimCaches = profile == PowerProfileRecommendation.THERMAL_THROTTLE ||
            profile == PowerProfileRecommendation.EMERGENCY_COOLDOWN

        val advice = buildAdviceSummary(
            profile = profile,
            severity = severity,
            reading = reading,
            suggestedRefreshRate = suggestedRefreshRate
        )

        var emittedEvent: ThermalRecommendationEvent? = null
        val updatedSnapshot = synchronized(lock) {
            val previousProfile = _snapshot.value.recommendedProfile
            val profileChanged = _snapshot.value.totalRecommendationEvents == 0L ||
                previousProfile != profile ||
                severity.code >= ThermalSeverity.SEVERE.code

            if (profileChanged) {
                val id = eventSequence.incrementAndGet()
                val event = ThermalRecommendationEvent(
                    eventId = id,
                    previousProfile = if (_snapshot.value.totalRecommendationEvents == 0L) null else previousProfile,
                    newProfile = profile,
                    severity = severity,
                    batteryTempCelsius = reading.batteryTempCelsius,
                    suggestedRefreshRate = suggestedRefreshRate,
                    reason = advice,
                    timestampMs = reading.timestampMs
                )
                history += event
                while (history.size > MAX_EVENT_HISTORY) {
                    runCatching { history.removeAt(0) }
                }
                emittedEvent = event
            }

            if (trimCaches) {
                val level = if (profile == PowerProfileRecommendation.EMERGENCY_COOLDOWN) {
                    ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                } else {
                    ComponentCallbacks2.TRIM_MEMORY_MODERATE
                }
                cachePool?.trimMemory(level)
            }

            if (profile == PowerProfileRecommendation.EMERGENCY_COOLDOWN) {
                val gameState = gameModeController?.state?.value
                if (gameState?.isGameModeActive == true) {
                    gameModeController.exitGameMode(wakeTargetOnly = false)
                }
            }

            val next = ThermalPowerSnapshot(
                isMonitoring = monitoring,
                severity = severity,
                recommendedProfile = profile,
                suggestedRefreshRate = suggestedRefreshRate,
                shouldPauseBackgroundWork = pauseBackground,
                shouldTrimCaches = trimCaches,
                batteryTempCelsius = reading.batteryTempCelsius,
                batteryLevelPercent = reading.batteryLevelPercent,
                isCharging = reading.isCharging,
                isPowerSaveMode = reading.isPowerSaveMode,
                thermalHeadroomSeconds = reading.thermalHeadroomSeconds,
                adviceSummary = advice,
                totalRecommendationEvents = eventSequence.get(),
                updatedAtMs = reading.timestampMs
            )
            _snapshot.value = next
            next
        }

        emittedEvent?.let { _events.tryEmit(it) }
        return updatedSnapshot
    }

    fun recentEvents(): List<ThermalRecommendationEvent> = history.toList()

    fun clearHistory() {
        history.clear()
    }

    private fun registerPlatformCallbacksLocked() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val parsed = hardwareReader.parseBatteryIntent(intent)
                evaluateReading(parsed)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            batteryReceiver = receiver
        }

        val pm = powerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                val current = hardwareReader.readCurrent().copy(
                    thermalStatusCode = status,
                    timestampMs = System.currentTimeMillis()
                )
                evaluateReading(current)
            }
            runCatching {
                pm.addThermalStatusListener(listener)
                thermalListener = listener
            }
        }
    }

    private fun computeRecommendedProfile(
        severity: ThermalSeverity,
        batteryTempC: Float,
        batteryLevel: Int,
        isCharging: Boolean,
        isPowerSaveMode: Boolean
    ): PowerProfileRecommendation {
        return when {
            severity.code >= ThermalSeverity.CRITICAL.code || batteryTempC >= TEMP_EMERGENCY_C ->
                PowerProfileRecommendation.EMERGENCY_COOLDOWN

            severity == ThermalSeverity.SEVERE ||
                severity == ThermalSeverity.MODERATE ||
                batteryTempC >= TEMP_THROTTLE_C ->
                PowerProfileRecommendation.THERMAL_THROTTLE

            severity == ThermalSeverity.LIGHT ||
                isPowerSaveMode ||
                batteryTempC >= TEMP_BALANCED_C ||
                (!isCharging && batteryLevel <= LOW_BATTERY_PERCENT) ->
                PowerProfileRecommendation.BALANCED

            else -> PowerProfileRecommendation.PERFORMANCE
        }
    }

    private fun buildAdviceSummary(
        profile: PowerProfileRecommendation,
        severity: ThermalSeverity,
        reading: ThermalPowerReading,
        suggestedRefreshRate: RefreshRatePreference
    ): String {
        val tempFormatted = String.format("%.1f°C", reading.batteryTempCelsius)
        return when (profile) {
            PowerProfileRecommendation.PERFORMANCE ->
                "Nominal thermal state (${severity.label}, $tempFormatted, ${reading.batteryLevelPercent}%): ${suggestedRefreshRate.label} unlocked"
            PowerProfileRecommendation.BALANCED ->
                "Balanced profile (${severity.label}, $tempFormatted, powerSave=${reading.isPowerSaveMode}): cap display to ${suggestedRefreshRate.label}"
            PowerProfileRecommendation.THERMAL_THROTTLE ->
                "Thermal throttle advised (${severity.label}, $tempFormatted): pause background sync, trim cache, cap at ${suggestedRefreshRate.label}"
            PowerProfileRecommendation.EMERGENCY_COOLDOWN ->
                "Emergency cooldown (${severity.label}, $tempFormatted): release heavy caches, cap at ${suggestedRefreshRate.label}, cool device"
        }
    }

    companion object {
        private const val TEMP_BALANCED_C = 36.5f
        private const val TEMP_THROTTLE_C = 40.5f
        private const val TEMP_EMERGENCY_C = 45.0f
        private const val LOW_BATTERY_PERCENT = 15
        private const val MAX_EVENT_HISTORY = 64
    }
}
