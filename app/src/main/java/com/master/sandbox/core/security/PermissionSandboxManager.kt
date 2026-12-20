package com.master.sandbox.core.security

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class SandboxPermissionCategory(
    val label: String,
    val mappedAndroidPermissions: Set<String>
) {
    CAMERA(
        label = "Camera",
        mappedAndroidPermissions = setOf("android.permission.CAMERA")
    ),
    MICROPHONE(
        label = "Microphone",
        mappedAndroidPermissions = setOf("android.permission.RECORD_AUDIO")
    ),
    LOCATION(
        label = "Location",
        mappedAndroidPermissions = setOf(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION"
        )
    ),
    STORAGE(
        label = "Storage",
        mappedAndroidPermissions = setOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.MANAGE_EXTERNAL_STORAGE"
        )
    );

    companion object {
        fun fromAndroidPermission(permission: String?): SandboxPermissionCategory? {
            val clean = permission?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return entries.firstOrNull { clean in it.mappedAndroidPermissions }
        }
    }
}

enum class SandboxPermissionMode(val label: String) {
    ALLOW("Allow"),
    DENY("Deny"),
    MOCK_EMPTY("Mock Empty");

    companion object {
        fun fromName(raw: String?): SandboxPermissionMode {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DENY
        }
    }
}

data class SlotPermissionKey(
    val packageName: String,
    val slotId: Int
) {
    fun storageKey(): String = "$packageName#$slotId"
}

data class SlotPermissionMatrix(
    val packageName: String,
    val slotId: Int,
    val policies: Map<SandboxPermissionCategory, SandboxPermissionMode>,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun modeFor(category: SandboxPermissionCategory): SandboxPermissionMode {
        return policies[category] ?: SandboxPermissionMode.DENY
    }
}

data class PermissionSandboxDecision(
    val packageName: String,
    val slotId: Int,
    val category: SandboxPermissionCategory,
    val mode: SandboxPermissionMode,
    val checkPermissionResult: Int,
    val shouldDelegateToHost: Boolean,
    val useMockEmptyPayload: Boolean,
    val reason: String
) {
    fun emptyCameraFrame(): ByteArray? = if (useMockEmptyPayload && category == SandboxPermissionCategory.CAMERA) {
        ByteArray(0)
    } else {
        null
    }

    fun silentPcmFrame(sampleCount: Int = 256): ShortArray? =
        if (useMockEmptyPayload && category == SandboxPermissionCategory.MICROPHONE) {
            ShortArray(sampleCount.coerceIn(0, 4096))
        } else {
            null
        }

    fun redactedCoordinates(): Pair<Double, Double>? =
        if (useMockEmptyPayload && category == SandboxPermissionCategory.LOCATION) {
            0.0 to 0.0
        } else {
            null
        }

    fun emptyStorageListing(): List<String>? =
        if (useMockEmptyPayload && category == SandboxPermissionCategory.STORAGE) {
            emptyList()
        } else {
            null
        }
}

data class PermissionSandboxTelemetry(
    val totalEvaluations: Long = 0L,
    val allowedCount: Long = 0L,
    val deniedCount: Long = 0L,
    val mockedEmptyCount: Long = 0L
)

class PermissionSandboxManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val matrices = ConcurrentHashMap<SlotPermissionKey, SlotPermissionMatrix>()

    private val _matricesFlow = MutableStateFlow<Map<SlotPermissionKey, SlotPermissionMatrix>>(emptyMap())
    val matricesFlow: StateFlow<Map<SlotPermissionKey, SlotPermissionMatrix>> = _matricesFlow.asStateFlow()

    private val _telemetry = MutableStateFlow(PermissionSandboxTelemetry())
    val telemetry: StateFlow<PermissionSandboxTelemetry> = _telemetry.asStateFlow()

    private val totalCount = AtomicLong(0L)
    private val allowCount = AtomicLong(0L)
    private val denyCount = AtomicLong(0L)
    private val mockCount = AtomicLong(0L)

    init {
        loadFromPrefs()
    }

    fun getMatrix(packageName: String, slotId: Int): SlotPermissionMatrix {
        val key = makeKey(packageName, slotId)
        return matrices[key] ?: defaultMatrix(key.packageName, key.slotId)
    }

    fun hasConfiguredMatrix(packageName: String, slotId: Int): Boolean {
        return matrices.containsKey(makeKey(packageName, slotId))
    }

    fun setPolicy(
        packageName: String,
        slotId: Int,
        category: SandboxPermissionCategory,
        mode: SandboxPermissionMode
    ): SlotPermissionMatrix {
        val key = makeKey(packageName, slotId)
        val current = matrices[key] ?: defaultMatrix(key.packageName, key.slotId)
        val updatedPolicies = current.policies.toMutableMap().apply {
            put(category, mode)
        }
        val updated = current.copy(
            policies = updatedPolicies.toMap(),
            updatedAtMs = System.currentTimeMillis()
        )
        matrices[key] = updated
        persistMatrix(updated)
        emitSnapshot()
        return updated
    }

    fun setMatrix(
        packageName: String,
        slotId: Int,
        policies: Map<SandboxPermissionCategory, SandboxPermissionMode>
    ): SlotPermissionMatrix {
        val key = makeKey(packageName, slotId)
        val fullPolicies = SandboxPermissionCategory.entries.associateWith { category ->
            policies[category] ?: DEFAULT_MODE
        }
        val updated = SlotPermissionMatrix(
            packageName = key.packageName,
            slotId = key.slotId,
            policies = fullPolicies,
            updatedAtMs = System.currentTimeMillis()
        )
        matrices[key] = updated
        persistMatrix(updated)
        emitSnapshot()
        return updated
    }

    fun evaluateCategory(
        packageName: String,
        slotId: Int,
        category: SandboxPermissionCategory,
        recordTelemetry: Boolean = true
    ): PermissionSandboxDecision {
        val matrix = getMatrix(packageName, slotId)
        val mode = matrix.modeFor(category)
        val decision = buildDecision(matrix.packageName, matrix.slotId, category, mode)
        if (recordTelemetry) {
            recordDecision(mode)
        }
        return decision
    }

    fun evaluatePermission(
        packageName: String,
        slotId: Int,
        androidPermission: String,
        recordTelemetry: Boolean = true
    ): PermissionSandboxDecision? {
        val category = SandboxPermissionCategory.fromAndroidPermission(androidPermission) ?: return null
        return evaluateCategory(packageName, slotId, category, recordTelemetry)
    }

    /**
     * Used by IPC hooks so unconfigured slots keep pass-through compatibility unless explicitly set.
     */
    fun evaluateIfConfigured(
        packageName: String,
        slotId: Int,
        androidPermission: String
    ): PermissionSandboxDecision? {
        if (!hasConfiguredMatrix(packageName, slotId)) return null
        return evaluatePermission(packageName, slotId, androidPermission, recordTelemetry = true)
    }

    fun removeSlotMatrix(packageName: String, slotId: Int): Boolean {
        val key = makeKey(packageName, slotId)
        val removed = matrices.remove(key) != null
        prefs.edit().remove(prefKeyFor(key)).apply()
        if (removed) {
            emitSnapshot()
        }
        return removed
    }

    fun removePackageMatrices(packageName: String): Int {
        val cleanPkg = validatePackageName(packageName)
        val targets = matrices.keys.filter { it.packageName == cleanPkg }
        val editor = prefs.edit()
        targets.forEach { key ->
            matrices.remove(key)
            editor.remove(prefKeyFor(key))
        }
        editor.apply()
        if (targets.isNotEmpty()) {
            emitSnapshot()
        }
        return targets.size
    }

    fun clearAll() {
        matrices.clear()
        prefs.edit().clear().apply()
        totalCount.set(0L)
        allowCount.set(0L)
        denyCount.set(0L)
        mockCount.set(0L)
        _telemetry.value = PermissionSandboxTelemetry()
        emitSnapshot()
    }

    private fun buildDecision(
        packageName: String,
        slotId: Int,
        category: SandboxPermissionCategory,
        mode: SandboxPermissionMode
    ): PermissionSandboxDecision {
        return when (mode) {
            SandboxPermissionMode.ALLOW -> PermissionSandboxDecision(
                packageName = packageName,
                slotId = slotId,
                category = category,
                mode = mode,
                checkPermissionResult = PackageManager.PERMISSION_GRANTED,
                shouldDelegateToHost = true,
                useMockEmptyPayload = false,
                reason = "${category.label} allowed in sandbox matrix for $packageName#slot_$slotId"
            )
            SandboxPermissionMode.DENY -> PermissionSandboxDecision(
                packageName = packageName,
                slotId = slotId,
                category = category,
                mode = mode,
                checkPermissionResult = PackageManager.PERMISSION_DENIED,
                shouldDelegateToHost = false,
                useMockEmptyPayload = false,
                reason = "${category.label} denied in sandbox matrix (host hardware untouched)"
            )
            SandboxPermissionMode.MOCK_EMPTY -> PermissionSandboxDecision(
                packageName = packageName,
                slotId = slotId,
                category = category,
                mode = mode,
                checkPermissionResult = PackageManager.PERMISSION_GRANTED,
                shouldDelegateToHost = false,
                useMockEmptyPayload = true,
                reason = "${category.label} virtualized with empty mock stream for $packageName#slot_$slotId"
            )
        }
    }

    private fun recordDecision(mode: SandboxPermissionMode) {
        val total = totalCount.incrementAndGet()
        when (mode) {
            SandboxPermissionMode.ALLOW -> allowCount.incrementAndGet()
            SandboxPermissionMode.DENY -> denyCount.incrementAndGet()
            SandboxPermissionMode.MOCK_EMPTY -> mockCount.incrementAndGet()
        }
        _telemetry.value = PermissionSandboxTelemetry(
            totalEvaluations = total,
            allowedCount = allowCount.get(),
            deniedCount = denyCount.get(),
            mockedEmptyCount = mockCount.get()
        )
    }

    private fun defaultMatrix(packageName: String, slotId: Int): SlotPermissionMatrix {
        return SlotPermissionMatrix(
            packageName = packageName,
            slotId = slotId,
            policies = SandboxPermissionCategory.entries.associateWith { DEFAULT_MODE },
            updatedAtMs = 0L
        )
    }

    private fun loadFromPrefs() {
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(KEY_PREFIX) || value !is String) return@forEach
            val rawId = key.removePrefix(KEY_PREFIX)
            val sep = rawId.lastIndexOf('#')
            if (sep <= 0) return@forEach
            val pkg = rawId.substring(0, sep)
            val slotId = rawId.substring(sep + 1).toIntOrNull() ?: return@forEach
            if (slotId < 0) return@forEach

            runCatching {
                val json = JSONObject(value)
                val policiesObj = json.optJSONObject("policies") ?: JSONObject()
                val loadedPolicies = SandboxPermissionCategory.entries.associateWith { cat ->
                    SandboxPermissionMode.fromName(policiesObj.optString(cat.name, DEFAULT_MODE.name))
                }
                val slotKey = SlotPermissionKey(pkg, slotId)
                matrices[slotKey] = SlotPermissionMatrix(
                    packageName = pkg,
                    slotId = slotId,
                    policies = loadedPolicies,
                    updatedAtMs = json.optLong("updatedAtMs", 0L)
                )
            }
        }
        emitSnapshot()
    }

    private fun persistMatrix(matrix: SlotPermissionMatrix) {
        val policiesJson = JSONObject()
        matrix.policies.forEach { (cat, mode) ->
            policiesJson.put(cat.name, mode.name)
        }
        val root = JSONObject().apply {
            put("packageName", matrix.packageName)
            put("slotId", matrix.slotId)
            put("updatedAtMs", matrix.updatedAtMs)
            put("policies", policiesJson)
        }
        val key = SlotPermissionKey(matrix.packageName, matrix.slotId)
        prefs.edit().putString(prefKeyFor(key), root.toString()).apply()
    }

    private fun emitSnapshot() {
        _matricesFlow.value = matrices.toMap()
    }

    private fun makeKey(packageName: String, slotId: Int): SlotPermissionKey {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return SlotPermissionKey(cleanPkg, slotId)
    }

    private fun prefKeyFor(key: SlotPermissionKey): String = "$KEY_PREFIX${key.storageKey()}"

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    companion object {
        private const val PREFS_NAME = "master_sandbox_permission_matrix"
        private const val KEY_PREFIX = "perm_"
        val DEFAULT_MODE = SandboxPermissionMode.DENY
    }
}
