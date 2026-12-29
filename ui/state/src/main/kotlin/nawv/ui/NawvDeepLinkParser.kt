package nawv.ui

import java.net.URI
import java.net.URLDecoder
import nawv.data.model.GitHubRepoRef
import nawv.data.model.NawvHomeTab

sealed interface NawvDeepLink {
    data class GitHubRepoLatest(val ref: GitHubRepoRef) : NawvDeepLink
    data class DownloadUrl(val url: String) : NawvDeepLink
    data class OpenTab(val tab: NawvHomeTab) : NawvDeepLink
    data class Invalid(val reason: String) : NawvDeepLink
}

object NawvDeepLinkParser {

    fun isNawvScheme(raw: String): Boolean =
        raw.trim().startsWith("nawv://", ignoreCase = true)

    fun parse(raw: String): NawvDeepLink {
        val trimmed = raw.trim()
        if (!isNawvScheme(trimmed)) {
            return NawvDeepLink.Invalid("Not a nawv:// URL.")
        }

        val afterScheme = trimmed.substring("nawv://".length)
        if (afterScheme.isBlank()) {
            return NawvDeepLink.OpenTab(NawvHomeTab.IMPORT)
        }

        // Support nawv://https://example.com/app.apk or nawv://http://...
        if (afterScheme.startsWith("https://", ignoreCase = true) ||
            afterScheme.startsWith("http://", ignoreCase = true)
        ) {
            return resolveRemoteOrGitHubUrl(afterScheme)
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return NawvDeepLink.Invalid("Malformed nawv:// URL.")

        val host = uri.host?.lowercase().orEmpty()
        val authorityFallback = if (host.isEmpty()) {
            uri.rawAuthority?.substringBefore(':')?.lowercase().orEmpty()
        } else {
            host
        }
        val pathSegments = uri.rawPath.orEmpty()
            .split('/')
            .filter { it.isNotBlank() }
            .map { decodeComponent(it) }
        val query = parseQuery(uri.rawQuery)

        return when (authorityFallback) {
            "github", "github.com", "repo" -> {
                val fromQuery = query["owner"]?.let { owner ->
                    query["repo"]?.let { repo -> GitHubRepoRef.create(owner, repo) }
                }
                val fromPath = if (pathSegments.size >= 2) {
                    GitHubRepoRef.create(pathSegments[0], pathSegments[1])
                } else {
                    query["repo"]?.let { GitHubRepoRef.parseFromText(it) }
                }
                val ref = fromQuery ?: fromPath
                if (ref != null) {
                    NawvDeepLink.GitHubRepoLatest(ref)
                } else {
                    NawvDeepLink.Invalid("Expected nawv://github/<owner>/<repo>.")
                }
            }

            "download", "install", "open" -> {
                val targetUrl = query["url"]?.trim().orEmpty()
                if (targetUrl.isEmpty()) {
                    NawvDeepLink.Invalid("Missing url parameter in nawv://$authorityFallback link.")
                } else {
                    resolveRemoteOrGitHubUrl(targetUrl)
                }
            }

            "import" -> {
                val targetUrl = query["url"]?.trim().orEmpty()
                val ownerParam = query["owner"]?.trim().orEmpty()
                val repoParam = query["repo"]?.trim().orEmpty()
                when {
                    ownerParam.isNotEmpty() && repoParam.isNotEmpty() -> {
                        val ref = GitHubRepoRef.create(ownerParam, repoParam)
                        if (ref != null) {
                            NawvDeepLink.GitHubRepoLatest(ref)
                        } else {
                            NawvDeepLink.Invalid("Invalid GitHub owner or repo name.")
                        }
                    }
                    targetUrl.isNotEmpty() -> resolveRemoteOrGitHubUrl(targetUrl)
                    pathSegments.size >= 2 -> {
                        val ref = GitHubRepoRef.create(pathSegments[0], pathSegments[1])
                        if (ref != null) {
                            NawvDeepLink.GitHubRepoLatest(ref)
                        } else {
                            NawvDeepLink.OpenTab(NawvHomeTab.IMPORT)
                        }
                    }
                    else -> NawvDeepLink.OpenTab(NawvHomeTab.IMPORT)
                }
            }

            "explore" -> NawvDeepLink.OpenTab(NawvHomeTab.EXPLORE)
            "installed" -> NawvDeepLink.OpenTab(NawvHomeTab.INSTALLED)
            "settings" -> NawvDeepLink.OpenTab(NawvHomeTab.SETTINGS)

            "" -> {
                if (pathSegments.size >= 2) {
                    val ref = GitHubRepoRef.create(pathSegments[0], pathSegments[1])
                    if (ref != null) {
                        NawvDeepLink.GitHubRepoLatest(ref)
                    } else {
                        NawvDeepLink.Invalid("Unrecognized nawv:// link.")
                    }
                } else {
                    NawvDeepLink.Invalid("Unrecognized nawv:// link.")
                }
            }

            else -> NawvDeepLink.Invalid("Unsupported nawv:// action: $authorityFallback")
        }
    }

    private fun resolveRemoteOrGitHubUrl(rawTarget: String): NawvDeepLink {
        val target = rawTarget.trim()
        val parsed = runCatching { URI(target) }.getOrNull()
            ?: return NawvDeepLink.Invalid("Invalid target URL inside nawv:// link.")
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return NawvDeepLink.Invalid("Only http:// and https:// targets are allowed in nawv:// links.")
        }
        val targetHost = parsed.host?.lowercase().orEmpty()
        if (targetHost.isBlank()) {
            return NawvDeepLink.Invalid("Target URL is missing a host name.")
        }

        // If the link points to a GitHub repo root or /releases(/latest), fetch its latest release.
        if (targetHost == "github.com" || targetHost == "www.github.com") {
            val segs = parsed.rawPath.orEmpty().split('/').filter { it.isNotBlank() }
            val isDirectAsset = segs.contains("download") ||
                target.substringBefore('?').substringBefore('#').let {
                    it.endsWith(".apk", ignoreCase = true) || it.endsWith(".zip", ignoreCase = true)
                }
            if (!isDirectAsset && segs.size >= 2) {
                val ref = GitHubRepoRef.create(segs[0], segs[1])
                if (ref != null) {
                    return NawvDeepLink.GitHubRepoLatest(ref)
                }
            }
        }

        return NawvDeepLink.DownloadUrl(target)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val key = decodeComponent(pair.substring(0, eqIdx)).lowercase()
            val value = decodeComponent(pair.substring(eqIdx + 1))
            if (key.isNotEmpty() && key !in result) {
                result[key] = value
            }
        }
        return result
    }

    private fun decodeComponent(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
