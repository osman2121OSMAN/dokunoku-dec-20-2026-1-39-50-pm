package com.master.sandbox.data.repository

import com.master.sandbox.data.local.SandboxAppDao
import com.master.sandbox.data.local.SandboxAppEntity
import com.master.sandbox.domain.model.SandboxApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SandboxAppRepository(
    private val sandboxAppDao: SandboxAppDao
) {

    val allAppsFlow: Flow<List<SandboxApp>> =
        sandboxAppDao.observeAllApps().map { entities ->
            entities.map { it.toDomain() }
        }

    val appCountFlow: Flow<Int> = sandboxAppDao.observeAppCount()

    fun observeAppsBySlot(slotId: Int): Flow<List<SandboxApp>> =
        sandboxAppDao.observeAppsBySlot(slotId).map { entities ->
            entities.map { it.toDomain() }
        }

    fun observeApp(packageName: String, slotId: Int): Flow<SandboxApp?> =
        sandboxAppDao.observeApp(packageName, slotId).map { it?.toDomain() }

    fun searchApps(query: String): Flow<List<SandboxApp>> =
        sandboxAppDao.searchApps(query.trim()).map { entities ->
            entities.map { it.toDomain() }
        }

    suspend fun getApp(packageName: String, slotId: Int): SandboxApp? =
        withContext(Dispatchers.IO) {
            sandboxAppDao.getApp(packageName, slotId)?.toDomain()
        }

    suspend fun saveApp(app: SandboxApp) = withContext(Dispatchers.IO) {
        sandboxAppDao.upsertApp(app.toEntity())
    }

    suspend fun saveApps(apps: List<SandboxApp>) = withContext(Dispatchers.IO) {
        sandboxAppDao.upsertApps(apps.map { it.toEntity() })
    }

    suspend fun updateApp(app: SandboxApp): Boolean = withContext(Dispatchers.IO) {
        sandboxAppDao.updateApp(app.toEntity()) > 0
    }

    suspend fun updatePolicyFlags(
        packageName: String,
        slotId: Int,
        adBlockEnabled: Boolean,
        gmsBlockEnabled: Boolean,
        offlineOnly: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        sandboxAppDao.updatePolicyFlags(
            packageName = packageName,
            slotId = slotId,
            adBlockEnabled = adBlockEnabled,
            gmsBlockEnabled = gmsBlockEnabled,
            offlineOnly = offlineOnly
        ) > 0
    }

    suspend fun markLaunched(
        packageName: String,
        slotId: Int,
        launchedAtMs: Long = System.currentTimeMillis()
    ): Boolean = withContext(Dispatchers.IO) {
        sandboxAppDao.updateLastLaunchedAt(
            packageName = packageName,
            slotId = slotId,
            launchedAt = launchedAtMs
        ) > 0
    }

    suspend fun updateTotalSize(
        packageName: String,
        slotId: Int,
        totalSizeBytes: Long
    ): Boolean = withContext(Dispatchers.IO) {
        sandboxAppDao.updateTotalSizeBytes(
            packageName = packageName,
            slotId = slotId,
            totalSizeBytes = totalSizeBytes.coerceAtLeast(0L)
        ) > 0
    }

    suspend fun deleteApp(packageName: String, slotId: Int): Boolean =
        withContext(Dispatchers.IO) {
            sandboxAppDao.deleteApp(packageName, slotId) > 0
        }

    suspend fun deleteAppsBySlot(slotId: Int): Int = withContext(Dispatchers.IO) {
        sandboxAppDao.deleteAppsBySlot(slotId)
    }

    suspend fun clearAllApps() = withContext(Dispatchers.IO) {
        sandboxAppDao.clearAllApps()
    }

    private fun SandboxAppEntity.toDomain() = SandboxApp(
        packageName = packageName,
        appName = appName,
        versionName = versionName,
        sandboxDir = sandboxDir,
        iconPath = iconPath,
        totalSizeBytes = totalSizeBytes,
        slotId = slotId,
        adBlockEnabled = adBlockEnabled,
        gmsBlockEnabled = gmsBlockEnabled,
        offlineOnly = offlineOnly,
        lastLaunchedAt = lastLaunchedAt
    )

    private fun SandboxApp.toEntity() = SandboxAppEntity(
        packageName = packageName.trim(),
        appName = appName.trim(),
        versionName = versionName.trim(),
        sandboxDir = sandboxDir.trim(),
        iconPath = iconPath?.trim()?.takeIf { it.isNotEmpty() },
        totalSizeBytes = totalSizeBytes.coerceAtLeast(0L),
        slotId = slotId,
        adBlockEnabled = adBlockEnabled,
        gmsBlockEnabled = gmsBlockEnabled,
        offlineOnly = offlineOnly,
        lastLaunchedAt = lastLaunchedAt
    )
}
