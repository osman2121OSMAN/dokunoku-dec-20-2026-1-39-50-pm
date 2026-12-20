package com.master.sandbox.core.stub

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

data class StubSlotDescriptor(
    val processIndex: Int,
    val processSuffix: String,
    val activityClassName: String,
    val serviceClassName: String,
    val receiverClassName: String,
    val providerClassName: String,
    val providerAuthoritySuffix: String
) {
    fun fullProcessName(hostPackageName: String): String = "$hostPackageName$processSuffix"

    fun providerAuthority(hostPackageName: String): String = "$hostPackageName.$providerAuthoritySuffix"

    fun activityComponent(hostPackageName: String): ComponentName =
        ComponentName(hostPackageName, activityClassName)

    fun serviceComponent(hostPackageName: String): ComponentName =
        ComponentName(hostPackageName, serviceClassName)

    fun receiverComponent(hostPackageName: String): ComponentName =
        ComponentName(hostPackageName, receiverClassName)
}

data class SlotProcessKey(
    val packageName: String,
    val slotId: Int
)

data class ProcessAssignment(
    val key: SlotProcessKey,
    val descriptor: StubSlotDescriptor,
    val assignedAtMs: Long,
    val lastAccessedAtMs: Long
)

data class ManifestAuditResult(
    val isComplete: Boolean,
    val missingComponents: List<String>,
    val misconfiguredComponents: List<String>,
    val verifiedCount: Int
)

class StubRegistry(private val context: Context) {

    private val lock = Any()
    private val assignmentsBySlot = ConcurrentHashMap<SlotProcessKey, ProcessAssignment>()
    private val assignmentsByProcess = ConcurrentHashMap<Int, ProcessAssignment>()

    val hostPackageName: String
        get() = context.packageName

    fun getPool(): List<StubSlotDescriptor> = POOL

    fun getDescriptor(processIndex: Int): StubSlotDescriptor {
        require(processIndex in 1..PROCESS_COUNT) {
            "processIndex must be in 1..$PROCESS_COUNT, was $processIndex"
        }
        return POOL[processIndex - 1]
    }

    fun assign(
        packageName: String,
        slotId: Int,
        reuseLruWhenFull: Boolean = true
    ): ProcessAssignment {
        val key = validateKey(packageName, slotId)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            assignmentsBySlot[key]?.let { existing ->
                val touched = existing.copy(lastAccessedAtMs = now)
                assignmentsBySlot[key] = touched
                assignmentsByProcess[touched.descriptor.processIndex] = touched
                return touched
            }

            val freeIndex = (1..PROCESS_COUNT).firstOrNull { !assignmentsByProcess.containsKey(it) }
            val chosenIndex = if (freeIndex != null) {
                freeIndex
            } else {
                if (!reuseLruWhenFull) {
                    throw IllegalStateException(
                        "All $PROCESS_COUNT isolated sandbox stub processes (:p1..:p$PROCESS_COUNT) are currently occupied"
                    )
                }
                val lru = assignmentsByProcess.values.minByOrNull { it.lastAccessedAtMs }
                    ?: throw IllegalStateException("Stub process pool state inconsistent")
                assignmentsBySlot.remove(lru.key)
                assignmentsByProcess.remove(lru.descriptor.processIndex)
                lru.descriptor.processIndex
            }

            val assignment = ProcessAssignment(
                key = key,
                descriptor = getDescriptor(chosenIndex),
                assignedAtMs = now,
                lastAccessedAtMs = now
            )
            assignmentsBySlot[key] = assignment
            assignmentsByProcess[chosenIndex] = assignment
            return assignment
        }
    }

    fun getAssignment(packageName: String, slotId: Int): ProcessAssignment? {
        val key = validateKey(packageName, slotId)
        synchronized(lock) {
            val existing = assignmentsBySlot[key] ?: return null
            val touched = existing.copy(lastAccessedAtMs = System.currentTimeMillis())
            assignmentsBySlot[key] = touched
            assignmentsByProcess[touched.descriptor.processIndex] = touched
            return touched
        }
    }

    fun resolveForSlot(packageName: String, slotId: Int): StubSlotDescriptor? {
        return getAssignment(packageName, slotId)?.descriptor
    }

    fun resolveActivityFor(
        packageName: String,
        slotId: Int,
        autoAssign: Boolean = true
    ): ComponentName {
        val descriptor = resolveDescriptor(packageName, slotId, autoAssign)
        return descriptor.activityComponent(hostPackageName)
    }

    fun resolveServiceFor(
        packageName: String,
        slotId: Int,
        autoAssign: Boolean = true
    ): ComponentName {
        val descriptor = resolveDescriptor(packageName, slotId, autoAssign)
        return descriptor.serviceComponent(hostPackageName)
    }

    fun resolveReceiverFor(
        packageName: String,
        slotId: Int,
        autoAssign: Boolean = true
    ): ComponentName {
        val descriptor = resolveDescriptor(packageName, slotId, autoAssign)
        return descriptor.receiverComponent(hostPackageName)
    }

    fun resolveProviderAuthorityFor(
        packageName: String,
        slotId: Int,
        autoAssign: Boolean = true
    ): String {
        val descriptor = resolveDescriptor(packageName, slotId, autoAssign)
        return descriptor.providerAuthority(hostPackageName)
    }

    fun resolveProcessNameFor(
        packageName: String,
        slotId: Int,
        autoAssign: Boolean = true
    ): String {
        val descriptor = resolveDescriptor(packageName, slotId, autoAssign)
        return descriptor.fullProcessName(hostPackageName)
    }

    fun release(packageName: String, slotId: Int): ProcessAssignment? {
        val key = validateKey(packageName, slotId)
        synchronized(lock) {
            val removed = assignmentsBySlot.remove(key) ?: return null
            assignmentsByProcess.remove(removed.descriptor.processIndex)
            return removed
        }
    }

    fun releaseProcess(processIndex: Int): ProcessAssignment? {
        require(processIndex in 1..PROCESS_COUNT) {
            "processIndex must be in 1..$PROCESS_COUNT, was $processIndex"
        }
        synchronized(lock) {
            val removed = assignmentsByProcess.remove(processIndex) ?: return null
            assignmentsBySlot.remove(removed.key)
            return removed
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            assignmentsBySlot.clear()
            assignmentsByProcess.clear()
        }
    }

    fun activeAssignments(): List<ProcessAssignment> {
        synchronized(lock) {
            return assignmentsByProcess.values.sortedBy { it.descriptor.processIndex }
        }
    }

    fun freeProcessIndices(): List<Int> {
        synchronized(lock) {
            return (1..PROCESS_COUNT).filter { !assignmentsByProcess.containsKey(it) }
        }
    }

    @Suppress("DEPRECATION")
    fun verifyManifestRegistration(): ManifestAuditResult {
        val pkgName = hostPackageName
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS

        val packageInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(pkgName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(pkgName, flags)
        }

        val activities = packageInfo.activities.orEmpty().associateBy { it.name }
        val services = packageInfo.services.orEmpty().associateBy { it.name }
        val receivers = packageInfo.receivers.orEmpty().associateBy { it.name }
        val providers = packageInfo.providers.orEmpty().associateBy { it.name }

        val missing = mutableListOf<String>()
        val misconfigured = mutableListOf<String>()
        var verified = 0

        for (descriptor in POOL) {
            val expectedProcess = descriptor.fullProcessName(pkgName)

            val activity = activities[descriptor.activityClassName]
            if (activity == null) {
                missing += descriptor.activityClassName
            } else {
                var ok = true
                if (activity.exported) {
                    misconfigured += "${descriptor.activityClassName}: exported=true"
                    ok = false
                }
                if (activity.processName != expectedProcess) {
                    misconfigured += "${descriptor.activityClassName}: process=${activity.processName} != $expectedProcess"
                    ok = false
                }
                if (ok) verified++
            }

            val service = services[descriptor.serviceClassName]
            if (service == null) {
                missing += descriptor.serviceClassName
            } else {
                var ok = true
                if (service.exported) {
                    misconfigured += "${descriptor.serviceClassName}: exported=true"
                    ok = false
                }
                if (service.processName != expectedProcess) {
                    misconfigured += "${descriptor.serviceClassName}: process=${service.processName} != $expectedProcess"
                    ok = false
                }
                if (ok) verified++
            }

            val receiver = receivers[descriptor.receiverClassName]
            if (receiver == null) {
                missing += descriptor.receiverClassName
            } else {
                var ok = true
                if (receiver.exported) {
                    misconfigured += "${descriptor.receiverClassName}: exported=true"
                    ok = false
                }
                if (receiver.processName != expectedProcess) {
                    misconfigured += "${descriptor.receiverClassName}: process=${receiver.processName} != $expectedProcess"
                    ok = false
                }
                if (ok) verified++
            }

            val provider = providers[descriptor.providerClassName]
            if (provider == null) {
                missing += descriptor.providerClassName
            } else {
                var ok = true
                if (provider.exported) {
                    misconfigured += "${descriptor.providerClassName}: exported=true"
                    ok = false
                }
                if (provider.processName != expectedProcess) {
                    misconfigured += "${descriptor.providerClassName}: process=${provider.processName} != $expectedProcess"
                    ok = false
                }
                val expectedAuthority = descriptor.providerAuthority(pkgName)
                if (provider.authority != expectedAuthority) {
                    misconfigured += "${descriptor.providerClassName}: authority=${provider.authority} != $expectedAuthority"
                    ok = false
                }
                if (ok) verified++
            }
        }

        return ManifestAuditResult(
            isComplete = missing.isEmpty() && misconfigured.isEmpty(),
            missingComponents = missing,
            misconfiguredComponents = misconfigured,
            verifiedCount = verified
        )
    }

    private fun resolveDescriptor(
        packageName: String,
        slotId: Int,
        autoAssign: Boolean
    ): StubSlotDescriptor {
        return if (autoAssign) {
            assign(packageName, slotId).descriptor
        } else {
            resolveForSlot(packageName, slotId)
                ?: throw IllegalStateException("No stub process assigned for $packageName slot $slotId")
        }
    }

    private fun validateKey(packageName: String, slotId: Int): SlotProcessKey {
        val cleanPkg = packageName.trim()
        require(
            cleanPkg.isNotEmpty() &&
                !cleanPkg.contains("/") &&
                !cleanPkg.contains("\\") &&
                !cleanPkg.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return SlotProcessKey(packageName = cleanPkg, slotId = slotId)
    }

    companion object {
        const val PROCESS_COUNT = 8
        const val COMPONENTS_PER_PROCESS = 4
        const val TOTAL_STUB_COMPONENTS = PROCESS_COUNT * COMPONENTS_PER_PROCESS

        private const val STUB_PACKAGE = "com.master.sandbox.core.stub"

        private val POOL: List<StubSlotDescriptor> = (1..PROCESS_COUNT).map { index ->
            StubSlotDescriptor(
                processIndex = index,
                processSuffix = ":p$index",
                activityClassName = "$STUB_PACKAGE.StubActivityP$index",
                serviceClassName = "$STUB_PACKAGE.StubServiceP$index",
                receiverClassName = "$STUB_PACKAGE.StubBroadcastReceiverP$index",
                providerClassName = "$STUB_PACKAGE.StubContentProviderP$index",
                providerAuthoritySuffix = "stub.provider.p$index"
            )
        }
    }
}
