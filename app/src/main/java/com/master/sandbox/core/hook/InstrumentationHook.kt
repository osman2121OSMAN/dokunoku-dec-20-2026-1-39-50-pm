package com.master.sandbox.core.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.master.sandbox.core.stub.BaseStubActivity
import com.master.sandbox.core.stub.StubRegistry
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

enum class HookEventLevel {
    INFO,
    PASS,
    WARN,
    ERROR
}

data class HookEvent(
    val timestampMs: Long,
    val tag: String,
    val level: HookEventLevel,
    val message: String
)

data class ActiveTargetContext(
    val targetPackageName: String,
    val slotId: Int
)

data class UnwrappedIntent(
    val targetIntent: Intent,
    val targetPackageName: String,
    val slotId: Int,
    val targetActivityClassName: String?,
    val stubComponent: ComponentName?
)

data class HookInstallResult(
    val installed: Boolean,
    val activeHookInstalled: Boolean,
    val usingFallbackMode: Boolean,
    val activityThreadResolved: Boolean,
    val originalInstrumentationClass: String?,
    val statusMessage: String,
    val events: List<HookEvent>
)

data class HookStatusSnapshot(
    val installed: Boolean,
    val usingFallbackMode: Boolean,
    val activityThreadResolved: Boolean,
    val originalInstrumentationClass: String?,
    val currentInstrumentationClass: String?,
    val activeTargetContext: ActiveTargetContext?,
    val recentEvents: List<HookEvent>
)

interface ActivityThreadAdapter {
    fun currentActivityThread(): Any?
    fun getInstrumentation(activityThread: Any): Instrumentation?
    fun setInstrumentation(activityThread: Any, instrumentation: Instrumentation)
}

class AndroidActivityThreadAdapter : ActivityThreadAdapter {

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    override fun currentActivityThread(): Any? {
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val methodResult = runCatching {
            val method = activityThreadClass.getDeclaredMethod("currentActivityThread")
            method.isAccessible = true
            method.invoke(null)
        }.getOrNull()
        if (methodResult != null) return methodResult

        val field = activityThreadClass.getDeclaredField("sCurrentActivityThread")
        field.isAccessible = true
        return field.get(null)
    }

    @SuppressLint("DiscouragedPrivateApi")
    override fun getInstrumentation(activityThread: Any): Instrumentation? {
        val field = findInstrumentationField(activityThread.javaClass)
        field.isAccessible = true
        return field.get(activityThread) as? Instrumentation
    }

    @SuppressLint("DiscouragedPrivateApi")
    override fun setInstrumentation(activityThread: Any, instrumentation: Instrumentation) {
        val field = findInstrumentationField(activityThread.javaClass)
        field.isAccessible = true
        field.set(activityThread, instrumentation)
    }

    private fun findInstrumentationField(clazz: Class<*>): java.lang.reflect.Field {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                return current.getDeclaredField("mInstrumentation")
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            }
        }
        throw NoSuchFieldException("mInstrumentation not found on ${clazz.name}")
    }
}

class SandboxInstrumentationWrapper(
    val base: Instrumentation,
    private val hook: InstrumentationHook
) : Instrumentation() {

    override fun onCreate(arguments: Bundle?) {
        base.onCreate(arguments)
    }

    override fun onDestroy() {
        base.onDestroy()
    }

    override fun callApplicationOnCreate(app: Application?) {
        base.callApplicationOnCreate(app)
    }

    override fun newActivity(cl: ClassLoader?, className: String?, intent: Intent?): Activity {
        if (intent != null) {
            val unwrapped = hook.unwrapIntent(intent)
            if (unwrapped != null && !unwrapped.targetActivityClassName.isNullOrBlank() && cl != null) {
                hook.recordEvent(
                    HookEventLevel.INFO,
                    "newActivity intercepted for ${unwrapped.targetPackageName} slot ${unwrapped.slotId}"
                )
            }
        }
        return base.newActivity(cl, className, intent)
    }

    override fun callActivityOnCreate(activity: Activity?, icicle: Bundle?) {
        if (activity != null) {
            val incomingIntent = activity.intent
            if (incomingIntent != null && hook.isWrappedIntent(incomingIntent)) {
                hook.recordEvent(
                    HookEventLevel.INFO,
                    "callActivityOnCreate delivering wrapped stub intent for ${activity.javaClass.simpleName}"
                )
            }
        }
        base.callActivityOnCreate(activity, icicle)
    }

    override fun callActivityOnResume(activity: Activity?) {
        base.callActivityOnResume(activity)
    }

    override fun callActivityOnPause(activity: Activity?) {
        base.callActivityOnPause(activity)
    }

    override fun callActivityOnDestroy(activity: Activity?) {
        base.callActivityOnDestroy(activity)
    }

    fun prepareOutgoingIntent(intent: Intent): Intent {
        val activeTarget = hook.getActiveTargetContext() ?: return intent
        if (hook.isWrappedIntent(intent)) return intent
        return hook.wrapIntent(
            targetIntent = intent,
            targetPackageName = activeTarget.targetPackageName,
            slotId = activeTarget.slotId,
            autoAssignStub = true
        )
    }
}

class InstrumentationHook(
    private val stubRegistry: StubRegistry,
    private val activityThreadAdapter: ActivityThreadAdapter = AndroidActivityThreadAdapter()
) {

    private val lock = Any()
    private val activeTargetRef = AtomicReference<ActiveTargetContext?>(null)
    private val eventLog = CopyOnWriteArrayList<HookEvent>()

    @Volatile
    private var installedFlag: Boolean = false

    @Volatile
    private var fallbackModeFlag: Boolean = false

    @Volatile
    private var activityThreadResolvedFlag: Boolean = false

    @Volatile
    private var backedUpActivityThread: Any? = null

    @Volatile
    private var originalInstrumentation: Instrumentation? = null

    @Volatile
    private var activeWrapper: SandboxInstrumentationWrapper? = null

    fun setActiveTargetContext(packageName: String, slotId: Int) {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        activeTargetRef.set(ActiveTargetContext(cleanPkg, slotId))
        recordEvent(HookEventLevel.INFO, "Active target context set to $cleanPkg (slot $slotId)")
    }

    fun getActiveTargetContext(): ActiveTargetContext? = activeTargetRef.get()

    fun clearActiveTargetContext() {
        activeTargetRef.set(null)
    }

    fun isInstalled(): Boolean = installedFlag

    fun isUsingFallbackMode(): Boolean = fallbackModeFlag

    fun install(): HookInstallResult {
        synchronized(lock) {
            if (installedFlag) {
                val msg = if (fallbackModeFlag) {
                    "InstrumentationHook already active in safe fallback mode"
                } else {
                    "InstrumentationHook already installed"
                }
                return HookInstallResult(
                    installed = true,
                    activeHookInstalled = !fallbackModeFlag,
                    usingFallbackMode = fallbackModeFlag,
                    activityThreadResolved = activityThreadResolvedFlag,
                    originalInstrumentationClass = originalInstrumentation?.javaClass?.name,
                    statusMessage = msg,
                    events = recentEvents()
                )
            }

            return try {
                val activityThread = activityThreadAdapter.currentActivityThread()
                if (activityThread == null) {
                    enableFallback(
                        activityThreadResolved = false,
                        originalClass = null,
                        reason = "ActivityThread.currentActivityThread() returned null; using safe Intent-proxy fallback mode"
                    )
                } else {
                    activityThreadResolvedFlag = true
                    val current = activityThreadAdapter.getInstrumentation(activityThread)
                    if (current == null) {
                        enableFallback(
                            activityThreadResolved = true,
                            originalClass = null,
                            reason = "ActivityThread.mInstrumentation is null; using safe Intent-proxy fallback mode"
                        )
                    } else if (current is SandboxInstrumentationWrapper) {
                        originalInstrumentation = current.base
                        activeWrapper = current
                        backedUpActivityThread = activityThread
                        installedFlag = true
                        fallbackModeFlag = false
                        recordEvent(
                            HookEventLevel.PASS,
                            "Attached to existing SandboxInstrumentationWrapper (${current.base.javaClass.name})"
                        )
                        HookInstallResult(
                            installed = true,
                            activeHookInstalled = true,
                            usingFallbackMode = false,
                            activityThreadResolved = true,
                            originalInstrumentationClass = current.base.javaClass.name,
                            statusMessage = "InstrumentationHook attached cleanly",
                            events = recentEvents()
                        )
                    } else {
                        val wrapper = SandboxInstrumentationWrapper(current, this)
                        activityThreadAdapter.setInstrumentation(activityThread, wrapper)
                        backedUpActivityThread = activityThread
                        originalInstrumentation = current
                        activeWrapper = wrapper
                        installedFlag = true
                        fallbackModeFlag = false
                        recordEvent(
                            HookEventLevel.PASS,
                            "Installed SandboxInstrumentationWrapper wrapping ${current.javaClass.name}"
                        )
                        HookInstallResult(
                            installed = true,
                            activeHookInstalled = true,
                            usingFallbackMode = false,
                            activityThreadResolved = true,
                            originalInstrumentationClass = current.javaClass.name,
                            statusMessage = "InstrumentationHook installed cleanly",
                            events = recentEvents()
                        )
                    }
                }
            } catch (t: Throwable) {
                enableFallback(
                    activityThreadResolved = activityThreadResolvedFlag,
                    originalClass = originalInstrumentation?.javaClass?.name,
                    reason = "Reflection restricted (${t.javaClass.simpleName}: ${t.message}); fallback active"
                )
            }
        }
    }

    fun uninstall(): Boolean {
        synchronized(lock) {
            if (!installedFlag) {
                return true
            }
            var restored = true
            val thread = backedUpActivityThread
            val original = originalInstrumentation
            if (!fallbackModeFlag && thread != null && original != null) {
                restored = try {
                    val current = activityThreadAdapter.getInstrumentation(thread)
                    if (current === activeWrapper || current is SandboxInstrumentationWrapper) {
                        activityThreadAdapter.setInstrumentation(thread, original)
                    }
                    recordEvent(
                        HookEventLevel.PASS,
                        "Uninstalled SandboxInstrumentationWrapper and restored ${original.javaClass.name}"
                    )
                    true
                } catch (t: Throwable) {
                    recordEvent(
                        HookEventLevel.ERROR,
                        "Failed to restore original Instrumentation (${t.javaClass.simpleName}: ${t.message})"
                    )
                    false
                }
            } else {
                recordEvent(HookEventLevel.INFO, "Uninstalled InstrumentationHook fallback session")
            }

            if (restored) {
                installedFlag = false
                fallbackModeFlag = false
                activeWrapper = null
                originalInstrumentation = null
                backedUpActivityThread = null
            }
            return restored
        }
    }

    fun wrapIntent(
        targetIntent: Intent,
        targetPackageName: String,
        slotId: Int,
        autoAssignStub: Boolean = true
    ): Intent {
        val cleanPkg = validatePackageName(targetPackageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }

        val stubComponent = stubRegistry.resolveActivityFor(
            packageName = cleanPkg,
            slotId = slotId,
            autoAssign = autoAssignStub
        )
        val unwrappedOriginal = unwrapIntent(targetIntent)?.targetIntent ?: Intent(targetIntent)
        val targetComponentName = unwrappedOriginal.component?.className
            ?: targetIntent.getStringExtra(BaseStubActivity.EXTRA_TARGET_ACTIVITY)

        val wrappedIntent = Intent(unwrappedOriginal).apply {
            component = stubComponent
            setPackage(stubRegistry.hostPackageName)
            putExtra(EXTRA_WRAPPED_MARKER, true)
            putExtra(EXTRA_WRAPPED_TARGET_INTENT, Intent(unwrappedOriginal))
            putExtra(BaseStubActivity.EXTRA_TARGET_PACKAGE, cleanPkg)
            putExtra(BaseStubActivity.EXTRA_SLOT_ID, slotId)
            if (!targetComponentName.isNullOrBlank()) {
                putExtra(BaseStubActivity.EXTRA_TARGET_ACTIVITY, targetComponentName)
            }
        }

        recordEvent(
            HookEventLevel.INFO,
            "Wrapped Intent (${targetComponentName ?: unwrappedOriginal.action ?: "implicit"}) -> ${stubComponent.className} for $cleanPkg slot $slotId"
        )
        return wrappedIntent
    }

    fun isWrappedIntent(intent: Intent): Boolean {
        return intent.getBooleanExtra(EXTRA_WRAPPED_MARKER, false) ||
            intent.hasExtra(EXTRA_WRAPPED_TARGET_INTENT)
    }

    fun unwrapIntent(stubIntent: Intent): UnwrappedIntent? {
        if (!isWrappedIntent(stubIntent)) {
            return null
        }

        val targetIntent: Intent = extractNestedIntent(stubIntent) ?: Intent()
        val targetPackage = stubIntent.getStringExtra(BaseStubActivity.EXTRA_TARGET_PACKAGE)
            ?: targetIntent.component?.packageName
            ?: targetIntent.`package`
            ?: return null
        val slotId = stubIntent.getIntExtra(BaseStubActivity.EXTRA_SLOT_ID, -1)
        if (slotId < 0) return null

        val targetActivityClassName = stubIntent.getStringExtra(BaseStubActivity.EXTRA_TARGET_ACTIVITY)
            ?: targetIntent.component?.className

        return UnwrappedIntent(
            targetIntent = targetIntent,
            targetPackageName = targetPackage,
            slotId = slotId,
            targetActivityClassName = targetActivityClassName,
            stubComponent = stubIntent.component
        )
    }

    fun getStatusSnapshot(): HookStatusSnapshot {
        synchronized(lock) {
            val currentClass = runCatching {
                backedUpActivityThread?.let { activityThreadAdapter.getInstrumentation(it)?.javaClass?.name }
            }.getOrNull()

            return HookStatusSnapshot(
                installed = installedFlag,
                usingFallbackMode = fallbackModeFlag,
                activityThreadResolved = activityThreadResolvedFlag,
                originalInstrumentationClass = originalInstrumentation?.javaClass?.name,
                currentInstrumentationClass = currentClass,
                activeTargetContext = activeTargetRef.get(),
                recentEvents = recentEvents()
            )
        }
    }

    fun recentEvents(): List<HookEvent> = eventLog.toList()

    fun clearEventLog() {
        eventLog.clear()
    }

    internal fun recordEvent(level: HookEventLevel, message: String) {
        eventLog.add(
            HookEvent(
                timestampMs = System.currentTimeMillis(),
                tag = LOG_TAG,
                level = level,
                message = message
            )
        )
        while (eventLog.size > MAX_LOG_EVENTS) {
            runCatching { eventLog.removeAt(0) }
        }
    }

    private fun enableFallback(
        activityThreadResolved: Boolean,
        originalClass: String?,
        reason: String
    ): HookInstallResult {
        this.activityThreadResolvedFlag = activityThreadResolved
        this.installedFlag = true
        this.fallbackModeFlag = true
        this.activeWrapper = null
        recordEvent(HookEventLevel.WARN, reason)
        return HookInstallResult(
            installed = true,
            activeHookInstalled = false,
            usingFallbackMode = true,
            activityThreadResolved = activityThreadResolved,
            originalInstrumentationClass = originalClass,
            statusMessage = reason,
            events = recentEvents()
        )
    }

    @Suppress("DEPRECATION")
    private fun extractNestedIntent(stubIntent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            stubIntent.getParcelableExtra(EXTRA_WRAPPED_TARGET_INTENT, Intent::class.java)
        } else {
            stubIntent.getParcelableExtra(EXTRA_WRAPPED_TARGET_INTENT)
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
        const val EXTRA_WRAPPED_MARKER = "com.master.sandbox.hook.WRAPPED_MARKER"
        const val EXTRA_WRAPPED_TARGET_INTENT = "com.master.sandbox.hook.WRAPPED_TARGET_INTENT"
        private const val LOG_TAG = "InstrumentationHook"
        private const val MAX_LOG_EVENTS = 200
    }
}
