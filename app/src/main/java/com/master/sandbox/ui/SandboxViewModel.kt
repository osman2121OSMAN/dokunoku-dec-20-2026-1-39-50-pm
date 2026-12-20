package com.master.sandbox.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.master.sandbox.data.repository.SandboxPreferencesRepository
import com.master.sandbox.data.repository.SandboxRepository
import com.master.sandbox.domain.model.ArchitectureLayer
import com.master.sandbox.domain.model.DigestResult
import com.master.sandbox.domain.model.LogSeverity
import com.master.sandbox.domain.model.NativeBenchmarkRecord
import com.master.sandbox.domain.model.NativeSelfCheckItem
import com.master.sandbox.domain.model.RuntimeSnapshot
import com.master.sandbox.domain.model.SandboxLogRecord
import com.master.sandbox.domain.model.ThemeMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SandboxUiState(
    val runtime: RuntimeSnapshot? = null,
    val isRefreshingRuntime: Boolean = false,
    val selfChecks: List<NativeSelfCheckItem> = emptyList(),
    val isRunningSelfCheck: Boolean = false,
    val isRunningBenchmark: Boolean = false,
    val selectedIterations: Int = SandboxPreferencesRepository.DEFAULT_BENCHMARK_ITERATIONS,
    val digestInput: String = "com.master.sandbox::arm64-v8a",
    val digestResult: DigestResult? = null,
    val digestError: String? = null,
    val logs: List<SandboxLogRecord> = emptyList(),
    val totalLogCount: Int = 0,
    val benchmarks: List<NativeBenchmarkRecord> = emptyList(),
    val totalBenchmarkCount: Int = 0,
    val searchQuery: String = "",
    val selectedSeverityFilter: LogSeverity? = null,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val architectureLayers: List<ArchitectureLayer> = defaultArchitectureLayers()
)

private data class LocalTransientState(
    val runtime: RuntimeSnapshot? = null,
    val isRefreshingRuntime: Boolean = false,
    val selfChecks: List<NativeSelfCheckItem> = emptyList(),
    val isRunningSelfCheck: Boolean = false,
    val isRunningBenchmark: Boolean = false,
    val digestInput: String = "com.master.sandbox::arm64-v8a",
    val digestResult: DigestResult? = null,
    val digestError: String? = null,
    val searchQuery: String = "",
    val selectedSeverityFilter: LogSeverity? = null
)

class SandboxViewModel(
    private val repository: SandboxRepository,
    private val preferencesRepository: SandboxPreferencesRepository
) : ViewModel() {

    private val transient = MutableStateFlow(LocalTransientState())
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    val uiState: StateFlow<SandboxUiState> = combine(
        transient,
        repository.logsFlow,
        repository.benchmarksFlow,
        preferencesRepository.themeModeFlow,
        preferencesRepository.defaultIterationsFlow
    ) { local, logs, benchmarks, themeMode, defaultIterations ->
        val filteredLogs = logs.filter { record ->
            val matchesSeverity = local.selectedSeverityFilter == null || record.severity == local.selectedSeverityFilter
            val query = local.searchQuery.trim()
            val matchesQuery = query.isEmpty() ||
                record.title.contains(query, ignoreCase = true) ||
                record.detail.contains(query, ignoreCase = true) ||
                record.category.contains(query, ignoreCase = true)
            matchesSeverity && matchesQuery
        }

        SandboxUiState(
            runtime = local.runtime,
            isRefreshingRuntime = local.isRefreshingRuntime,
            selfChecks = local.selfChecks,
            isRunningSelfCheck = local.isRunningSelfCheck,
            isRunningBenchmark = local.isRunningBenchmark,
            selectedIterations = defaultIterations,
            digestInput = local.digestInput,
            digestResult = local.digestResult,
            digestError = local.digestError,
            logs = filteredLogs,
            totalLogCount = logs.size,
            benchmarks = benchmarks,
            totalBenchmarkCount = benchmarks.size,
            searchQuery = local.searchQuery,
            selectedSeverityFilter = local.selectedSeverityFilter,
            themeMode = themeMode
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SandboxUiState()
    )

    init {
        refreshRuntime(showToast = false)
        computeDigest()
    }

    fun refreshRuntime(showToast: Boolean = true) {
        viewModelScope.launch {
            transient.update { it.copy(isRefreshingRuntime = true) }
            val snapshot = repository.collectRuntimeSnapshot()
            transient.update { it.copy(runtime = snapshot, isRefreshingRuntime = false) }
            if (showToast) {
                _events.tryEmit("Native runtime telemetry updated")
            }
        }
    }

    fun runSelfChecks() {
        if (transient.value.isRunningSelfCheck) return
        viewModelScope.launch {
            transient.update { it.copy(isRunningSelfCheck = true) }
            val result = repository.executeSelfChecksAndLog()
            result.onSuccess { checks ->
                transient.update { it.copy(selfChecks = checks, isRunningSelfCheck = false) }
                _events.tryEmit("Self-check completed (${checks.count { it.passed }}/${checks.size} passed)")
            }.onFailure { error ->
                transient.update { it.copy(isRunningSelfCheck = false) }
                _events.tryEmit(error.message ?: "Native self-check unavailable")
            }
        }
    }

    fun updateIterationPreset(iterations: Int) {
        viewModelScope.launch {
            preferencesRepository.setDefaultIterations(iterations)
        }
    }

    fun runBenchmark(iterations: Int = uiState.value.selectedIterations) {
        if (transient.value.isRunningBenchmark) return
        viewModelScope.launch {
            transient.update { it.copy(isRunningBenchmark = true) }
            val result = repository.runBenchmarkAndPersist(iterations)
            result.onSuccess { bench ->
                transient.update { it.copy(isRunningBenchmark = false) }
                _events.tryEmit("Benchmark saved: ${String.format("%.2f", bench.throughputMops)} Mops/s")
            }.onFailure { error ->
                transient.update { it.copy(isRunningBenchmark = false) }
                _events.tryEmit(error.message ?: "Benchmark failed")
            }
        }
    }

    fun updateDigestInput(value: String) {
        transient.update { it.copy(digestInput = value, digestError = null) }
    }

    fun computeDigest() {
        val payload = transient.value.digestInput
        viewModelScope.launch {
            val result = repository.computeDigest(payload)
            result.onSuccess { digest ->
                transient.update { it.copy(digestResult = digest, digestError = null) }
            }.onFailure { error ->
                transient.update { it.copy(digestResult = null, digestError = error.message) }
            }
        }
    }

    fun saveDigestToLogs() {
        val digest = transient.value.digestResult ?: return
        viewModelScope.launch {
            repository.addLog(
                category = "DIGEST",
                title = "FNV-1a 64-bit: 0x${digest.hexDigest}",
                detail = "Payload (${digest.inputBytes} B): \"${digest.inputPayload.take(80)}\"",
                severity = LogSeverity.INFO,
                nativeElapsedUs = (digest.elapsedNs / 1_000L).coerceAtLeast(1L)
            )
            _events.tryEmit("Digest saved to Room logs")
        }
    }

    fun updateSearchQuery(query: String) {
        transient.update { it.copy(searchQuery = query) }
    }

    fun selectSeverityFilter(severity: LogSeverity?) {
        transient.update { it.copy(selectedSeverityFilter = severity) }
    }

    fun addManualLog(title: String, detail: String, severity: LogSeverity) {
        if (title.isBlank()) return
        viewModelScope.launch {
            repository.addLog(
                category = "MANUAL",
                title = title,
                detail = detail.ifBlank { "Manual entry recorded from Sandbox UI." },
                severity = severity
            )
            _events.tryEmit("Log saved to Room")
        }
    }

    fun deleteLog(id: Long) {
        viewModelScope.launch {
            repository.deleteLog(id)
        }
    }

    fun clearAllLogs() {
        viewModelScope.launch {
            repository.clearLogs()
            _events.tryEmit("All logs cleared")
        }
    }

    fun clearBenchmarks() {
        viewModelScope.launch {
            repository.clearBenchmarks()
            _events.tryEmit("Benchmark history cleared")
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            preferencesRepository.setThemeMode(mode)
        }
    }

    class Factory(
        private val repository: SandboxRepository,
        private val preferencesRepository: SandboxPreferencesRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(SandboxViewModel::class.java)) {
                return SandboxViewModel(repository, preferencesRepository) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}

private fun defaultArchitectureLayers(): List<ArchitectureLayer> = listOf(
    ArchitectureLayer(
        title = "Presentation & Design System",
        packageName = "com.master.sandbox.ui",
        techStack = "Jetpack Compose · Material 3 · Edge-to-Edge",
        description = "Adaptive NavigationBar / NavigationRail layout, local Space Grotesk / Inter / JetBrains Mono typography, reactive StateFlow UI."
    ),
    ArchitectureLayer(
        title = "State & Business Coordination",
        packageName = "com.master.sandbox.ui.SandboxViewModel",
        techStack = "ViewModel · Kotlin Coroutines · StateFlow",
        description = "Lifecycle-aware state streams combining native JNI telemetry, Room Flow emissions, and DataStore preferences."
    ),
    ArchitectureLayer(
        title = "Domain Layer",
        packageName = "com.master.sandbox.domain.model",
        techStack = "Pure Kotlin Models",
        description = "Immutable runtime snapshots, self-check results, digest/benchmark payloads, and severity enums isolated from framework details."
    ),
    ArchitectureLayer(
        title = "Data & Local Persistence",
        packageName = "com.master.sandbox.data",
        techStack = "Room 2.7 · KSP · DataStore Preferences",
        description = "Thread-safe SQLite database storing diagnostic logs and benchmark records with indexed Flow queries plus DataStore settings."
    ),
    ArchitectureLayer(
        title = "JNI Interop Bridge",
        packageName = "com.master.sandbox.core.jni",
        techStack = "JNI 1.6 · Safe Library Loading",
        description = "Typed Kotlin bridge to libmaster_sandbox_native.so with ProGuard keep rules and structured JSON serialization."
    ),
    ArchitectureLayer(
        title = "Native ARM64 Engine",
        packageName = "app/src/main/cpp",
        techStack = "C++20 · NDK r28c · CMake 3.31.6 · 16 KB Align",
        description = "Native AArch64 diagnostics (NEON/ASIMD, page size, kernel, RSS), lock-free atomics, POSIX threads, SplitMix64 benchmark, and FNV-1a hash."
    )
)
