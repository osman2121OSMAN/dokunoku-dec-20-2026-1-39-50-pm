package com.master.sandbox

import android.content.Context
import com.master.sandbox.core.backup.SnapshotBackupManager
import com.master.sandbox.core.compat.ApiCompatGuard
import com.master.sandbox.core.compat.SignatureCompatManager
import com.master.sandbox.core.crash.IsolatedCrashHandler
import com.master.sandbox.core.crash.RecoveryManager
import com.master.sandbox.core.display.DisplayProfileManager
import com.master.sandbox.core.gms.GmsBlockerProxy
import com.master.sandbox.core.gms.GmsCompatibilityStub
import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.io.IoRedirectBridge
import com.master.sandbox.core.ipc.BinderProxyManager
import com.master.sandbox.core.jni.NativeSandboxBridge
import com.master.sandbox.core.lifecycle.SandboxLifecycleManager
import com.master.sandbox.core.net.AdBlockWebViewInterceptor
import com.master.sandbox.core.net.BlocklistEngine
import com.master.sandbox.core.net.InProcessNetInterceptor
import com.master.sandbox.core.net.NetBlockBridge
import com.master.sandbox.core.net.NetStatsTracker
import com.master.sandbox.core.performance.GameModeController
import com.master.sandbox.core.performance.ResourceMonitor
import com.master.sandbox.core.performance.SandboxCachePool
import com.master.sandbox.core.performance.ThermalPowerMonitor
import com.master.sandbox.core.process.ProcessManager
import com.master.sandbox.core.runtime.NativeLibLoader
import com.master.sandbox.core.runtime.SandboxClassLoader
import com.master.sandbox.core.scanner.AppScanner
import com.master.sandbox.core.security.PermissionSandboxManager
import com.master.sandbox.core.security.VaultManager
import com.master.sandbox.core.slot.SlotManager
import com.master.sandbox.core.storage.StorageIsolator
import com.master.sandbox.core.stub.StubRegistry
import com.master.sandbox.data.local.SandboxDatabase
import com.master.sandbox.data.repository.SandboxAppRepository
import com.master.sandbox.data.repository.SandboxPreferencesRepository
import com.master.sandbox.data.repository.SandboxRepository

class SandboxContainer(context: Context) {
    private val appContext = context.applicationContext
    private val database: SandboxDatabase = SandboxDatabase.getInstance(appContext)
    val nativeBridge: NativeSandboxBridge = NativeSandboxBridge()
    val cachePool: SandboxCachePool = SandboxCachePool(appContext)
    val appScanner: AppScanner = AppScanner(appContext)
    val repository: SandboxRepository = SandboxRepository(
        dao = database.sandboxDao(),
        nativeBridge = nativeBridge
    )
    val appRepository: SandboxAppRepository = SandboxAppRepository(
        sandboxAppDao = database.sandboxAppDao()
    )
    val apkImporter: ApkImporter = ApkImporter(
        context = appContext,
        sandboxAppRepository = appRepository
    )
    val slotManager: SlotManager = SlotManager(
        context = appContext,
        sandboxAppRepository = appRepository
    )
    val sandboxClassLoader: SandboxClassLoader = SandboxClassLoader(appContext)
    val nativeLibLoader: NativeLibLoader = NativeLibLoader(appContext)
    val stubRegistry: StubRegistry = StubRegistry(appContext)
    val processManager: ProcessManager = ProcessManager(
        context = appContext,
        stubRegistry = stubRegistry
    )
    val gameModeController: GameModeController = GameModeController(
        cachePool = cachePool,
        processManager = processManager
    )
    val resourceMonitor: ResourceMonitor = ResourceMonitor(
        context = appContext,
        processManager = processManager
    )
    val thermalPowerMonitor: ThermalPowerMonitor = ThermalPowerMonitor(
        context = appContext,
        cachePool = cachePool,
        gameModeController = gameModeController
    )
    val snapshotBackupManager: SnapshotBackupManager = SnapshotBackupManager(
        context = appContext,
        slotManager = slotManager,
        sandboxAppRepository = appRepository,
        cachePool = cachePool
    )
    val permissionSandboxManager: PermissionSandboxManager = PermissionSandboxManager(appContext)
    val signatureCompatManager: SignatureCompatManager = SignatureCompatManager(appContext)
    val apiCompatGuard: ApiCompatGuard = ApiCompatGuard(
        context = appContext,
        sandboxClassLoader = sandboxClassLoader,
        nativeLibLoader = nativeLibLoader
    )
    val displayProfileManager: DisplayProfileManager = DisplayProfileManager(appContext)
    val ioRedirectBridge: IoRedirectBridge = IoRedirectBridge(appContext)
    val storageIsolator: StorageIsolator = StorageIsolator(
        context = appContext,
        ioRedirectBridge = ioRedirectBridge
    )
    val instrumentationHook: InstrumentationHook = InstrumentationHook(stubRegistry = stubRegistry)
    val gmsCompatibilityStub: GmsCompatibilityStub = GmsCompatibilityStub()
    val gmsBlockerProxy: GmsBlockerProxy = GmsBlockerProxy(
        compatibilityStub = gmsCompatibilityStub
    )
    val binderProxyManager: BinderProxyManager = BinderProxyManager(
        context = appContext,
        stubRegistry = stubRegistry,
        storageIsolator = storageIsolator,
        gmsBlockerProxy = gmsBlockerProxy,
        permissionSandboxManager = permissionSandboxManager,
        signatureCompatManager = signatureCompatManager
    )
    val sandboxLifecycleManager: SandboxLifecycleManager = SandboxLifecycleManager(
        processManager = processManager,
        sandboxClassLoader = sandboxClassLoader,
        binderProxyManager = binderProxyManager,
        ioRedirectBridge = ioRedirectBridge,
        instrumentationHook = instrumentationHook,
        nativeLibLoader = nativeLibLoader,
        gameModeController = gameModeController
    )
    val isolatedCrashHandler: IsolatedCrashHandler = IsolatedCrashHandler(
        context = appContext,
        repository = repository,
        lifecycleManager = sandboxLifecycleManager,
        processManager = processManager,
        binderProxyManager = binderProxyManager,
        instrumentationHook = instrumentationHook
    )
    val recoveryManager: RecoveryManager = RecoveryManager(
        crashHandler = isolatedCrashHandler,
        lifecycleManager = sandboxLifecycleManager,
        processManager = processManager,
        ioRedirectBridge = ioRedirectBridge,
        instrumentationHook = instrumentationHook,
        binderProxyManager = binderProxyManager,
        gameModeController = gameModeController
    )
    val vaultManager: VaultManager = VaultManager(appContext)
    val netBlockBridge: NetBlockBridge = NetBlockBridge()
    val blocklistEngine: BlocklistEngine = BlocklistEngine(
        context = appContext,
        netBlockBridge = netBlockBridge,
        autoLoadAssets = true
    )
    val inProcessNetInterceptor: InProcessNetInterceptor = InProcessNetInterceptor(
        netBlockBridge = netBlockBridge,
        blocklistEngine = blocklistEngine
    )
    val adBlockWebViewInterceptor: AdBlockWebViewInterceptor = AdBlockWebViewInterceptor(
        inProcessNetInterceptor = inProcessNetInterceptor,
        blocklistEngine = blocklistEngine
    )
    val netStatsTracker: NetStatsTracker = NetStatsTracker(
        inProcessNetInterceptor = inProcessNetInterceptor,
        gmsBlockerProxy = gmsBlockerProxy,
        netBlockBridge = netBlockBridge
    )
    val preferencesRepository: SandboxPreferencesRepository = SandboxPreferencesRepository(appContext)
}
