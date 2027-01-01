package nawv.data.model

data class GitHubRepoRef(
    val owner: String,
    val repo: String
) {
    val fullName: String get() = "$owner/$repo"
    val storageKey: String get() = "${owner.lowercase()}/${repo.lowercase()}"

    companion object {
        private val OWNER_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")
        private val REPO_REGEX = Regex("^[A-Za-z0-9._-]{1,100}$")

        fun isValidOwner(raw: String): Boolean = OWNER_REGEX.matches(raw.trim())

        fun isValidRepo(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed == "." || trimmed == "..") return false
            return REPO_REGEX.matches(trimmed)
        }

        fun create(rawOwner: String, rawRepo: String): GitHubRepoRef? {
            val owner = rawOwner.trim().removePrefix("@")
            val repo = rawRepo.trim().removeSuffix(".git").removeSuffix("/")
            if (!isValidOwner(owner) || !isValidRepo(repo)) return null
            return GitHubRepoRef(owner = owner, repo = repo)
        }

        /**
         * Parses user input like "owner/repo", "https://github.com/owner/repo",
         * or "https://github.com/owner/repo/releases/latest" into a validated [GitHubRepoRef].
         */
        fun parseFromText(raw: String): GitHubRepoRef? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val withoutScheme = when {
                trimmed.startsWith("https://github.com/", ignoreCase = true) ->
                    trimmed.substring("https://github.com/".length)
                trimmed.startsWith("https://www.github.com/", ignoreCase = true) ->
                    trimmed.substring("https://www.github.com/".length)
                trimmed.startsWith("http://github.com/", ignoreCase = true) ->
                    trimmed.substring("http://github.com/".length)
                trimmed.startsWith("http://www.github.com/", ignoreCase = true) ->
                    trimmed.substring("http://www.github.com/".length)
                trimmed.startsWith("github.com/", ignoreCase = true) ->
                    trimmed.substring("github.com/".length)
                trimmed.startsWith("www.github.com/", ignoreCase = true) ->
                    trimmed.substring("www.github.com/".length)
                else -> trimmed
            }
            val cleaned = withoutScheme
                .substringBefore('?')
                .substringBefore('#')
                .trim('/')
            val segments = cleaned.split('/').filter { it.isNotEmpty() }
            if (segments.size < 2) return null
            return create(segments[0], segments[1])
        }

        /**
         * Strictly parses only explicit GitHub URLs (e.g. https://github.com/owner/repo or
         * https://github.com/owner/repo/releases/download/v1.0/app.apk), returning null for
         * non-GitHub hosts or bare text.
         */
        fun parseFromGitHubUrl(raw: String): GitHubRepoRef? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase()
            val isGitHub = lower.startsWith("https://github.com/") ||
                lower.startsWith("https://www.github.com/") ||
                lower.startsWith("http://github.com/") ||
                lower.startsWith("http://www.github.com/")
            if (!isGitHub) return null
            val ref = parseFromText(trimmed) ?: return null
            val reservedOwners = setOf(
                "settings", "notifications", "explore", "marketplace",
                "topics", "collections", "events", "sponsors", "login",
                "join", "features", "enterprise", "pricing", "search",
                "issues", "pulls", "orgs", "users", "about"
            )
            if (ref.owner.lowercase() in reservedOwners) return null
            return ref
        }
    }
}

enum class GitHubPatTokenType(
    val label: String,
    val createUrl: String,
    val summary: String,
    val expirationHint: String
) {
    FINE_GRAINED(
        label = "Fine-grained",
        createUrl = "https://github.com/settings/personal-access-tokens/new?name=nawv-apk-updater&description=Track+releases+and+CI+artifacts+in+nawv&expires_in=365&contents=read&actions=read",
        summary = "Prefilled: 1 year · Contents & Actions (Read-only)",
        expirationHint = "Prefilled to 1 year. Keep a long expiration (or extend to max) before clicking Generate token."
    ),
    CLASSIC(
        label = "Classic",
        createUrl = "https://github.com/settings/tokens/new?description=nawv-apk-updater&scopes=repo",
        summary = "Prefilled scope: repo (releases & CI artifacts)",
        expirationHint = "GitHub can't prefill classic expiration — pick No expiration or 1 year before clicking Generate token."
    )
}

data class GitHubRateLimitInfo(
    val limit: Int = 60,
    val remaining: Int = 60,
    val resetAtIso: String = "",
    val usedGraphQl: Boolean = false
)

data class GitHubAccountInfo(
    val username: String,
    val displayName: String = "",
    val rateLimit: GitHubRateLimitInfo? = null
)

data class GitHubReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val contentType: String,
    val apiUrl: String = ""
) {
    val isApk: Boolean get() = name.endsWith(".apk", ignoreCase = true)
    val isZip: Boolean get() = name.endsWith(".zip", ignoreCase = true)
}

data class GitHubLatestRelease(
    val owner: String,
    val repo: String,
    val tagName: String,
    val releaseName: String,
    val publishedAt: String,
    val htmlUrl: String,
    val assets: List<GitHubReleaseAsset>,
    val isPrivate: Boolean = false
) {
    val fullName: String get() = "$owner/$repo"
}

data class GitHubActionsUrlTarget(
    val owner: String,
    val repo: String,
    val workflowRunId: Long? = null,
    val artifactId: Long? = null,
    val isApiZipUrl: Boolean = false
) {
    val repoRef: GitHubRepoRef get() = GitHubRepoRef(owner = owner, repo = repo)
    val apiArtifactZipUrl: String?
        get() = artifactId?.let {
            "https://api.github.com/repos/$owner/$repo/actions/artifacts/$it/zip"
        }

    companion object {
        private val WEB_ARTIFACT_REGEX = Regex(
            """^https?://(?:www\.)?github\.com/([^/?#]+)/([^/?#]+)/actions/runs/(\d+)/artifacts/(\d+)(?:[/?#].*)?$""",
            RegexOption.IGNORE_CASE
        )
        private val WEB_RUN_REGEX = Regex(
            """^https?://(?:www\.)?github\.com/([^/?#]+)/([^/?#]+)/actions/runs/(\d+)(?:[/?#].*)?$""",
            RegexOption.IGNORE_CASE
        )
        private val WEB_ACTIONS_TAB_REGEX = Regex(
            """^https?://(?:www\.)?github\.com/([^/?#]+)/([^/?#]+)/actions/?(?:[?#].*)?$""",
            RegexOption.IGNORE_CASE
        )
        private val API_ARTIFACT_ZIP_REGEX = Regex(
            """^https://api\.github\.com/repos/([^/?#]+)/([^/?#]+)/actions/artifacts/(\d+)/zip(?:[?#].*)?$""",
            RegexOption.IGNORE_CASE
        )

        fun parse(raw: String): GitHubActionsUrlTarget? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            API_ARTIFACT_ZIP_REGEX.matchEntire(trimmed)?.let { m ->
                val ref = GitHubRepoRef.create(m.groupValues[1], m.groupValues[2]) ?: return null
                val artifactId = m.groupValues[3].toLongOrNull()?.takeIf { it > 0L } ?: return null
                return GitHubActionsUrlTarget(
                    owner = ref.owner,
                    repo = ref.repo,
                    artifactId = artifactId,
                    isApiZipUrl = true
                )
            }
            WEB_ARTIFACT_REGEX.matchEntire(trimmed)?.let { m ->
                val ref = GitHubRepoRef.create(m.groupValues[1], m.groupValues[2]) ?: return null
                val runId = m.groupValues[3].toLongOrNull()?.takeIf { it > 0L }
                val artifactId = m.groupValues[4].toLongOrNull()?.takeIf { it > 0L } ?: return null
                return GitHubActionsUrlTarget(
                    owner = ref.owner,
                    repo = ref.repo,
                    workflowRunId = runId,
                    artifactId = artifactId
                )
            }
            WEB_RUN_REGEX.matchEntire(trimmed)?.let { m ->
                val ref = GitHubRepoRef.create(m.groupValues[1], m.groupValues[2]) ?: return null
                val runId = m.groupValues[3].toLongOrNull()?.takeIf { it > 0L } ?: return null
                return GitHubActionsUrlTarget(
                    owner = ref.owner,
                    repo = ref.repo,
                    workflowRunId = runId
                )
            }
            WEB_ACTIONS_TAB_REGEX.matchEntire(trimmed)?.let { m ->
                val ref = GitHubRepoRef.create(m.groupValues[1], m.groupValues[2]) ?: return null
                return GitHubActionsUrlTarget(owner = ref.owner, repo = ref.repo)
            }
            return null
        }
    }
}

data class GitHubArtifact(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val archiveDownloadUrl: String,
    val expired: Boolean = false,
    val createdAt: String = "",
    val expiresAt: String = "",
    val workflowRunId: Long? = null,
    val headBranch: String = "",
    val headSha: String = "",
    val owner: String = "",
    val repo: String = ""
) {
    val shortSha: String get() = headSha.take(7)
    val displayZipName: String
        get() = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"
}

data class GitHubArtifactsResult(
    val owner: String,
    val repo: String,
    val artifacts: List<GitHubArtifact>,
    val workflowRunId: Long? = null
) {
    val fullName: String get() = "$owner/$repo"
}

enum class ReleaseAssetCompatibility {
    UNKNOWN,
    SPLIT_ABI,
    UNIVERSAL,
    UNTAGGED,
    UNSUPPORTED,
    NO_ASSETS;

    companion object {
        fun fromName(raw: String?): ReleaseAssetCompatibility {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: UNKNOWN
        }
    }
}

data class SavedGitHubRepo(
    val owner: String,
    val repo: String,
    val lastTagName: String = "",
    val lastAssetName: String = "",
    val lastAssetSizeBytes: Long = 0L,
    val lastPublishedAt: String = "",
    val addedAtMillis: Long = 0L,
    val lastCheckedAtMillis: Long = 0L,
    val downloadedTagName: String = "",
    val lastAssetMatchKind: ReleaseAssetCompatibility = ReleaseAssetCompatibility.UNKNOWN,
    val lastAssetAbi: String = "",
    val lastReleaseAssetCount: Int = 0,
    val lastAssetHint: String = "",
    val isPrivate: Boolean = false,
    val lastNotifiedTagName: String = ""
) {
    val fullName: String get() = "$owner/$repo"
    val storageKey: String get() = "${owner.lowercase()}/${repo.lowercase()}"
    val hasUpdateAvailable: Boolean
        get() = downloadedTagName.isNotBlank() &&
            lastTagName.isNotBlank() &&
            !downloadedTagName.equals(lastTagName, ignoreCase = true)
    val isUpToDate: Boolean
        get() = downloadedTagName.isNotBlank() &&
            lastTagName.isNotBlank() &&
            downloadedTagName.equals(lastTagName, ignoreCase = true)
    val isAssetUnsupported: Boolean
        get() = lastTagName.isNotBlank() &&
            (lastAssetMatchKind == ReleaseAssetCompatibility.UNSUPPORTED ||
                lastAssetMatchKind == ReleaseAssetCompatibility.NO_ASSETS)
    val canPickAssetsManually: Boolean
        get() = lastAssetMatchKind != ReleaseAssetCompatibility.NO_ASSETS

    fun encode(): String {
        // Tab-delimited, sanitized so values cannot inject separators or newlines.
        fun clean(v: String): String = v.replace(Regex("[\t\r\n]+"), " ").trim()
        return listOf(
            clean(owner),
            clean(repo),
            clean(lastTagName),
            clean(lastAssetName),
            lastAssetSizeBytes.coerceAtLeast(0L).toString(),
            clean(lastPublishedAt),
            addedAtMillis.coerceAtLeast(0L).toString(),
            lastCheckedAtMillis.coerceAtLeast(0L).toString(),
            clean(downloadedTagName),
            lastAssetMatchKind.name,
            clean(lastAssetAbi),
            lastReleaseAssetCount.coerceAtLeast(0).toString(),
            clean(lastAssetHint),
            if (isPrivate) "1" else "0",
            clean(lastNotifiedTagName)
        ).joinToString("\t")
    }

    companion object {
        fun defaultNawv(addedAtMillis: Long = 0L): SavedGitHubRepo = SavedGitHubRepo(
            owner = NawvConfig.DEFAULT_GITHUB_OWNER,
            repo = NawvConfig.DEFAULT_GITHUB_REPO,
            addedAtMillis = addedAtMillis
        )

        fun debugSeedRepos(nowMillis: Long = System.currentTimeMillis()): List<SavedGitHubRepo> {
            val hour = 3_600_000L
            val day = 24L * hour
            return listOf(
                SavedGitHubRepo(
                    owner = NawvConfig.DEFAULT_GITHUB_OWNER,
                    repo = NawvConfig.DEFAULT_GITHUB_REPO,
                    lastTagName = "v1.4.0",
                    lastAssetName = "nawv-arm64-v8a.apk",
                    lastAssetSizeBytes = 14_820_000L,
                    lastPublishedAt = formatIsoUtc(nowMillis - 2 * hour),
                    addedAtMillis = nowMillis - 30 * day,
                    lastCheckedAtMillis = nowMillis - 12 * 60_000L,
                    downloadedTagName = "v1.3.2",
                    lastAssetMatchKind = ReleaseAssetCompatibility.SPLIT_ABI,
                    lastAssetAbi = "arm64-v8a",
                    lastReleaseAssetCount = 5
                ),
                SavedGitHubRepo(
                    owner = "ImranR98",
                    repo = "Obtainium",
                    lastTagName = "v1.1.40",
                    lastAssetName = "app-release.apk",
                    lastAssetSizeBytes = 24_900_000L,
                    lastPublishedAt = formatIsoUtc(nowMillis - 6 * hour),
                    addedAtMillis = nowMillis - 21 * day,
                    lastCheckedAtMillis = nowMillis - 35 * 60_000L,
                    downloadedTagName = "v1.1.38",
                    lastAssetMatchKind = ReleaseAssetCompatibility.UNTAGGED,
                    lastAssetAbi = "",
                    lastReleaseAssetCount = 2
                ),
                SavedGitHubRepo(
                    owner = "ReVanced",
                    repo = "revanced-manager",
                    lastTagName = "v1.23.1",
                    lastAssetName = "revanced-manager-v1.23.1.apk",
                    lastAssetSizeBytes = 32_400_000L,
                    lastPublishedAt = formatIsoUtc(nowMillis - 5 * day),
                    addedAtMillis = nowMillis - 14 * day,
                    lastCheckedAtMillis = nowMillis - 2 * hour,
                    downloadedTagName = "v1.23.1",
                    lastAssetMatchKind = ReleaseAssetCompatibility.UNTAGGED,
                    lastAssetAbi = "",
                    lastReleaseAssetCount = 1
                ),
                SavedGitHubRepo(
                    owner = "localsend",
                    repo = "localsend",
                    lastTagName = "v1.16.1",
                    lastAssetName = "LocalSend-1.16.1-android-arm64.apk",
                    lastAssetSizeBytes = 19_450_000L,
                    lastPublishedAt = formatIsoUtc(nowMillis - 1 * day),
                    addedAtMillis = nowMillis - 10 * day,
                    lastCheckedAtMillis = nowMillis - 48 * 60_000L,
                    downloadedTagName = "",
                    lastAssetMatchKind = ReleaseAssetCompatibility.SPLIT_ABI,
                    lastAssetAbi = "arm64-v8a",
                    lastReleaseAssetCount = 4
                ),
                SavedGitHubRepo(
                    owner = "termux",
                    repo = "termux-app",
                    lastTagName = "v0.118.1",
                    lastAssetName = "termux-app_v0.118.1+github-arm64.apk",
                    lastAssetSizeBytes = 101_200_000L,
                    lastPublishedAt = formatIsoUtc(nowMillis - 12 * day),
                    addedAtMillis = nowMillis - 8 * day,
                    lastCheckedAtMillis = nowMillis - 4 * hour,
                    downloadedTagName = "v0.118.1",
                    lastAssetMatchKind = ReleaseAssetCompatibility.SPLIT_ABI,
                    lastAssetAbi = "arm64-v8a",
                    lastReleaseAssetCount = 4
                ),
                SavedGitHubRepo(
                    owner = "GrapheneOS",
                    repo = "Apps",
                    lastTagName = "",
                    lastAssetName = "",
                    lastAssetSizeBytes = 0L,
                    lastPublishedAt = "",
                    addedAtMillis = nowMillis - 3 * day,
                    lastCheckedAtMillis = 0L,
                    downloadedTagName = ""
                )
            )
        }

        private fun formatIsoUtc(epochMillis: Long): String {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return fmt.format(java.util.Date(epochMillis))
        }

        fun decode(raw: String): SavedGitHubRepo? {
            val parts = raw.split('\t')
            if (parts.size < 2) return null
            val ref = GitHubRepoRef.create(parts[0], parts[1]) ?: return null
            return SavedGitHubRepo(
                owner = ref.owner,
                repo = ref.repo,
                lastTagName = parts.getOrNull(2).orEmpty(),
                lastAssetName = parts.getOrNull(3).orEmpty(),
                lastAssetSizeBytes = parts.getOrNull(4)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                lastPublishedAt = parts.getOrNull(5).orEmpty(),
                addedAtMillis = parts.getOrNull(6)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                lastCheckedAtMillis = parts.getOrNull(7)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                downloadedTagName = parts.getOrNull(8).orEmpty(),
                lastAssetMatchKind = ReleaseAssetCompatibility.fromName(parts.getOrNull(9)),
                lastAssetAbi = parts.getOrNull(10).orEmpty(),
                lastReleaseAssetCount = parts.getOrNull(11)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                lastAssetHint = parts.getOrNull(12).orEmpty(),
                isPrivate = parts.getOrNull(13)?.let { it == "1" || it.equals("true", ignoreCase = true) } ?: false,
                lastNotifiedTagName = parts.getOrNull(14).orEmpty()
            )
        }
    }
}
