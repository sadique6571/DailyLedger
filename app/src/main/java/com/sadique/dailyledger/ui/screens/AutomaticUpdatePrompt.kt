package com.sadique.dailyledger.ui.screens

import com.sadique.dailyledger.i18n.LocalizedText as Text
import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sadique.dailyledger.BuildConfig
import com.sadique.dailyledger.update.GitHubUpdateService
import com.sadique.dailyledger.update.UpdateDecision
import com.sadique.dailyledger.update.UpdateException
import com.sadique.dailyledger.update.UpdateFailure
import com.sadique.dailyledger.update.UpdateInstaller
import com.sadique.dailyledger.update.UpdateRelease
import com.sadique.dailyledger.update.decideUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val AUTO_UPDATE_CHECK_MS = 24L * 60 * 60 * 1000
private const val AUTO_UPDATE_RETRY_MS = 60L * 60 * 1000

private sealed interface AutoUpdateState {
    data object Hidden : AutoUpdateState
    data class Downloading(val release: UpdateRelease, val percent: Int) : AutoUpdateState
    data class Ready(val release: UpdateRelease, val apk: File) : AutoUpdateState
    data class Failed(val release: UpdateRelease, val message: String) : AutoUpdateState
}

@Composable
fun AutomaticUpdatePrompt(
    context: Context,
    userId: String,
    runExternalIntent: (launch: () -> Unit) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val service = remember { GitHubUpdateService() }
    val scope = rememberCoroutineScope()
    val prefs = remember(context) {
        context.getSharedPreferences("dailyledger_auto_updates", Context.MODE_PRIVATE)
    }
    var foregroundTick by remember { mutableIntStateOf(0) }
    var observedInitialStart by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<AutoUpdateState>(AutoUpdateState.Hidden) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (observedInitialStart) foregroundTick++ else observedInitialStart = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun launchInstaller(ready: AutoUpdateState.Ready) {
        try {
            runExternalIntent {
                context.startActivity(UpdateInstaller.installIntent(context, ready.apk))
            }
        } catch (_: ActivityNotFoundException) {
            notice = "Android could not open the installer."
        }
    }

    val sourceSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val ready = state as? AutoUpdateState.Ready
        if (ready != null && UpdateInstaller.canRequestInstalls(context)) {
            notice = null
            launchInstaller(ready)
        } else if (ready != null) {
            notice = "Allow DailyLedger to install updates, then come back."
        }
    }

    fun install(ready: AutoUpdateState.Ready) {
        notice = null
        if (UpdateInstaller.canRequestInstalls(context)) {
            launchInstaller(ready)
        } else {
            notice = "Allow DailyLedger to install updates, then come back."
            try {
                runExternalIntent {
                    sourceSettingsLauncher.launch(UpdateInstaller.unknownSourcesIntent(context))
                }
            } catch (_: ActivityNotFoundException) {
                notice = "Android could not open the install permission screen."
            }
        }
    }

    fun download(release: UpdateRelease) {
        downloadJob?.cancel()
        state = AutoUpdateState.Downloading(release, 0)
        downloadJob = scope.launch {
            try {
                val installed = withContext(Dispatchers.IO) {
                    UpdateInstaller.installedApp(context)
                } ?: throw UpdateException(UpdateFailure.INVALID_RELEASE, "Installed app unavailable.")
                val apk = service.downloadApk(release, File(context.cacheDir, "updates")) { done, total ->
                    state = AutoUpdateState.Downloading(
                        release,
                        (done * 100 / total).toInt().coerceIn(0, 100),
                    )
                }
                val verified = withContext(Dispatchers.IO) {
                    UpdateInstaller.isExpectedUpdate(context, apk, release, installed)
                }
                if (!verified) {
                    apk.delete()
                    throw UpdateException(UpdateFailure.VERIFICATION_FAILED, "Update verification failed.")
                }
                state = AutoUpdateState.Ready(release, apk)
            } catch (e: CancellationException) {
                state = AutoUpdateState.Hidden
                throw e
            } catch (_: Exception) {
                state = AutoUpdateState.Failed(
                    release,
                    "Update download or verification failed. Check your connection and retry.",
                )
            } finally {
                downloadJob = null
            }
        }
    }

    LaunchedEffect(userId, foregroundTick) {
        if (BuildConfig.DEBUG || state !is AutoUpdateState.Hidden) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_successful_check", 0L) < AUTO_UPDATE_CHECK_MS ||
            now - prefs.getLong("last_check_attempt", 0L) < AUTO_UPDATE_RETRY_MS
        ) return@LaunchedEffect
        prefs.edit().putLong("last_check_attempt", now).apply()
        try {
            val installed = withContext(Dispatchers.IO) {
                UpdateInstaller.installedApp(context)
            } ?: return@LaunchedEffect
            val release = service.latestRelease()
            prefs.edit().putLong("last_successful_check", System.currentTimeMillis()).apply()
            if (decideUpdate(installed.version, release) is UpdateDecision.Available) {
                download(release)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Retry quietly after the one-hour backoff when the network returns.
        }
    }

    val current = state
    if (current !is AutoUpdateState.Hidden) {
        val release = when (current) {
            is AutoUpdateState.Downloading -> current.release
            is AutoUpdateState.Ready -> current.release
            is AutoUpdateState.Failed -> current.release
            AutoUpdateState.Hidden -> return
        }
        AlertDialog(
            onDismissRequest = {
                downloadJob?.cancel()
                state = AutoUpdateState.Hidden
                notice = null
            },
            title = { Text("DailyLedger update available") },
            text = {
                Column {
                    when (current) {
                        is AutoUpdateState.Downloading -> {
                            Text("Version ${release.version} is downloading and will be verified.")
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { current.percent / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("${current.percent}%")
                        }
                        is AutoUpdateState.Ready ->
                            Text("Version ${release.version} is downloaded and verified. Android will ask you to confirm installation.")
                        is AutoUpdateState.Failed -> Text(current.message)
                        AutoUpdateState.Hidden -> Unit
                    }
                    notice?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                when (current) {
                    is AutoUpdateState.Ready ->
                        TextButton(onClick = { install(current) }) { Text("Install update") }
                    is AutoUpdateState.Failed ->
                        TextButton(onClick = { download(current.release) }) { Text("Retry") }
                    else -> Unit
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    downloadJob?.cancel()
                    state = AutoUpdateState.Hidden
                    notice = null
                }) { Text("Later") }
            },
        )
    }
}
