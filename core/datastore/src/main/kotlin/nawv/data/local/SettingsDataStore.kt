package nawv.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import nawv.data.model.SavedGitHubRepo

private val Context.nawvDataStore by preferencesDataStore(name = "nawv_prefs")

data class DownloadedFileRecord(
    val normalizedUrl: String,
    val filePath: String,
    val fileName: String,
    val sizeBytes: Long = 0L,
    val downloadedAtMillis: Long = 0L
) {
    fun encode(): String {
        fun clean(v: String): String = v.replace(Regex("[\t\r\n]+"), " ").trim()
        return listOf(
            clean(normalizedUrl),
            clean(filePath),
            clean(fileName),
            sizeBytes.coerceAtLeast(0L).toString(),
            downloadedAtMillis.coerceAtLeast(0L).toString()
        ).joinToString("\t")
    }

    companion object {
        fun normalizeUrl(raw: String): String =
            raw.trim().substringBefore('#')

        fun decode(raw: String): DownloadedFileRecord? {
            val parts = raw.split('\t')
            if (parts.size < 3) return null
            val url = parts[0].trim()
            val path = parts[1].trim()
            val name = parts[2].trim()
            if (url.isEmpty() || path.isEmpty() || name.isEmpty()) return null
            return DownloadedFileRecord(
                normalizedUrl = url,
                filePath = path,
                fileName = name,
                sizeBytes = parts.getOrNull(3)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                downloadedAtMillis = parts.getOrNull(4)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            )
        }
    }
}

data class NawvSettings(
    val autoSignUnsigned: Boolean = true,
    val accent: MetroAccent = MetroAccent.COBALT,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val signedBuildCount: Int = 0,
    val downloadsFolderUri: String = "",
    val extraScanFolderUris: Set<String> = emptySet(),
    val installedByAppPackages: Set<String> = emptySet(),
    val savedGitHubRepos: List<SavedGitHubRepo> = listOf(SavedGitHubRepo.defaultNawv()),
    val downloadedFiles: List<DownloadedFileRecord> = emptyList(),
    val gitHubPatConnected: Boolean = false,
    val gitHubUsername: String = "",
    val gitHubDisplayName: String = "",
    val gitHubRateLimitRemaining: Int = -1,
    val gitHubRateLimitLimit: Int = -1,
    val gitHubRateLimitResetAt: String = ""
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val AUTO_SIGN = booleanPreferencesKey("auto_sign_unsigned")
        val ACCENT = stringPreferencesKey("metro_accent")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SIGNED_COUNT = intPreferencesKey("signed_build_count")
        val DOWNLOADS_FOLDER_URI = stringPreferencesKey("downloads_folder_uri")
        val EXTRA_SCAN_FOLDER_URIS = stringSetPreferencesKey("extra_scan_folder_uris")
        val INSTALLED_BY_APP_PACKAGES = stringSetPreferencesKey("installed_by_app_packages")
        val SAVED_GITHUB_REPOS = stringSetPreferencesKey("saved_github_repos")
        val DEFAULT_REPOS_SEEDED = booleanPreferencesKey("default_github_repos_seeded")
        val DEBUG_REPOS_SEEDED = booleanPreferencesKey("debug_github_repos_seeded_v2")
        val DOWNLOADED_FILES = stringSetPreferencesKey("downloaded_files")
        val GITHUB_PAT_CONNECTED = booleanPreferencesKey("github_pat_connected")
        val GITHUB_USERNAME = stringPreferencesKey("github_username")
        val GITHUB_DISPLAY_NAME = stringPreferencesKey("github_display_name")
        val GITHUB_RATE_REMAINING = intPreferencesKey("github_rate_limit_remaining")
        val GITHUB_RATE_LIMIT = intPreferencesKey("github_rate_limit_limit")
        val GITHUB_RATE_RESET_AT = stringPreferencesKey("github_rate_limit_reset_at")
    }

    val settingsFlow: Flow<NawvSettings> = context.nawvDataStore.data.map { prefs ->
        val accentName = prefs[Keys.ACCENT] ?: MetroAccent.COBALT.name
        val accent = MetroAccent.entries.firstOrNull { it.name == accentName } ?: MetroAccent.COBALT
        val themeName = prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name
        val themeMode = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.DARK
        val decodedRepos = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
            .mapNotNull(SavedGitHubRepo::decode)
            .distinctBy { it.storageKey }
        val isSeeded = prefs[Keys.DEFAULT_REPOS_SEEDED] == true
        val effectiveRepos = if (!isSeeded && decodedRepos.none { it.storageKey == SavedGitHubRepo.defaultNawv().storageKey }) {
            decodedRepos + SavedGitHubRepo.defaultNawv()
        } else {
            decodedRepos
        }
        NawvSettings(
            autoSignUnsigned = prefs[Keys.AUTO_SIGN] ?: true,
            accent = accent,
            themeMode = themeMode,
            signedBuildCount = prefs[Keys.SIGNED_COUNT] ?: 0,
            downloadsFolderUri = prefs[Keys.DOWNLOADS_FOLDER_URI] ?: "",
            extraScanFolderUris = prefs[Keys.EXTRA_SCAN_FOLDER_URIS] ?: emptySet(),
            installedByAppPackages = prefs[Keys.INSTALLED_BY_APP_PACKAGES] ?: emptySet(),
            savedGitHubRepos = effectiveRepos.sortedByDescending { it.addedAtMillis },
            downloadedFiles = (prefs[Keys.DOWNLOADED_FILES] ?: emptySet())
                .mapNotNull(DownloadedFileRecord::decode)
                .distinctBy { it.normalizedUrl }
                .sortedByDescending { it.downloadedAtMillis },
            gitHubPatConnected = prefs[Keys.GITHUB_PAT_CONNECTED] ?: false,
            gitHubUsername = prefs[Keys.GITHUB_USERNAME] ?: "",
            gitHubDisplayName = prefs[Keys.GITHUB_DISPLAY_NAME] ?: "",
            gitHubRateLimitRemaining = prefs[Keys.GITHUB_RATE_REMAINING] ?: -1,
            gitHubRateLimitLimit = prefs[Keys.GITHUB_RATE_LIMIT] ?: -1,
            gitHubRateLimitResetAt = prefs[Keys.GITHUB_RATE_RESET_AT] ?: ""
        )
    }

    suspend fun setAutoSignUnsigned(enabled: Boolean) {
        context.nawvDataStore.edit { prefs -> prefs[Keys.AUTO_SIGN] = enabled }
    }

    suspend fun setAccent(accent: MetroAccent) {
        context.nawvDataStore.edit { prefs -> prefs[Keys.ACCENT] = accent.name }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.nawvDataStore.edit { prefs -> prefs[Keys.THEME_MODE] = mode.name }
    }

    suspend fun incrementSignedCount() {
        context.nawvDataStore.edit { prefs ->
            val current = prefs[Keys.SIGNED_COUNT] ?: 0
            prefs[Keys.SIGNED_COUNT] = current + 1
        }
    }

    suspend fun setDownloadsFolderUri(uri: String) {
        context.nawvDataStore.edit { prefs ->
            if (uri.isBlank()) {
                prefs.remove(Keys.DOWNLOADS_FOLDER_URI)
            } else {
                prefs[Keys.DOWNLOADS_FOLDER_URI] = uri.trim()
            }
        }
    }

    suspend fun addExtraScanFolderUri(uri: String) {
        val trimmed = uri.trim()
        if (trimmed.isEmpty()) return
        context.nawvDataStore.edit { prefs ->
            val current = prefs[Keys.EXTRA_SCAN_FOLDER_URIS] ?: emptySet()
            prefs[Keys.EXTRA_SCAN_FOLDER_URIS] = current + trimmed
        }
    }

    suspend fun removeExtraScanFolderUri(uri: String) {
        val trimmed = uri.trim()
        context.nawvDataStore.edit { prefs ->
            val current = prefs[Keys.EXTRA_SCAN_FOLDER_URIS] ?: emptySet()
            prefs[Keys.EXTRA_SCAN_FOLDER_URIS] = current - trimmed
        }
    }

    suspend fun recordInstalledByAppPackage(packageId: String) {
        val normalized = packageId.trim().lowercase()
        if (normalized.isEmpty()) return
        context.nawvDataStore.edit { prefs ->
            val current = prefs[Keys.INSTALLED_BY_APP_PACKAGES] ?: emptySet()
            prefs[Keys.INSTALLED_BY_APP_PACKAGES] = current + normalized
        }
    }

    suspend fun removeInstalledByAppPackage(packageId: String) {
        val normalized = packageId.trim().lowercase()
        context.nawvDataStore.edit { prefs ->
            val current = prefs[Keys.INSTALLED_BY_APP_PACKAGES] ?: emptySet()
            prefs[Keys.INSTALLED_BY_APP_PACKAGES] = current - normalized
        }
    }

    suspend fun ensureDefaultReposSeeded() {
        context.nawvDataStore.edit { prefs ->
            if (prefs[Keys.DEFAULT_REPOS_SEEDED] == true) return@edit
            val current = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
                .distinctBy { it.storageKey }
            val defaultRepo = SavedGitHubRepo.defaultNawv(addedAtMillis = System.currentTimeMillis())
            val merged = if (current.any { it.storageKey == defaultRepo.storageKey }) {
                current
            } else {
                current + defaultRepo
            }
            prefs[Keys.SAVED_GITHUB_REPOS] = merged.map { it.encode() }.toSet()
            prefs[Keys.DEFAULT_REPOS_SEEDED] = true
        }
    }

    suspend fun ensureDebugReposSeeded() {
        context.nawvDataStore.edit { prefs ->
            if (prefs[Keys.DEBUG_REPOS_SEEDED] == true) return@edit
            val current = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
                .distinctBy { it.storageKey }
            val currentByKey = current.associateBy { it.storageKey }
            val seeds = SavedGitHubRepo.debugSeedRepos()
            val mergedByKey = currentByKey.toMutableMap()
            seeds.forEach { seed ->
                val existing = mergedByKey[seed.storageKey]
                mergedByKey[seed.storageKey] = if (existing == null) {
                    seed
                } else {
                    existing.copy(
                        lastTagName = existing.lastTagName.ifBlank { seed.lastTagName },
                        lastAssetName = existing.lastAssetName.ifBlank { seed.lastAssetName },
                        lastAssetSizeBytes = if (existing.lastAssetSizeBytes > 0L) existing.lastAssetSizeBytes else seed.lastAssetSizeBytes,
                        lastPublishedAt = existing.lastPublishedAt.ifBlank { seed.lastPublishedAt },
                        lastCheckedAtMillis = if (existing.lastCheckedAtMillis > 0L) existing.lastCheckedAtMillis else seed.lastCheckedAtMillis,
                        downloadedTagName = existing.downloadedTagName.ifBlank { seed.downloadedTagName }
                    )
                }
            }
            prefs[Keys.SAVED_GITHUB_REPOS] = mergedByKey.values.map { it.encode() }.toSet()
            prefs[Keys.DEFAULT_REPOS_SEEDED] = true
            prefs[Keys.DEBUG_REPOS_SEEDED] = true
        }
    }

    suspend fun upsertSavedGitHubRepo(repo: SavedGitHubRepo) {
        context.nawvDataStore.edit { prefs ->
            val current = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
            val prev = current.firstOrNull { it.storageKey == repo.storageKey }
            val existing = current.filterNot { it.storageKey == repo.storageKey }
            val preservedAddedAt = prev?.addedAtMillis?.takeIf { it > 0L }
                ?: repo.addedAtMillis.takeIf { it > 0L }
                ?: System.currentTimeMillis()
            val resolvedDownloadedTag = repo.downloadedTagName.ifBlank { prev?.downloadedTagName.orEmpty() }
            val resolvedNotifiedTag = repo.lastNotifiedTagName.ifBlank { prev?.lastNotifiedTagName.orEmpty() }
            val resolvedPrivate = repo.isPrivate || (prev?.isPrivate ?: false)
            val updated = repo.copy(
                addedAtMillis = preservedAddedAt,
                downloadedTagName = resolvedDownloadedTag,
                lastNotifiedTagName = resolvedNotifiedTag,
                isPrivate = resolvedPrivate
            )
            prefs[Keys.SAVED_GITHUB_REPOS] = (existing + updated).map { it.encode() }.toSet()
            prefs[Keys.DEFAULT_REPOS_SEEDED] = true
        }
    }

    suspend fun markGitHubRepoDownloaded(owner: String, repo: String, tagName: String) {
        if (tagName.isBlank()) return
        val targetKey = "${owner.trim().lowercase()}/${repo.trim().lowercase()}"
        context.nawvDataStore.edit { prefs ->
            val current = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
            val updated = current.map { entry ->
                if (entry.storageKey == targetKey) {
                    entry.copy(
                        downloadedTagName = tagName.trim(),
                        lastNotifiedTagName = tagName.trim()
                    )
                } else {
                    entry
                }
            }
            prefs[Keys.SAVED_GITHUB_REPOS] = updated.map { it.encode() }.toSet()
        }
    }

    suspend fun updateTrackedGitHubRepos(updates: List<SavedGitHubRepo>) {
        if (updates.isEmpty()) return
        val updatesByKey = updates.associateBy { it.storageKey }
        context.nawvDataStore.edit { prefs ->
            val current = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
            if (current.isEmpty()) return@edit
            val merged = current.map { existing ->
                val incoming = updatesByKey[existing.storageKey] ?: return@map existing
                incoming.copy(
                    addedAtMillis = existing.addedAtMillis.takeIf { it > 0L }
                        ?: incoming.addedAtMillis,
                    downloadedTagName = existing.downloadedTagName.ifBlank { incoming.downloadedTagName },
                    lastNotifiedTagName = incoming.lastNotifiedTagName.ifBlank { existing.lastNotifiedTagName }
                )
            }
            prefs[Keys.SAVED_GITHUB_REPOS] = merged.map { it.encode() }.toSet()
        }
    }

    suspend fun setGitHubAccount(
        connected: Boolean,
        username: String,
        displayName: String,
        rateLimitRemaining: Int = -1,
        rateLimitLimit: Int = -1,
        rateLimitResetAt: String = ""
    ) {
        context.nawvDataStore.edit { prefs ->
            prefs[Keys.GITHUB_PAT_CONNECTED] = connected
            if (connected) {
                prefs[Keys.GITHUB_USERNAME] = username.trim()
                prefs[Keys.GITHUB_DISPLAY_NAME] = displayName.trim()
                if (rateLimitRemaining >= 0) prefs[Keys.GITHUB_RATE_REMAINING] = rateLimitRemaining
                if (rateLimitLimit >= 0) prefs[Keys.GITHUB_RATE_LIMIT] = rateLimitLimit
                if (rateLimitResetAt.isNotBlank()) prefs[Keys.GITHUB_RATE_RESET_AT] = rateLimitResetAt.trim()
            } else {
                prefs.remove(Keys.GITHUB_USERNAME)
                prefs.remove(Keys.GITHUB_DISPLAY_NAME)
                prefs.remove(Keys.GITHUB_RATE_REMAINING)
                prefs.remove(Keys.GITHUB_RATE_LIMIT)
                prefs.remove(Keys.GITHUB_RATE_RESET_AT)
            }
        }
    }

    suspend fun updateGitHubRateLimit(
        remaining: Int,
        limit: Int,
        resetAt: String = ""
    ) {
        context.nawvDataStore.edit { prefs ->
            if (remaining >= 0) prefs[Keys.GITHUB_RATE_REMAINING] = remaining
            if (limit >= 0) prefs[Keys.GITHUB_RATE_LIMIT] = limit
            if (resetAt.isNotBlank()) prefs[Keys.GITHUB_RATE_RESET_AT] = resetAt.trim()
        }
    }

    suspend fun removeSavedGitHubRepo(owner: String, repo: String) {
        val targetKey = "${owner.trim().lowercase()}/${repo.trim().lowercase()}"
        context.nawvDataStore.edit { prefs ->
            val updated = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
                .filterNot { it.storageKey == targetKey }
                .map { it.encode() }
                .toSet()
            prefs[Keys.SAVED_GITHUB_REPOS] = updated
            prefs[Keys.DEFAULT_REPOS_SEEDED] = true
        }
    }

    suspend fun recordDownloadedFile(
        rawUrl: String,
        filePath: String,
        fileName: String,
        sizeBytes: Long
    ) {
        val normalized = DownloadedFileRecord.normalizeUrl(rawUrl)
        if (normalized.isEmpty() || filePath.isBlank() || fileName.isBlank()) return
        context.nawvDataStore.edit { prefs ->
            val current = (prefs[Keys.DOWNLOADED_FILES] ?: emptySet())
                .mapNotNull(DownloadedFileRecord::decode)
                .filterNot { it.normalizedUrl == normalized }
            val updated = DownloadedFileRecord(
                normalizedUrl = normalized,
                filePath = filePath.trim(),
                fileName = fileName.trim(),
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                downloadedAtMillis = System.currentTimeMillis()
            )
            // Keep at most 100 most recent entries so preferences stay compact.
            val capped = (listOf(updated) + current).take(100)
            prefs[Keys.DOWNLOADED_FILES] = capped.map { it.encode() }.toSet()
        }
    }
}
