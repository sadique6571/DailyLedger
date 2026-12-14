package com.sadique.dailyledger.ui.screens

import com.sadique.dailyledger.i18n.LocalizedIcon as Icon

import com.sadique.dailyledger.i18n.LocalizedText as Text
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.sadique.dailyledger.data.SettingsStore
import com.sadique.dailyledger.security.PinAttemptState
import com.sadique.dailyledger.security.PinLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The lock screen itself. Whether biometrics may be offered — and starting
 * the prompt once — is the caller's decision; this screen never launches it
 * on its own, so a PIN-only lock cannot be opened with a fingerprint the
 * user never enabled here.
 */
@Composable
fun LockedScreen(
    unlock: () -> Unit,
    pinHash: String = "",
    showBiometric: Boolean = true,
    onPinUnlock: () -> Unit = {},
    ownerId: String = "",
    settings: SettingsStore? = null,
) {
    val shake = remember { androidx.compose.animation.core.Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(64.dp))
            Text("Daily Ledger is locked", style = MaterialTheme.typography.headlineSmall)
            if (pinHash.isNotBlank()) {
                var pin by remember { mutableStateOf("") }
                var error by remember { mutableStateOf(false) }
                var busy by remember { mutableStateOf(false) }
                // Null until the durable wrong-PIN state has loaded, so a
                // cooldown from before a restart is honoured from the first tap.
                var attempts by remember(ownerId) { mutableStateOf<PinAttemptState?>(null) }
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(ownerId, settings) {
                    attempts = settings?.pinAttemptState(ownerId) ?: PinAttemptState()
                    now = System.currentTimeMillis()
                }
                val remaining = attempts?.let { PinLock.remainingMillis(it, now) } ?: 0L
                LaunchedEffect(attempts?.lockedUntil) {
                    while ((attempts?.let { PinLock.remainingMillis(it, System.currentTimeMillis()) } ?: 0L) > 0L) {
                        delay(250)
                        now = System.currentTimeMillis()
                    }
                    now = System.currentTimeMillis()
                }
                val coolingDown = remaining > 0L
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 8 && it.all { c -> c.isDigit() }) { pin = it; error = false } },
                    label = { Text("App PIN") },
                    singleLine = true,
                    isError = error,
                    enabled = !busy && !coolingDown && attempts != null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth().offset { androidx.compose.ui.unit.IntOffset(shake.value.roundToInt(), 0) },
                )
                if (coolingDown) {
                    val seconds = ceil(remaining / 1_000.0).toLong()
                    val wait = if (seconds >= 60) "${seconds / 60}m ${seconds % 60}s" else "${seconds}s"
                    Text("Too many incorrect PINs — try again in $wait", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else if (error) Text("Incorrect PIN — try again", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = {
                        if (busy || coolingDown || attempts == null) return@Button
                        val entered = pin
                        busy = true
                        scope.launch {
                            try {
                                // PBKDF2 is deliberately slow; never on the main thread.
                                if (withContext(Dispatchers.Default) { PinLock.matches(entered, pinHash) }) {
                                    try {
                                        if (PinLock.needsMigration(pinHash)) {
                                            // First good unlock upgrades an old hash (and clears the cooldown with it).
                                            settings?.setPinHash(ownerId, withContext(Dispatchers.Default) { PinLock.hash(entered) })
                                        } else settings?.clearPinAttempts(ownerId)
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { /* The PIN was right; the stored hash still works next time. */ }
                                    onPinUnlock()
                                } else {
                                    attempts = settings?.recordPinFailure(ownerId)
                                        ?: PinLock.recordFailure(attempts ?: PinAttemptState(), System.currentTimeMillis())
                                    now = System.currentTimeMillis()
                                    error = true; pin = ""
                                    shake.snapTo(0f)
                                    shake.animateTo(0f, androidx.compose.animation.core.keyframes {
                                        durationMillis = 400
                                        0f at 0; -12f at 60; 12f at 130; -8f at 200; 8f at 270; -4f at 330; 0f at 400
                                    })
                                }
                            } finally { busy = false }
                        }
                    },
                    enabled = pin.length >= 4 && !busy && !coolingDown && attempts != null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Unlock with PIN") }
            }
            if (showBiometric) Button(onClick = unlock) { Text(if (pinHash.isNotBlank()) "Use biometrics" else "Unlock") }
        }
    }
}
