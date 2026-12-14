package com.sadique.dailyledger.update

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * In-app update checks against the public GitHub repository that publishes
 * DailyLedger releases. The conventions below are the ones the repository
 * actually uses (verified against the v2.0.1 release and
 * .github/workflows/build-apk.yml): tags are `v<major>.<minor>.<patch>`
 * matching versionName, and the signed APK asset is always named
 * `DailyLedger.apk` next to a `verification.txt` report.
 */
internal object GitHubUpdateConfig {
    const val OWNER = "sadique6571"
    const val REPO = "DailyLedger"
    const val APK_ASSET_NAME = "DailyLedger.apk"
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/$OWNER/$REPO/releases/latest"

    /** The published APK is about 13 MB; anything far beyond that is not ours. */
    const val MAX_APK_BYTES = 250L * 1024 * 1024
    const val MAX_RELEASE_JSON_BYTES = 1024 * 1024
    const val MAX_NOTES_CHARS = 8_000

    fun expectedApkUrl(tag: String): String =
        "https://github.com/$OWNER/$REPO/releases/download/$tag/$APK_ASSET_NAME"
}

/** A plain three-part app version, for example 2.0.2. */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString(): String = "$major.$minor.$patch"
}

private val TAG_PATTERN = Regex("""v(\d{1,6})\.(\d{1,6})\.(\d{1,6})""")
private val VERSION_PATTERN = Regex("""(\d{1,6})\.(\d{1,6})\.(\d{1,6})""")

/**
 * Parses a release tag such as `v2.0.2`. Suffixes (beta, rc, build numbers)
 * are rejected on purpose: the repository only publishes plain versions,
 * and guessing at an unknown scheme could offer a wrong "update".
 */
fun parseReleaseTag(tag: String): AppVersion? =
    TAG_PATTERN.matchEntire(tag.trim())?.let { match ->
        AppVersion(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
    }

/** Parses an installed versionName such as `2.0.1`. */
fun parseInstalledVersion(versionName: String): AppVersion? =
    VERSION_PATTERN.matchEntire(versionName.trim())?.let { match ->
        AppVersion(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
    }

data class UpdateRelease(
    val version: AppVersion,
    val tag: String,
    val name: String,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    /** Lowercase hex SHA-256 from the GitHub asset digest, when GitHub provides one. */
    val sha256: String?,
)

sealed interface UpdateDecision {
    data object UpToDate : UpdateDecision
    data class Available(val release: UpdateRelease) : UpdateDecision
}

/**
 * An update is offered only when the release version is strictly newer than
 * the installed version. Equal or older releases never prompt, so a local
 * build ahead of GitHub stays quiet.
 */
fun decideUpdate(installed: AppVersion, release: UpdateRelease): UpdateDecision =
    if (release.version > installed) UpdateDecision.Available(release) else UpdateDecision.UpToDate

enum class UpdateFailure {
    NETWORK,
    RATE_LIMITED,
    NO_RELEASE,
    INVALID_RELEASE,
    DOWNLOAD_FAILED,
    VERIFICATION_FAILED,
}

class UpdateException(val failure: UpdateFailure, message: String, cause: Throwable? = null) :
    Exception(message, cause)

private fun invalid(message: String): Nothing =
    throw UpdateException(UpdateFailure.INVALID_RELEASE, message)

private val SHA256_DIGEST_PATTERN = Regex("""sha256:([0-9a-fA-F]{64})""")

/**
 * Parses and strictly validates the GitHub "latest release" response.
 * GitHub's latest endpoint already skips drafts and prereleases, but both
 * flags are re-checked here, and the APK asset must be the single uploaded
 * `DailyLedger.apk` served from this repository over HTTPS.
 */
fun parseLatestRelease(json: String): UpdateRelease {
    val root = try {
        UpdateJsonParser(json).parse()
    } catch (e: IllegalArgumentException) {
        invalid("Release response was not valid JSON: ${e.message}")
    } as? Map<*, *> ?: invalid("Release response was not a JSON object.")

    if (root["draft"] != false) invalid("Release is a draft.")
    if (root["prerelease"] != false) invalid("Release is a prerelease.")

    val tag = root["tag_name"] as? String ?: invalid("Release has no tag.")
    val version = parseReleaseTag(tag) ?: invalid("Release tag '$tag' is not a plain vX.Y.Z version.")

    val assets = root["assets"] as? List<*> ?: invalid("Release has no assets.")
    val apkAssets = assets.filterIsInstance<Map<*, *>>()
        .filter { it["name"] == GitHubUpdateConfig.APK_ASSET_NAME }
    if (apkAssets.size != 1) invalid("Release must contain exactly one ${GitHubUpdateConfig.APK_ASSET_NAME} asset.")
    val apk = apkAssets.single()

    if (apk["state"] != "uploaded") invalid("APK asset is not fully uploaded.")
    if (apk["content_type"] != "application/vnd.android.package-archive") {
        invalid("APK asset has an unexpected content type.")
    }
    val size = (apk["size"] as? Number)?.toLong() ?: invalid("APK asset has no size.")
    if (size <= 0L || size > GitHubUpdateConfig.MAX_APK_BYTES) invalid("APK asset size is out of range.")

    val url = apk["browser_download_url"] as? String ?: invalid("APK asset has no download URL.")
    if (url != GitHubUpdateConfig.expectedApkUrl(tag)) {
        invalid("APK download URL does not belong to this repository release.")
    }

    // GitHub currently returns "sha256:<hex>" digests; older responses may
    // omit the field entirely. A present but malformed digest is refused
    // rather than silently ignored.
    val digest = apk["digest"]
    val sha256 = when {
        digest == null -> null
        digest is String && digest.isBlank() -> null
        digest is String -> SHA256_DIGEST_PATTERN.matchEntire(digest.trim())?.groupValues?.get(1)?.lowercase()
            ?: invalid("APK asset digest is not a SHA-256 digest.")
        else -> invalid("APK asset digest has an unexpected type.")
    }

    val name = (root["name"] as? String)?.trim().orEmpty()
        .ifBlank { "DailyLedger v$version" }
    val notes = (root["body"] as? String).orEmpty().trim()
        .take(GitHubUpdateConfig.MAX_NOTES_CHARS)

    return UpdateRelease(
        version = version,
        tag = tag,
        name = name,
        notes = notes,
        apkUrl = url,
        apkSizeBytes = size,
        sha256 = sha256,
    )
}

fun sha256Hex(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * A downloaded APK is accepted only when its length matches the size GitHub
 * reported for the asset and, when GitHub provided a digest, its SHA-256
 * matches too. Android's installer still enforces the signing certificate.
 */
fun verifyDownloadedApk(file: File, release: UpdateRelease): Boolean {
    if (!file.isFile || file.length() != release.apkSizeBytes) return false
    val expected = release.sha256 ?: return true
    return file.inputStream().use { sha256Hex(it) } == expected.lowercase()
}
