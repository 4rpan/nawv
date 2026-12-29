package nawv

import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.NawvHomeTab
import nawv.data.model.SavedGitHubRepo
import nawv.ui.GitHubReleaseClient
import nawv.ui.NawvDeepLink
import nawv.ui.NawvDeepLinkParser
import nawv.ui.RemoteUrlDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NawvDeepLinkAndGitHubTest {

    @Test
    fun `parses nawv github deep links`() {
        val pathStyle = NawvDeepLinkParser.parse("nawv://github/4rpan/nawv")
        assertEquals(
            NawvDeepLink.GitHubRepoLatest(GitHubRepoRef("4rpan", "nawv")),
            pathStyle
        )

        val releasesStyle = NawvDeepLinkParser.parse("nawv://github.com/4rpan/nawv/releases/latest")
        assertEquals(
            NawvDeepLink.GitHubRepoLatest(GitHubRepoRef("4rpan", "nawv")),
            releasesStyle
        )

        val queryStyle = NawvDeepLinkParser.parse("nawv://repo?owner=4rpan&repo=nawv")
        assertEquals(
            NawvDeepLink.GitHubRepoLatest(GitHubRepoRef("4rpan", "nawv")),
            queryStyle
        )

        val embeddedRepo = NawvDeepLinkParser.parse("nawv://import?url=https%3A%2F%2Fgithub.com%2F4rpan%2Fnawv")
        assertEquals(
            NawvDeepLink.GitHubRepoLatest(GitHubRepoRef("4rpan", "nawv")),
            embeddedRepo
        )
    }

    @Test
    fun `parses nawv download and tab deep links`() {
        val download = NawvDeepLinkParser.parse(
            "nawv://download?url=https%3A%2F%2Fexample.com%2Fapp-release.apk"
        )
        assertEquals(
            NawvDeepLink.DownloadUrl("https://example.com/app-release.apk"),
            download
        )

        val prefixed = NawvDeepLinkParser.parse("nawv://https://example.com/tool.zip")
        assertEquals(
            NawvDeepLink.DownloadUrl("https://example.com/tool.zip"),
            prefixed
        )

        assertEquals(NawvDeepLink.OpenTab(NawvHomeTab.EXPLORE), NawvDeepLinkParser.parse("nawv://explore"))
        assertEquals(NawvDeepLink.OpenTab(NawvHomeTab.IMPORT), NawvDeepLinkParser.parse("nawv://import"))
        assertEquals(NawvDeepLink.OpenTab(NawvHomeTab.INSTALLED), NawvDeepLinkParser.parse("nawv://installed"))
        assertEquals(NawvDeepLink.OpenTab(NawvHomeTab.SETTINGS), NawvDeepLinkParser.parse("nawv://settings"))
    }

    @Test
    fun `rejects unsafe or malformed nawv deep links`() {
        assertTrue(NawvDeepLinkParser.parse("nawv://download?url=file%3A%2F%2F%2Fetc%2Fpasswd") is NawvDeepLink.Invalid)
        assertTrue(NawvDeepLinkParser.parse("nawv://download?url=javascript%3Aalert(1)") is NawvDeepLink.Invalid)
        assertTrue(NawvDeepLinkParser.parse("nawv://github/.. /bad") is NawvDeepLink.Invalid)
        assertTrue(NawvDeepLinkParser.parse("nawv://download") is NawvDeepLink.Invalid)
        assertTrue(NawvDeepLinkParser.parse("nawv://unknownaction/foo") is NawvDeepLink.Invalid)
    }

    @Test
    fun `validates and parses GitHub repo references`() {
        assertEquals(GitHubRepoRef("4rpan", "nawv"), GitHubRepoRef.create("@4rpan", "nawv.git"))
        assertEquals(GitHubRepoRef("4rpan", "nawv"), GitHubRepoRef.parseFromText("4rpan/nawv"))
        assertEquals(
            GitHubRepoRef("4rpan", "nawv"),
            GitHubRepoRef.parseFromText("https://github.com/4rpan/nawv/releases/latest")
        )
        assertNull(GitHubRepoRef.create("-badowner", "repo"))
        assertNull(GitHubRepoRef.create("owner", ".."))
        assertNull(GitHubRepoRef.create("owner/slash", "repo"))
        assertNull(GitHubRepoRef.create("owner", "repo?query=1"))
    }

    @Test
    fun `encodes and decodes SavedGitHubRepo safely`() {
        val original = SavedGitHubRepo(
            owner = "4rpan",
            repo = "nawv",
            lastTagName = "v1.4.2",
            lastAssetName = "nawv-arm64-v8a.apk",
            lastAssetSizeBytes = 12_345_678L,
            lastPublishedAt = "2026-12-20T10:00:00Z",
            addedAtMillis = 1_766_000_000_000L
        )
        val decoded = SavedGitHubRepo.decode(original.encode())
        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun `validates allowed GitHub asset hosts strictly`() {
        assertTrue(
            GitHubReleaseClient.isAllowedGitHubDownloadUrl(
                "https://github.com/4rpan/nawv/releases/download/v1.0/app.apk"
            )
        )
        assertTrue(
            GitHubReleaseClient.isAllowedGitHubDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/123/app.apk"
            )
        )
        assertFalse(
            GitHubReleaseClient.isAllowedGitHubDownloadUrl(
                "http://github.com/4rpan/nawv/releases/download/v1.0/app.apk"
            )
        )
        assertFalse(
            GitHubReleaseClient.isAllowedGitHubDownloadUrl(
                "https://evil.example.com/app.apk"
            )
        )
        assertFalse(
            GitHubReleaseClient.isAllowedGitHubDownloadUrl(
                "https://github.com@evil.example.com/app.apk"
            )
        )
    }

    @Test
    fun `sorts release assets preferring apk matching device abi`() {
        val assets = listOf(
            GitHubReleaseAsset("app-bundle.zip", "https://github.com/o/r/a.zip", 100, "application/zip"),
            GitHubReleaseAsset("app-x86_64.apk", "https://github.com/o/r/x86.apk", 100, "application/vnd.android.package-archive"),
            GitHubReleaseAsset("app-arm64-v8a-release.apk", "https://github.com/o/r/arm64.apk", 100, "application/vnd.android.package-archive"),
            GitHubReleaseAsset("app-armeabi-v7a-release.apk", "https://github.com/o/r/arm32.apk", 100, "application/vnd.android.package-archive")
        )
        val sorted = GitHubReleaseClient.sortAssetsForDevice(assets, listOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("app-arm64-v8a-release.apk", sorted.first().name)
        assertEquals("app-bundle.zip", sorted.last().name)
    }

    @Test
    fun `extracts nawv link from shared text`() {
        val extracted = RemoteUrlDownloader.extractSupportedUrl("Install via nawv://github/4rpan/nawv.")
        assertEquals("nawv://github/4rpan/nawv", extracted)
    }
}
