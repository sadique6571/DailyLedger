package com.sadique.dailyledger.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GitHubUpdateTest {

    // Shaped like the real v2.0.1 response: the APK next to verification.txt,
    // nested uploader objects, and a sha256 asset digest.
    private fun releaseJson(
        tag: String = "v2.0.2",
        draft: Boolean = false,
        prerelease: Boolean = false,
        apkName: String = "DailyLedger.apk",
        apkState: String = "uploaded",
        contentType: String = "application/vnd.android.package-archive",
        size: Long = 13_494_763L,
        url: String = "https://github.com/sadique6571/DailyLedger/releases/download/$tag/DailyLedger.apk",
        digest: String? = "sha256:" + "ab".repeat(32),
        extraApk: Boolean = false,
    ): String {
        val digestField = digest?.let { ""","digest":"$it"""" }.orEmpty()
        val apk = """{"id":1,"name":"$apkName","state":"$apkState","content_type":"$contentType",
            "size":$size,"browser_download_url":"$url","uploader":{"login":"github-actions[bot]","id":41898282}$digestField}"""
        val assets = if (extraApk) "$apk,$apk" else
            """{"id":2,"name":"verification.txt","state":"uploaded","content_type":"text/plain; charset=utf-8",
                "size":1313,"browser_download_url":"https://github.com/sadique6571/DailyLedger/releases/download/$tag/verification.txt"},$apk"""
        return """{"tag_name":"$tag","name":"DailyLedger $tag","draft":$draft,"prerelease":$prerelease,
            "body":"## Updates\n\n- Fixed \"totals\" and more.","assets":[$assets]}"""
    }

    private fun assertInvalid(json: String) {
        val error = assertThrows(UpdateException::class.java) { parseLatestRelease(json) }
        assertEquals(UpdateFailure.INVALID_RELEASE, error.failure)
    }

    @Test
    fun parsesPublishedReleaseWithDigestAndNotes() {
        val release = parseLatestRelease(releaseJson())
        assertEquals(AppVersion(2, 0, 2), release.version)
        assertEquals("v2.0.2", release.tag)
        assertEquals("DailyLedger v2.0.2", release.name)
        assertTrue(release.notes.contains("Fixed \"totals\""))
        assertEquals(13_494_763L, release.apkSizeBytes)
        assertEquals("ab".repeat(32), release.sha256)
        assertEquals(
            "https://github.com/sadique6571/DailyLedger/releases/download/v2.0.2/DailyLedger.apk",
            release.apkUrl,
        )
    }

    @Test
    fun releaseWithoutDigestStillParses() {
        assertNull(parseLatestRelease(releaseJson(digest = null)).sha256)
    }

    @Test
    fun draftsAndPrereleasesAreIgnored() {
        assertInvalid(releaseJson(draft = true))
        assertInvalid(releaseJson(prerelease = true))
    }

    @Test
    fun wrongOrAmbiguousAssetsAreRejected() {
        assertInvalid(releaseJson(apkName = "app-release.apk"))
        assertInvalid(releaseJson(extraApk = true))
        assertInvalid(releaseJson(apkState = "starter"))
        assertInvalid(releaseJson(contentType = "application/zip"))
        assertInvalid(releaseJson(size = 0L))
        assertInvalid(releaseJson(size = 900L * 1024 * 1024))
    }

    @Test
    fun downloadUrlMustBeThisRepositoryOverHttps() {
        assertInvalid(releaseJson(url = "http://github.com/sadique6571/DailyLedger/releases/download/v2.0.2/DailyLedger.apk"))
        assertInvalid(releaseJson(url = "https://github.com/someone-else/DailyLedger/releases/download/v2.0.2/DailyLedger.apk"))
        assertInvalid(releaseJson(url = "https://example.com/DailyLedger.apk"))
        assertInvalid(releaseJson(url = "https://github.com/sadique6571/DailyLedger/releases/download/v9.9.9/DailyLedger.apk"))
    }

    @Test
    fun malformedDigestAndJsonAreRejected() {
        assertInvalid(releaseJson(digest = "sha256:not-hex"))
        assertInvalid(releaseJson(digest = "md5:" + "ab".repeat(16)))
        assertInvalid("not json")
        assertInvalid("""{"tag_name":"v2.0.2","tag_name":"v9.9.9"}""")
        assertInvalid("""[]""")
    }

    @Test
    fun onlyPlainThreePartVersionsParse() {
        assertEquals(AppVersion(2, 0, 2), parseReleaseTag("v2.0.2"))
        assertNull(parseReleaseTag("2.0.2"))
        assertNull(parseReleaseTag("v2.0"))
        assertNull(parseReleaseTag("v2.0.2-beta"))
        assertNull(parseReleaseTag("v2.0.2.1"))
        assertEquals(AppVersion(2, 0, 1), parseInstalledVersion("2.0.1"))
        assertNull(parseInstalledVersion("v2.0.1"))
        assertNull(parseInstalledVersion(""))
    }

    @Test
    fun updateOnlyWhenReleaseIsStrictlyNewer() {
        val release = parseLatestRelease(releaseJson())
        assertTrue(decideUpdate(AppVersion(2, 0, 1), release) is UpdateDecision.Available)
        assertTrue(decideUpdate(AppVersion(1, 9, 9), release) is UpdateDecision.Available)
        assertEquals(UpdateDecision.UpToDate, decideUpdate(AppVersion(2, 0, 2), release))
        // A local build ahead of GitHub must never be offered a downgrade.
        assertEquals(UpdateDecision.UpToDate, decideUpdate(AppVersion(2, 0, 3), release))
        assertEquals(UpdateDecision.UpToDate, decideUpdate(AppVersion(3, 0, 0), release))
        // Numeric, not lexical: 2.10.0 is newer than 2.9.9.
        assertTrue(AppVersion(2, 10, 0) > AppVersion(2, 9, 9))
    }

    @Test
    fun downloadedApkMustMatchSizeAndSha256() {
        val directory = Files.createTempDirectory("dailyledger-update-test").toFile()
        try {
            val apk = File(directory, "DailyLedger.apk").apply { writeBytes("fake apk bytes".toByteArray()) }
            val sha256 = apk.inputStream().use { sha256Hex(it) }
            val release = UpdateRelease(
                version = AppVersion(2, 0, 2),
                tag = "v2.0.2",
                name = "DailyLedger v2.0.2",
                notes = "",
                apkUrl = "https://github.com/sadique6571/DailyLedger/releases/download/v2.0.2/DailyLedger.apk",
                apkSizeBytes = apk.length(),
                sha256 = sha256,
            )
            assertTrue(verifyDownloadedApk(apk, release))
            assertTrue(verifyDownloadedApk(apk, release.copy(sha256 = null)))
            assertFalse(verifyDownloadedApk(apk, release.copy(apkSizeBytes = apk.length() + 1)))
            assertFalse(verifyDownloadedApk(apk, release.copy(sha256 = "00".repeat(32))))
            assertFalse(verifyDownloadedApk(File(directory, "missing.apk"), release))

            // Same length, different bytes: only the digest catches this.
            apk.writeBytes("fake apk byteS".toByteArray())
            assertFalse(verifyDownloadedApk(apk, release))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun jsonParserHandlesGitHubShapesAndRejectsBrokenInput() {
        val parsed = UpdateJsonParser(
            """{"a":[1,-2,3.5,1e3,true,false,null,"x\u00e9y\n"],"b":{},"c":[]}""",
        ).parse() as Map<*, *>
        val list = parsed["a"] as List<*>
        assertEquals(1L, list[0])
        assertEquals(-2L, list[1])
        assertEquals(3.5, list[2])
        assertEquals(1000.0, list[3])
        assertEquals("xéy\n", list[7])
        assertThrows(IllegalArgumentException::class.java) { UpdateJsonParser("""{"a":}""").parse() }
        assertThrows(IllegalArgumentException::class.java) { UpdateJsonParser("""{"a":1} extra""").parse() }
        assertThrows(IllegalArgumentException::class.java) { UpdateJsonParser("[".repeat(64)).parse() }
    }
}
