package nawv.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import nawv.appops.ManagedPackageInfo
import nawv.appops.PackageAction
import nawv.appops.PackageActionResult
import nawv.appops.PackageController
import nawv.appops.PackageScope
import nawv.data.local.NawvSettings
import nawv.data.local.SettingsDataStore
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.NawvHomeTab
import nawv.data.model.SavedGitHubRepo
import nawv.installer.AndroidPackageController
import nawv.installer.ApkInstallManager
import nawv.installer.InstallEventBus
import nawv.installer.InstallSessionResult
import nawv.signing.ApkSignManager
import nawv.signing.KeystoreInfo
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NawvUiState(
    val settingsLoaded: Boolean = false,
    val canInstallUnknownApps: Boolean = true,
    val deviceAbis: List<String> = emptyList(),
    val keystoreInfo: KeystoreInfo? = null,
    val isRotatingKey: Boolean = false,
    val showInstallPermissionGuide: Boolean = false,
    val installPermissionOpenedSettings: Boolean = false,
    val installPermissionStillOffHint: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val signManager = ApkSignManager(application)
    private val installManager = ApkInstallManager(application)
    private val settingsStore = SettingsDataStore(application)

    val settings: StateFlow<NawvSettings> = settingsStore.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = NawvSettings()
    )

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    private val _uiState = MutableStateFlow(
        NawvUiState(
            canInstallUnknownApps = installManager.canRequestPackageInstalls(),
            deviceAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        )
    )
    val uiState: StateFlow<NawvUiState> = _uiState.asStateFlow()

    private val _activeHomeTab = MutableStateFlow(NawvHomeTab.EXPLORE)
    val activeHomeTab: StateFlow<NawvHomeTab> = _activeHomeTab.asStateFlow()

    val localExplorer: LocalExplorerController = LocalExplorerController(
        application = application,
        scope = viewModelScope,
        settingsStore = settingsStore,
        installManager = installManager,
        signManager = signManager,
        onRequestInstallPermission = ::openInstallPermissionGuide,
        onShowToast = ::showToast
    )

    private val _remoteDownloadState = MutableStateFlow(RemoteDownloadUiState())
    val remoteDownloadState: StateFlow<RemoteDownloadUiState> = _remoteDownloadState.asStateFlow()
    private var activeDownloadJob: Job? = null

    private val _prefilledImportUrl = MutableStateFlow<String?>(null)
    val prefilledImportUrl: StateFlow<String?> = _prefilledImportUrl.asStateFlow()

    private val _gitHubImportState = MutableStateFlow(GitHubImportUiState())
    val gitHubImportState: StateFlow<GitHubImportUiState> = _gitHubImportState.asStateFlow()
    private var activeGitHubFetchJob: Job? = null

    val byoApk: ByoApkController = ByoApkController(
        application = application,
        scope = viewModelScope,
        signManager = signManager,
        installManager = installManager,
        localCacheDirProvider = { localExplorer.localCacheDir },
        onInstalledPackage = { pkgId ->
            viewModelScope.launch { settingsStore.recordInstalledByAppPackage(pkgId) }
        },
        onLocalCacheChanged = { localExplorer.refresh() },
        onRequestInstallPermission = ::openInstallPermissionGuide,
        onShowToast = ::showToast
    )

    val packageController: PackageController = AndroidPackageController(
        context = application,
        managedPackageIdsProvider = { settings.value.installedByAppPackages }
    )

    val keyBackup: KeyBackupController = KeyBackupController(
        application = application,
        scope = viewModelScope,
        signManager = signManager,
        hasStorageAccessProvider = { localExplorer.hasStorageAccess() },
        nawvRootDirProvider = { localExplorer.nawvRootDir },
        onKeystoreRestored = { restored ->
            _uiState.update { it.copy(keystoreInfo = restored) }
            byoApk.updateLocalKeystoreFingerprint(restored.sha256Fingerprint)
        },
        onShowToast = ::showToast
    )

    init {
        observeInstallResults()
        initializeStartup()
    }

    private fun initializeStartup() {
        viewModelScope.launch {
            settingsStore.settingsFlow.first()
            _uiState.update { it.copy(settingsLoaded = true) }
            runCatching { signManager.ensureKeystoreInfo() }
                .onSuccess { info ->
                    _uiState.update { it.copy(keystoreInfo = info) }
                    byoApk.updateLocalKeystoreFingerprint(info.sha256Fingerprint)
                }
            keyBackup.refreshDetectedBackup()
        }
    }

    private fun observeInstallResults() {
        viewModelScope.launch {
            InstallEventBus.events.collect { result -> handleInstallSessionResult(result) }
        }
    }

    private suspend fun handleInstallSessionResult(result: InstallSessionResult) {
        when (result.status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Unit
            PackageInstaller.STATUS_SUCCESS -> {
                val installedPkg = result.packageName.trim()
                if (installedPkg.isNotBlank()) {
                    settingsStore.recordInstalledByAppPackage(installedPkg)
                }
                settingsStore.incrementSignedCount()
                byoApk.refreshInstalledStatus()
                localExplorer.refresh()
                showToast("${installedPkg.ifBlank { "APK" }} installed")
            }
            else -> {
                showToast(result.message)
            }
        }
    }

    fun selectHomeTab(tab: NawvHomeTab) {
        _activeHomeTab.value = tab
    }

    fun showToast(message: String) {
        if (message.isNotBlank()) {
            _toastEvents.tryEmit(message)
        }
    }

    fun consumePrefilledImportUrl() {
        _prefilledImportUrl.value = null
    }

    fun cancelRemoteDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        _remoteDownloadState.value = RemoteDownloadUiState()
        showToast("Download cancelled")
    }

    fun downloadFromUrl(rawUrl: String, onError: (String) -> Unit = {}) {
        val trimmed = rawUrl.trim()
        when {
            RemoteUrlDownloader.isFtp(trimmed) -> {
                val msg = "FTP downloads are not implemented yet."
                onError(msg)
                showToast(msg)
                return
            }
            RemoteUrlDownloader.isMagnet(trimmed) -> {
                val msg = "Magnet links are not implemented yet."
                onError(msg)
                showToast(msg)
                return
            }
            !RemoteUrlDownloader.isHttpOrHttps(trimmed) -> {
                val msg = "Only http:// and https:// URLs are supported."
                onError(msg)
                showToast(msg)
                return
            }
        }

        activeDownloadJob?.cancel()
        _remoteDownloadState.value = RemoteDownloadUiState(
            isDownloading = true,
            sourceUrl = trimmed,
            fileName = trimmed.substringAfterLast('/').substringBefore('?').ifBlank { "Connecting…" }
        )

        val app = getApplication<Application>()
        val targetDir = if (localExplorer.hasStorageAccess()) {
            localExplorer.ensureNawvDirectories()
            localExplorer.nawvDownloadDir
        } else {
            File(app.cacheDir, "downloads").apply { mkdirs() }
        }

        activeDownloadJob = viewModelScope.launch {
            val result = runCatching {
                RemoteUrlDownloader.download(
                    rawUrl = trimmed,
                    targetDir = targetDir,
                    onProgress = { name, bytesRead, totalBytes ->
                        _remoteDownloadState.update {
                            it.copy(
                                isDownloading = true,
                                fileName = name,
                                bytesRead = bytesRead,
                                totalBytes = totalBytes,
                                errorMessage = null
                            )
                        }
                    }
                )
            }
            activeDownloadJob = null
            result.onSuccess { downloaded ->
                _remoteDownloadState.value = RemoteDownloadUiState()
                when (downloaded.kind) {
                    RemoteDownloadKind.APK -> {
                        showToast("Downloaded ${downloaded.displayName}")
                        byoApk.loadApkFromUri(Uri.fromFile(downloaded.file), deleteSourceAfterSign = false)
                        localExplorer.refresh()
                    }
                    RemoteDownloadKind.ZIP -> {
                        showToast("Downloaded ${downloaded.displayName} — extracting…")
                        localExplorer.importZipFromFile(
                            zipFile = downloaded.file,
                            onError = { errMsg ->
                                _remoteDownloadState.update { it.copy(errorMessage = errMsg) }
                                onError(errMsg)
                            },
                            onSuccess = {
                                selectHomeTab(NawvHomeTab.EXPLORE)
                            }
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Download failed."
                _remoteDownloadState.value = RemoteDownloadUiState(errorMessage = msg)
                onError(msg)
                showToast(msg)
            }
        }
    }

    fun handleNawvUrl(rawUrl: String, onError: (String) -> Unit = {}) {
        when (val parsed = NawvDeepLinkParser.parse(rawUrl)) {
            is NawvDeepLink.GitHubRepoLatest -> {
                selectHomeTab(NawvHomeTab.IMPORT)
                addAndDownloadGitHubRepo(
                    rawOwner = parsed.ref.owner,
                    rawRepo = parsed.ref.repo,
                    onError = onError
                )
            }
            is NawvDeepLink.DownloadUrl -> {
                selectHomeTab(NawvHomeTab.IMPORT)
                _prefilledImportUrl.value = parsed.url
                downloadFromUrl(parsed.url, onError = onError)
            }
            is NawvDeepLink.OpenTab -> {
                selectHomeTab(parsed.tab)
            }
            is NawvDeepLink.Invalid -> {
                selectHomeTab(NawvHomeTab.IMPORT)
                onError(parsed.reason)
                showToast(parsed.reason)
            }
        }
    }

    fun dismissGitHubAssetPicker() {
        _gitHubImportState.update { it.copy(latestRelease = null) }
    }

    fun clearGitHubImportError() {
        _gitHubImportState.update { it.copy(errorMessage = null) }
    }

    fun addAndDownloadGitHubRepo(
        rawOwner: String,
        rawRepo: String,
        onError: (String) -> Unit = {}
    ) {
        val ref = GitHubRepoRef.create(rawOwner, rawRepo)
            ?: GitHubRepoRef.parseFromText(rawOwner)
        if (ref == null) {
            val msg = "Enter a valid GitHub username and repository name."
            _gitHubImportState.update { it.copy(errorMessage = msg) }
            onError(msg)
            showToast(msg)
            return
        }
        fetchAndDownloadGitHubRelease(ref = ref, showPickerOnly = false, onError = onError)
    }

    fun refreshAndDownloadGitHubRepo(
        saved: SavedGitHubRepo,
        showPickerOnly: Boolean = false,
        onError: (String) -> Unit = {}
    ) {
        val ref = GitHubRepoRef.create(saved.owner, saved.repo) ?: return
        fetchAndDownloadGitHubRelease(ref = ref, showPickerOnly = showPickerOnly, onError = onError)
    }

    fun downloadGitHubAsset(release: GitHubLatestRelease, asset: GitHubReleaseAsset) {
        _gitHubImportState.update { it.copy(latestRelease = null, errorMessage = null) }
        viewModelScope.launch {
            settingsStore.upsertSavedGitHubRepo(
                SavedGitHubRepo(
                    owner = release.owner,
                    repo = release.repo,
                    lastTagName = release.tagName,
                    lastAssetName = asset.name,
                    lastAssetSizeBytes = asset.sizeBytes,
                    lastPublishedAt = release.publishedAt,
                    addedAtMillis = System.currentTimeMillis()
                )
            )
        }
        _prefilledImportUrl.value = asset.downloadUrl
        downloadFromUrl(asset.downloadUrl) { errMsg ->
            _gitHubImportState.update { it.copy(errorMessage = errMsg) }
        }
    }

    fun removeSavedGitHubRepo(owner: String, repo: String) {
        viewModelScope.launch {
            settingsStore.removeSavedGitHubRepo(owner, repo)
            showToast("Removed $owner/$repo")
        }
    }

    private fun fetchAndDownloadGitHubRelease(
        ref: GitHubRepoRef,
        showPickerOnly: Boolean,
        onError: (String) -> Unit
    ) {
        activeGitHubFetchJob?.cancel()
        _gitHubImportState.value = GitHubImportUiState(
            isFetchingRelease = true,
            activeRepoKey = ref.storageKey,
            latestRelease = null,
            errorMessage = null
        )

        activeGitHubFetchJob = viewModelScope.launch {
            val result = runCatching { GitHubReleaseClient.fetchLatestRelease(ref) }
            activeGitHubFetchJob = null
            result.onSuccess { release ->
                val preferred = GitHubReleaseClient.choosePreferredAsset(
                    release = release,
                    supportedAbis = _uiState.value.deviceAbis
                )
                settingsStore.upsertSavedGitHubRepo(
                    SavedGitHubRepo(
                        owner = release.owner,
                        repo = release.repo,
                        lastTagName = release.tagName,
                        lastAssetName = preferred?.name.orEmpty(),
                        lastAssetSizeBytes = preferred?.sizeBytes ?: 0L,
                        lastPublishedAt = release.publishedAt,
                        addedAtMillis = System.currentTimeMillis()
                    )
                )

                if (release.assets.isEmpty()) {
                    val msg = "${release.fullName} ${release.tagName} has no APK or ZIP assets."
                    _gitHubImportState.value = GitHubImportUiState(errorMessage = msg)
                    onError(msg)
                    showToast(msg)
                    return@onSuccess
                }

                if (showPickerOnly && release.assets.size > 1) {
                    _gitHubImportState.value = GitHubImportUiState(latestRelease = release)
                    return@onSuccess
                }

                val target = preferred ?: release.assets.first()
                _gitHubImportState.value = GitHubImportUiState()
                val tagLabel = release.tagName.ifBlank { "latest" }
                showToast("Fetching ${release.fullName} $tagLabel (${target.name})")
                _prefilledImportUrl.value = target.downloadUrl
                downloadFromUrl(target.downloadUrl) { errMsg ->
                    _gitHubImportState.update { it.copy(errorMessage = errMsg) }
                    onError(errMsg)
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Failed to fetch latest release from GitHub."
                _gitHubImportState.value = GitHubImportUiState(errorMessage = msg)
                onError(msg)
                showToast(msg)
            }
        }
    }

    fun handleSharedText(rawText: String) {
        val extracted = RemoteUrlDownloader.extractSupportedUrl(rawText) ?: rawText.trim()
        if (NawvDeepLinkParser.isNawvScheme(extracted)) {
            handleNawvUrl(extracted)
            return
        }
        selectHomeTab(NawvHomeTab.IMPORT)
        _prefilledImportUrl.value = extracted
        when {
            RemoteUrlDownloader.isHttpOrHttps(extracted) -> downloadFromUrl(extracted)
            RemoteUrlDownloader.isFtp(extracted) -> showToast("FTP downloads are not implemented yet.")
            RemoteUrlDownloader.isMagnet(extracted) -> showToast("Magnet links are not implemented yet.")
            extracted.startsWith("file://", ignoreCase = true) -> {
                showToast("Link loaded — tap Import")
            }
            else -> showToast("Shared text is not a supported nawv:// or http/https URL")
        }
    }

    fun handleSharedFileUri(uri: Uri) {
        localExplorer.importSharedStreamUri(
            uri = uri,
            onApkReady = { apkUri ->
                byoApk.loadApkFromUri(apkUri, deleteSourceAfterSign = false)
            },
            onZipExtracted = {
                selectHomeTab(NawvHomeTab.EXPLORE)
            }
        )
    }

    fun openInstallPermissionGuide() {
        _uiState.update {
            it.copy(
                canInstallUnknownApps = false,
                showInstallPermissionGuide = true,
                installPermissionOpenedSettings = false,
                installPermissionStillOffHint = false
            )
        }
    }

    fun markInstallPermissionSettingsOpened() {
        _uiState.update {
            it.copy(
                installPermissionOpenedSettings = true,
                installPermissionStillOffHint = false
            )
        }
    }

    fun dismissInstallPermissionGuide() {
        _uiState.update {
            it.copy(
                showInstallPermissionGuide = false,
                installPermissionOpenedSettings = false,
                installPermissionStillOffHint = false
            )
        }
    }

    fun refreshPermissionState(fromManualCheck: Boolean = false) {
        val granted = installManager.canRequestPackageInstalls()
        _uiState.update { state ->
            when {
                granted -> state.copy(
                    canInstallUnknownApps = true,
                    showInstallPermissionGuide = false,
                    installPermissionOpenedSettings = false,
                    installPermissionStillOffHint = false
                )
                state.showInstallPermissionGuide && (fromManualCheck || state.installPermissionOpenedSettings) -> state.copy(
                    canInstallUnknownApps = false,
                    installPermissionStillOffHint = true
                )
                else -> state.copy(canInstallUnknownApps = false)
            }
        }
        byoApk.refreshInstalledStatus()
        keyBackup.refreshDetectedBackup()
    }

    fun unknownSourcesIntent() = installManager.unknownSourcesSettingsIntent()

    fun fallbackAppDetailsIntent() = installManager.fallbackAppDetailsIntent()

    suspend fun listPackages(scope: PackageScope): List<ManagedPackageInfo> =
        packageController.listPackages(scope)

    fun executePackageAction(
        action: PackageAction,
        onComplete: ((PackageActionResult) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val result = packageController.execute(action)
            when (result) {
                is PackageActionResult.Success -> showToast(result.message)
                is PackageActionResult.Failure -> showToast(result.message)
            }
            onComplete?.invoke(result)
        }
    }

    fun rotateSigningKey() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRotatingKey = true) }
            runCatching { signManager.rotateKeystore() }
                .onSuccess { info ->
                    _uiState.update { it.copy(keystoreInfo = info, isRotatingKey = false) }
                    byoApk.updateLocalKeystoreFingerprint(info.sha256Fingerprint)
                    showToast("Signing key rotated")
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isRotatingKey = false) }
                    showToast(err.message ?: "Key rotation failed")
                }
        }
    }

    fun setAutoSignUnsigned(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setAutoSignUnsigned(enabled)
            showToast(if (enabled) "Auto-signing enabled (V3)" else "Auto-signing disabled")
        }
    }

    fun openExternalHttpsUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            showToast("Only secure https:// links can be opened.")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            getApplication<Application>().startActivity(intent)
        }.onFailure {
            showToast("No browser found to open link.")
        }
    }
}
