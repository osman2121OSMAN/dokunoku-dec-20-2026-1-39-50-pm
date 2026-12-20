package com.master.sandbox.core.display

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class RefreshRatePreference(val targetHz: Float, val label: String) {
    AUTO(0f, "Auto"),
    HZ_60(60f, "60 Hz"),
    HZ_90(90f, "90 Hz"),
    HZ_120(120f, "120 Hz"),
    HZ_144(144f, "144 Hz");

    companion object {
        fun fromName(raw: String?): RefreshRatePreference {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
        }
    }
}

enum class ScreenOrientationLock(val activityInfoOrientation: Int, val label: String) {
    AUTO(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, "Auto"),
    PORTRAIT(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, "Portrait"),
    LANDSCAPE(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, "Landscape");

    companion object {
        fun fromName(raw: String?): ScreenOrientationLock {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
        }
    }
}

data class DisplayModeInfo(
    val modeId: Int,
    val widthPx: Int,
    val heightPx: Int,
    val refreshRateHz: Float
)

data class AppDisplayProfile(
    val packageName: String,
    val preferredRefreshRate: RefreshRatePreference = RefreshRatePreference.AUTO,
    val immersiveSticky: Boolean = false,
    val orientationLock: ScreenOrientationLock = ScreenOrientationLock.AUTO,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class DisplayApplyReport(
    val packageName: String,
    val appliedModeId: Int?,
    val selectedRefreshRateHz: Float,
    val immersiveStickyApplied: Boolean,
    val orientationLockApplied: ScreenOrientationLock,
    val supportedRefreshRates: List<Float>,
    val note: String
)

class DisplayProfileManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val profiles = ConcurrentHashMap<String, AppDisplayProfile>()
    private val _profilesFlow = MutableStateFlow<Map<String, AppDisplayProfile>>(emptyMap())
    val profilesFlow: StateFlow<Map<String, AppDisplayProfile>> = _profilesFlow.asStateFlow()

    init {
        loadFromPrefs()
    }

    fun saveProfile(profile: AppDisplayProfile): AppDisplayProfile {
        val cleanPkg = validatePackageName(profile.packageName)
        val normalized = profile.copy(
            packageName = cleanPkg,
            updatedAtMs = System.currentTimeMillis()
        )
        profiles[cleanPkg] = normalized
        persistProfile(normalized)
        emitSnapshot()
        return normalized
    }

    fun setRefreshRate(packageName: String, preference: RefreshRatePreference): AppDisplayProfile {
        val current = getProfile(packageName)
        return saveProfile(current.copy(preferredRefreshRate = preference))
    }

    fun setImmersiveSticky(packageName: String, enabled: Boolean): AppDisplayProfile {
        val current = getProfile(packageName)
        return saveProfile(current.copy(immersiveSticky = enabled))
    }

    fun setOrientationLock(packageName: String, lock: ScreenOrientationLock): AppDisplayProfile {
        val current = getProfile(packageName)
        return saveProfile(current.copy(orientationLock = lock))
    }

    fun getProfile(packageName: String): AppDisplayProfile {
        val cleanPkg = validatePackageName(packageName)
        return profiles[cleanPkg] ?: AppDisplayProfile(packageName = cleanPkg)
    }

    fun removeProfile(packageName: String): Boolean {
        val cleanPkg = validatePackageName(packageName)
        val removed = profiles.remove(cleanPkg) != null
        prefs.edit().remove(profileKey(cleanPkg)).apply()
        if (removed) {
            emitSnapshot()
        }
        return removed
    }

    fun clearAllProfiles() {
        profiles.clear()
        prefs.edit().clear().apply()
        emitSnapshot()
    }

    fun applyProfileToActivity(activity: Activity, packageName: String): DisplayApplyReport {
        val profile = getProfile(packageName)
        val window = activity.window

        // 1. Apply orientation lock
        activity.requestedOrientation = profile.orientationLock.activityInfoOrientation

        // 2. Apply immersive sticky system bar policy & cutout compatibility
        if (window != null) {
            runCatching {
                WindowCompat.setDecorFitsSystemWindows(window, !profile.immersiveSticky)
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                if (profile.immersiveSticky) {
                    controller.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode = if (profile.immersiveSticky) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
                window.attributes = lp
            }
        }

        // 3. Apply preferred refresh rate (60 / 90 / 120 / 144 Hz / Auto)
        val displayModes = readDisplayModes(activity)
        val currentMode = readCurrentMode(activity)
        val selectedMode = selectBestDisplayMode(
            preference = profile.preferredRefreshRate,
            supportedModes = displayModes,
            currentWidthPx = currentMode?.widthPx,
            currentHeightPx = currentMode?.heightPx
        )

        if (window != null) {
            val lp = window.attributes
            if (profile.preferredRefreshRate == RefreshRatePreference.AUTO) {
                lp.preferredDisplayModeId = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lp.preferredRefreshRate = 0f
                }
            } else {
                if (selectedMode != null) {
                    lp.preferredDisplayModeId = selectedMode.modeId
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lp.preferredRefreshRate = selectedMode?.refreshRateHz
                        ?: profile.preferredRefreshRate.targetHz
                }
            }
            window.attributes = lp
        }

        val supportedRates = displayModes.map { it.refreshRateHz }.distinct().sorted()
        val effectiveHz = when {
            profile.preferredRefreshRate == RefreshRatePreference.AUTO -> currentMode?.refreshRateHz ?: 0f
            selectedMode != null -> selectedMode.refreshRateHz
            else -> profile.preferredRefreshRate.targetHz
        }
        val note = when {
            profile.preferredRefreshRate == RefreshRatePreference.AUTO -> "Auto refresh rate active"
            selectedMode != null -> "Matched display mode #${selectedMode.modeId} (${selectedMode.refreshRateHz} Hz)"
            else -> "Requested ${profile.preferredRefreshRate.targetHz} Hz preference"
        }

        return DisplayApplyReport(
            packageName = profile.packageName,
            appliedModeId = selectedMode?.modeId,
            selectedRefreshRateHz = effectiveHz,
            immersiveStickyApplied = profile.immersiveSticky,
            orientationLockApplied = profile.orientationLock,
            supportedRefreshRates = supportedRates,
            note = note
        )
    }

    fun selectBestDisplayMode(
        preference: RefreshRatePreference,
        supportedModes: List<DisplayModeInfo>,
        currentWidthPx: Int? = null,
        currentHeightPx: Int? = null
    ): DisplayModeInfo? {
        if (preference == RefreshRatePreference.AUTO || supportedModes.isEmpty()) {
            return null
        }
        val targetHz = preference.targetHz
        val sameResolutionModes = if (currentWidthPx != null && currentHeightPx != null) {
            supportedModes.filter {
                it.widthPx == currentWidthPx && it.heightPx == currentHeightPx
            }.ifEmpty { supportedModes }
        } else {
            supportedModes
        }

        val exactOrNear = sameResolutionModes
            .filter { abs(it.refreshRateHz - targetHz) <= 0.6f }
            .minByOrNull { abs(it.refreshRateHz - targetHz) }
        if (exactOrNear != null) return exactOrNear

        // If 144Hz is requested on a 120Hz panel, pick the highest refresh rate <= targetHz (or closest overall)
        val atOrBelowTarget = sameResolutionModes
            .filter { it.refreshRateHz <= targetHz + 0.5f }
            .maxByOrNull { it.refreshRateHz }
        return atOrBelowTarget ?: sameResolutionModes.minByOrNull { abs(it.refreshRateHz - targetHz) }
    }

    private fun readDisplayModes(activity: Activity): List<DisplayModeInfo> {
        val display = resolveDisplay(activity) ?: return emptyList()
        return runCatching {
            display.supportedModes.map { mode ->
                DisplayModeInfo(
                    modeId = mode.modeId,
                    widthPx = mode.physicalWidth,
                    heightPx = mode.physicalHeight,
                    refreshRateHz = mode.refreshRate
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun readCurrentMode(activity: Activity): DisplayModeInfo? {
        val display = resolveDisplay(activity) ?: return null
        return runCatching {
            val mode = display.mode
            DisplayModeInfo(
                modeId = mode.modeId,
                widthPx = mode.physicalWidth,
                heightPx = mode.physicalHeight,
                refreshRateHz = mode.refreshRate
            )
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun resolveDisplay(activity: Activity): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { activity.display }.getOrNull()
        } else {
            runCatching { activity.windowManager?.defaultDisplay }.getOrNull()
        }
    }

    private fun loadFromPrefs() {
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(KEY_PREFIX) || value !is String) return@forEach
            val pkg = key.removePrefix(KEY_PREFIX)
            runCatching {
                val json = JSONObject(value)
                val profile = AppDisplayProfile(
                    packageName = pkg,
                    preferredRefreshRate = RefreshRatePreference.fromName(json.optString("refreshRate")),
                    immersiveSticky = json.optBoolean("immersiveSticky", false),
                    orientationLock = ScreenOrientationLock.fromName(json.optString("orientationLock")),
                    updatedAtMs = json.optLong("updatedAtMs", System.currentTimeMillis())
                )
                profiles[pkg] = profile
            }
        }
        emitSnapshot()
    }

    private fun persistProfile(profile: AppDisplayProfile) {
        val json = JSONObject().apply {
            put("refreshRate", profile.preferredRefreshRate.name)
            put("immersiveSticky", profile.immersiveSticky)
            put("orientationLock", profile.orientationLock.name)
            put("updatedAtMs", profile.updatedAtMs)
        }
        prefs.edit().putString(profileKey(profile.packageName), json.toString()).apply()
    }

    private fun emitSnapshot() {
        _profilesFlow.value = profiles.toMap()
    }

    private fun profileKey(packageName: String): String = "$KEY_PREFIX$packageName"

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    companion object {
        private const val PREFS_NAME = "master_sandbox_display_profiles"
        private const val KEY_PREFIX = "profile_"
    }
}
