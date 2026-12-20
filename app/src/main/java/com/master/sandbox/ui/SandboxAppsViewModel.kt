package com.master.sandbox.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.net.GlobalNetStatsSnapshot
import com.master.sandbox.core.net.NetStatsTracker
import com.master.sandbox.core.net.SandboxNetworkMode
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.scanner.AppScanner
import com.master.sandbox.core.slot.SlotManager
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.domain.model.ImportOptions
import com.master.sandbox.domain.model.ImportProgress
import com.master.sandbox.domain.model.ImportStage
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.domain.model.ScannedAppInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SandboxRetryOperation {
    SCAN_APPS,
    IMPORT_APP,
    CLONE_SLOT,
    RESET_SLOT,
    DELETE_SLOT,
    UPDATE_POLICY
}

data class SandboxActionError(
    val title: String,
    val message: String,
    val operation: SandboxRetryOperation
)

sealed interface ImportModalState {
    data object Hidden : ImportModalState
    data class Running(
        val app: ScannedAppInfo,
        val slotId: Int,
        val progress: ImportProgress.InProgress
    ) : ImportModalState

    data class Failed(
        val app: ScannedAppInfo,
        val options: ImportOptions,
        val errorMessage: String
    ) : ImportModalState
}

data class SandboxAppsUiState(
    val sandboxApps: List<SandboxApp> = emptyList(),
    val totalSandboxedCount: Int = 0,
    val totalDiskUsageBytes: Long = 0L,
    val dashboardSearchQuery: String = "",
    val showAppPicker: Boolean = false,
    val isScanningApps: Boolean = false,
    val scannedApps: List<ScannedAppInfo> = emptyList(),
    val pickerSearchQuery: String = "",
    val hideSystemApps: Boolean = true,
    val gamesOnlyFilter: Boolean = false,
    val scanError: String? = null,
    val importModalState: ImportModalState = ImportModalState.Hidden,
    val busySlotKey: String? = null,
    val nextCloneSlotPreview: Int? = null,
    val actionError: SandboxActionError? = null,
    val netStats: GlobalNetStatsSnapshot = GlobalNetStatsSnapshot()
)

private data class SandboxAppsTransientState(
    val dashboardSearchQuery: String = "",
    val showAppPicker: Boolean = false,
    val isScanningApps: Boolean = false,
    val rawScannedApps: List<ScannedAppInfo> = emptyList(),
    val hasScannedOnce: Boolean = false,
    val lastScannedIncludeSystem: Boolean = false,
    val pickerSearchQuery: String = "",
    val hideSystemApps: Boolean = true,
    val gamesOnlyFilter: Boolean = false,
    val scanError: String? = null,
    val importModalState: ImportModalState = ImportModalState.Hidden,
    val busySlotKey: String? = null,
    val nextCloneSlotPreview: Int? = null,
    val actionError: SandboxActionError? = null
)

class SandboxAppsViewModel(
    private val appScanner: AppScanner,
    private val apkImporter: ApkImporter,
    private val slotManager: SlotManager,
    private val appRepository: SandboxAppRepository,
    private val netStatsTracker: NetStatsTracker? = null,
    private val cachePool: SandboxCachePool? = null
) : ViewModel() {

    private val transient = MutableStateFlow(SandboxAppsTransientState())
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var importJob: Job? = null
    private var scanJob: Job? = null
    private var lastRetryBlock: (() -> Unit)? = null

    private val emptyNetStatsFlow = MutableStateFlow(GlobalNetStatsSnapshot())

    val uiState: StateFlow<SandboxAppsUiState> = combine(
        transient,
        appRepository.allAppsFlow,
        netStatsTracker?.statsFlow ?: emptyNetStatsFlow
    ) { local, allApps, netStats ->
        netStatsTracker?.syncFromApps(allApps)

        val dashQuery = local.dashboardSearchQuery.trim()
        val filteredSandboxApps = if (dashQuery.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.appName.contains(dashQuery, ignoreCase = true) ||
                    it.packageName.contains(dashQuery, ignoreCase = true)
            }
        }

        val pickerQuery = local.pickerSearchQuery.trim()
        val filteredPickerApps = local.rawScannedApps.filter { app ->
            val systemOk = !local.hideSystemApps || !app.isSystemApp || app.isUpdatedSystemApp
            val gameOk = !local.gamesOnlyFilter || app.isGame
            val queryOk = pickerQuery.isEmpty() ||
                app.appName.contains(pickerQuery, ignoreCase = true) ||
                app.packageName.contains(pickerQuery, ignoreCase = true)
            systemOk && gameOk && queryOk
        }

        SandboxAppsUiState(
            sandboxApps = filteredSandboxApps,
            totalSandboxedCount = allApps.size,
            totalDiskUsageBytes = allApps.sumOf { it.totalSizeBytes },
            dashboardSearchQuery = local.dashboardSearchQuery,
            showAppPicker = local.showAppPicker,
            isScanningApps = local.isScanningApps,
            scannedApps = filteredPickerApps,
            pickerSearchQuery = local.pickerSearchQuery,
            hideSystemApps = local.hideSystemApps,
            gamesOnlyFilter = local.gamesOnlyFilter,
            scanError = local.scanError,
            importModalState = local.importModalState,
            busySlotKey = local.busySlotKey,
            nextCloneSlotPreview = local.nextCloneSlotPreview,
            actionError = local.actionError,
            netStats = netStats
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SandboxAppsUiState()
    )

    fun updateDashboardSearchQuery(query: String) {
        transient.update { it.copy(dashboardSearchQuery = query) }
    }

    fun openAppPicker() {
        transient.update { it.copy(showAppPicker = true, scanError = null) }
        val state = transient.value
        if (!state.hasScannedOnce || (!state.hideSystemApps && !state.lastScannedIncludeSystem)) {
            scanInstalledApps(forceRefresh = true)
        }
    }

    fun closeAppPicker() {
        transient.update { it.copy(showAppPicker = false) }
    }

    fun updatePickerSearchQuery(query: String) {
        transient.update { it.copy(pickerSearchQuery = query) }
    }

    fun toggleHideSystemApps(hideSystem: Boolean) {
        val prevNeedRescan = !hideSystem && !transient.value.lastScannedIncludeSystem
        transient.update { it.copy(hideSystemApps = hideSystem) }
        if (prevNeedRescan) {
            scanInstalledApps(forceRefresh = true)
        }
    }

    fun toggleGamesOnly(gamesOnly: Boolean) {
        transient.update { it.copy(gamesOnlyFilter = gamesOnly) }
    }

    fun scanInstalledApps(forceRefresh: Boolean = true) {
        if (!forceRefresh && transient.value.hasScannedOnce) return
        scanJob?.cancel()
        val includeSystem = !transient.value.hideSystemApps
        scanJob = viewModelScope.launch {
            transient.update { it.copy(isScanningApps = true, scanError = null) }
            runCatching {
                appScanner.scanInstalledApps(
                    includeSystemApps = includeSystem,
                    excludeSelf = true,
                    cacheIcons = true
                )
            }.onSuccess { list ->
                transient.update {
                    it.copy(
                        isScanningApps = false,
                        rawScannedApps = list,
                        hasScannedOnce = true,
                        lastScannedIncludeSystem = includeSystem,
                        scanError = null
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                val msg = error.message ?: "Unable to scan installed applications"
                transient.update {
                    it.copy(
                        isScanningApps = false,
                        scanError = msg
                    )
                }
            }
        }
    }

    fun startImport(
        app: ScannedAppInfo,
        adBlockEnabled: Boolean = true,
        gmsBlockEnabled: Boolean = false,
        offlineOnly: Boolean = false
    ) {
        if (importJob?.isActive == true) return
        transient.update { it.copy(showAppPicker = false, actionError = null) }

        importJob = viewModelScope.launch {
            val nextSlotId = runCatching {
                slotManager.nextAvailableSlotId(app.packageName)
            }.getOrElse { error ->
                transient.update {
                    it.copy(
                        importModalState = ImportModalState.Failed(
                            app = app,
                            options = ImportOptions(0, adBlockEnabled, gmsBlockEnabled, offlineOnly),
                            errorMessage = error.message ?: "Could not allocate sandbox slot"
                        )
                    )
                }
                return@launch
            }

            val options = ImportOptions(
                slotId = nextSlotId,
                adBlockEnabled = adBlockEnabled,
                gmsBlockEnabled = gmsBlockEnabled,
                offlineOnly = offlineOnly
            )

            launchImportWithOptions(app, options)
        }
    }

    fun retryImport() {
        val failed = transient.value.importModalState as? ImportModalState.Failed ?: return
        if (importJob?.isActive == true) return
        importJob = viewModelScope.launch {
            launchImportWithOptions(failed.app, failed.options)
        }
    }

    private suspend fun launchImportWithOptions(app: ScannedAppInfo, options: ImportOptions) {
        transient.update {
            it.copy(
                importModalState = ImportModalState.Running(
                    app = app,
                    slotId = options.slotId,
                    progress = ImportProgress.InProgress(
                        stage = ImportStage.PREPARING,
                        percent = 0,
                        bytesCopied = 0L,
                        totalBytes = app.totalSizeBytes.coerceAtLeast(1L),
                        currentFile = app.appName
                    )
                )
            )
        }

        try {
            apkImporter.importApp(app, options)
                .catch { error ->
                    if (error is CancellationException) throw error
                    transient.update {
                        it.copy(
                            importModalState = ImportModalState.Failed(
                                app = app,
                                options = options,
                                errorMessage = error.message ?: "APK import failed"
                            )
                        )
                    }
                }
                .collect { progress ->
                    when (progress) {
                        is ImportProgress.InProgress -> {
                            transient.update {
                                it.copy(
                                    importModalState = ImportModalState.Running(
                                        app = app,
                                        slotId = options.slotId,
                                        progress = progress
                                    )
                                )
                            }
                        }

                        is ImportProgress.Completed -> {
                            transient.update { it.copy(importModalState = ImportModalState.Hidden) }
                            _events.tryEmit("${app.appName} imported into Slot #${options.slotId}")
                        }

                        is ImportProgress.Failed -> {
                            transient.update {
                                it.copy(
                                    importModalState = ImportModalState.Failed(
                                        app = app,
                                        options = options,
                                        errorMessage = progress.errorMessage
                                    )
                                )
                            }
                        }
                    }
                }
        } catch (cancel: CancellationException) {
            transient.update { it.copy(importModalState = ImportModalState.Hidden) }
            _events.tryEmit("Import cancelled and rolled back cleanly")
            throw cancel
        }
    }

    fun cancelActiveImport() {
        importJob?.cancel()
        importJob = null
    }

    fun dismissImportError() {
        transient.update { it.copy(importModalState = ImportModalState.Hidden) }
    }

    fun prepareClonePreview(packageName: String) {
        viewModelScope.launch {
            val nextId = runCatching { slotManager.nextAvailableSlotId(packageName) }.getOrNull()
            transient.update { it.copy(nextCloneSlotPreview = nextId) }
        }
    }

    fun cloneSlot(app: SandboxApp, includeUserData: Boolean) {
        val key = slotKey(app)
        lastRetryBlock = { cloneSlot(app, includeUserData) }
        viewModelScope.launch {
            transient.update { it.copy(busySlotKey = key, actionError = null) }
            val result = slotManager.cloneSlot(
                packageName = app.packageName,
                sourceSlotId = app.slotId,
                includeUserData = includeUserData
            )
            transient.update { it.copy(busySlotKey = null, nextCloneSlotPreview = null) }
            result.onSuccess { cloned ->
                _events.tryEmit("Cloned ${app.appName} to Slot #${cloned.slotId}")
            }.onFailure { error ->
                transient.update {
                    it.copy(
                        actionError = SandboxActionError(
                            title = "Slot Clone Failed",
                            message = error.message ?: "Could not clone Slot #${app.slotId}",
                            operation = SandboxRetryOperation.CLONE_SLOT
                        )
                    )
                }
            }
        }
    }

    fun resetSlotData(app: SandboxApp) {
        val key = slotKey(app)
        lastRetryBlock = { resetSlotData(app) }
        viewModelScope.launch {
            transient.update { it.copy(busySlotKey = key, actionError = null) }
            val result = slotManager.resetSlotData(app.packageName, app.slotId)
            transient.update { it.copy(busySlotKey = null) }
            result.onSuccess {
                cachePool?.invalidateSlot(app.packageName, app.slotId)
                _events.tryEmit("User data reset for ${app.appName} (Slot #${app.slotId})")
            }.onFailure { error ->
                transient.update {
                    it.copy(
                        actionError = SandboxActionError(
                            title = "Data Reset Failed",
                            message = error.message ?: "Could not reset Slot #${app.slotId}",
                            operation = SandboxRetryOperation.RESET_SLOT
                        )
                    )
                }
            }
        }
    }

    fun deleteSlot(app: SandboxApp) {
        val key = slotKey(app)
        lastRetryBlock = { deleteSlot(app) }
        viewModelScope.launch {
            transient.update { it.copy(busySlotKey = key, actionError = null) }
            val result = slotManager.deleteSlot(app.packageName, app.slotId)
            transient.update { it.copy(busySlotKey = null) }
            result.onSuccess {
                netStatsTracker?.removeSlot(app.packageName, app.slotId)
                cachePool?.invalidateSlot(app.packageName, app.slotId)
                _events.tryEmit("Deleted ${app.appName} (Slot #${app.slotId})")
            }.onFailure { error ->
                transient.update {
                    it.copy(
                        actionError = SandboxActionError(
                            title = "Delete Slot Failed",
                            message = error.message ?: "Could not delete Slot #${app.slotId}",
                            operation = SandboxRetryOperation.DELETE_SLOT
                        )
                    )
                }
            }
        }
    }

    fun updateNetworkMode(app: SandboxApp, mode: SandboxNetworkMode) {
        updatePolicyFlags(
            app = app,
            adBlockEnabled = mode.adBlockEnabled,
            gmsBlockEnabled = app.gmsBlockEnabled,
            offlineOnly = mode.offlineOnly
        )
    }

    fun updatePolicyFlags(
        app: SandboxApp,
        adBlockEnabled: Boolean = app.adBlockEnabled,
        gmsBlockEnabled: Boolean = app.gmsBlockEnabled,
        offlineOnly: Boolean = app.offlineOnly
    ) {
        lastRetryBlock = { updatePolicyFlags(app, adBlockEnabled, gmsBlockEnabled, offlineOnly) }
        viewModelScope.launch {
            runCatching {
                appRepository.updatePolicyFlags(
                    packageName = app.packageName,
                    slotId = app.slotId,
                    adBlockEnabled = adBlockEnabled,
                    gmsBlockEnabled = gmsBlockEnabled,
                    offlineOnly = offlineOnly
                )
                netStatsTracker?.setPolicyFlags(
                    packageName = app.packageName,
                    slotId = app.slotId,
                    adBlockEnabled = adBlockEnabled,
                    gmsBlockEnabled = gmsBlockEnabled,
                    offlineOnly = offlineOnly
                )
            }.onFailure { error ->
                transient.update {
                    it.copy(
                        actionError = SandboxActionError(
                            title = "Policy Update Failed",
                            message = error.message ?: "Could not update network policy flags",
                            operation = SandboxRetryOperation.UPDATE_POLICY
                        )
                    )
                }
            }
        }
    }

    fun recalculateSlotSizes() {
        viewModelScope.launch {
            val apps = uiState.value.sandboxApps
            var updatedCount = 0
            for (app in apps) {
                val res = slotManager.calculateSlotDiskUsage(
                    packageName = app.packageName,
                    slotId = app.slotId,
                    syncToRepository = true
                )
                if (res.isSuccess) updatedCount++
            }
            _events.tryEmit("Recalculated disk usage for $updatedCount slot(s)")
        }
    }

    fun retryLastAction() {
        val block = lastRetryBlock
        transient.update { it.copy(actionError = null) }
        if (block != null) {
            block()
        } else {
            scanInstalledApps(forceRefresh = true)
        }
    }

    fun dismissActionError() {
        transient.update { it.copy(actionError = null) }
    }

    companion object {
        fun slotKey(app: SandboxApp): String = "${app.packageName}:${app.slotId}"
    }

    class Factory(
        private val appScanner: AppScanner,
        private val apkImporter: ApkImporter,
        private val slotManager: SlotManager,
        private val appRepository: SandboxAppRepository,
        private val netStatsTracker: NetStatsTracker? = null,
        private val cachePool: SandboxCachePool? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(SandboxAppsViewModel::class.java)) {
                return SandboxAppsViewModel(
                    appScanner = appScanner,
                    apkImporter = apkImporter,
                    slotManager = slotManager,
                    appRepository = appRepository,
                    netStatsTracker = netStatsTracker,
                    cachePool = cachePool
                ) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
