package nawv.ui

import android.os.Build
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import org.json.JSONObject

data class GitHubImportUiState(
    val isFetchingRelease: Boolean = false,
    val isCheckingTrackedRepos: Boolean = false,
    val checkingRepoKey: String? = null,
    val activeRepoKey: String? = null,
    val latestRelease: GitHubLatestRelease? = null,
    val errorMessage: String? = null
)

object GitHubReleaseClient {
    private const val API_BASE = "https://api.github.com"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    private val KNOWN_ABIS = listOf(
        "arm64-v8a",
        "armeabi-v7a",
        "x86_64",
        "x86"
    )

    suspend fun fetchLatestRelease(ref: GitHubRepoRef): GitHubLatestRelease =
        withContext(Dispatchers.IO) {
            val encodedOwner = URLEncoder.encode(ref.owner, "UTF-8")
            val encodedRepo = URLEncoder.encode(ref.repo, "UTF-8")
            val endpoint = "$API_BASE/repos/$encodedOwner/$encodedRepo/releases/latest"

            var currentUrl = URL(endpoint)
            var connection: HttpURLConnection? = null
            var redirects = 0

            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val conn = (currentUrl.openConnection() as? HttpURLConnection)
                        ?: throw IllegalStateException("Unsupported connection type.")
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = CONNECT_TIMEOUT_MS
                    conn.readTimeout = READ_TIMEOUT_MS
                    conn.requestMethod = "GET"
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    conn.setRequestProperty("User-Agent", "nawv-android-installer/1.0")
                    conn.connect()

                    val code = conn.responseCode
                    if (code in 300..399) {
                        val location = conn.getHeaderField("Location")
                        conn.disconnect()
                        if (location.isNullOrBlank()) {
                            throw IllegalStateException("GitHub redirect missing Location header.")
                        }
                        if (++redirects > MAX_REDIRECTS) {
                            throw IllegalStateException("Too many redirects from GitHub API.")
                        }
                        val nextUrl = URL(currentUrl, location)
                        if (!nextUrl.protocol.equals("https", ignoreCase = true) ||
                            !nextUrl.host.equals("api.github.com", ignoreCase = true)
                        ) {
                            throw IllegalStateException("Blocked unexpected redirect host: ${nextUrl.host}")
                        }
                        currentUrl = nextUrl
                        continue
                    }

                    if (code == 404) {
                        conn.disconnect()
                        throw IllegalStateException(
                            "No public latest release found for ${ref.fullName}."
                        )
                    }

                    if (code == 403 || code == 429) {
                        val remaining = conn.getHeaderField("X-RateLimit-Remaining")
                        conn.disconnect()
                        if (remaining == "0" || code == 429) {
                            throw IllegalStateException(
                                "GitHub API rate limit reached. Try again later."
                            )
                        }
                        throw IllegalStateException("Access denied by GitHub API (HTTP $code).")
                    }

                    if (code !in 200..299) {
                        conn.disconnect()
                        throw IllegalStateException("GitHub API returned HTTP $code.")
                    }

                    connection = conn
                    break
                }

                val conn = connection ?: throw IllegalStateException("Failed to reach GitHub API.")
                val body = conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_RESPONSE_BYTES) {
                            throw IllegalStateException("GitHub release response is too large.")
                        }
                        out.write(buf, 0, read)
                    }
                    out.toString(Charsets.UTF_8.name())
                }

                parseLatestReleaseJson(ref, body)
            } finally {
                runCatching { connection?.disconnect() }
            }
        }

    fun parseLatestReleaseJson(ref: GitHubRepoRef, jsonBody: String): GitHubLatestRelease {
        val root = JSONObject(jsonBody)
        val tagName = root.optString("tag_name").trim()
        val releaseName = root.optString("name").trim().ifBlank { tagName }
        val publishedAt = root.optString("published_at").trim()
        val htmlUrl = root.optString("html_url").trim()
        val assetsJson = root.optJSONArray("assets")

        val assets = mutableListOf<GitHubReleaseAsset>()
        if (assetsJson != null) {
            for (i in 0 until assetsJson.length()) {
                val obj = assetsJson.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val downloadUrl = obj.optString("browser_download_url").trim()
                val size = obj.optLong("size", 0L).coerceAtLeast(0L)
                val contentType = obj.optString("content_type").trim().lowercase()
                if (name.isBlank() || !isAllowedGitHubDownloadUrl(downloadUrl)) continue
                val isApk = name.endsWith(".apk", ignoreCase = true) ||
                    contentType == "application/vnd.android.package-archive"
                val isZip = name.endsWith(".zip", ignoreCase = true) ||
                    contentType == "application/zip"
                if (isApk || isZip) {
                    assets.add(
                        GitHubReleaseAsset(
                            name = name,
                            downloadUrl = downloadUrl,
                            sizeBytes = size,
                            contentType = contentType
                        )
                    )
                }
            }
        }

        val sorted = sortAssetsForDevice(assets, Build.SUPPORTED_ABIS?.toList().orEmpty())
        return GitHubLatestRelease(
            owner = ref.owner,
            repo = ref.repo,
            tagName = tagName,
            releaseName = releaseName,
            publishedAt = publishedAt,
            htmlUrl = if (isAllowedGitHubDownloadUrl(htmlUrl)) htmlUrl else "",
            assets = sorted
        )
    }

    fun isAllowedGitHubDownloadUrl(rawUrl: String): Boolean {
        if (rawUrl.isBlank()) return false
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (!uri.rawUserInfo.isNullOrEmpty()) return false
        val host = uri.host?.lowercase().orEmpty()
        return host == "github.com" ||
            host == "www.github.com" ||
            host == "api.github.com" ||
            host == "objects.githubusercontent.com" ||
            host == "release-assets.githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    fun sortAssetsForDevice(
        assets: List<GitHubReleaseAsset>,
        supportedAbis: List<String>
    ): List<GitHubReleaseAsset> {
        val normalizedAbis = supportedAbis.map { it.lowercase() }
        return assets.sortedByDescending { asset ->
            scoreAsset(asset, normalizedAbis)
        }
    }

    fun choosePreferredAsset(
        release: GitHubLatestRelease,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): GitHubReleaseAsset? = sortAssetsForDevice(release.assets, supportedAbis).firstOrNull()

    private fun scoreAsset(asset: GitHubReleaseAsset, normalizedAbis: List<String>): Int {
        val lower = asset.name.lowercase()
        var score = 0
        if (asset.isApk) score += 1000
        else if (asset.isZip) score += 200

        if (lower.contains("universal") || lower.contains("fat") || lower.contains("all-abi")) {
            score += 250
        }

        val matchingAbiIndex = normalizedAbis.indexOfFirst { abi -> lower.contains(abi) }
        val mentionsKnownAbi = KNOWN_ABIS.any { abi -> lower.contains(abi) }
        when {
            matchingAbiIndex == 0 -> score += 300
            matchingAbiIndex > 0 -> score += (200 - matchingAbiIndex * 20).coerceAtLeast(100)
            !mentionsKnownAbi -> score += 180
            else -> score -= 200
        }

        if (lower.contains("release")) score += 40
        if (lower.contains("debug")) score -= 40
        if (lower.contains("unsigned")) score += 10
        return score
    }
}
