package com.master.sandbox.ui.screens.security

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.master.sandbox.core.security.VaultLockState
import com.master.sandbox.core.security.VaultManager

@Composable
fun SecurityLockScreen(
    vaultState: VaultLockState,
    onSubmitPin: (String) -> Unit,
    onTriggerBiometric: () -> Unit,
    modifier: Modifier = Modifier
) {
    var enteredPin by remember { mutableStateOf("") }
    val bgBrush = Brush.verticalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.background,
            MaterialTheme.colorScheme.surfaceContainerLow,
            MaterialTheme.colorScheme.background
        )
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp)
            .testTag("security_lock_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Vault locked",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Master Sandbox Vault",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (vaultState.usesKeystoreEncryption) {
                        "Android Keystore encrypted PIN required"
                    } else {
                        "Enter your PIN to unlock isolated slots"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            // PIN dot indicator
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.testTag("vault_pin_dots")
            ) {
                repeat(4.coerceAtLeast(enteredPin.length).coerceAtMost(VaultManager.MAX_PIN_LENGTH)) { idx ->
                    val filled = idx < enteredPin.length
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(
                                if (filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                            .border(
                                width = 1.dp,
                                color = if (filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape
                            )
                    )
                }
            }

            if (!vaultState.lastError.isNullOrBlank()) {
                Text(
                    text = vaultState.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("vault_error_text")
                )
            }

            // Numeric keypad
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9")
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                    ) {
                        row.forEach { digit ->
                            KeypadButton(
                                label = digit,
                                onClick = {
                                    if (enteredPin.length < VaultManager.MAX_PIN_LENGTH) {
                                        enteredPin += digit
                                    }
                                },
                                testTag = "pin_key_$digit"
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (vaultState.isBiometricEnabled && vaultState.isBiometricHardwareAvailable) {
                        FilledTonalButton(
                            onClick = onTriggerBiometric,
                            modifier = Modifier
                                .size(width = 88.dp, height = 56.dp)
                                .testTag("pin_biometric_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = "Unlock with biometrics",
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.size(width = 88.dp, height = 56.dp))
                    }

                    KeypadButton(
                        label = "0",
                        onClick = {
                            if (enteredPin.length < VaultManager.MAX_PIN_LENGTH) {
                                enteredPin += "0"
                            }
                        },
                        testTag = "pin_key_0"
                    )

                    FilledTonalButton(
                        onClick = {
                            if (enteredPin.isNotEmpty()) {
                                enteredPin = enteredPin.dropLast(1)
                            }
                        },
                        modifier = Modifier
                            .size(width = 88.dp, height = 56.dp)
                            .testTag("pin_key_backspace")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "Delete digit",
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Button(
                onClick = {
                    val candidate = enteredPin
                    enteredPin = ""
                    onSubmitPin(candidate)
                },
                enabled = enteredPin.length >= VaultManager.MIN_PIN_LENGTH,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("pin_unlock_button")
            ) {
                Text("Unlock Vault")
            }
        }
    }
}

@Composable
private fun KeypadButton(
    label: String,
    onClick: () -> Unit,
    testTag: String
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier
            .size(width = 88.dp, height = 56.dp)
            .testTag(testTag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
        )
    }
}

@Composable
fun VaultSettingsDialog(
    vaultState: VaultLockState,
    onSetPin: (String) -> Unit,
    onToggleLockEnabled: (Boolean) -> Unit,
    onToggleBiometric: (Boolean) -> Unit,
    onLockNow: () -> Unit,
    onClearPin: () -> Unit,
    onDismiss: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Vault Security Lock") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (vaultState.usesKeystoreEncryption) {
                        "Hardware Android Keystore AES-GCM + PBKDF2 protection active."
                    } else {
                        "PIN protection stored with salted PBKDF2 + AES-GCM."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Enable Vault Lock", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = vaultState.isLockEnabled,
                        enabled = vaultState.hasPinConfigured,
                        onCheckedChange = onToggleLockEnabled,
                        modifier = Modifier.testTag("vault_lock_enable_switch")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (vaultState.isBiometricHardwareAvailable) "Biometric Unlock" else "Biometric (N/A)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = vaultState.isBiometricEnabled,
                        enabled = vaultState.hasPinConfigured && vaultState.isBiometricHardwareAvailable,
                        onCheckedChange = onToggleBiometric,
                        modifier = Modifier.testTag("vault_biometric_switch")
                    )
                }

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { next ->
                        if (next.length <= VaultManager.MAX_PIN_LENGTH && next.all { it.isDigit() }) {
                            pinInput = next
                            feedback = null
                        }
                    },
                    label = { Text(if (vaultState.hasPinConfigured) "New PIN (4–8 digits)" else "Set PIN (4–8 digits)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vault_set_pin_input")
                )

                feedback?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (pinInput.length < VaultManager.MIN_PIN_LENGTH) {
                                feedback = "Enter at least 4 digits"
                            } else {
                                onSetPin(pinInput)
                                pinInput = ""
                                feedback = "Encrypted PIN saved"
                            }
                        },
                        modifier = Modifier.height(48.dp).testTag("vault_save_pin_button")
                    ) {
                        Text(if (vaultState.hasPinConfigured) "Update PIN" else "Save PIN")
                    }
                    if (vaultState.isLockEnabled) {
                        OutlinedButton(
                            onClick = {
                                onLockNow()
                                onDismiss()
                            },
                            modifier = Modifier.height(48.dp).testTag("vault_lock_now_button")
                        ) {
                            Text("Lock Now")
                        }
                    }
                }

                if (vaultState.hasPinConfigured) {
                    TextButton(
                        onClick = {
                            onClearPin()
                            feedback = "Vault lock removed"
                        },
                        modifier = Modifier.testTag("vault_clear_pin_button")
                    ) {
                        Text("Remove PIN & Disable Lock", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}
