package com.sadique.dailyledger.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

data class InstalledApp(val version: AppVersion, val versionCode: Long)

/**
 * Hands a verified APK to Android's own installer. DailyLedger never
 * installs silently: Android shows its confirmation screen, enforces the
 * signing certificate, and the user can refuse.
 *
 * The two external intents (unknown-sources settings and the installer) are
 * built here but launched by the Settings UI, so the app-lock relock
 * suppression can be wired at the exact launch points.
 */
object UpdateInstaller {

    /** The version Android actually has installed, not just a build constant. */
    fun installedApp(context: Context): InstalledApp? {
        val info = runCatching { packageInfo(context.packageManager, context.packageName) }.getOrNull()
            ?: return null
        val version = parseInstalledVersion(info.versionName.orEmpty()) ?: return null
        return InstalledApp(version, info.longVersionCode)
    }

    /**
     * Last check before the installer opens: the file must really be a
     * DailyLedger APK, carry the release version, and have a higher
     * versionCode than the installed copy.
     */
    fun isExpectedUpdate(context: Context, file: File, release: UpdateRelease, installed: InstalledApp): Boolean {
        val info = runCatching { archiveInfo(context.packageManager, file) }.getOrNull() ?: return false
        return info.packageName == context.packageName &&
            parseInstalledVersion(info.versionName.orEmpty()) == release.version &&
            info.longVersionCode > installed.versionCode
    }

    /** True when the user has allowed DailyLedger to install other apps. */
    fun canRequestInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Android's per-app "install unknown apps" screen for DailyLedger. */
    fun unknownSourcesIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )

    fun installIntent(context: Context, file: File): Intent {
        // The existing exports provider also serves cacheDir/updates/
        // (see res/xml/export_paths.xml); the APK stays in private cache
        // and is shared read-only with the installer alone.
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun packageInfo(manager: PackageManager, packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageInfo(packageName, 0)
        }

    private fun archiveInfo(manager: PackageManager, file: File): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageArchiveInfo(file.absolutePath, 0)
        }
}
