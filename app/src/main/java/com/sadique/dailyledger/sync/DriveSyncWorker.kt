package com.sadique.dailyledger.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sadique.dailyledger.auth.FirebaseRuntime
import com.sadique.dailyledger.data.SettingsStore
import kotlinx.coroutines.flow.first
import kotlin.coroutines.cancellation.CancellationException

internal fun backupOwnerMatches(requested: String?, settingsOwner: String, signedInOwner: String?) =
    settingsOwner == signedInOwner && (requested == null || requested == settingsOwner)

internal fun backupAttemptDue(lastSync: Long, now: Long) = lastSync <= 0L || now < lastSync || now - lastSync >= java.util.concurrent.TimeUnit.HOURS.toMillis(SyncScheduler.INTERVAL_HOURS)

/**
 * Whether a queued backup may run now. The 3-hour interval paces routine
 * checks only — it must never swallow work that is already owed:
 *
 *  - Edit work always runs. It runs 15 minutes after an edit (and
 *    coalesced with every edit since), so skipping it because a routine
 *    check happened recently left those changes unbacked until some later
 *    periodic run. If a manual backup beat it to it, the upload reconciles
 *    as unchanged and sends nothing.
 *  - Periodic and catch-up work runs when changes are pending, however
 *    recent the last check, and otherwise only once the interval is due.
 *  - Work queued by an older app version carries no reason; it gets the
 *    periodic rule, which still honours its pending changes.
 */
internal fun backupWorkShouldRun(reason: String?, driveState: String, lastCheck: Long, now: Long): Boolean =
    reason == SyncScheduler.REASON_EDIT || driveState == "pending" || backupAttemptDue(lastCheck, now)

class DriveSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = SettingsStore(applicationContext)
        val state = store.all.first()
        val user = state.user ?: return Result.success()
        if (!state.driveEnabled || !FirebaseRuntime.configured(applicationContext)) return Result.success()
        if (!backupOwnerMatches(inputData.getString(SyncScheduler.OWNER), user.id,
                FirebaseRuntime.auth(applicationContext).currentUser?.uid)) return Result.success()
        if (!backupWorkShouldRun(inputData.getString(SyncScheduler.REASON), state.driveState,
                store.lastDriveCheck(user.id), System.currentTimeMillis())) return Result.success()
        val outcome = runBackupAttempt(
            upload = { DriveSync(applicationContext, user.id).upload() },
        )
        if (outcome.message.isNotEmpty()) store.setDriveStatus(user.id, outcome.message, outcome.state)
        return when (outcome.result) {
            BackupAttemptResult.SUCCESS -> Result.success()
            BackupAttemptResult.RETRY -> Result.retry()
            BackupAttemptResult.FAILURE -> Result.failure()
        }
    }
}

internal enum class BackupAttemptResult { SUCCESS, RETRY, FAILURE }
internal data class BackupAttempt(val result: BackupAttemptResult, val message: String = "", val state: String = "")

/** The upload belongs to the durable retry boundary. No attempt-count cutoff. */
internal suspend fun runBackupAttempt(upload: suspend () -> Unit): BackupAttempt {
    fun retry() = BackupAttempt(BackupAttemptResult.RETRY,
        "Backup is pending. Your records are saved on this phone; the cloud backup will retry automatically when available.", "pending")
    return try {
        upload()
        BackupAttempt(BackupAttemptResult.SUCCESS)
    } catch (e: CancellationException) { throw e }
    catch (e: DriveBackupConflictException) {
        BackupAttempt(BackupAttemptResult.FAILURE, e.message.orEmpty(), "conflict")
    } catch (e: DriveHttpException) {
        if (e.retryable) retry() else {
            BackupAttempt(BackupAttemptResult.FAILURE,
                "Cloud backup needs attention. Open Settings and try Back up now. Local records are still on this phone.", "error")
        }
    } catch (_: Exception) { retry() }
}
