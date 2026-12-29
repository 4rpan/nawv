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

data class NawvSettings(
    val autoSignUnsigned: Boolean = true,
    val accent: MetroAccent = MetroAccent.COBALT,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val signedBuildCount: Int = 0,
    val downloadsFolderUri: String = "",
    val extraScanFolderUris: Set<String> = emptySet(),
    val installedByAppPackages: Set<String> = emptySet(),
    val savedGitHubRepos: List<SavedGitHubRepo> = emptyList()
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
    }

    val settingsFlow: Flow<NawvSettings> = context.nawvDataStore.data.map { prefs ->
        val accentName = prefs[Keys.ACCENT] ?: MetroAccent.COBALT.name
        val accent = MetroAccent.entries.firstOrNull { it.name == accentName } ?: MetroAccent.COBALT
        val themeName = prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name
        val themeMode = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.DARK
        NawvSettings(
            autoSignUnsigned = prefs[Keys.AUTO_SIGN] ?: true,
            accent = accent,
            themeMode = themeMode,
            signedBuildCount = prefs[Keys.SIGNED_COUNT] ?: 0,
            downloadsFolderUri = prefs[Keys.DOWNLOADS_FOLDER_URI] ?: "",
            extraScanFolderUris = prefs[Keys.EXTRA_SCAN_FOLDER_URIS] ?: emptySet(),
            installedByAppPackages = prefs[Keys.INSTALLED_BY_APP_PACKAGES] ?: emptySet(),
            savedGitHubRepos = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
                .distinctBy { it.storageKey }
                .sortedByDescending { it.addedAtMillis }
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

    suspend fun upsertSavedGitHubRepo(repo: SavedGitHubRepo) {
        context.nawvDataStore.edit { prefs ->
            val existing = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
                .filterNot { it.storageKey == repo.storageKey }
            val preservedAddedAt = (prefs[Keys.SAVED_GITHUB_REPOS] ?: emptySet())
                .mapNotNull(SavedGitHubRepo::decode)
                .firstOrNull { it.storageKey == repo.storageKey }
                ?.addedAtMillis
                ?.takeIf { it > 0L }
                ?: repo.addedAtMillis.takeIf { it > 0L }
                ?: System.currentTimeMillis()
            val updated = repo.copy(addedAtMillis = preservedAddedAt)
            prefs[Keys.SAVED_GITHUB_REPOS] = (existing + updated).map { it.encode() }.toSet()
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
        }
    }
}
