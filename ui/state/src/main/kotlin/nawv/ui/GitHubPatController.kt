package nawv.ui

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nawv.data.local.SettingsDataStore
import nawv.data.model.GitHubPatTokenType
import nawv.signing.AndroidSecretStore
import nawv.signing.SecretProtectionStatus

data class GitHubPatDrawerState(
    val isOpen: Boolean = false,
    val selectedTokenType: GitHubPatTokenType = GitHubPatTokenType.FINE_GRAINED,
    val tokenInput: String = "",
    val isVerifying: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val hasNotificationPermission: Boolean = true,
    val protectionStatus: SecretProtectionStatus = SecretProtectionStatus.STANDARD
)

class GitHubPatController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val settingsStore: SettingsDataStore,
    private val secretStore: AndroidSecretStore = AndroidSecretStore(application),
    private val onConnectedRefreshRepos: () -> Unit,
    private val onShowToast: (String) -> Unit
) {
    private val _uiState = MutableStateFlow(
        GitHubPatDrawerState(
            hasNotificationPermission = TrackedRepoUpdateNotifier.hasNotificationPermission(application)
        )
    )
    val uiState: StateFlow<GitHubPatDrawerState> = _uiState.asStateFlow()

    fun openDrawer() {
        _uiState.update {
            it.copy(
                isOpen = true,
                tokenInput = "",
                errorMessage = null,
                statusMessage = null,
                hasNotificationPermission = TrackedRepoUpdateNotifier.hasNotificationPermission(application),
                protectionStatus = secretStore.getProtectionStatus()
            )
        }
    }

    fun dismissDrawer() {
        _uiState.update {
            it.copy(
                isOpen = false,
                tokenInput = "",
                isVerifying = false,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    fun selectTokenType(type: GitHubPatTokenType) {
        _uiState.update { it.copy(selectedTokenType = type, errorMessage = null) }
    }

    fun updateTokenInput(raw: String) {
        _uiState.update { it.copy(tokenInput = raw, errorMessage = null, statusMessage = null) }
    }

    fun refreshNotificationStatus() {
        _uiState.update {
            it.copy(
                hasNotificationPermission = TrackedRepoUpdateNotifier.hasNotificationPermission(application)
            )
        }
    }

    fun loadSavedToken(): String? = secretStore.loadGitHubPat()

    fun hasSavedToken(): Boolean = secretStore.hasGitHubPat()

    fun syncStoredStateWithKeystore() {
        scope.launch(Dispatchers.IO) {
            val protection = secretStore.getProtectionStatus()
            val hasToken = secretStore.hasGitHubPat() && !secretStore.loadGitHubPat().isNullOrBlank()
            if (!hasToken) {
                settingsStore.setGitHubAccount(
                    connected = false,
                    username = "",
                    displayName = ""
                )
            }
            TrackedRepoUpdateScheduler.syncSchedule(application, hasPat = hasToken)
            _uiState.update {
                it.copy(
                    protectionStatus = protection,
                    hasNotificationPermission = TrackedRepoUpdateNotifier.hasNotificationPermission(application)
                )
            }
        }
    }

    fun verifyAndSaveToken(onConnected: (() -> Unit)? = null) {
        val candidate = _uiState.value.tokenInput.trim()
        if (candidate.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Paste a GitHub Personal Access Token first.") }
            return
        }
        if (candidate.length < 16 || candidate.any { it.isWhitespace() }) {
            _uiState.update {
                it.copy(errorMessage = "That doesn't look like a valid GitHub token (no spaces allowed).")
            }
            return
        }
        if (_uiState.value.isVerifying) return

        _uiState.update { it.copy(isVerifying = true, errorMessage = null, statusMessage = null) }
        scope.launch {
            val result = runCatching {
                GitHubReleaseClient.fetchAuthenticatedUser(candidate)
            }
            result.onSuccess { account ->
                val saved = withContext(Dispatchers.IO) {
                    secretStore.saveGitHubPat(candidate)
                }
                if (!saved) {
                    _uiState.update {
                        it.copy(
                            isVerifying = false,
                            errorMessage = "Could not securely store token in Android Keystore on this device."
                        )
                    }
                    return@onSuccess
                }
                settingsStore.setGitHubAccount(
                    connected = true,
                    username = account.username,
                    displayName = account.displayName,
                    rateLimitRemaining = account.rateLimit?.remaining ?: -1,
                    rateLimitLimit = account.rateLimit?.limit ?: -1,
                    rateLimitResetAt = account.rateLimit?.resetAtIso.orEmpty()
                )
                TrackedRepoUpdateNotifier.ensureChannel(application)
                TrackedRepoUpdateScheduler.syncSchedule(application, hasPat = true)

                _uiState.update {
                    it.copy(
                        isVerifying = false,
                        tokenInput = "",
                        errorMessage = null,
                        statusMessage = "Connected as @${account.username} · Auto-checking every 15 min",
                        hasNotificationPermission = TrackedRepoUpdateNotifier.hasNotificationPermission(application)
                    )
                }
                onShowToast("Connected GitHub as @${account.username}")
                onConnectedRefreshRepos()
                onConnected?.invoke()
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        isVerifying = false,
                        errorMessage = err.message ?: "Failed to verify GitHub token."
                    )
                }
            }
        }
    }

    fun refreshConnectedAccount() {
        if (_uiState.value.isVerifying) return
        _uiState.update { it.copy(isVerifying = true, errorMessage = null, statusMessage = null) }
        scope.launch {
            val token = withContext(Dispatchers.IO) { secretStore.loadGitHubPat() }
            if (token.isNullOrBlank()) {
                settingsStore.setGitHubAccount(connected = false, username = "", displayName = "")
                TrackedRepoUpdateScheduler.syncSchedule(application, hasPat = false)
                _uiState.update {
                    it.copy(
                        isVerifying = false,
                        errorMessage = "No saved GitHub token found."
                    )
                }
                return@launch
            }
            val result = runCatching { GitHubReleaseClient.fetchAuthenticatedUser(token) }
            result.onSuccess { account ->
                settingsStore.setGitHubAccount(
                    connected = true,
                    username = account.username,
                    displayName = account.displayName,
                    rateLimitRemaining = account.rateLimit?.remaining ?: -1,
                    rateLimitLimit = account.rateLimit?.limit ?: -1,
                    rateLimitResetAt = account.rateLimit?.resetAtIso.orEmpty()
                )
                TrackedRepoUpdateScheduler.syncSchedule(application, hasPat = true)
                _uiState.update {
                    it.copy(
                        isVerifying = false,
                        statusMessage = "Verified @${account.username}",
                        hasNotificationPermission = TrackedRepoUpdateNotifier.hasNotificationPermission(application)
                    )
                }
                onConnectedRefreshRepos()
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        isVerifying = false,
                        errorMessage = err.message ?: "Could not verify saved GitHub token."
                    )
                }
            }
        }
    }

    fun disconnectToken() {
        scope.launch {
            withContext(Dispatchers.IO) {
                secretStore.clearGitHubPat()
            }
            settingsStore.setGitHubAccount(
                connected = false,
                username = "",
                displayName = ""
            )
            TrackedRepoUpdateScheduler.syncSchedule(application, hasPat = false)
            _uiState.update {
                it.copy(
                    tokenInput = "",
                    isVerifying = false,
                    errorMessage = null,
                    statusMessage = "GitHub disconnected · Reverted to 8h public checks"
                )
            }
            onShowToast("GitHub PAT removed")
        }
    }
}
