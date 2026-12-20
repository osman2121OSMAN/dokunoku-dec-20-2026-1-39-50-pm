package com.master.sandbox.ui.screens.logs

import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.master.sandbox.core.crash.SandboxCrashReport
import com.master.sandbox.core.hook.HookEvent
import com.master.sandbox.core.ipc.IpcCallRecord
import com.master.sandbox.core.net.GlobalNetStatsSnapshot
import com.master.sandbox.domain.model.LogSeverity
import com.master.sandbox.domain.model.SandboxLogRecord
import com.master.sandbox.ui.SandboxUiState
import com.master.sandbox.ui.components.EmptyStatePanel
import com.master.sandbox.ui.components.SectionHeader
import com.master.sandbox.ui.components.SeverityBadge
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConsoleStreamTab(val label: String) {
    LOGS("Logs"),
    HOOKS("Hooks"),
    NET_GMS("Ad / GMS"),
    CRASHES("Crashes")
}

@Composable
fun DebugConsoleScreen(
    uiState: SandboxUiState,
    hookEvents: List<HookEvent> = emptyList(),
    ipcCalls: List<IpcCallRecord> = emptyList(),
    netStats: GlobalNetStatsSnapshot = GlobalNetStatsSnapshot(),
    crashReports: List<SandboxCrashReport> = emptyList(),
    onSearchQueryChange: (String) -> Unit,
    onSelectSeverity: (LogSeverity?) -> Unit,
    onAddManualLog: (title: String, detail: String, severity: LogSeverity) -> Unit,
    onDeleteLog: (Long) -> Unit,
    onClearAllLogs: () -> Unit,
    onExportFeedback: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showClearDialog by rememberSaveable { mutableStateOf(false) }
    var activeTab by rememberSaveable { mutableStateOf(ConsoleStreamTab.LOGS) }
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val query = uiState.searchQuery.trim()

    val filteredHookEvents = remember(hookEvents, query) {
        if (query.isEmpty()) hookEvents.reversed() else hookEvents.reversed().filter {
            it.tag.contains(query, ignoreCase = true) ||
                it.message.contains(query, ignoreCase = true) ||
                it.level.name.contains(query, ignoreCase = true)
        }
    }
    val filteredIpcCalls = remember(ipcCalls, query) {
        if (query.isEmpty()) ipcCalls.reversed() else ipcCalls.reversed().filter {
            it.serviceName.contains(query, ignoreCase = true) ||
                it.methodName.contains(query, ignoreCase = true) ||
                it.summary.contains(query, ignoreCase = true)
        }
    }
    val filteredCrashes = remember(crashReports, query) {
        if (query.isEmpty()) crashReports else crashReports.filter {
            it.packageName.contains(query, ignoreCase = true) ||
                it.exceptionClass.contains(query, ignoreCase = true) ||
                it.message.contains(query, ignoreCase = true)
        }
    }

    val exportConsoleReport: () -> Unit = {
        val text = buildExportPayload(uiState.logs, hookEvents, ipcCalls, netStats, crashReports)
        runCatching {
            val exportFile = File(context.cacheDir, "master_sandbox_debug_export.log")
            exportFile.writeText(text)
            clipboardManager.setText(AnnotatedString(text))
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Master Sandbox Debug Console Export")
                putExtra(Intent.EXTRA_TEXT, text.take(16_000))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(Intent.createChooser(shareIntent, "Export Debug Logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            onExportFeedback("Debug report copied & saved (${exportFile.name})")
        }.onFailure { err ->
            onExportFeedback("Export failed: ${err.message}")
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
                    .testTag("debug_console_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    SectionHeader(
                        title = "Live Debug Console",
                        subtitle = "${uiState.logs.size}/${uiState.totalLogCount} logs · ${hookEvents.size + ipcCalls.size} hooks · ${netStats.totalBlocked} blocked",
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = exportConsoleReport,
                                    modifier = Modifier.testTag("export_logs_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FileDownload,
                                        contentDescription = "Export debug console logs",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (uiState.totalLogCount > 0) {
                                    IconButton(
                                        onClick = { showClearDialog = true },
                                        modifier = Modifier.testTag("clear_logs_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteSweep,
                                            contentDescription = stringResource(R.string.desc_clear_all_logs),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    )
                }

                item {
                    ConsoleSummaryStrip(
                        netStats = netStats,
                        hookCount = hookEvents.size + ipcCalls.size,
                        crashCount = crashReports.size
                    )
                }

                item {
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("debug_console_tab_row")
                    ) {
                        ConsoleStreamTab.entries.forEachIndexed { index, tab ->
                            SegmentedButton(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = ConsoleStreamTab.entries.size
                                ),
                                modifier = Modifier.testTag("console_tab_${tab.name.lowercase()}"),
                                label = {
                                    Text(
                                        text = tab.label,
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

                item {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = { Text(stringResource(R.string.label_search_logs)) },
                        leadingIcon = {
                            Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                        },
                        trailingIcon = if (uiState.searchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { onSearchQueryChange("") }) {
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
                            .testTag("logs_search_input")
                    )
                }

                when (activeTab) {
                    ConsoleStreamTab.LOGS -> {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = uiState.selectedSeverityFilter == null,
                                    onClick = { onSelectSeverity(null) },
                                    label = { Text("ALL") },
                                    modifier = Modifier.testTag("filter_severity_all")
                                )
                                LogSeverity.entries.forEach { severity ->
                                    FilterChip(
                                        selected = uiState.selectedSeverityFilter == severity,
                                        onClick = {
                                            onSelectSeverity(
                                                if (uiState.selectedSeverityFilter == severity) null else severity
                                            )
                                        },
                                        label = { Text(severity.name) },
                                        modifier = Modifier.testTag("filter_severity_${severity.name.lowercase()}")
                                    )
                                }
                            }
                        }

                        if (uiState.logs.isEmpty()) {
                            item {
                                EmptyStatePanel(
                                    icon = Icons.Rounded.Terminal,
                                    title = stringResource(R.string.empty_logs_title),
                                    description = stringResource(R.string.empty_logs_desc)
                                )
                            }
                        } else {
                            items(uiState.logs, key = { it.id }) { record ->
                                LogEntryCard(
                                    record = record,
                                    onDelete = { onDeleteLog(record.id) }
                                )
                            }
                        }
                    }

                    ConsoleStreamTab.HOOKS -> {
                        if (filteredHookEvents.isEmpty() && filteredIpcCalls.isEmpty()) {
                            item {
                                EmptyStatePanel(
                                    icon = Icons.Rounded.Terminal,
                                    title = "No hook or IPC events yet",
                                    description = "Instrumentation and BinderProxy events appear here as isolated slots run."
                                )
                            }
                        } else {
                            items(filteredHookEvents.take(60)) { event ->
                                HookEventCard(event = event)
                            }
                            items(filteredIpcCalls.take(80)) { call ->
                                IpcCallCard(call = call)
                            }
                        }
                    }

                    ConsoleStreamTab.NET_GMS -> {
                        if (netStats.perSlotStats.isEmpty()) {
                            item {
                                EmptyStatePanel(
                                    icon = Icons.Rounded.Shield,
                                    title = "No blocked ad/GMS traffic yet",
                                    description = "In-process AdBlock, WebView 204 interceptor, and GMS blocker counters stream here (no VpnService)."
                                )
                            }
                        } else {
                            items(netStats.perSlotStats.values.toList()) { slotStat ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outlineVariant,
                                            MaterialTheme.shapes.medium
                                        ),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerLow
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "${slotStat.packageName} (Slot #${slotStat.slotId})",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Mode: ${slotStat.mode.displayName} · GMS Block: ${if (slotStat.gmsBlockEnabled) "ON" else "OFF"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("Ads: ${slotStat.adsBlockedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                                            Text("GMS: ${slotStat.gmsBlockedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                                            Text("Offline: ${slotStat.offlineBlockedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                            Text("Allowed: ${slotStat.allowedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ConsoleStreamTab.CRASHES -> {
                        if (filteredCrashes.isEmpty()) {
                            item {
                                EmptyStatePanel(
                                    icon = Icons.Rounded.BugReport,
                                    title = "No isolated crashes recorded",
                                    description = "When an isolated slot throws an uncaught exception, IsolatedCrashHandler contains and logs it here."
                                )
                            }
                        } else {
                            items(filteredCrashes, key = { it.crashId }) { crash ->
                                CrashReportCard(crash = crash)
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showAddDialog = true },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("add_log_fab")
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.desc_add_log_fab)
            )
        }
    }

    if (showAddDialog) {
        AddLogDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { title, detail, severity ->
                onAddManualLog(title, detail, severity)
                showAddDialog = false
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.dialog_clear_logs_title)) },
            text = { Text(stringResource(R.string.dialog_clear_logs_desc)) },
            confirmButton = {
                Button(
                    onClick = {
                        onClearAllLogs()
                        showClearDialog = false
                    },
                    modifier = Modifier.testTag("confirm_clear_logs_button")
                ) {
                    Text(stringResource(R.string.action_clear_logs))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun ConsoleSummaryStrip(
    netStats: GlobalNetStatsSnapshot,
    hookCount: Int,
    crashCount: Int
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ConsoleMiniStat("Ads", "${netStats.totalAdsBlocked}", MaterialTheme.colorScheme.secondary)
            ConsoleMiniStat("GMS", "${netStats.totalGmsBlocked}", MaterialTheme.colorScheme.tertiary)
            ConsoleMiniStat("Hooks", "$hookCount", MaterialTheme.colorScheme.primary)
            ConsoleMiniStat("Crashes", "$crashCount", if (crashCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ConsoleMiniStat(label: String, value: String, color: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = color
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HookEventCard(event: HookEvent) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "${event.level.name} · ${event.tag}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = formatter.format(Date(event.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = event.message,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun IpcCallCard(call: IpcCallRecord) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "IPC · ${call.serviceName}.${call.methodName}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (call.rewrittenResult) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatter.format(Date(call.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = call.summary,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun CrashReportCard(crash: SandboxCrashReport) {
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f), MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "${crash.packageName} (Slot #${crash.slotId})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = formatter.format(Date(crash.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "${crash.exceptionClass}: ${crash.message.ifBlank { "(no message)" }}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "proc=${crash.processName} · contained=${crash.containedInSandbox} · terminated=${crash.slotTerminated}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LogEntryCard(
    record: SandboxLogRecord,
    onDelete: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium
            ),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    SeverityBadge(severity = record.severity)
                    Text(
                        text = record.category,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_log_${record.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.desc_delete_log),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = record.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = record.detail,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formatter.format(Date(record.createdAtMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (record.nativeElapsedUs > 0L) {
                    Text(
                        text = "${record.nativeElapsedUs} µs",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

@Composable
private fun AddLogDialog(
    onDismiss: () -> Unit,
    onConfirm: (title: String, detail: String, severity: LogSeverity) -> Unit
) {
    var title by rememberSaveable { mutableStateOf("") }
    var detail by rememberSaveable { mutableStateOf("") }
    var severity by rememberSaveable { mutableStateOf(LogSeverity.INFO) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_add_log_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.label_log_title)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_log_title_input")
                )
                OutlinedTextField(
                    value = detail,
                    onValueChange = { detail = it },
                    label = { Text(stringResource(R.string.label_log_detail)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_log_detail_input")
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LogSeverity.entries.forEach { option ->
                        FilterChip(
                            selected = severity == option,
                            onClick = { severity = option },
                            label = { Text(option.name) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(title, detail, severity) },
                enabled = title.isNotBlank(),
                modifier = Modifier.testTag("confirm_add_log_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private fun buildExportPayload(
    logs: List<SandboxLogRecord>,
    hookEvents: List<HookEvent>,
    ipcCalls: List<IpcCallRecord>,
    netStats: GlobalNetStatsSnapshot,
    crashes: List<SandboxCrashReport>
): String = buildString {
    appendLine("=== MASTER SANDBOX DEBUG CONSOLE EXPORT ===")
    appendLine("Blocked Ads: ${netStats.totalAdsBlocked}")
    appendLine("Blocked GMS: ${netStats.totalGmsBlocked}")
    appendLine("Blocked Offline: ${netStats.totalOfflineBlocked}")
    appendLine("Allowed Requests: ${netStats.totalAllowed}")
    appendLine()
    appendLine("--- ROOM LOGS (${logs.size}) ---")
    logs.forEach { l ->
        appendLine("[${l.severity}] [${l.category}] ${l.title} | ${l.detail}")
    }
    appendLine()
    appendLine("--- HOOK EVENTS (${hookEvents.size}) ---")
    hookEvents.forEach { h ->
        appendLine("[${h.timestampMs}] [${h.level}] [${h.tag}] ${h.message}")
    }
    appendLine()
    appendLine("--- IPC CALLS (${ipcCalls.size}) ---")
    ipcCalls.forEach { c ->
        appendLine("[${c.timestampMs}] ${c.serviceName}.${c.methodName} rewritten=${c.rewrittenResult} ${c.summary}")
    }
    appendLine()
    appendLine("--- CRASH REPORTS (${crashes.size}) ---")
    crashes.forEach { cr ->
        appendLine("${cr.packageName}#slot_${cr.slotId} ${cr.exceptionClass}: ${cr.message}")
    }
}
