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
import nawv.data.model.GitHubAccountInfo
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubRateLimitInfo
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.ReleaseAssetCompatibility
import org.json.JSONObject

enum class AssetAbiCategory {
    SPLIT_ABI_MATCH,
    UNIVERSAL_EXPLICIT,
    UNTAGGED,
    INCOMPATIBLE_ABI
}

data class GitHubAssetClassification(
    val asset: GitHubReleaseAsset,
    val category: AssetAbiCategory,
    val detectedAbis: Set<String>,
    val matchedAbi: String = "",
    val matchedAbiIndex: Int = Int.MAX_VALUE
) {
    val isSupported: Boolean
        get() = category != AssetAbiCategory.INCOMPATIBLE_ABI

    val abiBadgeLabel: String
        get() = when (category) {
            AssetAbiCategory.SPLIT_ABI_MATCH -> matchedAbi.ifBlank { detectedAbis.firstOrNull().orEmpty() }
            AssetAbiCategory.UNIVERSAL_EXPLICIT -> "Universal"
            AssetAbiCategory.UNTAGGED -> ""
            AssetAbiCategory.INCOMPATIBLE_ABI -> detectedAbis.joinToString(" / ")
        }
}

data class GitHubAssetResolution(
    val preferredAsset: GitHubReleaseAsset?,
    val matchKind: ReleaseAssetCompatibility,
    val matchedAbi: String = "",
    val usedUniversalFallback: Boolean = false,
    val hintMessage: String = ""
) {
    val isSupported: Boolean
        get() = preferredAsset != null &&
            (matchKind == ReleaseAssetCompatibility.SPLIT_ABI ||
                matchKind == ReleaseAssetCompatibility.UNIVERSAL ||
                matchKind == ReleaseAssetCompatibility.UNTAGGED)
}

data class GitHubImportUiState(
    val isFetchingRelease: Boolean = false,
    val isCheckingTrackedRepos: Boolean = false,
    val checkingRepoKey: String? = null,
    val activeRepoKey: String? = null,
    val latestRelease: GitHubLatestRelease? = null,
    val latestResolution: GitHubAssetResolution? = null,
    val deviceAbis: List<String> = emptyList(),
    val errorMessage: String? = null
)

data class GitHubGraphQlBatchResult(
    val releasesByKey: Map<String, GitHubLatestRelease?>,
    val account: GitHubAccountInfo?,
    val rateLimit: GitHubRateLimitInfo?
)

object GitHubReleaseClient {
    private const val API_BASE = "https://api.github.com"
    private const val GRAPHQL_ENDPOINT = "$API_BASE/graphql"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_GRAPHQL_REPOS_PER_REQUEST = 25

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

    suspend fun fetchAuthenticatedUser(token: String): GitHubAccountInfo =
        withContext(Dispatchers.IO) {
            val cleanToken = token.trim()
            require(cleanToken.isNotEmpty()) { "Enter a valid GitHub Personal Access Token." }

            val query = """
                query {
                  viewer {
                    login
                    name
                  }
                  rateLimit {
                    limit
                    remaining
                    resetAt
                  }
                }
            """.trimIndent()

            val body = executeGraphQlRequest(query = query, variables = null, token = cleanToken)
            val root = JSONObject(body)
            val data = root.optJSONObject("data")
            val viewer = data?.optJSONObject("viewer")
            val login = viewer?.optString("login")?.trim().orEmpty()
            if (login.isBlank()) {
                val errMsg = root.optJSONArray("errors")
                    ?.optJSONObject(0)
                    ?.optString("message")
                    ?.takeIf { it.isNotBlank() }
                throw IllegalStateException(
                    errMsg ?: "Could not verify GitHub token. Check token permissions."
                )
            }
            val displayName = viewer?.optString("name")?.trim()
                ?.takeUnless { it.equals("null", ignoreCase = true) }
                .orEmpty()
            val rateLimit = parseRateLimitJson(data?.optJSONObject("rateLimit"), usedGraphQl = true)
            GitHubAccountInfo(
                username = login,
                displayName = displayName,
                rateLimit = rateLimit
            )
        }

    /**
     * Fetches the latest release (including private repositories) for all [refs] using
     * batched GitHub GraphQL queries (up to 25 repos per request) instead of 1 REST call per repo.
     */
    suspend fun fetchLatestReleasesGraphQl(
        refs: List<GitHubRepoRef>,
        token: String,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): GitHubGraphQlBatchResult = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        require(cleanToken.isNotEmpty()) { "GitHub token is required for GraphQL queries." }
        val uniqueRefs = refs.distinctBy { it.storageKey }
        if (uniqueRefs.isEmpty()) {
            val account = runCatching { fetchAuthenticatedUser(cleanToken) }.getOrNull()
            return@withContext GitHubGraphQlBatchResult(
                releasesByKey = emptyMap(),
                account = account,
                rateLimit = account?.rateLimit
            )
        }

        val allReleases = LinkedHashMap<String, GitHubLatestRelease?>()
        var latestAccount: GitHubAccountInfo? = null
        var latestRateLimit: GitHubRateLimitInfo? = null

        for (chunk in uniqueRefs.chunked(MAX_GRAPHQL_REPOS_PER_REQUEST)) {
            currentCoroutineContext().ensureActive()
            val (query, variables) = buildBatchReleaseGraphQlQuery(chunk)
            val body = executeGraphQlRequest(query = query, variables = variables, token = cleanToken)
            val parsed = parseBatchReleaseGraphQlJson(
                refs = chunk,
                jsonBody = body,
                supportedAbis = supportedAbis
            )
            allReleases.putAll(parsed.releasesByKey)
            if (parsed.account != null) latestAccount = parsed.account
            if (parsed.rateLimit != null) latestRateLimit = parsed.rateLimit
        }

        GitHubGraphQlBatchResult(
            releasesByKey = allReleases,
            account = latestAccount,
            rateLimit = latestRateLimit
        )
    }

    fun buildBatchReleaseGraphQlQuery(refs: List<GitHubRepoRef>): Pair<String, JSONObject> {
        val varDefs = StringBuilder()
        val repoFields = StringBuilder()
        val variables = JSONObject()

        refs.forEachIndexed { index, ref ->
            if (index > 0) varDefs.append(", ")
            varDefs.append("\$o$index: String!, \$n$index: String!")
            variables.put("o$index", ref.owner)
            variables.put("n$index", ref.repo)
            repoFields.append(
                """
                  r$index: repository(owner: ${'$'}o$index, name: ${'$'}n$index) {
                    name
                    owner { login }
                    isPrivate
                    latestRelease {
                      tagName
                      name
                      publishedAt
                      url
                      releaseAssets(first: 25) {
                        nodes {
                          name
                          downloadUrl
                          size
                          contentType
                        }
                      }
                    }
                  }
                """.trimIndent()
            ).append('\n')
        }

        val query = buildString {
            append("query(")
            append(varDefs)
            append(") {\n")
            append("  viewer { login name }\n")
            append("  rateLimit { limit remaining resetAt }\n")
            append(repoFields)
            append("}")
        }
        return query to variables
    }

    fun parseBatchReleaseGraphQlJson(
        refs: List<GitHubRepoRef>,
        jsonBody: String,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): GitHubGraphQlBatchResult {
        val root = JSONObject(jsonBody)
        val data = root.optJSONObject("data")
        val rateLimit = parseRateLimitJson(data?.optJSONObject("rateLimit"), usedGraphQl = true)
        val viewer = data?.optJSONObject("viewer")
        val account = viewer?.optString("login")?.trim()?.takeIf { it.isNotEmpty() }?.let { login ->
            val displayName = viewer.optString("name").trim()
                .takeUnless { it.equals("null", ignoreCase = true) }
                .orEmpty()
            GitHubAccountInfo(
                username = login,
                displayName = displayName,
                rateLimit = rateLimit
            )
        }

        val releasesByKey = LinkedHashMap<String, GitHubLatestRelease?>()
        if (data != null) {
            refs.forEachIndexed { index, ref ->
                val repoObj = data.optJSONObject("r$index")
                if (repoObj == null) {
                    releasesByKey[ref.storageKey] = null
                    return@forEachIndexed
                }
                val isPrivate = repoObj.optBoolean("isPrivate", false)
                val ownerLogin = repoObj.optJSONObject("owner")?.optString("login")?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: ref.owner
                val repoName = repoObj.optString("name").trim().ifBlank { ref.repo }
                val latest = repoObj.optJSONObject("latestRelease")
                if (latest == null) {
                    releasesByKey[ref.storageKey] = null
                    return@forEachIndexed
                }
                val tagName = latest.optString("tagName").trim()
                val releaseName = latest.optString("name").trim()
                    .takeUnless { it.equals("null", ignoreCase = true) }
                    .orEmpty()
                    .ifBlank { tagName }
                val publishedAt = latest.optString("publishedAt").trim()
                    .takeUnless { it.equals("null", ignoreCase = true) }
                    .orEmpty()
                val htmlUrl = latest.optString("url").trim()
                val nodes = latest.optJSONObject("releaseAssets")?.optJSONArray("nodes")

                val assets = mutableListOf<GitHubReleaseAsset>()
                if (nodes != null) {
                    for (i in 0 until nodes.length()) {
                        val obj = nodes.optJSONObject(i) ?: continue
                        val name = obj.optString("name").trim()
                        val downloadUrl = obj.optString("downloadUrl").trim()
                        val size = obj.optLong("size", 0L).coerceAtLeast(0L)
                        val contentType = obj.optString("contentType").trim().lowercase()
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
                val sorted = sortAssetsForDevice(assets, supportedAbis)
                releasesByKey[ref.storageKey] = GitHubLatestRelease(
                    owner = ownerLogin,
                    repo = repoName,
                    tagName = tagName,
                    releaseName = releaseName,
                    publishedAt = publishedAt,
                    htmlUrl = if (isAllowedGitHubDownloadUrl(htmlUrl)) htmlUrl else "",
                    assets = sorted,
                    isPrivate = isPrivate
                )
            }
        }
        return GitHubGraphQlBatchResult(
            releasesByKey = releasesByKey,
            account = account,
            rateLimit = rateLimit
        )
    }

    private fun parseRateLimitJson(
        obj: JSONObject?,
        usedGraphQl: Boolean
    ): GitHubRateLimitInfo? {
        if (obj == null) return null
        val limit = obj.optInt("limit", -1)
        val remaining = obj.optInt("remaining", -1)
        if (limit < 0 && remaining < 0) return null
        return GitHubRateLimitInfo(
            limit = limit.coerceAtLeast(0),
            remaining = remaining.coerceAtLeast(0),
            resetAtIso = obj.optString("resetAt").trim(),
            usedGraphQl = usedGraphQl
        )
    }

    private suspend fun executeGraphQlRequest(
        query: String,
        variables: JSONObject?,
        token: String
    ): String {
        val payload = JSONObject().apply {
            put("query", query)
            if (variables != null) put("variables", variables)
        }.toString().toByteArray(Charsets.UTF_8)

        var connection: HttpURLConnection? = null
        try {
            val conn = (URL(GRAPHQL_ENDPOINT).openConnection() as? HttpURLConnection)
                ?: throw IllegalStateException("Unsupported connection type.")
            connection = conn
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            conn.setRequestProperty("User-Agent", "nawv-android-installer/1.0")
            conn.outputStream.use { out -> out.write(payload) }

            val code = conn.responseCode
            if (code == 401) {
                throw IllegalStateException("GitHub token rejected (HTTP 401). Check or renew your PAT.")
            }
            if (code == 403 || code == 429) {
                val remaining = conn.getHeaderField("X-RateLimit-Remaining")
                if (remaining == "0" || code == 429) {
                    throw IllegalStateException("GitHub GraphQL rate limit reached. Try again later.")
                }
                throw IllegalStateException("Access denied by GitHub GraphQL API (HTTP $code).")
            }
            if (code !in 200..299) {
                throw IllegalStateException("GitHub GraphQL API returned HTTP $code.")
            }

            return readBoundedBody(conn)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    suspend fun fetchLatestRelease(
        ref: GitHubRepoRef,
        authToken: String? = null
    ): GitHubLatestRelease =
        withContext(Dispatchers.IO) {
            val cleanToken = authToken?.trim()?.takeIf { it.isNotEmpty() }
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
                    if (cleanToken != null &&
                        currentUrl.host.equals("api.github.com", ignoreCase = true)
                    ) {
                        conn.setRequestProperty("Authorization", "Bearer $cleanToken")
                    }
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

                    if (code == 401) {
                        conn.disconnect()
                        throw IllegalStateException(
                            "GitHub token rejected (HTTP 401). Update or disconnect your PAT in Settings."
                        )
                    }

                    if (code == 404) {
                        conn.disconnect()
                        val hint = if (cleanToken == null) {
                            "No public latest release found for ${ref.fullName}. Connect a GitHub PAT in Settings if this is a private repo."
                        } else {
                            "No latest release found for ${ref.fullName} (or token lacks Contents read access)."
                        }
                        throw IllegalStateException(hint)
                    }

                    if (code == 403 || code == 429) {
                        val remaining = conn.getHeaderField("X-RateLimit-Remaining")
                        conn.disconnect()
                        if (remaining == "0" || code == 429) {
                            val limitMsg = if (cleanToken == null) {
                                "GitHub API rate limit reached (60 req/hr per IP). Connect a PAT to use GraphQL (5,000 req/hr)."
                            } else {
                                "GitHub API rate limit reached. Try again later."
                            }
                            throw IllegalStateException(limitMsg)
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
                val body = readBoundedBody(conn)
                val parsed = parseLatestReleaseJson(ref, body)
                if (cleanToken != null && !parsed.isPrivate) {
                    val repoIsPrivate = runCatching {
                        fetchRepoPrivacy(ref, cleanToken)
                    }.getOrDefault(false)
                    if (repoIsPrivate) parsed.copy(isPrivate = true) else parsed
                } else {
                    parsed
                }
            } finally {
                runCatching { connection?.disconnect() }
            }
        }

    private suspend fun fetchRepoPrivacy(ref: GitHubRepoRef, token: String): Boolean {
        val encodedOwner = URLEncoder.encode(ref.owner, "UTF-8")
        val encodedRepo = URLEncoder.encode(ref.repo, "UTF-8")
        val endpoint = "$API_BASE/repos/$encodedOwner/$encodedRepo"
        var connection: HttpURLConnection? = null
        return try {
            val conn = (URL(endpoint).openConnection() as? HttpURLConnection) ?: return false
            connection = conn
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            conn.setRequestProperty("User-Agent", "nawv-android-installer/1.0")
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (conn.responseCode !in 200..299) return false
            val body = readBoundedBody(conn)
            JSONObject(body).optBoolean("private", false)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private suspend fun readBoundedBody(conn: HttpURLConnection): String =
        conn.inputStream.use { input ->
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

    fun parseLatestReleaseJson(
        ref: GitHubRepoRef,
        jsonBody: String,
        isPrivate: Boolean = false
    ): GitHubLatestRelease {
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
                val apiUrl = obj.optString("url").trim()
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
                            contentType = contentType,
                            apiUrl = if (isAllowedGitHubDownloadUrl(apiUrl)) apiUrl else ""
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
            assets = sorted,
            isPrivate = isPrivate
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

    fun normalizeDeviceAbis(supportedAbis: List<String>): List<String> =
        supportedAbis.mapNotNull { raw ->
            when (val lower = raw.trim().lowercase()) {
                "arm64-v8a", "arm64", "aarch64" -> "arm64-v8a"
                "armeabi-v7a", "armeabi", "armv7a", "armv7" -> "armeabi-v7a"
                "x86_64", "x86-64", "amd64" -> "x86_64"
                "x86", "i686", "i386" -> "x86"
                "" -> null
                else -> lower
            }
        }.distinct()

    fun detectAssetAbis(assetName: String): Set<String> {
        val tokens = assetName.lowercase()
            .split(NON_ALNUM_REGEX)
            .filter { it.isNotEmpty() }
        val tokenSet = tokens.toSet()
        val abis = linkedSetOf<String>()

        if ("arm64" in tokenSet ||
            "arm64v8a" in tokenSet ||
            "aarch64" in tokenSet ||
            "armv8" in tokenSet ||
            "armv8a" in tokenSet ||
            "armv8l" in tokenSet ||
            "v8a" in tokenSet ||
            hasAdjacentTokens(tokens, "arm", "64") ||
            hasAdjacentTokens(tokens, "arm", "v8a") ||
            hasAdjacentTokens(tokens, "arm", "v8")
        ) {
            abis.add("arm64-v8a")
        }

        if ("armeabi" in tokenSet ||
            "armeabiv7a" in tokenSet ||
            "armv7a" in tokenSet ||
            "armv7l" in tokenSet ||
            "armv7" in tokenSet ||
            "arm32" in tokenSet ||
            hasAdjacentTokens(tokens, "arm", "v7a") ||
            hasAdjacentTokens(tokens, "arm", "v7") ||
            ("v7a" in tokenSet && "arm64" !in tokenSet)
        ) {
            abis.add("armeabi-v7a")
        }

        if (hasAdjacentTokens(tokens, "x86", "64") ||
            "x8664" in tokenSet ||
            "amd64" in tokenSet ||
            "x64" in tokenSet
        ) {
            abis.add("x86_64")
        }

        val hasStandaloneX86 = tokens.indices.any { idx ->
            val tok = tokens[idx]
            tok == "i686" || tok == "i386" ||
                (tok == "x86" && tokens.getOrNull(idx + 1) != "64")
        }
        if (hasStandaloneX86) {
            abis.add("x86")
        }

        if ("arm" in tokenSet && "arm64-v8a" !in abis && "armeabi-v7a" !in abis) {
            abis.add("armeabi-v7a")
        }

        if ("mips64" in tokenSet) abis.add("mips64")
        else if ("mips" in tokenSet) abis.add("mips")
        if ("riscv64" in tokenSet) abis.add("riscv64")

        return abis
    }

    fun isExplicitUniversalAsset(assetName: String): Boolean {
        val tokens = assetName.lowercase()
            .split(NON_ALNUM_REGEX)
            .filter { it.isNotEmpty() }
        val tokenSet = tokens.toSet()
        return "universal" in tokenSet ||
            "fat" in tokenSet ||
            "allabi" in tokenSet ||
            "allarch" in tokenSet ||
            "multiabi" in tokenSet ||
            "noarch" in tokenSet ||
            hasAdjacentTokens(tokens, "all", "abi") ||
            hasAdjacentTokens(tokens, "all", "abis") ||
            hasAdjacentTokens(tokens, "all", "arch") ||
            hasAdjacentTokens(tokens, "multi", "abi") ||
            hasAdjacentTokens(tokens, "multi", "arch")
    }

    fun classifyAsset(
        asset: GitHubReleaseAsset,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): GitHubAssetClassification {
        val normalizedDeviceAbis = normalizeDeviceAbis(supportedAbis)
        val explicitUniversal = isExplicitUniversalAsset(asset.name)
        val detectedAbis = detectAssetAbis(asset.name)
        return when {
            explicitUniversal -> GitHubAssetClassification(
                asset = asset,
                category = AssetAbiCategory.UNIVERSAL_EXPLICIT,
                detectedAbis = detectedAbis
            )
            detectedAbis.isEmpty() -> GitHubAssetClassification(
                asset = asset,
                category = AssetAbiCategory.UNTAGGED,
                detectedAbis = emptySet()
            )
            else -> {
                val matchedIdx = normalizedDeviceAbis.indexOfFirst { it in detectedAbis }
                if (matchedIdx >= 0) {
                    GitHubAssetClassification(
                        asset = asset,
                        category = AssetAbiCategory.SPLIT_ABI_MATCH,
                        detectedAbis = detectedAbis,
                        matchedAbi = normalizedDeviceAbis[matchedIdx],
                        matchedAbiIndex = matchedIdx
                    )
                } else {
                    GitHubAssetClassification(
                        asset = asset,
                        category = AssetAbiCategory.INCOMPATIBLE_ABI,
                        detectedAbis = detectedAbis
                    )
                }
            }
        }
    }

    fun sortAssetsForDevice(
        assets: List<GitHubReleaseAsset>,
        supportedAbis: List<String>
    ): List<GitHubReleaseAsset> {
        val normalizedAbis = normalizeDeviceAbis(supportedAbis)
        return assets.sortedByDescending { asset ->
            scoreAsset(classifyAsset(asset, normalizedAbis))
        }
    }

    /**
     * Resolves the best compatible asset for this device:
     * 1. Matching split ABI variant (preferring APKs over ZIPs, ordered by device ABI priority).
     * 2. Universal fallback (explicitly universal first, then untagged APK/ZIP).
     * 3. Otherwise returns [ReleaseAssetCompatibility.UNSUPPORTED] with no preferred asset and a user hint.
     */
    fun resolvePreferredAsset(
        release: GitHubLatestRelease,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): GitHubAssetResolution {
        if (release.assets.isEmpty()) {
            return GitHubAssetResolution(
                preferredAsset = null,
                matchKind = ReleaseAssetCompatibility.NO_ASSETS,
                hintMessage = "No APK or ZIP files attached to this release."
            )
        }

        val normalizedDeviceAbis = normalizeDeviceAbis(supportedAbis)
        val classifications = release.assets.map { classifyAsset(it, normalizedDeviceAbis) }
        val apkPool = classifications.filter { it.asset.isApk }
        val candidatePool = if (apkPool.isNotEmpty()) apkPool else classifications
        val hasSplitVariants = candidatePool.any { it.detectedAbis.isNotEmpty() }

        // 1. Auto-detect split ABI variant matching device
        val splitMatch = candidatePool
            .filter { it.category == AssetAbiCategory.SPLIT_ABI_MATCH }
            .maxByOrNull { scoreAsset(it) }
        if (splitMatch != null) {
            return GitHubAssetResolution(
                preferredAsset = splitMatch.asset,
                matchKind = ReleaseAssetCompatibility.SPLIT_ABI,
                matchedAbi = splitMatch.matchedAbi
            )
        }

        // 2. Fallback to explicitly labeled universal asset
        val universalMatch = candidatePool
            .filter { it.category == AssetAbiCategory.UNIVERSAL_EXPLICIT }
            .maxByOrNull { scoreAsset(it) }
        if (universalMatch != null) {
            val primaryAbi = normalizedDeviceAbis.firstOrNull().orEmpty()
            val hint = if (hasSplitVariants && primaryAbi.isNotBlank()) {
                "No $primaryAbi split build found — using universal."
            } else {
                ""
            }
            return GitHubAssetResolution(
                preferredAsset = universalMatch.asset,
                matchKind = ReleaseAssetCompatibility.UNIVERSAL,
                matchedAbi = "universal",
                usedUniversalFallback = hasSplitVariants,
                hintMessage = hint
            )
        }

        // 3. Fallback to untagged asset WITHOUT assuming or labeling it universal
        val untaggedMatch = candidatePool
            .filter { it.category == AssetAbiCategory.UNTAGGED }
            .maxByOrNull { scoreAsset(it) }
        if (untaggedMatch != null) {
            val primaryAbi = normalizedDeviceAbis.firstOrNull().orEmpty()
            val hint = if (hasSplitVariants && primaryAbi.isNotBlank()) {
                "No $primaryAbi or universal build labeled — check Files if needed."
            } else {
                ""
            }
            return GitHubAssetResolution(
                preferredAsset = untaggedMatch.asset,
                matchKind = ReleaseAssetCompatibility.UNTAGGED,
                matchedAbi = "",
                usedUniversalFallback = false,
                hintMessage = hint
            )
        }

        // 3. Neither split ABI nor universal is available
        val primaryAbi = normalizedDeviceAbis.firstOrNull()
        val availableAbis = candidatePool
            .flatMap { it.detectedAbis }
            .distinct()
        val hint = buildString {
            if (primaryAbi != null) {
                append("No $primaryAbi or universal build")
            } else {
                append("No compatible or universal build")
            }
            if (availableAbis.isNotEmpty()) {
                append(" (available: ${availableAbis.joinToString(", ")})")
            }
            append(". Tap Files to pick manually.")
        }
        return GitHubAssetResolution(
            preferredAsset = null,
            matchKind = ReleaseAssetCompatibility.UNSUPPORTED,
            hintMessage = hint
        )
    }

    fun choosePreferredAsset(
        release: GitHubLatestRelease,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): GitHubReleaseAsset? = resolvePreferredAsset(release, supportedAbis).preferredAsset

    private fun hasAdjacentTokens(tokens: List<String>, first: String, second: String): Boolean {
        for (i in 0 until tokens.size - 1) {
            if (tokens[i] == first && tokens[i + 1] == second) return true
        }
        return false
    }

    private fun scoreAsset(classification: GitHubAssetClassification): Int {
        val asset = classification.asset
        val lower = asset.name.lowercase()
        var score = 0

        if (asset.isApk) score += 10_000
        else if (asset.isZip) score += 1_000

        score += when (classification.category) {
            AssetAbiCategory.SPLIT_ABI_MATCH ->
                (5_000 - classification.matchedAbiIndex * 100).coerceAtLeast(3_000)
            AssetAbiCategory.UNIVERSAL_EXPLICIT -> 2_500
            AssetAbiCategory.UNTAGGED -> 2_000
            AssetAbiCategory.INCOMPATIBLE_ABI -> 500
        }

        if (lower.contains("release")) score += 40
        if (lower.contains("debug")) score -= 40
        if (lower.contains("unsigned")) score += 10
        return score
    }
}
