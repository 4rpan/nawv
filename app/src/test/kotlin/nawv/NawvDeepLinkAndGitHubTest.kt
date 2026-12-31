package nawv

import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.NawvHomeTab
import nawv.data.model.ReleaseAssetCompatibility
import nawv.data.model.SavedGitHubRepo
import nawv.ui.AssetAbiCategory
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

    @Test
    fun `prefers matching split abi variant over universal fallback`() {
        val release = GitHubLatestRelease(
            owner = "o",
            repo = "r",
            tagName = "v2.0.0",
            releaseName = "v2.0.0",
            publishedAt = "",
            htmlUrl = "",
            assets = listOf(
                GitHubReleaseAsset("app-universal-release.apk", "https://github.com/o/r/u.apk", 200, "application/vnd.android.package-archive"),
                GitHubReleaseAsset("app-armeabi-v7a-release.apk", "https://github.com/o/r/v7.apk", 100, "application/vnd.android.package-archive"),
                GitHubReleaseAsset("app-aarch64-release.apk", "https://github.com/o/r/v8.apk", 120, "application/vnd.android.package-archive")
            )
        )
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, listOf("arm64-v8a", "armeabi-v7a"))
        assertTrue(resolution.isSupported)
        assertEquals(ReleaseAssetCompatibility.SPLIT_ABI, resolution.matchKind)
        assertEquals("arm64-v8a", resolution.matchedAbi)
        assertEquals("app-aarch64-release.apk", resolution.preferredAsset?.name)
        assertFalse(resolution.usedUniversalFallback)
    }

    @Test
    fun `falls back to universal when no matching split abi exists`() {
        val release = GitHubLatestRelease(
            owner = "o",
            repo = "r",
            tagName = "v2.1.0",
            releaseName = "v2.1.0",
            publishedAt = "",
            htmlUrl = "",
            assets = listOf(
                GitHubReleaseAsset("app-x86_64-release.apk", "https://github.com/o/r/x64.apk", 100, "application/vnd.android.package-archive"),
                GitHubReleaseAsset("app-armeabi-v7a-release.apk", "https://github.com/o/r/v7.apk", 100, "application/vnd.android.package-archive"),
                GitHubReleaseAsset("app-universal-release.apk", "https://github.com/o/r/u.apk", 200, "application/vnd.android.package-archive")
            )
        )
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, listOf("arm64-v8a"))
        assertTrue(resolution.isSupported)
        assertEquals(ReleaseAssetCompatibility.UNIVERSAL, resolution.matchKind)
        assertEquals("app-universal-release.apk", resolution.preferredAsset?.name)
        assertTrue(resolution.usedUniversalFallback)
        assertTrue(resolution.hintMessage.contains("arm64-v8a"))
    }

    @Test
    fun `returns unsupported when neither split abi nor universal exists`() {
        val release = GitHubLatestRelease(
            owner = "o",
            repo = "r",
            tagName = "v3.0.0",
            releaseName = "v3.0.0",
            publishedAt = "",
            htmlUrl = "",
            assets = listOf(
                GitHubReleaseAsset("app-x86_64-release.apk", "https://github.com/o/r/x64.apk", 100, "application/vnd.android.package-archive"),
                GitHubReleaseAsset("app-x86-release.apk", "https://github.com/o/r/x86.apk", 90, "application/vnd.android.package-archive"),
                GitHubReleaseAsset("source-bundle.zip", "https://github.com/o/r/src.zip", 50, "application/zip")
            )
        )
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, listOf("arm64-v8a"))
        assertFalse(resolution.isSupported)
        assertNull(resolution.preferredAsset)
        assertEquals(ReleaseAssetCompatibility.UNSUPPORTED, resolution.matchKind)
        assertTrue(resolution.hintMessage.contains("arm64-v8a"))
        assertTrue(resolution.hintMessage.contains("x86_64"))
    }

    @Test
    fun `returns no assets when release has no apk or zip files`() {
        val release = GitHubLatestRelease(
            owner = "o",
            repo = "r",
            tagName = "v3.1.0",
            releaseName = "v3.1.0",
            publishedAt = "",
            htmlUrl = "",
            assets = emptyList()
        )
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, listOf("arm64-v8a"))
        assertFalse(resolution.isSupported)
        assertNull(resolution.preferredAsset)
        assertEquals(ReleaseAssetCompatibility.NO_ASSETS, resolution.matchKind)
    }

    @Test
    fun `detects abi tokens without false positives`() {
        val alarmAsset = GitHubReleaseAsset("alarm-clock-v2.0.apk", "https://github.com/o/r/a.apk", 100, "")
        val x8664Asset = GitHubReleaseAsset("app-x86_64.apk", "https://github.com/o/r/x.apk", 100, "")
        val x64Asset = GitHubReleaseAsset("nawv-x64.apk", "https://github.com/o/r/x64.apk", 100, "")
        val x86Asset = GitHubReleaseAsset("app-x86.apk", "https://github.com/o/r/x86.apk", 100, "")
        val armv8Asset = GitHubReleaseAsset("nawv-armv8a.apk", "https://github.com/o/r/v8.apk", 100, "")
        val untaggedAsset = GitHubReleaseAsset("app-release.apk", "https://github.com/o/r/r.apk", 100, "")
        val universalAsset = GitHubReleaseAsset("nawv-universal.apk", "https://github.com/o/r/u.apk", 100, "")

        assertTrue(GitHubReleaseClient.detectAssetAbis(alarmAsset.name).isEmpty())
        assertEquals(setOf("x86_64"), GitHubReleaseClient.detectAssetAbis(x8664Asset.name))
        assertEquals(setOf("x86_64"), GitHubReleaseClient.detectAssetAbis(x64Asset.name))
        assertEquals(setOf("x86"), GitHubReleaseClient.detectAssetAbis(x86Asset.name))
        assertEquals(setOf("arm64-v8a"), GitHubReleaseClient.detectAssetAbis(armv8Asset.name))
        assertEquals(
            AssetAbiCategory.INCOMPATIBLE_ABI,
            GitHubReleaseClient.classifyAsset(x8664Asset, listOf("x86")).category
        )
        assertEquals(
            AssetAbiCategory.UNTAGGED,
            GitHubReleaseClient.classifyAsset(untaggedAsset, listOf("arm64-v8a")).category
        )
        assertEquals(
            AssetAbiCategory.UNIVERSAL_EXPLICIT,
            GitHubReleaseClient.classifyAsset(universalAsset, listOf("arm64-v8a")).category
        )
    }

    @Test
    fun `does not assume untagged apk is universal`() {
        val release = GitHubLatestRelease(
            owner = "o",
            repo = "r",
            tagName = "v1.0.0",
            releaseName = "v1.0.0",
            publishedAt = "",
            htmlUrl = "",
            assets = listOf(
                GitHubReleaseAsset("app-release.apk", "https://github.com/o/r/app-release.apk", 120, "application/vnd.android.package-archive")
            )
        )
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, listOf("arm64-v8a"))
        assertTrue(resolution.isSupported)
        assertEquals(ReleaseAssetCompatibility.UNTAGGED, resolution.matchKind)
        assertEquals("", resolution.matchedAbi)
        assertFalse(resolution.usedUniversalFallback)
        assertEquals("app-release.apk", resolution.preferredAsset?.name)
    }

    @Test
    fun `resolves explicit universal apk as universal`() {
        val release = GitHubLatestRelease(
            owner = "4rpan",
            repo = "nawv",
            tagName = "v1.5.0",
            releaseName = "v1.5.0",
            publishedAt = "",
            htmlUrl = "",
            assets = listOf(
                GitHubReleaseAsset("nawv-universal.apk", "https://github.com/4rpan/nawv/nawv-universal.apk", 250, "application/vnd.android.package-archive")
            )
        )
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, listOf("arm64-v8a"))
        assertTrue(resolution.isSupported)
        assertEquals(ReleaseAssetCompatibility.UNIVERSAL, resolution.matchKind)
        assertEquals("universal", resolution.matchedAbi)
        assertEquals("nawv-universal.apk", resolution.preferredAsset?.name)
    }

    @Test
    fun `decodes legacy SavedGitHubRepo and preserves new compatibility fields`() {
        val legacyEncoded = "4rpan\tnawv\tv1.4.2\tnawv-arm64-v8a.apk\t1234\t2026-12-20T10:00:00Z\t1000\t2000\tv1.4.0"
        val legacyDecoded = SavedGitHubRepo.decode(legacyEncoded)
        assertNotNull(legacyDecoded)
        assertEquals(ReleaseAssetCompatibility.UNKNOWN, legacyDecoded?.lastAssetMatchKind)
        assertTrue(legacyDecoded?.canPickAssetsManually == true)

        val unsupported = SavedGitHubRepo(
            owner = "o",
            repo = "r",
            lastTagName = "v1.0.0",
            lastAssetMatchKind = ReleaseAssetCompatibility.UNSUPPORTED,
            lastReleaseAssetCount = 2,
            lastAssetHint = "No arm64-v8a or universal build."
        )
        val roundTrip = SavedGitHubRepo.decode(unsupported.encode())
        assertEquals(unsupported, roundTrip)
        assertTrue(roundTrip?.isAssetUnsupported == true)
        assertTrue(roundTrip?.canPickAssetsManually == true)
    }

    @Test
    fun `parses only valid GitHub repo URLs for default auto-tracking`() {
        assertEquals(
            GitHubRepoRef("4rpan", "nawv"),
            GitHubRepoRef.parseFromGitHubUrl("https://github.com/4rpan/nawv")
        )
        assertEquals(
            GitHubRepoRef("4rpan", "nawv"),
            GitHubRepoRef.parseFromGitHubUrl("https://github.com/4rpan/nawv/releases/download/v1.0/app.apk")
        )
        assertNull(GitHubRepoRef.parseFromGitHubUrl("https://github.com/settings/tokens"))
        assertNull(GitHubRepoRef.parseFromGitHubUrl("https://example.com/4rpan/nawv"))
        assertNull(GitHubRepoRef.parseFromGitHubUrl("4rpan/nawv"))
    }

    @Test
    fun `encodes and decodes private repo and lastNotifiedTagName fields`() {
        val repo = SavedGitHubRepo(
            owner = "acme",
            repo = "internal-app",
            lastTagName = "v2.4.0",
            downloadedTagName = "v2.3.0",
            isPrivate = true,
            lastNotifiedTagName = "v2.3.0"
        )
        val decoded = SavedGitHubRepo.decode(repo.encode())
        assertEquals(repo, decoded)
        assertTrue(decoded?.isPrivate == true)
        assertEquals("v2.3.0", decoded?.lastNotifiedTagName)
    }
}
