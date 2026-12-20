package com.master.sandbox.ui.screens.logs

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.master.sandbox.core.crash.SandboxCrashReport
import com.master.sandbox.core.hook.HookEvent
import com.master.sandbox.core.ipc.IpcCallRecord
import com.master.sandbox.core.net.GlobalNetStatsSnapshot
import com.master.sandbox.domain.model.LogSeverity
import com.master.sandbox.ui.SandboxUiState

@Composable
fun LogsScreen(
    uiState: SandboxUiState,
    onSearchQueryChange: (String) -> Unit,
    onSelectSeverity: (LogSeverity?) -> Unit,
    onAddManualLog: (title: String, detail: String, severity: LogSeverity) -> Unit,
    onDeleteLog: (Long) -> Unit,
    onClearAllLogs: () -> Unit,
    hookEvents: List<HookEvent> = emptyList(),
    ipcCalls: List<IpcCallRecord> = emptyList(),
    netStats: GlobalNetStatsSnapshot = GlobalNetStatsSnapshot(),
    crashReports: List<SandboxCrashReport> = emptyList(),
    onExportFeedback: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    DebugConsoleScreen(
        uiState = uiState,
        hookEvents = hookEvents,
        ipcCalls = ipcCalls,
        netStats = netStats,
        crashReports = crashReports,
        onSearchQueryChange = onSearchQueryChange,
        onSelectSeverity = onSelectSeverity,
        onAddManualLog = onAddManualLog,
        onDeleteLog = onDeleteLog,
        onClearAllLogs = onClearAllLogs,
        onExportFeedback = onExportFeedback,
        modifier = modifier
    )
}
