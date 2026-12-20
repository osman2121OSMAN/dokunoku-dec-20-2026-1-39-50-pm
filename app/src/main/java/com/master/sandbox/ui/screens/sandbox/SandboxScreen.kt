package com.master.sandbox.ui.screens.sandbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.master.sandbox.core.net.GlobalNetStatsSnapshot
import com.master.sandbox.core.net.SandboxNetworkMode
import com.master.sandbox.core.net.SlotNetStats
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.domain.model.ScannedAppInfo
import com.master.sandbox.ui.SandboxAppsUiState
import com.master.sandbox.ui.SandboxAppsViewModel
import com.master.sandbox.ui.components.EmptyStatePanel
import com.master.sandbox.ui.components.MetricTile
import com.master.sandbox.ui.components.SectionHeader

@Composable
fun SandboxScreen(
    uiState: SandboxAppsUiState,
    onDashboardSearchChange: (String) -> Unit,
    onOpenAppPicker: () -> Unit,
    onCloseAppPicker: () -> Unit,
    onPickerSearchChange: (String) -> Unit,
    onToggleHideSystem: (Boolean) -> Unit,
    onToggleGamesOnly: (Boolean) -> Unit,
    onRescanInstalled: () -> Unit,
    onStartImport: (ScannedAppInfo, Boolean, Boolean, Boolean) -> Unit,
    onCancelImport: () -> Unit,
    onRetryImport: () -> Unit,
    onDismissImportError: () -> Unit,
    onPrepareClonePreview: (String) -> Unit,
    onCloneSlot: (SandboxApp, Boolean) -> Unit,
    onResetSlotData: (SandboxApp) -> Unit,
    onDeleteSlot: (SandboxApp) -> Unit,
    onUpdatePolicy: (SandboxApp, Boolean, Boolean, Boolean) -> Unit,
    onSelectNetworkMode: (SandboxApp, SandboxNetworkMode) -> Unit = { _, _ -> },
    onRecalculateSizes: () -> Unit,
    onRetryAction: () -> Unit,
    onDismissActionError: () -> Unit,
    slotControlsProvider: (SandboxApp) -> SlotControlsSnapshot = { SlotControlsSnapshot() },
    slotControlsCallbacks: SlotControlsCallbacks = SlotControlsCallbacks.NoOp,
    onOpenSlotControls: (SandboxApp) -> Unit = {},
    isVaultLockedOrEnabled: Boolean = false,
    onOpenVaultSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var cloneTargetApp by remember { mutableStateOf<SandboxApp?>(null) }
    var resetTargetApp by remember { mutableStateOf<SandboxApp?>(null) }
    var deleteTargetApp by remember { mutableStateOf<SandboxApp?>(null) }
    var controlsTargetApp by remember { mutableStateOf<SandboxApp?>(null) }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("sandbox_lazy_column"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                SandboxHeroHeader(
                    totalCount = uiState.totalSandboxedCount,
                    totalSizeBytes = uiState.totalDiskUsageBytes,
                    onAddApp = onOpenAppPicker,
                    onRecalculate = onRecalculateSizes,
                    isVaultEnabled = isVaultLockedOrEnabled,
                    onOpenVaultSettings = onOpenVaultSettings
                )
            }

            if (uiState.actionError != null) {
                item {
                    SandboxErrorCard(
                        title = uiState.actionError.title,
                        message = uiState.actionError.message,
                        onRetry = onRetryAction,
                        onDismiss = onDismissActionError
                    )
                }
            }

            if (uiState.totalSandboxedCount > 0) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MetricTile(
                            label = "Isolated Slots",
                            value = "${uiState.totalSandboxedCount}",
                            icon = Icons.Rounded.Apps,
                            accentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "Total Disk Usage",
                            value = formatByteSize(uiState.totalDiskUsageBytes),
                            icon = Icons.Rounded.Storage,
                            accentColor = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                item {
                    GlobalNetTelemetryBanner(netStats = uiState.netStats)
                }

                item {
                    OutlinedTextField(
                        value = uiState.dashboardSearchQuery,
                        onValueChange = onDashboardSearchChange,
                        placeholder = { Text(stringResource(R.string.label_search_sandbox_apps)) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        trailingIcon = if (uiState.dashboardSearchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { onDashboardSearchChange("") }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.desc_clear_search)
                                    )
                                }
                            }
                        } else null,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sandbox_dashboard_search_input")
                    )
                }
            }

            item {
                SectionHeader(
                    title = "Sandboxed Applications",
                    subtitle = if (uiState.totalSandboxedCount == 0) {
                        "Import an installed APK/game into an isolated slot"
                    } else {
                        "${uiState.sandboxApps.size} slot(s) displayed"
                    }
                )
            }

            if (uiState.sandboxApps.isEmpty()) {
                item {
                    EmptyStatePanel(
                        icon = Icons.Rounded.Apps,
                        title = stringResource(R.string.empty_sandbox_title),
                        description = stringResource(R.string.empty_sandbox_desc)
                    )
                }
            } else {
                items(
                    items = uiState.sandboxApps,
                    key = { "${it.packageName}:${it.slotId}" }
                ) { app ->
                    val isBusy = uiState.busySlotKey == SandboxAppsViewModel.slotKey(app)
                    val slotStats = uiState.netStats.statsFor(app.packageName, app.slotId)
                    SandboxAppCard(
                        app = app,
                        slotStats = slotStats,
                        isBusy = isBusy,
                        onUpdatePolicy = { adBlock, gmsBlock, offline ->
                            onUpdatePolicy(app, adBlock, gmsBlock, offline)
                        },
                        onSelectNetworkMode = { mode ->
                            onSelectNetworkMode(app, mode)
                        },
                        onRequestClone = {
                            onPrepareClonePreview(app.packageName)
                            cloneTargetApp = app
                        },
                        onRequestControls = {
                            onOpenSlotControls(app)
                            controlsTargetApp = app
                        },
                        onRequestReset = { resetTargetApp = app },
                        onRequestDelete = { deleteTargetApp = app }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    if (uiState.showAppPicker) {
        AppPickerDialog(
            uiState = uiState,
            onSearchQueryChange = onPickerSearchChange,
            onToggleHideSystem = onToggleHideSystem,
            onToggleGamesOnly = onToggleGamesOnly,
            onRescan = onRescanInstalled,
            onSelectApp = onStartImport,
            onDismiss = onCloseAppPicker
        )
    }

    ImportProgressDialog(
        state = uiState.importModalState,
        onCancelImport = onCancelImport,
        onRetryImport = onRetryImport,
        onDismissError = onDismissImportError
    )

    cloneTargetApp?.let { target ->
        CloneSlotDialog(
            app = target,
            nextSlotId = uiState.nextCloneSlotPreview,
            onDismiss = { cloneTargetApp = null },
            onConfirm = { includeUserData ->
                onCloneSlot(target, includeUserData)
                cloneTargetApp = null
            }
        )
    }

    resetTargetApp?.let { target ->
        AlertDialog(
            onDismissRequest = { resetTargetApp = null },
            title = { Text(stringResource(R.string.dialog_reset_title)) },
            text = {
                Text(
                    "${target.appName} (Slot #${target.slotId}): ${stringResource(R.string.dialog_reset_desc)}"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onResetSlotData(target)
                        resetTargetApp = null
                    },
                    modifier = Modifier.testTag("confirm_reset_slot_button")
                ) {
                    Text(stringResource(R.string.action_reset_data))
                }
            },
            dismissButton = {
                TextButton(onClick = { resetTargetApp = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    deleteTargetApp?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTargetApp = null },
            title = { Text(stringResource(R.string.dialog_delete_slot_title)) },
            text = {
                Text(
                    "${target.appName} (Slot #${target.slotId}): ${stringResource(R.string.dialog_delete_slot_desc)}"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteSlot(target)
                        deleteTargetApp = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_delete_slot_button")
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetApp = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    controlsTargetApp?.let { target ->
        SlotDetailsSheet(
            app = target,
            controls = slotControlsProvider(target),
            callbacks = slotControlsCallbacks,
            onDismiss = { controlsTargetApp = null }
        )
    }
}

@Composable
private fun SandboxHeroHeader(
    totalCount: Int,
    totalSizeBytes: Long,
    onAddApp: () -> Unit,
    onRecalculate: () -> Unit,
    isVaultEnabled: Boolean = false,
    onOpenVaultSettings: (() -> Unit)? = null
) {
    val gradient = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
            MaterialTheme.colorScheme.surfaceContainerLow
        )
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                shape = MaterialTheme.shapes.large
            ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(gradient)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sandbox Workspace",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (totalCount > 0) {
                            "$totalCount slot(s) · ${formatByteSize(totalSizeBytes)} · SHA-256 & 0444 APK"
                        } else {
                            "Multi-slot APK/OBB isolation with read-only Android 14+ compliance"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onOpenVaultSettings != null) {
                        IconButton(
                            onClick = onOpenVaultSettings,
                            modifier = Modifier.testTag("open_vault_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Vault security lock settings",
                                tint = if (isVaultEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                    if (totalCount > 0) {
                        IconButton(
                            onClick = onRecalculate,
                            modifier = Modifier.testTag("recalculate_slots_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.action_refresh)
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onAddApp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("add_sandbox_app_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.action_add_app))
            }
        }
    }
}

@Composable
private fun GlobalNetTelemetryBanner(netStats: GlobalNetStatsSnapshot) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium
            )
            .testTag("global_net_telemetry_banner"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            NetCounterPill(
                label = "Ads Blocked",
                count = netStats.totalAdsBlocked,
                accentColor = MaterialTheme.colorScheme.secondary,
                testTag = "global_ads_blocked_count"
            )
            NetCounterPill(
                label = "GMS Blocked",
                count = netStats.totalGmsBlocked,
                accentColor = MaterialTheme.colorScheme.tertiary,
                testTag = "global_gms_blocked_count"
            )
            NetCounterPill(
                label = "Offline Blocked",
                count = netStats.totalOfflineBlocked,
                accentColor = MaterialTheme.colorScheme.primary,
                testTag = "global_offline_blocked_count"
            )
        }
    }
}

@Composable
private fun NetCounterPill(
    label: String,
    count: Long,
    accentColor: androidx.compose.ui.graphics.Color,
    testTag: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.testTag(testTag)
    ) {
        Text(
            text = "$count",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = accentColor,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SandboxAppCard(
    app: SandboxApp,
    slotStats: SlotNetStats,
    isBusy: Boolean,
    onUpdatePolicy: (adBlock: Boolean, gmsBlock: Boolean, offline: Boolean) -> Unit,
    onSelectNetworkMode: (SandboxNetworkMode) -> Unit,
    onRequestClone: () -> Unit,
    onRequestControls: () -> Unit,
    onRequestReset: () -> Unit,
    onRequestDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.large
            )
            .testTag("sandbox_app_card_${app.packageName}_${app.slotId}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CachedAppIcon(iconPath = app.iconPath, size = 48.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = app.appName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "Slot #${app.slotId}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "v${app.versionName} · ${formatByteSize(app.totalSizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PolicyStatusChip(
                    label = stringResource(R.string.label_policy_adblock),
                    enabled = app.adBlockEnabled,
                    activeColor = MaterialTheme.colorScheme.secondary
                )
                PolicyStatusChip(
                    label = stringResource(R.string.label_policy_gmsblock),
                    enabled = app.gmsBlockEnabled,
                    activeColor = MaterialTheme.colorScheme.tertiary
                )
                PolicyStatusChip(
                    label = stringResource(R.string.label_policy_offline),
                    enabled = app.offlineOnly,
                    activeColor = MaterialTheme.colorScheme.primary
                )
            }

            val currentMode = SandboxNetworkMode.fromFlags(
                adBlockEnabled = app.adBlockEnabled,
                offlineOnly = app.offlineOnly
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Network Mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("network_mode_row_${app.packageName}_${app.slotId}")
                ) {
                    SandboxNetworkMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = currentMode == mode,
                            onClick = { onSelectNetworkMode(mode) },
                            enabled = !isBusy,
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = SandboxNetworkMode.entries.size
                            ),
                            modifier = Modifier.testTag("mode_${mode.name.lowercase()}_${app.packageName}_${app.slotId}"),
                            label = {
                                Text(
                                    text = mode.displayName,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("slot_net_counters_${app.packageName}_${app.slotId}"),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Blocked Ads: ${slotStats.adsBlockedCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "GMS: ${slotStats.gmsBlockedCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "Offline: ${slotStats.offlineBlockedCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PolicySwitchRow(
                    label = "Ad-Shield / AdBlock",
                    checked = app.adBlockEnabled,
                    enabled = !isBusy,
                    testTag = "switch_adblock_${app.packageName}_${app.slotId}",
                    onCheckedChange = { checked ->
                        onUpdatePolicy(checked, app.gmsBlockEnabled, app.offlineOnly)
                    }
                )
                PolicySwitchRow(
                    label = "GMS Isolation Block",
                    checked = app.gmsBlockEnabled,
                    enabled = !isBusy,
                    testTag = "switch_gmsblock_${app.packageName}_${app.slotId}",
                    onCheckedChange = { checked ->
                        onUpdatePolicy(app.adBlockEnabled, checked, app.offlineOnly)
                    }
                )
                PolicySwitchRow(
                    label = "Offline-Only Firewall",
                    checked = app.offlineOnly,
                    enabled = !isBusy,
                    testTag = "switch_offline_${app.packageName}_${app.slotId}",
                    onCheckedChange = { checked ->
                        onUpdatePolicy(app.adBlockEnabled, app.gmsBlockEnabled, checked)
                    }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onRequestControls,
                    enabled = !isBusy,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("controls_slot_${app.packageName}_${app.slotId}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Controls")
                }
                OutlinedButton(
                    onClick = onRequestClone,
                    enabled = !isBusy,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("clone_slot_${app.packageName}_${app.slotId}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_clone_slot))
                }
                OutlinedButton(
                    onClick = onRequestReset,
                    enabled = !isBusy,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("reset_slot_${app.packageName}_${app.slotId}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_reset_data))
                }
                OutlinedButton(
                    onClick = onRequestDelete,
                    enabled = !isBusy,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("delete_slot_${app.packageName}_${app.slotId}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_delete))
                }
            }
        }
    }
}

@Composable
private fun PolicySwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun CloneSlotDialog(
    app: SandboxApp,
    nextSlotId: Int?,
    onDismiss: () -> Unit,
    onConfirm: (includeUserData: Boolean) -> Unit
) {
    var includeUserData by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_clone_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Clone ${app.appName} from Slot #${app.slotId} into ${
                        if (nextSlotId != null) "Slot #$nextSlotId" else "next available slot"
                    }. Read-only APK permissions (0444) are preserved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = includeUserData,
                        onCheckedChange = { includeUserData = it },
                        modifier = Modifier.testTag("clone_include_userdata_checkbox")
                    )
                    Text(
                        text = "Include user data & saves (uncheck for clean clone)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(includeUserData) },
                modifier = Modifier.testTag("confirm_clone_slot_button")
            ) {
                Text(stringResource(R.string.action_clone_slot))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
