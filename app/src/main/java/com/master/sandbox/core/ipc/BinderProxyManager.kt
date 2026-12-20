package com.master.sandbox.core.ipc

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.IBinder
import android.os.IInterface
import com.master.sandbox.core.compat.SignatureCompatManager
import com.master.sandbox.core.gms.GmsBlockerProxy
import com.master.sandbox.core.security.PermissionSandboxManager
import com.master.sandbox.core.storage.StorageIsolator
import com.master.sandbox.core.stub.StubRegistry
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

enum class IpcHookTarget {
    SERVICE_MANAGER,
    ACTIVITY_MANAGER,
    PACKAGE_MANAGER,
    CONTEXT_IDENTITY
}

data class VirtualIdentitySession(
    val sessionId: String,
    val hostPackageName: String,
    val virtualPackageName: String,
    val slotId: Int,
    val stubProcessIndex: Int?,
    val stubProcessName: String?,
    val installedAtMs: Long
)

data class IpcCallRecord(
    val timestampMs: Long,
    val serviceName: String,
    val methodName: String,
    val rewrittenResult: Boolean,
    val summary: String
)

data class BinderProxyStatus(
    val isInstalled: Boolean,
    val activeSession: VirtualIdentitySession?,
    val hookedTargets: Set<IpcHookTarget>,
    val hookedServiceCount: Int,
    val usingFallbackMode: Boolean,
    val warnings: List<String>,
    val recentCalls: List<IpcCallRecord>
)

data class AdapterHookReport(
    val hookedTargets: Set<IpcHookTarget>,
    val hookedServiceCount: Int,
    val usingFallbackMode: Boolean,
    val warnings: List<String>
)

interface BinderHookAdapter {
    fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport
    fun uninstallSystemHooks(): Boolean
}

class AndroidBinderHookAdapter : BinderHookAdapter {

    private var backedUpPackageManager: Any? = null
    private var packageManagerHooked: Boolean = false

    private var backedUpActivityManager: Any? = null
    private var activityManagerSingleton: Any? = null
    private var activityManagerHooked: Boolean = false

    private val backedUpServiceBinders = linkedMapOf<String, IBinder>()

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    override fun installSystemHooks(proxyFactory: (Class<*>, Any, String) -> Any): AdapterHookReport {
        val hookedTargets = linkedSetOf(IpcHookTarget.CONTEXT_IDENTITY)
        val warnings = mutableListOf<String>()
        var hookedCount = 0

        // 1. Try hooking ActivityThread.sPackageManager (IPackageManager)
        runCatching {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val getPmMethod = activityThreadClass.getDeclaredMethod("getPackageManager").apply {
                isAccessible = true
            }
            val originalPm = getPmMethod.invoke(null)
            val pmInterface = Class.forName("android.content.pm.IPackageManager")
            if (originalPm != null && pmInterface.isInstance(originalPm)) {
                val field = activityThreadClass.getDeclaredField("sPackageManager").apply {
                    isAccessible = true
                }
                val proxyPm = proxyFactory(pmInterface, originalPm, SERVICE_PACKAGE)
                field.set(null, proxyPm)
                backedUpPackageManager = originalPm
                packageManagerHooked = true
                hookedTargets += IpcHookTarget.PACKAGE_MANAGER
                hookedCount++
            }
        }.onFailure { t ->
            warnings += "IPackageManager hook fallback (${t.javaClass.simpleName}): ${t.message}"
        }

        // 2. Try hooking ActivityManager.IActivityManagerSingleton.mInstance
        runCatching {
            val amClass = Class.forName("android.app.ActivityManager")
            val singletonField = amClass.getDeclaredField("IActivityManagerSingleton").apply {
                isAccessible = true
            }
            val singleton = singletonField.get(null)
            if (singleton != null) {
                val singletonClass = Class.forName("android.util.Singleton")
                val getMethod = singletonClass.getDeclaredMethod("get").apply {
                    isAccessible = true
                }
                val originalAm = getMethod.invoke(singleton)
                val amInterface = Class.forName("android.app.IActivityManager")
                if (originalAm != null && amInterface.isInstance(originalAm)) {
                    val mInstanceField = singletonClass.getDeclaredField("mInstance").apply {
                        isAccessible = true
                    }
                    val proxyAm = proxyFactory(amInterface, originalAm, SERVICE_ACTIVITY)
                    mInstanceField.set(singleton, proxyAm)
                    activityManagerSingleton = singleton
                    backedUpActivityManager = originalAm
                    activityManagerHooked = true
                    hookedTargets += IpcHookTarget.ACTIVITY_MANAGER
                    hookedCount++
                }
            }
        }.onFailure { t ->
            warnings += "IActivityManager hook fallback (${t.javaClass.simpleName}): ${t.message}"
        }

        // 3. Try inspecting ServiceManager.sCache safely
        runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val sCacheField = smClass.getDeclaredField("sCache").apply {
                isAccessible = true
            }
            @Suppress("UNCHECKED_CAST")
            val cache = sCacheField.get(null) as? MutableMap<String, IBinder>
            if (cache != null) {
                var smUpdated = false
                listOf(SERVICE_PACKAGE, SERVICE_ACTIVITY).forEach { name ->
                    val binder = cache[name]
                    if (binder != null && !Proxy.isProxyClass(binder.javaClass)) {
                        backedUpServiceBinders[name] = binder
                        val proxiedBinder = Proxy.newProxyInstance(
                            IBinder::class.java.classLoader,
                            arrayOf(IBinder::class.java)
                        ) { _, method, args ->
                            try {
                                val res = if (args == null) method.invoke(binder) else method.invoke(binder, *args)
                                if (method.name == "queryLocalInterface" && res is IInterface) {
                                    val targetIface = res.javaClass.interfaces.firstOrNull {
                                        IInterface::class.java.isAssignableFrom(it)
                                    }
                                    if (targetIface != null) {
                                        proxyFactory(targetIface, res, name)
                                    } else {
                                        res
                                    }
                                } else {
                                    res
                                }
                            } catch (ite: InvocationTargetException) {
                                throw ite.targetException
                            }
                        } as IBinder
                        cache[name] = proxiedBinder
                        smUpdated = true
                        hookedCount++
                    }
                }
                if (smUpdated) {
                    hookedTargets += IpcHookTarget.SERVICE_MANAGER
                }
            }
        }.onFailure { t ->
            warnings += "ServiceManager.sCache hook fallback (${t.javaClass.simpleName}): ${t.message}"
        }

        val fallbackNeeded = warnings.isNotEmpty() || hookedCount == 0
        return AdapterHookReport(
            hookedTargets = hookedTargets,
            hookedServiceCount = hookedCount,
            usingFallbackMode = fallbackNeeded,
            warnings = warnings
        )
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    override fun uninstallSystemHooks(): Boolean {
        var success = true

        if (packageManagerHooked && backedUpPackageManager != null) {
            runCatching {
                val activityThreadClass = Class.forName("android.app.ActivityThread")
                val field = activityThreadClass.getDeclaredField("sPackageManager").apply {
                    isAccessible = true
                }
                field.set(null, backedUpPackageManager)
            }.onFailure { success = false }
            packageManagerHooked = false
            backedUpPackageManager = null
        }

        if (activityManagerHooked && activityManagerSingleton != null && backedUpActivityManager != null) {
            runCatching {
                val singletonClass = Class.forName("android.util.Singleton")
                val mInstanceField = singletonClass.getDeclaredField("mInstance").apply {
                    isAccessible = true
                }
                mInstanceField.set(activityManagerSingleton, backedUpActivityManager)
            }.onFailure { success = false }
            activityManagerHooked = false
            activityManagerSingleton = null
            backedUpActivityManager = null
        }

        if (backedUpServiceBinders.isNotEmpty()) {
            runCatching {
                val smClass = Class.forName("android.os.ServiceManager")
                val sCacheField = smClass.getDeclaredField("sCache").apply {
                    isAccessible = true
                }
                @Suppress("UNCHECKED_CAST")
                val cache = sCacheField.get(null) as? MutableMap<String, IBinder>
                if (cache != null) {
                    backedUpServiceBinders.forEach { (key, originalBinder) ->
                        cache[key] = originalBinder
                    }
                }
            }.onFailure { success = false }
            backedUpServiceBinders.clear()
        }

        return success
    }

    companion object {
        const val SERVICE_PACKAGE = "package"
        const val SERVICE_ACTIVITY = "activity"
    }
}

class VirtualSandboxContextWrapper(
    base: Context,
    private val binderProxyManager: BinderProxyManager,
    private val storageIsolator: StorageIsolator,
    private val pinnedSession: VirtualIdentitySession? = null
) : ContextWrapper(base) {

    private fun currentIdentity(): VirtualIdentitySession? {
        return pinnedSession ?: binderProxyManager.getActiveSession()
    }

    override fun getPackageName(): String {
        return currentIdentity()?.virtualPackageName ?: super.getPackageName()
    }

    override fun getOpPackageName(): String {
        return currentIdentity()?.virtualPackageName ?: super.getOpPackageName()
    }

    override fun getApplicationContext(): Context = this

    override fun getFilesDir(): File {
        val session = currentIdentity() ?: return super.getFilesDir()
        return storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).filesDir
    }

    override fun getCacheDir(): File {
        val session = currentIdentity() ?: return super.getCacheDir()
        return storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).cacheDir
    }

    override fun getCodeCacheDir(): File {
        val session = currentIdentity() ?: return super.getCodeCacheDir()
        return storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).codeCacheDir
    }

    override fun getDataDir(): File {
        val session = currentIdentity() ?: return super.getDataDir()
        return storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).dataDir
    }

    override fun getNoBackupFilesDir(): File {
        val session = currentIdentity() ?: return super.getNoBackupFilesDir()
        return storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).noBackupFilesDir
    }

    override fun getExternalFilesDir(type: String?): File? {
        val session = currentIdentity() ?: return super.getExternalFilesDir(type)
        val baseExt = storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).externalFilesDir
        if (type.isNullOrBlank()) return baseExt
        return storageIsolator.resolveConfinedFile(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            relativePath = "ext_data/files/${type.trim()}"
        ).apply { if (!exists()) mkdirs() }
    }

    override fun getObbDir(): File {
        val session = currentIdentity() ?: return super.getObbDir()
        return storageIsolator.prepareSlotStorage(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            registerIoRedirect = false
        ).obbDir
    }

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val session = currentIdentity() ?: return super.getSharedPreferences(name, mode)
        return storageIsolator.openIsolatedSharedPreferences(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            prefsName = name
        )
    }

    override fun deleteSharedPreferences(name: String): Boolean {
        val session = currentIdentity() ?: return super.deleteSharedPreferences(name)
        return storageIsolator.deleteIsolatedSharedPreferences(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            prefsName = name
        )
    }

    override fun getDatabasePath(name: String): File {
        val session = currentIdentity() ?: return super.getDatabasePath(name)
        return storageIsolator.getIsolatedDatabasePath(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            dbName = name
        )
    }

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?
    ): SQLiteDatabase {
        val session = currentIdentity() ?: return super.openOrCreateDatabase(name, mode, factory)
        return storageIsolator.openOrCreateIsolatedDatabase(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            dbName = name,
            factory = factory
        )
    }

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?
    ): SQLiteDatabase {
        val session = currentIdentity() ?: return super.openOrCreateDatabase(name, mode, factory, errorHandler)
        return storageIsolator.openOrCreateIsolatedDatabase(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            dbName = name,
            factory = factory,
            errorHandler = errorHandler
        )
    }

    override fun deleteDatabase(name: String): Boolean {
        val session = currentIdentity() ?: return super.deleteDatabase(name)
        return storageIsolator.deleteIsolatedDatabase(
            packageName = session.virtualPackageName,
            slotId = session.slotId,
            dbName = name
        )
    }

    override fun databaseList(): Array<String> {
        val session = currentIdentity() ?: return super.databaseList()
        return storageIsolator.listIsolatedDatabases(
            packageName = session.virtualPackageName,
            slotId = session.slotId
        ).toTypedArray()
    }
}

class BinderProxyManager(
    private val context: Context,
    private val stubRegistry: StubRegistry,
    private val binderHookAdapter: BinderHookAdapter = AndroidBinderHookAdapter(),
    private val storageIsolator: StorageIsolator = StorageIsolator(context),
    val gmsBlockerProxy: GmsBlockerProxy? = null,
    val permissionSandboxManager: PermissionSandboxManager? = null,
    val signatureCompatManager: SignatureCompatManager? = null
) {

    private val lock = Any()
    private val activeSessionRef = AtomicReference<VirtualIdentitySession?>(null)
    private val callLog = CopyOnWriteArrayList<IpcCallRecord>()

    @Volatile
    private var installedFlag: Boolean = false

    @Volatile
    private var hookedTargets: Set<IpcHookTarget> = emptySet()

    @Volatile
    private var hookedServiceCount: Int = 0

    @Volatile
    private var fallbackModeFlag: Boolean = false

    @Volatile
    private var warningsList: List<String> = emptyList()

    fun isInstalled(): Boolean = installedFlag

    fun getActiveSession(): VirtualIdentitySession? = activeSessionRef.get()

    fun install(
        targetPackageName: String,
        slotId: Int,
        assignStubProcess: Boolean = true,
        gmsBlockEnabled: Boolean? = null
    ): BinderProxyStatus {
        val cleanPkg = validatePackageName(targetPackageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }

        synchronized(lock) {
            if (installedFlag) {
                binderHookAdapter.uninstallSystemHooks()
                installedFlag = false
            }

            if (gmsBlockEnabled != null) {
                gmsBlockerProxy?.setSlotPolicy(cleanPkg, slotId, gmsBlockEnabled)
            }

            val descriptor = if (assignStubProcess) {
                stubRegistry.assign(cleanPkg, slotId).descriptor
            } else {
                stubRegistry.resolveForSlot(cleanPkg, slotId)
            }

            val session = VirtualIdentitySession(
                sessionId = "$cleanPkg#slot_$slotId",
                hostPackageName = context.packageName,
                virtualPackageName = cleanPkg,
                slotId = slotId,
                stubProcessIndex = descriptor?.processIndex,
                stubProcessName = descriptor?.fullProcessName(context.packageName),
                installedAtMs = System.currentTimeMillis()
            )
            activeSessionRef.set(session)

            val report = try {
                binderHookAdapter.installSystemHooks { iface, target, serviceName ->
                    createRawServiceProxy(iface, target, serviceName)
                }
            } catch (t: Throwable) {
                AdapterHookReport(
                    hookedTargets = setOf(IpcHookTarget.CONTEXT_IDENTITY),
                    hookedServiceCount = 0,
                    usingFallbackMode = true,
                    warnings = listOf("Binder hook fallback (${t.javaClass.simpleName}): ${t.message}")
                )
            }

            hookedTargets = report.hookedTargets
            hookedServiceCount = report.hookedServiceCount
            fallbackModeFlag = report.usingFallbackMode
            warningsList = report.warnings
            installedFlag = true

            recordCall(
                serviceName = "BinderProxyManager",
                methodName = "install",
                rewrittenResult = true,
                summary = "Session ${session.sessionId} installed (targets=$hookedTargets, fallback=$fallbackModeFlag)"
            )
            return getStatus()
        }
    }

    fun uninstall(): Boolean {
        synchronized(lock) {
            if (!installedFlag && activeSessionRef.get() == null) {
                return true
            }
            val adapterRestored = runCatching { binderHookAdapter.uninstallSystemHooks() }.getOrDefault(false)
            val prevSession = activeSessionRef.getAndSet(null)
            installedFlag = false
            hookedTargets = emptySet()
            hookedServiceCount = 0
            fallbackModeFlag = false
            warningsList = emptyList()
            recordCall(
                serviceName = "BinderProxyManager",
                methodName = "uninstall",
                rewrittenResult = adapterRestored,
                summary = "Uninstalled session ${prevSession?.sessionId ?: "none"} (restored=$adapterRestored)"
            )
            return adapterRestored
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> createServiceProxy(
        serviceInterface: Class<T>,
        target: T,
        serviceName: String = serviceInterface.simpleName
    ): T {
        require(serviceInterface.isInterface) {
            "${serviceInterface.name} must be an interface for dynamic Java Proxy"
        }
        return createRawServiceProxy(serviceInterface, target, serviceName) as T
    }

    fun createBinderProxy(
        targetBinder: IBinder,
        serviceName: String
    ): IBinder {
        return Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java)
        ) { _, method, args ->
            try {
                val result = if (args == null) {
                    method.invoke(targetBinder)
                } else {
                    method.invoke(targetBinder, *args)
                }
                if (method.name == "queryLocalInterface" && result is IInterface) {
                    val primaryInterface = result.javaClass.interfaces.firstOrNull {
                        IInterface::class.java.isAssignableFrom(it)
                    }
                    if (primaryInterface != null) {
                        createRawServiceProxy(primaryInterface, result, serviceName)
                    } else {
                        result
                    }
                } else {
                    result
                }
            } catch (ite: InvocationTargetException) {
                throw ite.targetException
            }
        } as IBinder
    }

    fun wrapContext(
        baseContext: Context = context,
        session: VirtualIdentitySession? = null
    ): VirtualSandboxContextWrapper {
        return VirtualSandboxContextWrapper(
            base = baseContext,
            binderProxyManager = this,
            storageIsolator = storageIsolator,
            pinnedSession = session
        )
    }

    fun getStatus(): BinderProxyStatus {
        synchronized(lock) {
            return BinderProxyStatus(
                isInstalled = installedFlag,
                activeSession = activeSessionRef.get(),
                hookedTargets = hookedTargets,
                hookedServiceCount = hookedServiceCount,
                usingFallbackMode = fallbackModeFlag,
                warnings = warningsList,
                recentCalls = callLog.toList()
            )
        }
    }

    fun clearCallLog() {
        callLog.clear()
    }

    private fun createRawServiceProxy(
        serviceInterface: Class<*>,
        target: Any,
        serviceName: String
    ): Any {
        val classLoader = serviceInterface.classLoader ?: javaClass.classLoader
        val handler = InvocationHandler { _, method, args ->
            val session = activeSessionRef.get()
            if (session != null && gmsBlockerProxy != null) {
                @Suppress("UNCHECKED_CAST")
                val rawArgs = args as? Array<Any?>
                val gmsOutcome = gmsBlockerProxy.interceptCall(
                    callerPackageName = session.virtualPackageName,
                    slotId = session.slotId,
                    serviceName = serviceName,
                    method = method,
                    args = rawArgs
                )
                if (gmsOutcome.blocked) {
                    recordCall(
                        serviceName = serviceName,
                        methodName = method.name,
                        rewrittenResult = true,
                        summary = gmsOutcome.reason
                    )
                    gmsOutcome.throwableToThrow?.let { throw it }
                    return@InvocationHandler gmsOutcome.syntheticReturnValue
                }
            }

            if (session != null && permissionSandboxManager != null &&
                (method.name == "checkPermission" || method.name == "checkSelfPermission")
            ) {
                val permissionArg = args?.firstOrNull { it is String } as? String
                if (permissionArg != null) {
                    val permDecision = permissionSandboxManager.evaluateIfConfigured(
                        packageName = session.virtualPackageName,
                        slotId = session.slotId,
                        androidPermission = permissionArg
                    )
                    if (permDecision != null && !permDecision.shouldDelegateToHost) {
                        recordCall(
                            serviceName = serviceName,
                            methodName = method.name,
                            rewrittenResult = true,
                            summary = permDecision.reason
                        )
                        return@InvocationHandler permDecision.checkPermissionResult
                    }
                }
            }

            val preparedArgs = prepareInvocationArgs(method, args, session)
            val rawResult = try {
                if (preparedArgs == null) {
                    method.invoke(target)
                } else {
                    method.invoke(target, *preparedArgs)
                }
            } catch (ite: InvocationTargetException) {
                throw ite.targetException
            }

            if (session == null) {
                return@InvocationHandler rawResult
            }

            val rewrittenResult = rewriteInvocationResult(method, rawResult, session)
            val wasRewritten = rewrittenResult !== rawResult && rewrittenResult != rawResult
            if (isIdentityQueryMethod(method.name) || wasRewritten) {
                recordCall(
                    serviceName = serviceName,
                    methodName = method.name,
                    rewrittenResult = wasRewritten,
                    summary = "${session.hostPackageName} -> ${session.virtualPackageName} (slot ${session.slotId})"
                )
            }
            rewrittenResult
        }

        return Proxy.newProxyInstance(classLoader, arrayOf(serviceInterface), handler)
    }

    private fun prepareInvocationArgs(
        method: Method,
        args: Array<out Any?>?,
        session: VirtualIdentitySession?
    ): Array<Any?>? {
        if (args == null) return null
        val rewritten = Array<Any?>(args.size) { index -> args[index] }
        if (session == null) return rewritten

        if (method.name in CALLING_PACKAGE_REWRITE_METHODS) {
            for (index in rewritten.indices) {
                if (rewritten[index] == session.virtualPackageName) {
                    rewritten[index] = session.hostPackageName
                }
            }
        }
        return rewritten
    }

    private fun rewriteInvocationResult(
        method: Method,
        result: Any?,
        session: VirtualIdentitySession
    ): Any? {
        if (result == null) return null
        if (result is String && isIdentityQueryMethod(method.name)) {
            if (result == session.hostPackageName) {
                return session.virtualPackageName
            }
        }
        return result
    }

    private fun isIdentityQueryMethod(methodName: String): Boolean {
        return methodName in IDENTITY_QUERY_METHODS
    }

    private fun recordCall(
        serviceName: String,
        methodName: String,
        rewrittenResult: Boolean,
        summary: String
    ) {
        callLog.add(
            IpcCallRecord(
                timestampMs = System.currentTimeMillis(),
                serviceName = serviceName,
                methodName = methodName,
                rewrittenResult = rewrittenResult,
                summary = summary
            )
        )
        while (callLog.size > MAX_CALL_RECORDS) {
            runCatching { callLog.removeAt(0) }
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
        private const val MAX_CALL_RECORDS = 200

        private val IDENTITY_QUERY_METHODS = setOf(
            "getPackageName",
            "getOpPackageName",
            "getBasePackageName",
            "getCallingPackage",
            "getNameForUid",
            "getCurrentPackageName",
            "getLaunchedFromPackage"
        )

        private val CALLING_PACKAGE_REWRITE_METHODS = setOf(
            "startActivity",
            "startActivityAsUser",
            "registerReceiver",
            "checkPermission",
            "bindService",
            "bindIsolatedService",
            "startService"
        )
    }
}
