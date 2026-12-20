package com.master.sandbox.core.process

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import com.master.sandbox.core.stub.SlotProcessKey
import com.master.sandbox.core.stub.StubRegistry
import java.util.concurrent.ConcurrentHashMap

enum class SandboxProcessState {
    STARTING,
    ACTIVE,
    SLEEPING,
    TERMINATING,
    TERMINATED
}

enum class PoolFullPolicy {
    EVICT_LRU,
    FAIL_FAST
}

data class ProcessRecord(
    val slotId: Int,
    val packageName: String,
    val processIndex: Int,
    val processSuffix: String,
    val processName: String,
    val pid: Int,
    val startedAt: Long,
    val lastActiveAt: Long,
    val state: SandboxProcessState
) {
    val isLiveState: Boolean
        get() = state == SandboxProcessState.STARTING ||
            state == SandboxProcessState.ACTIVE ||
            state == SandboxProcessState.SLEEPING
}

interface SystemProcessAdapter {
    fun findPidForProcess(processName: String): Int
    fun killProcessSafely(processName: String, pid: Int): Boolean
}

class AndroidSystemProcessAdapter(private val context: Context) : SystemProcessAdapter {

    override fun findPidForProcess(processName: String): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return UNASSIGNED_PID
        val running = runCatching { am.runningAppProcesses }.getOrNull().orEmpty()
        return running.firstOrNull { it.processName == processName }?.pid ?: UNASSIGNED_PID
    }

    override fun killProcessSafely(processName: String, pid: Int): Boolean {
        val hostPid = Process.myPid()
        if (pid > 0 && pid != hostPid) {
            runCatching { Process.killProcess(pid) }
            return true
        }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            val runningPid = findPidForProcess(processName)
            if (runningPid > 0 && runningPid != hostPid) {
                runCatching { Process.killProcess(runningPid) }
                return true
            }
        }
        return false
    }

    companion object {
        const val UNASSIGNED_PID = -1
    }
}

class ProcessManager(
    private val stubRegistry: StubRegistry,
    private val systemProcessAdapter: SystemProcessAdapter
) {

    constructor(context: Context, stubRegistry: StubRegistry) : this(
        stubRegistry = stubRegistry,
        systemProcessAdapter = AndroidSystemProcessAdapter(context.applicationContext)
    )

    private val lock = Any()
    private val recordsBySlot = ConcurrentHashMap<SlotProcessKey, ProcessRecord>()
    private val historyRecords = mutableListOf<ProcessRecord>()

    fun allocateProcess(
        packageName: String,
        slotId: Int,
        poolFullPolicy: PoolFullPolicy = PoolFullPolicy.EVICT_LRU,
        overridePid: Int? = null
    ): Result<ProcessRecord> = runCatching {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val key = SlotProcessKey(cleanPkg, slotId)
        val now = System.currentTimeMillis()

        synchronized(lock) {
            val existing = recordsBySlot[key]
            if (existing != null && existing.isLiveState) {
                val touched = existing.copy(
                    pid = overridePid ?: refreshPidIfUnknown(existing),
                    lastActiveAt = now,
                    state = SandboxProcessState.ACTIVE
                )
                recordsBySlot[key] = touched
                stubRegistry.getAssignment(cleanPkg, slotId)
                return@runCatching touched
            }

            // Capture current slot->process mapping to detect LRU eviction when pool is full.
            val activeKeysBefore = stubRegistry.activeAssignments().map { it.key }.toSet()
            val assignment = stubRegistry.assign(
                packageName = cleanPkg,
                slotId = slotId,
                reuseLruWhenFull = (poolFullPolicy == PoolFullPolicy.EVICT_LRU)
            )
            val activeKeysAfter = stubRegistry.activeAssignments().map { it.key }.toSet()
            val evictedKeys = activeKeysBefore - activeKeysAfter - key
            for (evictedKey in evictedKeys) {
                val evicted = recordsBySlot.remove(evictedKey)
                if (evicted != null) {
                    systemProcessAdapter.killProcessSafely(evicted.processName, evicted.pid)
                    recordHistory(
                        evicted.copy(
                            lastActiveAt = now,
                            state = SandboxProcessState.TERMINATED
                        )
                    )
                }
            }

            val fullProcessName = assignment.descriptor.fullProcessName(stubRegistry.hostPackageName)
            val resolvedPid = overridePid ?: systemProcessAdapter.findPidForProcess(fullProcessName)
            val created = ProcessRecord(
                slotId = slotId,
                packageName = cleanPkg,
                processIndex = assignment.descriptor.processIndex,
                processSuffix = assignment.descriptor.processSuffix,
                processName = fullProcessName,
                pid = resolvedPid,
                startedAt = now,
                lastActiveAt = now,
                state = SandboxProcessState.ACTIVE
            )
            recordsBySlot[key] = created
            created
        }
    }

    fun updatePid(packageName: String, slotId: Int, pid: Int): ProcessRecord? {
        val key = SlotProcessKey(validatePackageName(packageName), slotId)
        synchronized(lock) {
            val existing = recordsBySlot[key] ?: return null
            val updated = existing.copy(
                pid = pid,
                lastActiveAt = System.currentTimeMillis()
            )
            recordsBySlot[key] = updated
            return updated
        }
    }

    fun markSleeping(packageName: String, slotId: Int): ProcessRecord? {
        val key = SlotProcessKey(validatePackageName(packageName), slotId)
        synchronized(lock) {
            val existing = recordsBySlot[key] ?: return null
            if (!existing.isLiveState) return existing
            val updated = existing.copy(
                lastActiveAt = System.currentTimeMillis(),
                state = SandboxProcessState.SLEEPING
            )
            recordsBySlot[key] = updated
            return updated
        }
    }

    fun markAllActiveAsSleeping(): List<ProcessRecord> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val transitioned = mutableListOf<ProcessRecord>()
            for ((key, record) in recordsBySlot.entries.toList()) {
                if (record.state == SandboxProcessState.ACTIVE || record.state == SandboxProcessState.STARTING) {
                    val sleeping = record.copy(
                        lastActiveAt = now,
                        state = SandboxProcessState.SLEEPING
                    )
                    recordsBySlot[key] = sleeping
                    transitioned += sleeping
                }
            }
            return transitioned
        }
    }

    fun markActive(packageName: String, slotId: Int): ProcessRecord? {
        val key = SlotProcessKey(validatePackageName(packageName), slotId)
        synchronized(lock) {
            val existing = recordsBySlot[key] ?: return null
            if (!existing.isLiveState) return null
            val updated = existing.copy(
                lastActiveAt = System.currentTimeMillis(),
                state = SandboxProcessState.ACTIVE
            )
            recordsBySlot[key] = updated
            stubRegistry.getAssignment(key.packageName, key.slotId)
            return updated
        }
    }

    fun terminateProcess(
        packageName: String,
        slotId: Int,
        forceKillOsProcess: Boolean = true
    ): Boolean {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val key = SlotProcessKey(cleanPkg, slotId)
        synchronized(lock) {
            val existing = recordsBySlot.remove(key)
            val stubReleased = stubRegistry.release(cleanPkg, slotId) != null
            if (existing != null) {
                if (forceKillOsProcess) {
                    systemProcessAdapter.killProcessSafely(existing.processName, existing.pid)
                }
                recordHistory(
                    existing.copy(
                        lastActiveAt = System.currentTimeMillis(),
                        state = SandboxProcessState.TERMINATED
                    )
                )
                return true
            }
            return stubReleased
        }
    }

    fun terminatePackageProcesses(
        packageName: String,
        forceKillOsProcess: Boolean = true
    ): Int {
        val cleanPkg = validatePackageName(packageName)
        synchronized(lock) {
            val matching = recordsBySlot.keys.filter { it.packageName == cleanPkg }
            var terminated = 0
            for (key in matching) {
                if (terminateProcess(key.packageName, key.slotId, forceKillOsProcess)) {
                    terminated++
                }
            }
            return terminated
        }
    }

    fun terminateAll(forceKillOsProcess: Boolean = true): Int {
        synchronized(lock) {
            val keys = recordsBySlot.keys.toList()
            var count = 0
            for (key in keys) {
                if (terminateProcess(key.packageName, key.slotId, forceKillOsProcess)) {
                    count++
                }
            }
            stubRegistry.releaseAll()
            return count
        }
    }

    fun getProcessRecord(packageName: String, slotId: Int): ProcessRecord? {
        val key = SlotProcessKey(validatePackageName(packageName), slotId)
        return recordsBySlot[key]
    }

    fun listActiveProcesses(): List<ProcessRecord> {
        synchronized(lock) {
            return recordsBySlot.values
                .filter { it.isLiveState }
                .sortedBy { it.processIndex }
        }
    }

    fun recentTerminatedHistory(): List<ProcessRecord> {
        synchronized(lock) {
            return historyRecords.toList()
        }
    }

    fun isPoolFull(): Boolean = stubRegistry.freeProcessIndices().isEmpty()

    fun availableProcessCount(): Int = stubRegistry.freeProcessIndices().size

    private fun refreshPidIfUnknown(record: ProcessRecord): Int {
        if (record.pid > 0) return record.pid
        return systemProcessAdapter.findPidForProcess(record.processName)
    }

    private fun recordHistory(record: ProcessRecord) {
        historyRecords += record
        while (historyRecords.size > MAX_HISTORY_RECORDS) {
            historyRecords.removeAt(0)
        }
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(
            clean.isNotEmpty() &&
                !clean.contains("/") &&
                !clean.contains("\\") &&
                !clean.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    companion object {
        private const val MAX_HISTORY_RECORDS = 100
    }
}
