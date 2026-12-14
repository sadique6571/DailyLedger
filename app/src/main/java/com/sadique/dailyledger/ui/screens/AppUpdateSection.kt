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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sadique.dailyledger.ui.GradientButton
import com.sadique.dailyledger.update.GitHubUpdateService
import com.sadique.dailyledger.update.UpdateDecision
import com.sadique.dailyledger.update.UpdateException
import com.sadique.dailyledger.update.UpdateFailure
import com.sadique.dailyledger.update.UpdateInstaller
import com.sadique.dailyledger.update.UpdateRelease
import com.sadique.dailyledger.update.decideUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

private sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val release: UpdateRelease) : UpdateUiState
    data class Downloading(val release: UpdateRelease, val percent: Int) : UpdateUiState
    data class Ready(val release: UpdateRelease, val apk: File) : UpdateUiState
    data class Failed(val message: String, val release: UpdateRelease? = null) : UpdateUiState
}

private fun updateFailureMessage(failure: UpdateFailure): String = when (failure) {
    UpdateFailure.NETWORK -> "Could not reach GitHub. Check your internet connection and try again."
    UpdateFailure.RATE_LIMITED -> "GitHub is limiting update checks right now. Try again later."
    UpdateFailure.NO_RELEASE -> "No published DailyLedger release was found."
    UpdateFailure.INVALID_RELEASE -> "The latest release could not be verified, so nothing was downloaded."
    UpdateFailure.DOWNLOAD_FAILED -> "The update download failed. Try again."
    UpdateFailure.VERIFICATION_FAILED ->
        "The downloaded update did not match the published release, so it was discarded."
}

/**
 * "Check for updates" inside Settings → App info. A check only happens when
 * the user taps; a newer GitHub release shows its version and notes, the APK
 * downloads with progress and can be cancelled, and Android's own installer
 * asks for the final confirmation. Nothing installs silently.
 *
 * [runExternalIntent] wraps each launch that leaves the app (the
 * unknown-sources settings screen and the Android installer), so the app
 * lock can suppress its background relock for that trip.
 */
@Composable
fun AppUpdateSection(context: Context, runExternalIntent: (launch: () -> Unit) -> Unit = { it() }) {
    val scope = rememberCoroutineScope()
    val service = remember { GitHubUpdateService() }
    var state by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var notice by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    fun launchInstaller(apk: File) {
        try {
            // External intent 1 of 2: Android's installer confirmation.
            runExternalIntent { context.startActivity(UpdateInstaller.installIntent(context, apk)) }
        } catch (e: ActivityNotFoundException) {
            notice = "The Android installer could not be opened."
        }
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        // Back from Android's "install unknown apps" screen: continue to the
        // installer only if the user actually allowed DailyLedger.
        val ready = state as? UpdateUiState.Ready
        if (ready != null && UpdateInstaller.canRequestInstalls(context)) {
            notice = null
            launchInstaller(ready.apk)
        } else if (ready != null) {
            notice = "Allow DailyLedger to install updates, then come back to finish."
        }
    }

    fun requestInstall(release: UpdateRelease, apk: File) {
        notice = null
        if (UpdateInstaller.canRequestInstalls(context)) {
            launchInstaller(apk)
        } else {
            state = UpdateUiState.Ready(release, apk)
            notice = "Allow DailyLedger to install updates, then come back to finish."
            try {
                // External intent 2 of 2: per-app unknown-sources settings.
                runExternalIntent { unknownSourcesLauncher.launch(UpdateInstaller.unknownSourcesIntent(context)) }
            } catch (e: ActivityNotFoundException) {
                notice = "The Android installer could not be opened."
            }
        }
    }

    fun checkForUpdates() {
        if (state is UpdateUiState.Checking || state is UpdateUiState.Downloading) return
        notice = null
        state = UpdateUiState.Checking
        scope.launch {
            try {
                val installed = UpdateInstaller.installedApp(context)
                    ?: throw UpdateException(UpdateFailure.INVALID_RELEASE, "Installed version is unknown.")
                state = when (val decision = decideUpdate(installed.version, service.latestRelease())) {
                    UpdateDecision.UpToDate -> UpdateUiState.UpToDate
                    is UpdateDecision.Available -> UpdateUiState.Available(decision.release)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateException) {
                state = UpdateUiState.Failed(updateFailureMessage(e.failure))
            } catch (e: Exception) {
                state = UpdateUiState.Failed(updateFailureMessage(UpdateFailure.NETWORK))
            }
        }
    }

    fun download(release: UpdateRelease) {
        if (state is UpdateUiState.Downloading) return
        notice = null
        state = UpdateUiState.Downloading(release, 0)
        downloadJob = scope.launch {
            try {
                val installed = UpdateInstaller.installedApp(context)
                    ?: throw UpdateException(UpdateFailure.INVALID_RELEASE, "Installed version is unknown.")
                val apk = service.downloadApk(release, File(context.cacheDir, "updates")) { downloaded, total ->
                    state = UpdateUiState.Downloading(release, (downloaded * 100 / total).toInt())
                }
                val expected = withContext(Dispatchers.IO) {
                    UpdateInstaller.isExpectedUpdate(context, apk, release, installed)
                }
                if (!expected) {
                    apk.delete()
                    throw UpdateException(
                        UpdateFailure.VERIFICATION_FAILED,
                        "Downloaded APK is not the expected DailyLedger update.",
                    )
                }
                state = UpdateUiState.Ready(release, apk)
            } catch (e: CancellationException) {
                // The user cancelled; the partial file is already removed.
                state = UpdateUiState.Available(release)
                throw e
            } catch (e: UpdateException) {
                state = UpdateUiState.Failed(updateFailureMessage(e.failure), release)
            } catch (e: Exception) {
                state = UpdateUiState.Failed(updateFailureMessage(UpdateFailure.DOWNLOAD_FAILED), release)
            } finally {
                downloadJob = null
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Text(
            "Updates come from the public DailyLedger GitHub releases. Android will ask before installing anything.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        when (val current = state) {
            UpdateUiState.Idle, UpdateUiState.UpToDate -> {
                if (current == UpdateUiState.UpToDate) {
                    Text("DailyLedger is up to date.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedButton(onClick = ::checkForUpdates, modifier = Modifier.fillMaxWidth().testTag("check-for-updates")) {
                    Text("Check for updates")
                }
            }
            UpdateUiState.Checking -> {
                Text("Checking for updates…", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            is UpdateUiState.Available -> {
                ReleaseSummary(current.release)
                Spacer(Modifier.height(8.dp))
                GradientButton(
                    "Download update",
                    { download(current.release) },
                    Modifier.fillMaxWidth().testTag("download-update"),
                    icon = Icons.Rounded.FileDownload,
                )
            }
            is UpdateUiState.Downloading -> {
                Text("Downloading update… ${current.percent}%", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { current.percent / 100f },
                    modifier = Modifier.fillMaxWidth().testTag("update-download-progress"),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { downloadJob?.cancel() },
                    modifier = Modifier.fillMaxWidth().testTag("cancel-update-download"),
                ) { Text("Cancel download") }
            }
            is UpdateUiState.Ready -> {
                Text(
                    "Update downloaded and verified. Android will ask you to confirm the installation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                GradientButton(
                    "Install update",
                    { requestInstall(current.release, current.apk) },
                    Modifier.fillMaxWidth().testTag("install-update"),
                    icon = Icons.Rounded.FileDownload,
                )
            }
            is UpdateUiState.Failed -> {
                Text(current.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                if (current.release != null) {
                    GradientButton(
                        "Download update",
                        { download(current.release) },
                        Modifier.fillMaxWidth().testTag("download-update"),
                        icon = Icons.Rounded.FileDownload,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedButton(onClick = ::checkForUpdates, modifier = Modifier.fillMaxWidth().testTag("check-for-updates")) {
                    Text("Check for updates")
                }
            }
        }
        notice?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReleaseSummary(release: UpdateRelease) {
    val megabytes = String.format(Locale.US, "%.1f", release.apkSizeBytes / (1024.0 * 1024.0))
    Text(
        "Update available: version ${release.version} ($megabytes MB)",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    if (release.notes.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        Text("Release notes", style = MaterialTheme.typography.labelLarge)
        // Notes are shown exactly as published on GitHub, never translated
        // word by word.
        Text(
            release.notes,
            translate = false,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
