package com.master.sandbox.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.master.sandbox.SandboxContainer
import com.master.sandbox.core.compat.ApiCompatAuditReport
import com.master.sandbox.core.crash.RecoverySummaryReport
import com.master.sandbox.core.display.RefreshRatePreference
import com.master.sandbox.core.display.ScreenOrientationLock
import com.master.sandbox.core.performance.GameModeState
import com.master.sandbox.core.performance.ResourceMonitorSnapshot
import com.master.sandbox.core.performance.ThermalPowerSnapshot
import com.master.sandbox.core.security.SandboxPermissionCategory
import com.master.sandbox.core.security.SandboxPermissionMode
import com.master.sandbox.core.security.VaultLockState
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.ui.navigation.SandboxDestination
import com.master.sandbox.ui.screens.architecture.ArchitectureScreen
import com.master.sandbox.ui.screens.logs.DebugConsoleScreen
import com.master.sandbox.ui.screens.native_lab.NativeLabScreen
import com.master.sandbox.ui.screens.overview.OverviewScreen
import com.master.sandbox.ui.screens.sandbox.SandboxScreen
import com.master.sandbox.ui.screens.sandbox.SlotControlsCallbacks
import com.master.sandbox.ui.screens.sandbox.SlotControlsSnapshot
import com.master.sandbox.ui.screens.security.SecurityLockScreen
import com.master.sandbox.ui.screens.security.VaultSettingsDialog
import com.master.sandbox.ui.theme.MasterSandboxTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@Composable
fun SandboxAppRoot(
    viewModel: SandboxViewModel,
    appsViewModel: SandboxAppsViewModel,
    container: SandboxContainer? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val appsUiState by appsViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: SandboxDestination.SANDBOX.route

    val emptyVaultFlow = remember { MutableStateFlow(VaultLockState()) }
    val emptyResourceFlow = remember { MutableStateFlow(ResourceMonitorSnapshot()) }
    val emptyThermalFlow = remember { MutableStateFlow(ThermalPowerSnapshot()) }
    val emptyGameModeFlow = remember { MutableStateFlow(GameModeState()) }
    val emptyDisplayFlow = remember { MutableStateFlow(emptyMap<String, com.master.sandbox.core.display.AppDisplayProfile>()) }
    val emptyPermFlow = remember { MutableStateFlow(emptyMap<com.master.sandbox.core.security.SlotPermissionKey, com.master.sandbox.core.security.SlotPermissionMatrix>()) }
    val emptySigFlow = remember { MutableStateFlow(emptyMap<String, com.master.sandbox.core.compat.SlotSignatureRecord>()) }
    val emptyRecoveryFlow = remember { MutableStateFlow(emptyMap<String, RecoverySummaryReport>()) }

    val vaultState by (container?.vaultManager?.state ?: emptyVaultFlow).collectAsStateWithLifecycle()
    val resourceSnapshot by (container?.resourceMonitor?.snapshotFlow ?: emptyResourceFlow).collectAsStateWithLifecycle()
    val thermalSnapshot by (container?.thermalPowerMonitor?.snapshot ?: emptyThermalFlow).collectAsStateWithLifecycle()
    val gameModeState by (container?.gameModeController?.state ?: emptyGameModeFlow).collectAsStateWithLifecycle()
    val displayProfiles by (container?.displayProfileManager?.profilesFlow ?: emptyDisplayFlow).collectAsStateWithLifecycle()
    val permMatrices by (container?.permissionSandboxManager?.matricesFlow ?: emptyPermFlow).collectAsStateWithLifecycle()
    val sigRecords by (container?.signatureCompatManager?.recordsFlow ?: emptySigFlow).collectAsStateWithLifecycle()
    val recoveryReports by (container?.recoveryManager?.lastReports ?: emptyRecoveryFlow).collectAsStateWithLifecycle()

    val slotCompatReports = remember { mutableStateMapOf<String, ApiCompatAuditReport>() }
    val slotBackupCounts = remember { mutableStateMapOf<String, Int>() }
    val slotStatusMessages = remember { mutableStateMapOf<String, String>() }
    var cacheRefreshTick by remember { mutableIntStateOf(0) }
    var showVaultSettings by remember { mutableStateOf(false) }

    val refreshSlotMetadata: (SandboxApp) -> Unit = { app ->
        if (container != null) {
            val key = SandboxAppsViewModel.slotKey(app)
            container.resourceMonitor.sampleOnce()
            container.thermalPowerMonitor.refreshNow()
            container.recoveryManager.buildRecoveryReport(app.packageName, app.slotId)
            scope.launch {
                val count = runCatching {
                    container.snapshotBackupManager.listBackups(app.packageName, app.slotId).size
                }.getOrDefault(0)
                slotBackupCounts[key] = count
            }
        }
    }

    val slotControlsCallbacks = remember(container, scope) {
        if (container == null) {
            SlotControlsCallbacks.NoOp
        } else {
            object : SlotControlsCallbacks {
                override fun onRefreshTelemetry() {
                    container.resourceMonitor.sampleOnce()
                    container.thermalPowerMonitor.refreshNow()
                    cacheRefreshTick++
                }

                override fun onClearCache() {
                    container.cachePool.clearAll()
                    cacheRefreshTick++
                    scope.launch { snackbarHostState.showSnackbar("Cache pool cleared") }
                }

                override fun onToggleGameMode(app: SandboxApp, enable: Boolean) {
                    val key = SandboxAppsViewModel.slotKey(app)
                    if (enable) {
                        container.gameModeController.enterGameMode(app.packageName, app.slotId)
                        slotStatusMessages[key] = "Game Mode enabled for Slot #${app.slotId}"
                    } else {
                        container.gameModeController.exitGameMode()
                        slotStatusMessages[key] = "Game Mode paused/exited"
                    }
                    cacheRefreshTick++
                }

                override fun onUpdateRefreshRate(app: SandboxApp, rate: RefreshRatePreference) {
                    container.displayProfileManager.setRefreshRate(app.packageName, rate)
                    slotStatusMessages[SandboxAppsViewModel.slotKey(app)] = "Refresh rate set to ${rate.label}"
                }

                override fun onUpdateImmersive(app: SandboxApp, enabled: Boolean) {
                    container.displayProfileManager.setImmersiveSticky(app.packageName, enabled)
                    slotStatusMessages[SandboxAppsViewModel.slotKey(app)] = "Immersive mode: ${if (enabled) "ON" else "OFF"}"
                }

                override fun onUpdateOrientation(app: SandboxApp, lock: ScreenOrientationLock) {
                    container.displayProfileManager.setOrientationLock(app.packageName, lock)
                    slotStatusMessages[SandboxAppsViewModel.slotKey(app)] = "Orientation lock: ${lock.label}"
                }

                override fun onCreateBackup(app: SandboxApp) {
                    val key = SandboxAppsViewModel.slotKey(app)
                    scope.launch {
                        val res = container.snapshotBackupManager.createSnapshot(app.packageName, app.slotId)
                        res.onSuccess { backup ->
                            val count = container.snapshotBackupManager.listBackups(app.packageName, app.slotId).size
                            slotBackupCounts[key] = count
                            slotStatusMessages[key] = "Backup saved (${backup.entryCount} files · SHA-256 ${backup.archiveSha256.take(12)}…)"
                        }.onFailure { err ->
                            slotStatusMessages[key] = "Backup failed: ${err.message}"
                        }
                    }
                }

                override fun onRestoreLatestBackup(app: SandboxApp) {
                    val key = SandboxAppsViewModel.slotKey(app)
                    scope.launch {
                        val backups = container.snapshotBackupManager.listBackups(app.packageName, app.slotId)
                        val latest = backups.firstOrNull()
                        if (latest == null) {
                            slotStatusMessages[key] = "No backup archive found for Slot #${app.slotId}"
                            return@launch
                        }
                        val res = container.snapshotBackupManager.restoreSnapshot(app.packageName, app.slotId, latest)
                        res.onSuccess { restored ->
                            slotStatusMessages[key] = "Restored ${restored.restoredFileCount} file(s) from ${latest.name}"
                            appsViewModel.recalculateSlotSizes()
                        }.onFailure { err ->
                            slotStatusMessages[key] = "Restore failed: ${err.message}"
                        }
                    }
                }

                override fun onUpdatePermission(
                    app: SandboxApp,
                    category: SandboxPermissionCategory,
                    mode: SandboxPermissionMode
                ) {
                    container.permissionSandboxManager.setPolicy(app.packageName, app.slotId, category, mode)
                    slotStatusMessages[SandboxAppsViewModel.slotKey(app)] = "${category.label} set to ${mode.label}"
                }

                override fun onAuditCompatAndSignature(app: SandboxApp, autoFixReadOnly: Boolean) {
                    val key = SandboxAppsViewModel.slotKey(app)
                    val report = container.apiCompatGuard.auditHostAndSlot(
                        packageName = app.packageName,
                        slotId = app.slotId,
                        enforceReadOnlyFix = autoFixReadOnly
                    )
                    slotCompatReports[key] = report
                    val sigRes = container.signatureCompatManager.captureAndSaveForSlot(app.packageName, app.slotId)
                    slotStatusMessages[key] = buildString {
                        append("Compat Audit: ${report.overallStatus.name}")
                        sigRes.onSuccess { append(" · Sig ${it.primarySha256.take(10)}…") }
                    }
                }

                override fun onRefreshRecoveryReport(app: SandboxApp) {
                    val report = container.recoveryManager.buildRecoveryReport(app.packageName, app.slotId)
                    slotStatusMessages[SandboxAppsViewModel.slotKey(app)] = report.summaryText
                }

                override fun onLaunchSafeMode(app: SandboxApp) {
                    val key = SandboxAppsViewModel.slotKey(app)
                    val res = container.recoveryManager.launchInSafeMode(app.packageName, app.slotId)
                    res.onSuccess { launch ->
                        slotStatusMessages[key] = launch.summary
                    }.onFailure { err ->
                        slotStatusMessages[key] = "Safe Mode failed: ${err.message}"
                    }
                }
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(appsViewModel) {
        appsViewModel.events.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val navigateTo: (SandboxDestination) -> Unit = { destination ->
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    MasterSandboxTheme(themeMode = uiState.themeMode) {
        if (vaultState.isLocked && container != null) {
            SecurityLockScreen(
                vaultState = vaultState,
                onSubmitPin = { pin -> container.vaultManager.verifyPin(pin) },
                onTriggerBiometric = {
                    container.vaultManager.launchBiometricPrompt(
                        activityContext = context,
                        onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                    )
                }
            )
            return@MasterSandboxTheme
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            SandboxDestination.entries.forEach { destination ->
                                val selected = currentRoute == destination.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(destination) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                            contentDescription = stringResource(destination.labelRes)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(destination.labelRes),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag(destination.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NavigationRail(
                            modifier = Modifier.fillMaxHeight(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            SandboxDestination.entries.forEach { destination ->
                                val selected = currentRoute == destination.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTo(destination) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                            contentDescription = stringResource(destination.labelRes)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(destination.labelRes),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag(destination.testTag)
                                )
                            }
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = SandboxDestination.SANDBOX.route,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        composable(SandboxDestination.SANDBOX.route) {
                            SandboxScreen(
                                uiState = appsUiState,
                                onDashboardSearchChange = appsViewModel::updateDashboardSearchQuery,
                                onOpenAppPicker = appsViewModel::openAppPicker,
                                onCloseAppPicker = appsViewModel::closeAppPicker,
                                onPickerSearchChange = appsViewModel::updatePickerSearchQuery,
                                onToggleHideSystem = appsViewModel::toggleHideSystemApps,
                                onToggleGamesOnly = appsViewModel::toggleGamesOnly,
                                onRescanInstalled = { appsViewModel.scanInstalledApps(forceRefresh = true) },
                                onStartImport = appsViewModel::startImport,
                                onCancelImport = appsViewModel::cancelActiveImport,
                                onRetryImport = appsViewModel::retryImport,
                                onDismissImportError = appsViewModel::dismissImportError,
                                onPrepareClonePreview = appsViewModel::prepareClonePreview,
                                onCloneSlot = appsViewModel::cloneSlot,
                                onResetSlotData = appsViewModel::resetSlotData,
                                onDeleteSlot = appsViewModel::deleteSlot,
                                onUpdatePolicy = appsViewModel::updatePolicyFlags,
                                onSelectNetworkMode = appsViewModel::updateNetworkMode,
                                onRecalculateSizes = appsViewModel::recalculateSlotSizes,
                                onRetryAction = appsViewModel::retryLastAction,
                                onDismissActionError = appsViewModel::dismissActionError,
                                onOpenSlotControls = refreshSlotMetadata,
                                slotControlsProvider = { app ->
                                    val key = SandboxAppsViewModel.slotKey(app)
                                    val sigKey = "${app.packageName}#${app.slotId}"
                                    val permKey = com.master.sandbox.core.security.SlotPermissionKey(app.packageName, app.slotId)
                                    val _tick = cacheRefreshTick
                                    SlotControlsSnapshot(
                                        resourceSnapshot = resourceSnapshot,
                                        thermalSnapshot = thermalSnapshot,
                                        cacheStats = container?.cachePool?.getStats(),
                                        gameModeState = gameModeState,
                                        displayProfile = displayProfiles[app.packageName],
                                        permissionMatrix = permMatrices[permKey],
                                        signatureRecord = sigRecords[sigKey],
                                        compatReport = slotCompatReports[key],
                                        recoveryReport = recoveryReports[sigKey],
                                        backupCount = slotBackupCounts[key] ?: 0,
                                        lastStatusMessage = slotStatusMessages[key]
                                    )
                                },
                                slotControlsCallbacks = slotControlsCallbacks,
                                isVaultLockedOrEnabled = vaultState.isLockEnabled,
                                onOpenVaultSettings = if (container != null) {
                                    { showVaultSettings = true }
                                } else null
                            )
                        }
                        composable(SandboxDestination.OVERVIEW.route) {
                            OverviewScreen(
                                uiState = uiState,
                                onRefreshRuntime = { viewModel.refreshRuntime(showToast = true) },
                                onRunSelfChecks = viewModel::runSelfChecks,
                                onOpenNativeLab = { navigateTo(SandboxDestination.NATIVE_LAB) }
                            )
                        }
                        composable(SandboxDestination.NATIVE_LAB.route) {
                            NativeLabScreen(
                                uiState = uiState,
                                onSelectIterations = viewModel::updateIterationPreset,
                                onRunBenchmark = { viewModel.runBenchmark() },
                                onClearBenchmarks = viewModel::clearBenchmarks,
                                onDigestInputChange = viewModel::updateDigestInput,
                                onComputeDigest = viewModel::computeDigest,
                                onSaveDigestToLogs = viewModel::saveDigestToLogs,
                                onNotify = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )
                        }
                        composable(SandboxDestination.LOGS.route) {
                            DebugConsoleScreen(
                                uiState = uiState,
                                hookEvents = container?.instrumentationHook?.recentEvents().orEmpty(),
                                ipcCalls = container?.binderProxyManager?.getStatus()?.recentCalls.orEmpty(),
                                netStats = appsUiState.netStats,
                                crashReports = container?.recoveryManager?.getAllCrashReportsSummary().orEmpty(),
                                onSearchQueryChange = viewModel::updateSearchQuery,
                                onSelectSeverity = viewModel::selectSeverityFilter,
                                onAddManualLog = viewModel::addManualLog,
                                onDeleteLog = viewModel::deleteLog,
                                onClearAllLogs = viewModel::clearAllLogs,
                                onExportFeedback = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )
                        }
                        composable(SandboxDestination.ARCHITECTURE.route) {
                            ArchitectureScreen(
                                uiState = uiState,
                                onSelectThemeMode = viewModel::setThemeMode,
                                isVaultEnabled = vaultState.isLockEnabled,
                                onOpenVaultSettings = if (container != null) {
                                    { showVaultSettings = true }
                                } else null
                            )
                        }
                    }
                }
            }

            if (showVaultSettings && container != null) {
                VaultSettingsDialog(
                    vaultState = vaultState,
                    onSetPin = { pin -> container.vaultManager.setPin(pin, enableLock = true) },
                    onToggleLockEnabled = { enabled -> container.vaultManager.setLockEnabled(enabled) },
                    onToggleBiometric = { enabled -> container.vaultManager.setBiometricEnabled(enabled) },
                    onLockNow = { container.vaultManager.lockVault() },
                    onClearPin = { container.vaultManager.clearPinAndDisable() },
                    onDismiss = { showVaultSettings = false }
                )
            }
        }
    }
}
