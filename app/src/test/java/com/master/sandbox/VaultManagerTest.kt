package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.security.PinVerifyResult
import com.master.sandbox.core.security.VaultManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VaultManagerTest {

    private lateinit var context: Context
    private var fakeNowMs: Long = 1_000_000L
    private lateinit var vaultManager: VaultManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fakeNowMs = 1_000_000L
        vaultManager = VaultManager(context, nowMsProvider = { fakeNowMs })
        vaultManager.clearPinAndDisable()
    }

    @Test
    fun defaultsToDisabledAndUnlocked() {
        val state = vaultManager.state.value
        assertFalse(state.isLockEnabled)
        assertFalse(state.hasPinConfigured)
        assertFalse(state.isLocked)
    }

    @Test
    fun setLockEnabled_withoutPin_failsSafely() {
        val result = vaultManager.setLockEnabled(true)
        assertTrue(result.isFailure)
        assertFalse(vaultManager.state.value.isLockEnabled)
    }

    @Test
    fun setPin_rejectsInvalidLengthsOrNonDigits() {
        assertTrue(vaultManager.setPin("123").isFailure)
        assertTrue(vaultManager.setPin("123456789").isFailure)
        assertTrue(vaultManager.setPin("12ab").isFailure)
        assertFalse(vaultManager.state.value.hasPinConfigured)
    }

    @Test
    fun setPinAndVerify_succeedsAndSupportsLockNow() {
        assertTrue(vaultManager.setPin("2468", enableLock = true).isSuccess)
        assertTrue(vaultManager.state.value.hasPinConfigured)
        assertTrue(vaultManager.state.value.isLockEnabled)
        assertFalse(vaultManager.state.value.isLocked)

        vaultManager.lockVault()
        assertTrue(vaultManager.state.value.isLocked)

        val verify = vaultManager.verifyPin("2468")
        assertEquals(PinVerifyResult.Success, verify)
        assertFalse(vaultManager.state.value.isLocked)
    }

    @Test
    fun verifyPin_locksOutAfterMaxFailedAttemptsAndUnlocksAfterCooldown() {
        assertTrue(vaultManager.setPin("135790", enableLock = true).isSuccess)
        vaultManager.lockVault()

        repeat(VaultManager.MAX_FAILED_ATTEMPTS - 1) { attempt ->
            val res = vaultManager.verifyPin("000000")
            assertTrue(res is PinVerifyResult.Invalid)
            val remaining = (res as PinVerifyResult.Invalid).remainingAttempts
            assertEquals(VaultManager.MAX_FAILED_ATTEMPTS - (attempt + 1), remaining)
        }

        val lockout = vaultManager.verifyPin("000000")
        assertTrue(lockout is PinVerifyResult.LockedOut)

        // Even the right PIN is blocked while inside cooldown window.
        val blockedEvenCorrect = vaultManager.verifyPin("135790")
        assertTrue(blockedEvenCorrect is PinVerifyResult.LockedOut)

        // Advance time past lockout duration.
        fakeNowMs += VaultManager.LOCKOUT_DURATION_MS + 1_000L
        assertEquals(PinVerifyResult.Success, vaultManager.verifyPin("135790"))
        assertFalse(vaultManager.state.value.isLocked)
    }

    @Test
    fun biometricToggleAndUnlock_andClearPin_resetState() {
        assertTrue(vaultManager.setPin("9988", enableLock = true).isSuccess)
        vaultManager.setBiometricEnabled(true)
        assertTrue(vaultManager.state.value.isBiometricEnabled)

        vaultManager.lockVault()
        assertTrue(vaultManager.state.value.isLocked)

        vaultManager.markUnlockedByBiometric()
        assertFalse(vaultManager.state.value.isLocked)

        vaultManager.clearPinAndDisable()
        val cleared = vaultManager.state.value
        assertFalse(cleared.hasPinConfigured)
        assertFalse(cleared.isLockEnabled)
        assertFalse(cleared.isBiometricEnabled)
        assertFalse(cleared.isLocked)
    }
}
