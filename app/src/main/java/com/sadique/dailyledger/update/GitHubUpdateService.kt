package com.sadique.dailyledger.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import kotlin.coroutines.cancellation.CancellationException

/**
 * Talks to the public GitHub API without any account or token: one request
 * for the latest release, and, only after the user asks, the APK download.
 * Nothing about the user's records is sent.
 */
class GitHubUpdateService {

    suspend fun latestRelease(): UpdateRelease = withContext(Dispatchers.IO) {
        val connection = open(GitHubUpdateConfig.LATEST_RELEASE_URL)
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_OK -> Unit
                HttpURLConnection.HTTP_NOT_FOUND ->
                    throw UpdateException(UpdateFailure.NO_RELEASE, "GitHub has no published release yet.")
                // Unauthenticated API calls are rate limited per network.
                HttpURLConnection.HTTP_FORBIDDEN, 429 ->
                    throw UpdateException(UpdateFailure.RATE_LIMITED, "GitHub rate limit reached.")
                else -> throw UpdateException(UpdateFailure.NETWORK, "GitHub answered HTTP $code.")
            }
            parseLatestRelease(readLimited(connection, GitHubUpdateConfig.MAX_RELEASE_JSON_BYTES))
        } catch (e: UpdateException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException(UpdateFailure.NETWORK, "Could not reach GitHub.", e)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Downloads [release]'s APK into [directory], reporting bytes received.
     * The partial file is always removed on failure or cancellation, and the
     * finished file is returned only after size and SHA-256 verification.
     */
    suspend fun downloadApk(
        release: UpdateRelease,
        directory: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw UpdateException(UpdateFailure.DOWNLOAD_FAILED, "Update folder could not be created.")
        }
        val target = File(directory, "DailyLedger-${release.version}.apk")
        val partial = File(directory, target.name + ".part")
        partial.delete()
        try {
            val connection = openDownload(release.apkUrl)
            try {
                val announced = connection.contentLengthLong
                if (announced > 0L && announced != release.apkSizeBytes) {
                    throw UpdateException(
                        UpdateFailure.VERIFICATION_FAILED,
                        "Download size does not match the release asset.",
                    )
                }
                var downloaded = 0L
                var reportedPercent = -1L
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            if (downloaded > release.apkSizeBytes) {
                                throw UpdateException(
                                    UpdateFailure.VERIFICATION_FAILED,
                                    "Download is larger than the release asset.",
                                )
                            }
                            output.write(buffer, 0, count)
                            val percent = downloaded * 100 / release.apkSizeBytes
                            if (percent != reportedPercent) {
                                reportedPercent = percent
                                onProgress(downloaded, release.apkSizeBytes)
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            currentCoroutineContext().ensureActive()
            if (!verifyDownloadedApk(partial, release)) {
                throw UpdateException(
                    UpdateFailure.VERIFICATION_FAILED,
                    "Downloaded APK did not match the release size or SHA-256.",
                )
            }
            target.delete()
            if (!partial.renameTo(target)) {
                throw UpdateException(UpdateFailure.DOWNLOAD_FAILED, "Downloaded APK could not be saved.")
            }
            target
        } catch (e: Throwable) {
            partial.delete()
            when (e) {
                is UpdateException, is CancellationException -> throw e
                is IOException -> throw UpdateException(UpdateFailure.DOWNLOAD_FAILED, "APK download failed.", e)
                else -> throw e
            }
        }
    }

    private fun open(url: String): HttpURLConnection =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "DailyLedger-Android")
        }

    /**
     * Follows GitHub's download redirects manually so every hop stays on
     * HTTPS and on a GitHub host. The starting URL was already pinned to
     * this repository's release asset by [parseLatestRelease].
     */
    private fun openDownload(startUrl: String): HttpURLConnection {
        var url = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = URI(url)
            if (uri.scheme != "https" || uri.host !in DOWNLOAD_HOSTS) {
                throw UpdateException(UpdateFailure.VERIFICATION_FAILED, "Download left GitHub over an unexpected address.")
            }
            val connection = open(url).apply { instanceFollowRedirects = false }
            val code = try {
                connection.responseCode
            } catch (e: IOException) {
                connection.disconnect()
                throw e
            }
            if (code in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) {
                    throw UpdateException(UpdateFailure.DOWNLOAD_FAILED, "GitHub redirect had no destination.")
                }
                url = uri.resolve(location).toString()
            } else if (code == HttpURLConnection.HTTP_OK) {
                return connection
            } else {
                connection.disconnect()
                throw UpdateException(UpdateFailure.DOWNLOAD_FAILED, "GitHub download answered HTTP $code.")
            }
        }
        throw UpdateException(UpdateFailure.DOWNLOAD_FAILED, "GitHub download redirected too many times.")
    }

    private fun readLimited(connection: HttpURLConnection, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (out.size() + count > maxBytes) {
                    throw UpdateException(UpdateFailure.INVALID_RELEASE, "Release response is too large.")
                }
                out.write(buffer, 0, count)
            }
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val DOWNLOAD_HOSTS = setOf(
            "github.com",
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com",
        )
    }
}
