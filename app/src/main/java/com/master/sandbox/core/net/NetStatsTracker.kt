package com.master.sandbox.core.net

import com.master.sandbox.core.gms.GmsBlockedCallListener
import com.master.sandbox.core.gms.GmsBlockerProxy
import com.master.sandbox.domain.model.SandboxApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

enum class SandboxNetworkMode(
    val displayName: String,
    val adBlockEnabled: Boolean,
    val offlineOnly: Boolean
) {
    OFFLINE_ONLY(
        displayName = "Offline Only",
        adBlockEnabled = true,
        offlineOnly = true
    ),
    ADBLOCK_ONLY(
        displayName = "AdBlock Only",
        adBlockEnabled = true,
        offlineOnly = false
    ),
    OPEN(
        displayName = "Open",
        adBlockEnabled = false,
        offlineOnly = false
    );

    companion object {
        fun fromFlags(adBlockEnabled: Boolean, offlineOnly: Boolean): SandboxNetworkMode {
            return when {
                offlineOnly -> OFFLINE_ONLY
                adBlockEnabled -> ADBLOCK_ONLY
                else -> OPEN
            }
        }
    }
}

data class SlotNetStats(
    val packageName: String,
    val slotId: Int,
    val mode: SandboxNetworkMode = SandboxNetworkMode.ADBLOCK_ONLY,
    val gmsBlockEnabled: Boolean = false,
    val adsBlockedCount: Long = 0L,
    val gmsBlockedCount: Long = 0L,
    val offlineBlockedCount: Long = 0L,
    val allowedCount: Long = 0L,
    val lastBlockedTarget: String? = null,
    val updatedAtMs: Long = 0L
) {
    val totalBlockedCount: Long
        get() = adsBlockedCount + gmsBlockedCount + offlineBlockedCount
}

data class GlobalNetStatsSnapshot(
    val totalAdsBlocked: Long = 0L,
    val totalGmsBlocked: Long = 0L,
    val totalOfflineBlocked: Long = 0L,
    val totalAllowed: Long = 0L,
    val perSlotStats: Map<String, SlotNetStats> = emptyMap()
) {
    val totalBlocked: Long
        get() = totalAdsBlocked + totalGmsBlocked + totalOfflineBlocked

    fun statsFor(packageName: String, slotId: Int): SlotNetStats {
        val key = "${packageName.trim()}#$slotId"
        return perSlotStats[key] ?: SlotNetStats(packageName = packageName.trim(), slotId = slotId)
    }
}

class NetStatsTracker(
    private val inProcessNetInterceptor: InProcessNetInterceptor,
    private val gmsBlockerProxy: GmsBlockerProxy,
    private val netBlockBridge: NetBlockBridge? = null
) {

    private val lock = Any()
    private val slotMap = ConcurrentHashMap<String, SlotNetStats>()
    private val _statsFlow = MutableStateFlow(GlobalNetStatsSnapshot())
    val statsFlow: StateFlow<GlobalNetStatsSnapshot> = _statsFlow.asStateFlow()

    private val netDecisionCallback = BlockDecisionCallback { decision ->
        recordNetDecision(decision)
    }

    private val gmsBlockedListener = GmsBlockedCallListener { record ->
        recordGmsBlock(
            packageName = record.callerPackageName,
            slotId = record.slotId,
            targetPackage = record.targetPackage,
            timestampMs = record.timestampMs
        )
    }

    init {
        inProcessNetInterceptor.addDecisionCallback(netDecisionCallback)
        gmsBlockerProxy.addBlockedCallListener(gmsBlockedListener)
    }

    fun setNetworkMode(
        packageName: String,
        slotId: Int,
        mode: SandboxNetworkMode,
        gmsBlockEnabled: Boolean? = null,
        syncNativeBridge: Boolean = false
    ): SlotNetStats {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }

        inProcessNetInterceptor.setPolicy(
            NetAppPolicy(
                packageName = cleanPkg,
                slotId = slotId,
                adBlockEnabled = mode.adBlockEnabled,
                offlineOnly = mode.offlineOnly
            )
        )
        if (gmsBlockEnabled != null) {
            gmsBlockerProxy.setSlotPolicy(cleanPkg, slotId, gmsBlockEnabled)
        }
        if (syncNativeBridge) {
            netBlockBridge?.setPolicy(mode.adBlockEnabled, mode.offlineOnly)
        }

        return synchronized(lock) {
            val key = slotKey(cleanPkg, slotId)
            val existing = slotMap[key] ?: SlotNetStats(packageName = cleanPkg, slotId = slotId)
            val updated = existing.copy(
                mode = mode,
                gmsBlockEnabled = gmsBlockEnabled ?: gmsBlockerProxy.isGmsBlockEnabled(cleanPkg, slotId),
                updatedAtMs = System.currentTimeMillis()
            )
            slotMap[key] = updated
            emitSnapshotLocked()
            updated
        }
    }

    fun setPolicyFlags(
        packageName: String,
        slotId: Int,
        adBlockEnabled: Boolean,
        gmsBlockEnabled: Boolean,
        offlineOnly: Boolean,
        syncNativeBridge: Boolean = false
    ): SlotNetStats {
        val mode = SandboxNetworkMode.fromFlags(adBlockEnabled = adBlockEnabled, offlineOnly = offlineOnly)
        return setNetworkMode(
            packageName = packageName,
            slotId = slotId,
            mode = mode,
            gmsBlockEnabled = gmsBlockEnabled,
            syncNativeBridge = syncNativeBridge
        )
    }

    fun syncFromApps(apps: List<SandboxApp>) {
        if (apps.isEmpty()) return
        synchronized(lock) {
            var changed = false
            for (app in apps) {
                val mode = SandboxNetworkMode.fromFlags(
                    adBlockEnabled = app.adBlockEnabled,
                    offlineOnly = app.offlineOnly
                )
                inProcessNetInterceptor.setPolicy(
                    NetAppPolicy(
                        packageName = app.packageName,
                        slotId = app.slotId,
                        adBlockEnabled = mode.adBlockEnabled,
                        offlineOnly = mode.offlineOnly
                    )
                )
                gmsBlockerProxy.setSlotPolicy(app.packageName, app.slotId, app.gmsBlockEnabled)

                val key = slotKey(app.packageName, app.slotId)
                val existing = slotMap[key]
                if (existing == null || existing.mode != mode || existing.gmsBlockEnabled != app.gmsBlockEnabled) {
                    slotMap[key] = (existing ?: SlotNetStats(app.packageName, app.slotId)).copy(
                        mode = mode,
                        gmsBlockEnabled = app.gmsBlockEnabled
                    )
                    changed = true
                }
            }
            if (changed) {
                emitSnapshotLocked()
            }
        }
    }

    fun getNetworkMode(packageName: String, slotId: Int): SandboxNetworkMode {
        val key = slotKey(packageName, slotId)
        val cached = slotMap[key]?.mode
        if (cached != null) return cached
        val policy = inProcessNetInterceptor.getPolicy(packageName, slotId)
        return SandboxNetworkMode.fromFlags(policy.adBlockEnabled, policy.offlineOnly)
    }

    fun getSlotStats(packageName: String, slotId: Int): SlotNetStats {
        return slotMap[slotKey(packageName, slotId)]
            ?: SlotNetStats(
                packageName = validatePackageName(packageName),
                slotId = slotId,
                mode = getNetworkMode(packageName, slotId),
                gmsBlockEnabled = gmsBlockerProxy.isGmsBlockEnabled(packageName, slotId)
            )
    }

    fun removeSlot(packageName: String, slotId: Int) {
        val cleanPkg = validatePackageName(packageName)
        inProcessNetInterceptor.removePolicy(cleanPkg, slotId)
        gmsBlockerProxy.removeSlotPolicy(cleanPkg, slotId)
        synchronized(lock) {
            slotMap.remove(slotKey(cleanPkg, slotId))
            emitSnapshotLocked()
        }
    }

    fun resetSlotStats(packageName: String, slotId: Int) {
        val cleanPkg = validatePackageName(packageName)
        synchronized(lock) {
            val key = slotKey(cleanPkg, slotId)
            val current = slotMap[key] ?: SlotNetStats(packageName = cleanPkg, slotId = slotId)
            slotMap[key] = current.copy(
                adsBlockedCount = 0L,
                gmsBlockedCount = 0L,
                offlineBlockedCount = 0L,
                allowedCount = 0L,
                lastBlockedTarget = null,
                updatedAtMs = System.currentTimeMillis()
            )
            emitSnapshotLocked()
        }
    }

    fun resetAllCounters() {
        inProcessNetInterceptor.resetCounters()
        gmsBlockerProxy.resetStats()
        synchronized(lock) {
            slotMap.keys.forEach { key ->
                val current = slotMap[key] ?: return@forEach
                slotMap[key] = current.copy(
                    adsBlockedCount = 0L,
                    gmsBlockedCount = 0L,
                    offlineBlockedCount = 0L,
                    allowedCount = 0L,
                    lastBlockedTarget = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            emitSnapshotLocked()
        }
    }

    fun release() {
        inProcessNetInterceptor.removeDecisionCallback(netDecisionCallback)
        gmsBlockerProxy.removeBlockedCallListener(gmsBlockedListener)
    }

    private fun recordNetDecision(decision: NetFilterDecision) {
        val cleanPkg = decision.packageName.trim()
        if (cleanPkg.isEmpty() || decision.slotId < 0) return
        val key = slotKey(cleanPkg, decision.slotId)
        val policy = inProcessNetInterceptor.getPolicy(cleanPkg, decision.slotId)
        val mode = SandboxNetworkMode.fromFlags(policy.adBlockEnabled, policy.offlineOnly)
        val gmsFlag = gmsBlockerProxy.isGmsBlockEnabled(cleanPkg, decision.slotId)

        synchronized(lock) {
            val current = slotMap[key] ?: SlotNetStats(
                packageName = cleanPkg,
                slotId = decision.slotId,
                mode = mode,
                gmsBlockEnabled = gmsFlag
            )
            val updated = when (decision.verdict) {
                NetFilterVerdict.BLOCK_AD -> current.copy(
                    mode = mode,
                    gmsBlockEnabled = gmsFlag,
                    adsBlockedCount = current.adsBlockedCount + 1L,
                    lastBlockedTarget = decision.host.ifEmpty { decision.url },
                    updatedAtMs = decision.timestampMs
                )
                NetFilterVerdict.BLOCK_OFFLINE -> current.copy(
                    mode = mode,
                    gmsBlockEnabled = gmsFlag,
                    offlineBlockedCount = current.offlineBlockedCount + 1L,
                    lastBlockedTarget = decision.host.ifEmpty { decision.url },
                    updatedAtMs = decision.timestampMs
                )
                NetFilterVerdict.ALLOW -> current.copy(
                    mode = mode,
                    gmsBlockEnabled = gmsFlag,
                    allowedCount = current.allowedCount + 1L,
                    updatedAtMs = decision.timestampMs
                )
            }
            slotMap[key] = updated
            emitSnapshotLocked()
        }
    }

    private fun recordGmsBlock(
        packageName: String,
        slotId: Int,
        targetPackage: String,
        timestampMs: Long
    ) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty() || slotId < 0) return
        val key = slotKey(cleanPkg, slotId)
        val policy = inProcessNetInterceptor.getPolicy(cleanPkg, slotId)
        val mode = SandboxNetworkMode.fromFlags(policy.adBlockEnabled, policy.offlineOnly)

        synchronized(lock) {
            val current = slotMap[key] ?: SlotNetStats(
                packageName = cleanPkg,
                slotId = slotId,
                mode = mode,
                gmsBlockEnabled = true
            )
            slotMap[key] = current.copy(
                mode = mode,
                gmsBlockEnabled = gmsBlockerProxy.isGmsBlockEnabled(cleanPkg, slotId),
                gmsBlockedCount = current.gmsBlockedCount + 1L,
                lastBlockedTarget = targetPackage,
                updatedAtMs = timestampMs
            )
            emitSnapshotLocked()
        }
    }

    private fun emitSnapshotLocked() {
        var ads = 0L
        var gms = 0L
        var offline = 0L
        var allowed = 0L
        val snapshotMap = LinkedHashMap<String, SlotNetStats>(slotMap.size)
        slotMap.entries.sortedBy { it.key }.forEach { (key, value) ->
            ads += value.adsBlockedCount
            gms += value.gmsBlockedCount
            offline += value.offlineBlockedCount
            allowed += value.allowedCount
            snapshotMap[key] = value
        }
        _statsFlow.value = GlobalNetStatsSnapshot(
            totalAdsBlocked = ads,
            totalGmsBlocked = gms,
            totalOfflineBlocked = offline,
            totalAllowed = allowed,
            perSlotStats = snapshotMap
        )
    }

    private fun slotKey(packageName: String, slotId: Int): String {
        val clean = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return "$clean#$slotId"
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }
}
