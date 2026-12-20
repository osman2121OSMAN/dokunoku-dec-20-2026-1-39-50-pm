package com.master.sandbox.ui.screens.sandbox

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.master.sandbox.core.compat.ApiCompatAuditReport
import com.master.sandbox.core.compat.CompatCheckStatus
import com.master.sandbox.core.compat.SlotSignatureRecord
import com.master.sandbox.core.crash.RecoverySummaryReport
import com.master.sandbox.core.display.AppDisplayProfile
import com.master.sandbox.core.display.RefreshRatePreference
import com.master.sandbox.core.display.ScreenOrientationLock
import com.master.sandbox.core.performance.GameModeState
import com.master.sandbox.core.performance.ResourceMonitorSnapshot
import com.master.sandbox.core.performance.SandboxCacheStats
import com.master.sandbox.core.performance.ThermalPowerSnapshot
import com.master.sandbox.core.security.SandboxPermissionCategory
import com.master.sandbox.core.security.SandboxPermissionMode
import com.master.sandbox.core.security.SlotPermissionMatrix
import com.master.sandbox.domain.model.SandboxApp

data class SlotControlsSnapshot(
    val resourceSnapshot: ResourceMonitorSnapshot = ResourceMonitorSnapshot(),
    val thermalSnapshot: ThermalPowerSnapshot = ThermalPowerSnapshot(),
    val cacheStats: SandboxCacheStats? = null,
    val gameModeState: GameModeState = GameModeState(),
    val displayProfile: AppDisplayProfile? = null,
    val permissionMatrix: SlotPermissionMatrix? = null,
    val signatureRecord: SlotSignatureRecord? = null,
    val compatReport: ApiCompatAuditReport? = null,
    val recoveryReport: RecoverySummaryReport? = null,
    val backupCount: Int = 0,
    val lastStatusMessage: String? = null
)

interface SlotControlsCallbacks {
    fun onRefreshTelemetry() {}
    fun onClearCache() {}
    fun onToggleGameMode(app: SandboxApp, enable: Boolean) {}
    fun onUpdateRefreshRate(app: SandboxApp, rate: RefreshRatePreference) {}
    fun onUpdateImmersive(app: SandboxApp, enabled: Boolean) {}
    fun onUpdateOrientation(app: SandboxApp, lock: ScreenOrientationLock) {}
    fun onCreateBackup(app: SandboxApp) {}
    fun onRestoreLatestBackup(app: SandboxApp) {}
    fun onUpdatePermission(app: SandboxApp, category: SandboxPermissionCategory, mode: SandboxPermissionMode) {}
    fun onAuditCompatAndSignature(app: SandboxApp, autoFixReadOnly: Boolean) {}
    fun onRefreshRecoveryReport(app: SandboxApp) {}
    fun onLaunchSafeMode(app: SandboxApp) {}

    companion object {
        val NoOp = object : SlotControlsCallbacks {}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlotDetailsSheet(
    app: SandboxApp,
    controls: SlotControlsSnapshot,
    callbacks: SlotControlsCallbacks,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val displayProfile = controls.displayProfile ?: AppDisplayProfile(packageName = app.packageName)
    val isGameModeThisSlot = controls.gameModeState.isGameModeActive &&
        controls.gameModeState.activePackageName == app.packageName &&
        controls.gameModeState.activeSlotId == app.slotId

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag("slot_details_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CachedAppIcon(iconPath = app.iconPath, size = 40.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${app.appName} (Slot #${app.slotId})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_slot_details_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close controls")
                }
            }

            if (!controls.lastStatusMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().testTag("slot_controls_status_banner")
                ) {
                    Text(
                        text = controls.lastStatusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // 1. ResourceMonitor + ThermalPowerMonitor + SandboxCachePool + GameModeController
            ControlSectionCard(
                title = "Performance, Thermal & Cache",
                icon = Icons.Rounded.Memory
            ) {
                val res = controls.resourceSnapshot
                val thermal = controls.thermalSnapshot
                val cache = controls.cacheStats
                val hitPct = cache?.let { String.format("%.0f%%", it.overallHitRatio * 100.0) } ?: "0%"

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MiniMetric("RAM PSS/RSS", "${String.format("%.1f", res.totalPssMb)} / ${String.format("%.1f", res.totalRssMb)} MB")
                    MiniMetric("CPU / Threads", "${String.format("%.1f%%", res.totalEstimatedCpuPercent)} / ${res.totalThreadCount}")
                    MiniMetric("Cache Hit", hitPct)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Thermostat,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "${thermal.severity.label} · ${String.format("%.1f°C", thermal.batteryTempCelsius)} · ${thermal.recommendedProfile.label} (${thermal.suggestedRefreshRate.label})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SportsEsports,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text("Game Mode Boost", style = MaterialTheme.typography.bodyMedium)
                    }
                    Switch(
                        checked = isGameModeThisSlot,
                        onCheckedChange = { enable -> callbacks.onToggleGameMode(app, enable) },
                        modifier = Modifier.testTag("slot_game_mode_switch")
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = callbacks::onRefreshTelemetry,
                        modifier = Modifier.height(48.dp).testTag("slot_refresh_telemetry_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Refresh")
                    }
                    OutlinedButton(
                        onClick = callbacks::onClearCache,
                        modifier = Modifier.height(48.dp).testTag("slot_clear_cache_button")
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear Cache")
                    }
                }
            }

            // 2. DisplayProfileManager
            ControlSectionCard(
                title = "Display Profile",
                icon = Icons.Rounded.DisplaySettings
            ) {
                Text("Refresh Rate", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RefreshRatePreference.entries.forEach { rate ->
                        FilterChip(
                            selected = displayProfile.preferredRefreshRate == rate,
                            onClick = { callbacks.onUpdateRefreshRate(app, rate) },
                            label = { Text(rate.label) },
                            modifier = Modifier.testTag("display_rate_${rate.name.lowercase()}")
                        )
                    }
                }

                Text("Orientation Lock", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ScreenOrientationLock.entries.forEachIndexed { index, lock ->
                        SegmentedButton(
                            selected = displayProfile.orientationLock == lock,
                            onClick = { callbacks.onUpdateOrientation(app, lock) },
                            shape = SegmentedButtonDefaults.itemShape(index, ScreenOrientationLock.entries.size),
                            modifier = Modifier.testTag("display_orient_${lock.name.lowercase()}"),
                            label = { Text(lock.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Immersive Fullscreen", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = displayProfile.immersiveSticky,
                        onCheckedChange = { callbacks.onUpdateImmersive(app, it) },
                        modifier = Modifier.testTag("display_immersive_switch")
                    )
                }
            }

            // 3. SnapshotBackupManager
            ControlSectionCard(
                title = "Snapshot Backup (SHA-256 ZIP)",
                icon = Icons.Rounded.Backup
            ) {
                Text(
                    text = "Saved snapshots: ${controls.backupCount} (data, shared_prefs, databases)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { callbacks.onCreateBackup(app) },
                        modifier = Modifier.height(48.dp).testTag("slot_backup_now_button")
                    ) {
                        Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Backup")
                    }
                    OutlinedButton(
                        onClick = { callbacks.onRestoreLatestBackup(app) },
                        enabled = controls.backupCount > 0,
                        modifier = Modifier.height(48.dp).testTag("slot_restore_backup_button")
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Restore")
                    }
                }
            }

            // 4. PermissionSandboxManager
            ControlSectionCard(
                title = "Permission Sandbox Matrix",
                icon = Icons.Rounded.Security
            ) {
                SandboxPermissionCategory.entries.forEach { category ->
                    val currentMode = controls.permissionMatrix?.modeFor(category) ?: SandboxPermissionMode.DENY
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SandboxPermissionMode.entries.forEachIndexed { index, mode ->
                                SegmentedButton(
                                    selected = currentMode == mode,
                                    onClick = { callbacks.onUpdatePermission(app, category, mode) },
                                    shape = SegmentedButtonDefaults.itemShape(index, SandboxPermissionMode.entries.size),
                                    modifier = Modifier.testTag("perm_${category.name.lowercase()}_${mode.name.lowercase()}"),
                                    label = {
                                        Text(
                                            text = if (mode == SandboxPermissionMode.MOCK_EMPTY) "MOCK" else mode.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 5. SignatureCompatManager + ApiCompatGuard
            ControlSectionCard(
                title = "Compatibility & Signature Audit",
                icon = Icons.Rounded.VerifiedUser
            ) {
                controls.signatureRecord?.let { sig ->
                    Text(
                        text = "SHA-256: ${sig.primarySha256.take(24)}… (${sig.source.name})",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary
                    )
                } ?: Text(
                    text = "Signature baseline not captured yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                controls.compatReport?.let { report ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    report.checks.forEach { check ->
                        val statusColor = when (check.status) {
                            CompatCheckStatus.PASS -> MaterialTheme.colorScheme.secondary
                            CompatCheckStatus.WARN -> MaterialTheme.colorScheme.tertiary
                            CompatCheckStatus.FAIL -> MaterialTheme.colorScheme.error
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = check.category.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = check.status.name,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = statusColor
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { callbacks.onAuditCompatAndSignature(app, false) },
                        modifier = Modifier.height(48.dp).testTag("slot_audit_compat_button")
                    ) {
                        Text("Audit Compat & Sign")
                    }
                    OutlinedButton(
                        onClick = { callbacks.onAuditCompatAndSignature(app, true) },
                        modifier = Modifier.height(48.dp).testTag("slot_fix_readonly_button")
                    ) {
                        Text("Fix 0444")
                    }
                }
            }

            // 6. RecoveryManager
            ControlSectionCard(
                title = "Crash Recovery & Safe Mode",
                icon = Icons.Rounded.HealthAndSafety
            ) {
                val report = controls.recoveryReport
                Text(
                    text = report?.summaryText ?: "Inspect isolated crash reports or start this slot without extra hooks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (report?.safeModeRecommended == true) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { callbacks.onRefreshRecoveryReport(app) },
                        modifier = Modifier.height(48.dp).testTag("slot_crash_report_button")
                    ) {
                        Text("Crash Report")
                    }
                    Button(
                        onClick = { callbacks.onLaunchSafeMode(app) },
                        modifier = Modifier.height(48.dp).testTag("slot_safe_mode_button")
                    ) {
                        Text(if (report?.safeModeActive == true) "Safe Mode Active" else "Open Safe Mode")
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlSectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Text(text = title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            }
            content()
        }
    }
}

@Composable
private fun MiniMetric(label: String, value: String) {
    Column {
        Text(text = value, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.onSurface)
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
