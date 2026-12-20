package com.master.sandbox.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class VaultLockState(
    val isLockEnabled: Boolean = false,
    val hasPinConfigured: Boolean = false,
    val isLocked: Boolean = false,
    val isBiometricEnabled: Boolean = false,
    val isBiometricHardwareAvailable: Boolean = false,
    val usesKeystoreEncryption: Boolean = false,
    val failedAttempts: Int = 0,
    val lockoutRemainingMs: Long = 0L,
    val lastError: String? = null
)

sealed interface PinVerifyResult {
    data object Success : PinVerifyResult
    data class Invalid(val remainingAttempts: Int) : PinVerifyResult
    data class LockedOut(val remainingMs: Long) : PinVerifyResult
    data object NotConfigured : PinVerifyResult
}

interface VaultKeyCipher {
    val usesHardwareKeystore: Boolean
    fun encrypt(plaintext: ByteArray): Pair<ByteArray, ByteArray>
    fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray
}

class AndroidKeystoreVaultCipher(
    private val keyAlias: String = KEY_ALIAS
) : VaultKeyCipher {

    @Volatile
    private var softwareFallbackKey: SecretKey? = null

    private var backingUsesKeystore: Boolean = false

    override val usesHardwareKeystore: Boolean
        get() {
            ensureSecretKey()
            return backingUsesKeystore
        }

    override fun encrypt(plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        val key = ensureSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext)
        return iv to encrypted
    }

    override fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val key = ensureSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
        cipher.init(Cipher.DECRYPT_MODE, key, spec)
        return cipher.doFinal(ciphertext)
    }

    @Synchronized
    private fun ensureSecretKey(): SecretKey {
        // Attempt Android Keystore first (works on all real Android 24+ devices).
        val keystoreKey = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(keyAlias, null) as? SecretKey
            if (existing != null) {
                backingUsesKeystore = true
                return@runCatching existing
            }
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            val created = keyGenerator.generateKey()
            backingUsesKeystore = true
            created
        }.getOrNull()

        if (keystoreKey != null) return keystoreKey

        // Deterministic in-process fallback only when AndroidKeyStore provider is unavailable (e.g. JVM/Robolectric).
        backingUsesKeystore = false
        val existingFallback = softwareFallbackKey
        if (existingFallback != null) return existingFallback
        val randomBytes = ByteArray(32)
        SecureRandom().nextBytes(randomBytes)
        return SecretKeySpec(randomBytes, "AES").also { softwareFallbackKey = it }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "master_sandbox_vault_pin_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

class VaultManager(
    context: Context,
    private val keyCipher: VaultKeyCipher = AndroidKeystoreVaultCipher(),
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val random = SecureRandom()
    private val lock = Any()

    private val _state = MutableStateFlow(buildCurrentState(lockedOverride = null, error = null))
    val state: StateFlow<VaultLockState> = _state.asStateFlow()

    init {
        val enabled = prefs.getBoolean(KEY_LOCK_ENABLED, false) && hasStoredPin()
        _state.value = buildCurrentState(lockedOverride = enabled, error = null)
    }

    fun isBiometricAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val pm = appContext.packageManager ?: return false
        val hasFingerprint = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        val hasFace = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pm.hasSystemFeature(PackageManager.FEATURE_FACE)
        } else {
            false
        }
        val hasIris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pm.hasSystemFeature(PackageManager.FEATURE_IRIS)
        } else {
            false
        }
        return hasFingerprint || hasFace || hasIris
    }

    fun setPin(rawPin: String, enableLock: Boolean = true): Result<Unit> = synchronized(lock) {
        val cleanPin = validatePin(rawPin) ?: return@synchronized Result.failure(
            IllegalArgumentException("PIN must be 4 to 8 numeric digits")
        )
        runCatching {
            val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
            val derivedHash = derivePbkdf2(cleanPin, salt, PBKDF2_ITERATIONS)
            val payload = encodePayload(salt, derivedHash, PBKDF2_ITERATIONS)
            val (iv, ciphertext) = keyCipher.encrypt(payload)

            prefs.edit()
                .putString(KEY_ENC_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_ENC_PAYLOAD, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .putBoolean(KEY_LOCK_ENABLED, enableLock)
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .apply()

            _state.value = buildCurrentState(lockedOverride = false, error = null)
        }
    }

    fun verifyPin(rawPin: String): PinVerifyResult = synchronized(lock) {
        if (!hasStoredPin()) {
            _state.value = buildCurrentState(lockedOverride = false, error = "PIN is not configured")
            return@synchronized PinVerifyResult.NotConfigured
        }

        val now = nowMsProvider()
        val lockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        if (lockoutUntil > now) {
            val remaining = lockoutUntil - now
            _state.value = buildCurrentState(
                lockedOverride = true,
                error = "Too many attempts. Try again in ${(remaining / 1000L).coerceAtLeast(1L)}s"
            )
            return@synchronized PinVerifyResult.LockedOut(remaining)
        }

        val matched = runCatching {
            val iv = Base64.decode(prefs.getString(KEY_ENC_IV, null) ?: return@runCatching false, Base64.NO_WRAP)
            val ciphertext = Base64.decode(
                prefs.getString(KEY_ENC_PAYLOAD, null) ?: return@runCatching false,
                Base64.NO_WRAP
            )
            val plaintext = keyCipher.decrypt(iv, ciphertext)
            val (salt, expectedHash, iterations) = decodePayload(plaintext)
            val actualHash = derivePbkdf2(rawPin.trim(), salt, iterations)
            MessageDigest.isEqual(expectedHash, actualHash)
        }.getOrDefault(false)

        if (matched) {
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .apply()
            _state.value = buildCurrentState(lockedOverride = false, error = null)
            return@synchronized PinVerifyResult.Success
        }

        val newAttempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        if (newAttempts >= MAX_FAILED_ATTEMPTS) {
            val until = now + LOCKOUT_DURATION_MS
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, until)
                .apply()
            _state.value = buildCurrentState(
                lockedOverride = true,
                error = "Locked for ${LOCKOUT_DURATION_MS / 1000L}s after $MAX_FAILED_ATTEMPTS failed attempts"
            )
            PinVerifyResult.LockedOut(LOCKOUT_DURATION_MS)
        } else {
            val remaining = MAX_FAILED_ATTEMPTS - newAttempts
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, newAttempts)
                .apply()
            _state.value = buildCurrentState(
                lockedOverride = true,
                error = "Incorrect PIN ($remaining attempt(s) left)"
            )
            PinVerifyResult.Invalid(remaining)
        }
    }

    fun setLockEnabled(enabled: Boolean): Result<Unit> = synchronized(lock) {
        if (enabled && !hasStoredPin()) {
            return@synchronized Result.failure(IllegalStateException("Configure a PIN before enabling Vault Lock"))
        }
        prefs.edit().putBoolean(KEY_LOCK_ENABLED, enabled).apply()
        _state.value = buildCurrentState(lockedOverride = if (enabled) _state.value.isLocked else false, error = null)
        Result.success(Unit)
    }

    fun setBiometricEnabled(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).apply()
        _state.value = buildCurrentState(lockedOverride = _state.value.isLocked, error = null)
    }

    fun lockVault() = synchronized(lock) {
        if (prefs.getBoolean(KEY_LOCK_ENABLED, false) && hasStoredPin()) {
            _state.value = buildCurrentState(lockedOverride = true, error = null)
        }
    }

    fun markUnlockedByBiometric() = synchronized(lock) {
        if (hasStoredPin()) {
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .apply()
            _state.value = buildCurrentState(lockedOverride = false, error = null)
        }
    }

    fun clearPinAndDisable() = synchronized(lock) {
        prefs.edit()
            .remove(KEY_ENC_IV)
            .remove(KEY_ENC_PAYLOAD)
            .putBoolean(KEY_LOCK_ENABLED, false)
            .putBoolean(KEY_BIOMETRIC_ENABLED, false)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            .apply()
        _state.value = buildCurrentState(lockedOverride = false, error = null)
    }

    fun launchBiometricPrompt(
        activityContext: Context,
        title: String = "Unlock Master Sandbox",
        subtitle: String = "Verify your identity to access isolated slots",
        onError: (String) -> Unit = {}
    ): CancellationSignal? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !isBiometricAvailable()) {
            onError("Biometric authentication unavailable on this device")
            return null
        }
        return runCatching {
            val signal = CancellationSignal()
            val executor = activityContext.mainExecutor
            val prompt = BiometricPrompt.Builder(activityContext)
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButton("Use PIN", executor) { _, _ ->
                    signal.cancel()
                }
                .build()

            prompt.authenticate(
                signal,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        markUnlockedByBiometric()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        onError(errString?.toString() ?: "Biometric authentication canceled")
                    }

                    override fun onAuthenticationFailed() {
                        onError("Biometric not recognized")
                    }
                }
            )
            signal
        }.onFailure { err ->
            onError(err.message ?: "Unable to start biometric prompt")
        }.getOrNull()
    }

    private fun hasStoredPin(): Boolean {
        return !prefs.getString(KEY_ENC_IV, null).isNullOrBlank() &&
            !prefs.getString(KEY_ENC_PAYLOAD, null).isNullOrBlank()
    }

    private fun buildCurrentState(lockedOverride: Boolean?, error: String?): VaultLockState {
        val hasPin = hasStoredPin()
        val enabled = prefs.getBoolean(KEY_LOCK_ENABLED, false) && hasPin
        val now = nowMsProvider()
        val lockoutRemaining = (prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L) - now).coerceAtLeast(0L)
        return VaultLockState(
            isLockEnabled = enabled,
            hasPinConfigured = hasPin,
            isLocked = lockedOverride ?: enabled,
            isBiometricEnabled = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false),
            isBiometricHardwareAvailable = isBiometricAvailable(),
            usesKeystoreEncryption = runCatching { keyCipher.usesHardwareKeystore }.getOrDefault(false),
            failedAttempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0),
            lockoutRemainingMs = lockoutRemaining,
            lastError = error
        )
    }

    private fun validatePin(raw: String): String? {
        val clean = raw.trim()
        return if (clean.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && clean.all { it.isDigit() }) {
            clean
        } else {
            null
        }
    }

    private fun derivePbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, DERIVED_KEY_BITS)
        val factory = SecretKeyFactory.getInstance(PBKDF2_ALGO)
        return factory.generateSecret(spec).encoded
    }

    private fun encodePayload(salt: ByteArray, hash: ByteArray, iterations: Int): ByteArray {
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = Base64.encodeToString(hash, Base64.NO_WRAP)
        return "$iterations:$saltB64:$hashB64".toByteArray(Charsets.UTF_8)
    }

    private fun decodePayload(bytes: ByteArray): Triple<ByteArray, ByteArray, Int> {
        val parts = bytes.toString(Charsets.UTF_8).split(':')
        require(parts.size == 3) { "Malformed vault credential payload" }
        val iterations = parts[0].toInt()
        val salt = Base64.decode(parts[1], Base64.NO_WRAP)
        val hash = Base64.decode(parts[2], Base64.NO_WRAP)
        return Triple(salt, hash, iterations)
    }

    companion object {
        private const val PREFS_NAME = "master_sandbox_vault"
        private const val KEY_LOCK_ENABLED = "lock_enabled"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_ENC_IV = "enc_pin_iv"
        private const val KEY_ENC_PAYLOAD = "enc_pin_payload"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_MS = "lockout_until_ms"

        private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS = 10_000
        private const val SALT_BYTES = 16
        private const val DERIVED_KEY_BITS = 256
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L
    }
}
