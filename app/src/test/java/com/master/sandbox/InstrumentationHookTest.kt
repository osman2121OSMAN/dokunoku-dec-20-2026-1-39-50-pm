package com.master.sandbox

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.hook.ActivityThreadAdapter
import com.master.sandbox.core.hook.HookEventLevel
import com.master.sandbox.core.hook.InstrumentationHook
import com.master.sandbox.core.hook.SandboxInstrumentationWrapper
import com.master.sandbox.core.stub.BaseStubActivity
import com.master.sandbox.core.stub.StubRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InstrumentationHookTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context)
        stubRegistry.releaseAll()
    }

    @After
    fun tearDown() {
        stubRegistry.releaseAll()
    }

    @Test
    fun wrapIntent_andUnwrapIntent_roundTripsOriginalTargetAndAssignsStubActivity() {
        val hook = InstrumentationHook(stubRegistry)
        val rawIntent = Intent("com.target.game.ACTION_LAUNCH").apply {
            component = ComponentName("com.target.game", "com.target.game.ui.GameMainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("profile_name", "PlayerOne")
            putExtra("level", 42)
        }

        val wrapped = hook.wrapIntent(
            targetIntent = rawIntent,
            targetPackageName = "com.target.game",
            slotId = 2
        )

        assertTrue(hook.isWrappedIntent(wrapped))
        assertEquals("com.master.sandbox.core.stub.StubActivityP1", wrapped.component?.className)
        assertEquals("com.target.game", wrapped.getStringExtra(BaseStubActivity.EXTRA_TARGET_PACKAGE))
        assertEquals(2, wrapped.getIntExtra(BaseStubActivity.EXTRA_SLOT_ID, -1))
        assertEquals(
            "com.target.game.ui.GameMainActivity",
            wrapped.getStringExtra(BaseStubActivity.EXTRA_TARGET_ACTIVITY)
        )

        val unwrapped = hook.unwrapIntent(wrapped)
        assertNotNull(unwrapped)
        assertEquals("com.target.game", unwrapped!!.targetPackageName)
        assertEquals(2, unwrapped.slotId)
        assertEquals("com.target.game.ui.GameMainActivity", unwrapped.targetActivityClassName)
        assertEquals("com.target.game.ACTION_LAUNCH", unwrapped.targetIntent.action)
        assertEquals("PlayerOne", unwrapped.targetIntent.getStringExtra("profile_name"))
        assertEquals(42, unwrapped.targetIntent.getIntExtra("level", -1))
        assertEquals(
            ComponentName("com.target.game", "com.target.game.ui.GameMainActivity"),
            unwrapped.targetIntent.component
        )
    }

    @Test
    fun install_andUninstall_wrapsAndRestoresOriginalInstrumentation() {
        val originalInstrumentation = Instrumentation()
        val fakeThread = Any()
        var currentInstrumentation: Instrumentation? = originalInstrumentation

        val fakeAdapter = object : ActivityThreadAdapter {
            override fun currentActivityThread(): Any = fakeThread
            override fun getInstrumentation(activityThread: Any): Instrumentation? = currentInstrumentation
            override fun setInstrumentation(activityThread: Any, instrumentation: Instrumentation) {
                currentInstrumentation = instrumentation
            }
        }

        val hook = InstrumentationHook(stubRegistry, fakeAdapter)
        val installResult = hook.install()

        assertTrue(installResult.installed)
        assertTrue(installResult.activeHookInstalled)
        assertFalse(installResult.usingFallbackMode)
        assertTrue(hook.isInstalled())
        assertTrue(currentInstrumentation is SandboxInstrumentationWrapper)
        assertSame(
            originalInstrumentation,
            (currentInstrumentation as SandboxInstrumentationWrapper).base
        )

        // Ensure SandboxInstrumentationWrapper wraps outgoing intents when context is set.
        hook.setActiveTargetContext("com.example.sandboxed", 0)
        val outgoing = Intent().apply {
            component = ComponentName("com.example.sandboxed", "com.example.sandboxed.StartActivity")
        }
        val prepared = (currentInstrumentation as SandboxInstrumentationWrapper).prepareOutgoingIntent(outgoing)
        assertEquals("com.master.sandbox.core.stub.StubActivityP1", prepared.component?.className)

        // Rollback verification.
        assertTrue(hook.uninstall())
        assertFalse(hook.isInstalled())
        assertSame(originalInstrumentation, currentInstrumentation)
        assertNull(hook.getStatusSnapshot().originalInstrumentationClass)
    }

    @Test
    fun install_fallsBackGracefullyWhenHiddenApiBlocked() {
        val blockedAdapter = object : ActivityThreadAdapter {
            override fun currentActivityThread(): Any {
                throw SecurityException("Hidden API access denied on Android 16")
            }

            override fun getInstrumentation(activityThread: Any): Instrumentation? = null
            override fun setInstrumentation(activityThread: Any, instrumentation: Instrumentation) = Unit
        }

        val hook = InstrumentationHook(stubRegistry, blockedAdapter)
        val result = hook.install()

        assertTrue(result.installed)
        assertFalse(result.activeHookInstalled)
        assertTrue(result.usingFallbackMode)
        assertTrue(hook.recentEvents().any { it.level == HookEventLevel.WARN })

        // Intent wrapping still works even in fallback mode.
        val wrapped = hook.wrapIntent(Intent("android.intent.action.VIEW"), "org.demo.app", 0)
        assertEquals("org.demo.app", hook.unwrapIntent(wrapped)?.targetPackageName)

        assertTrue(hook.uninstall())
        assertFalse(hook.isInstalled())
    }
}
