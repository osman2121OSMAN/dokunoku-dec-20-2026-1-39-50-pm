package com.example.hardware

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import com.example.service.SmartReaderAccessibilityService

data class DeviceTelemetry(
    val modelLabel: String,
    val androidVersionLabel: String,
    val primaryAbi: String,
    val maxRefreshRateHz: Int,
    val currentRefreshRateHz: Int,
    val isBatteryUnrestricted: Boolean
)

data class SystemPermissionSnapshot(
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false
)

/**
 * POCO F9 Ultra / HyperOS 4 izin kontrolü ve doğrudan sistem ayarları kısayolları.
 * (QUERY_ALL_PACKAGES veya NotificationListener bağımlılığı yok.)
 */
object HyperOsOptimizer {
    fun readTelemetry(context: Context): DeviceTelemetry {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display: Display? = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val maxHz = runCatching {
            display?.supportedModes?.maxOfOrNull { it.refreshRate }?.toInt() ?: 60
        }.getOrDefault(60)
        val currentHz = runCatching { display?.refreshRate?.toInt() ?: 60 }.getOrDefault(60)
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "arm64-v8a" }

        return DeviceTelemetry(
            modelLabel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersionLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            primaryAbi = abi,
            maxRefreshRateHz = maxHz,
            currentRefreshRateHz = currentHz,
            isBatteryUnrestricted = powerManager.isIgnoringBatteryOptimizations(context.packageName)
        )
    }

    fun readPermissionSnapshot(context: Context): SystemPermissionSnapshot {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return SystemPermissionSnapshot(
            accessibilityEnabled = isAccessibilityServiceEnabled(context),
            overlayGranted = Settings.canDrawOverlays(context),
            batteryUnrestricted = powerManager.isIgnoringBatteryOptimizations(context.packageName)
        )
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val expectedComponent = ComponentName(context, SmartReaderAccessibilityService::class.java)
        val flatFull = expectedComponent.flattenToString()
        val flatShort = expectedComponent.flattenToShortString()
        val enabled = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        return enabled.split(':').any { it.equals(flatFull, ignoreCase = true) || it.equals(flatShort, ignoreCase = true) }
    }

    fun openAccessibilitySettings(context: Context): Boolean = safeLaunch(
        context,
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    )

    fun openOverlayPermissionSettings(context: Context): Boolean = safeLaunch(
        context,
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
    ) || safeLaunch(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))

    fun openBatterySettings(context: Context): Boolean = safeLaunch(
        context,
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    ) || openAppDetails(context)

    fun openHyperOsAutoStart(context: Context): Boolean {
        val intents = listOf(
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            },
            Intent("miui.intent.action.OP_AUTO_START").apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            }
        )
        for (i in intents) {
            if (safeLaunch(context, i)) return true
        }
        return openAppDetails(context)
    }

    fun openTtsSettings(context: Context): Boolean = safeLaunch(
        context,
        Intent("com.android.settings.TTS_SETTINGS")
    ) || safeLaunch(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openAppDetails(context: Context): Boolean = safeLaunch(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    )

    private fun safeLaunch(context: Context, intent: Intent): Boolean {
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
