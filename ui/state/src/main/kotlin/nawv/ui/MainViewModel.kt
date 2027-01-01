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
import nawv.data.local.DownloadedFileRecord
import nawv.data.local.NawvSettings
import nawv.data.local.SettingsDataStore
import nawv.data.model.GitHubActionsUrlTarget
import nawv.data.model.GitHubArtifact
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.NawvHomeTab
import nawv.data.model.ReleaseAssetCompatibility
import nawv.data.model.SavedGitHubRepo
import nawv.installer.AndroidPackageController
import nawv.installer.ApkInstallManager
import nawv.installer.InstallEventBus
import nawv.installer.InstallSessionResult
import nawv.signing.ApkSignManager
import nawv.signing.ByoApkPatchConfig
import nawv.signing.ByoApkPatcher
import nawv.signing.KeystoreInfo
import nawv.signing.SecretProtectionStatus
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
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
    val keyProtectionStatus: SecretProtectionStatus = SecretProtectionStatus.STANDARD,
    val isRotatingKey: Boolean = false,
    val showInstallPermissionGuide: Boolean = false,
    val installPermissionOpenedSettings: Boolean = false,
    val installPermissionStillOffHint: Boolean = false
)

data class PendingRedownloadPrompt(
    val url: String,
    val fileName: String,
    val existingFilePath: String,
    val existingSizeBytes: Long,
    val kind: RemoteDownloadKind,
    val folderLabel: String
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

    private val _gitHubImportState = MutableStateFlow(
        GitHubImportUiState(deviceAbis = Build.SUPPORTED_ABIS?.toList().orEmpty())
    )
    val gitHubImportState: StateFlow<GitHubImportUiState> = _gitHubImportState.asStateFlow()
    private var activeGitHubFetchJob: Job? = null
    private var hasCheckedTrackedReposOnImportOpen = false
    private var hasAppliedDebugSeeds = false
    private var debugSeedsEnabled = false

    private val _pendingRedownload = MutableStateFlow<PendingRedownloadPrompt?>(null)
    val pendingRedownload: StateFlow<PendingRedownloadPrompt?> = _pendingRedownload.asStateFlow()
    private var pendingRedownloadOnError: ((String) -> Unit)? = null
    private var pendingRedownloadRepoKey: String? = null
    private var pendingRedownloadFromArtifact: Boolean = false

    private val _importTaskState = MutableStateFlow(ImportTaskState())
    val importTaskState: StateFlow<ImportTaskState> = _importTaskState.asStateFlow()
    private var activePrepareJob: Job? = null

    private val _artifactPickerState = MutableStateFlow<GitHubArtifactPickerState?>(null)
    val artifactPickerState: StateFlow<GitHubArtifactPickerState?> = _artifactPickerState.asStateFlow()

    private val _zipApkPickerState = MutableStateFlow<ZipApkPickerState?>(null)
    val zipApkPickerState: StateFlow<ZipApkPickerState?> = _zipApkPickerState.asStateFlow()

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
        },
        onShowToast = ::showToast
    )

    val gitHubPat: GitHubPatController = GitHubPatController(
        application = application,
        scope = viewModelScope,
        settingsStore = settingsStore,
        onConnectedRefreshRepos = { checkAllTrackedReposNow(silent = true) },
        onShowToast = ::showToast
    )

    init {
        observeInstallResults()
        initializeStartup()
    }

    private fun initializeStartup() {
        viewModelScope.launch {
            settingsStore.ensureDefaultReposSeeded()
            settingsStore.settingsFlow.first()
            gitHubPat.syncStoredStateWithKeystore()
            TrackedRepoUpdateNotifier.ensureChannel(getApplication())
            _uiState.update { it.copy(settingsLoaded = true) }
            runCatching { signManager.ensureKeystoreInfo() }
                .onSuccess { info ->
                    val protection = signManager.getSecretProtectionStatus()
                    _uiState.update {
                        it.copy(
                            keystoreInfo = info,
                            keyProtectionStatus = protection
                        )
                    }
                }
            keyBackup.refreshDetectedBackup()
        }
    }

    private fun observeInstallResults() {
        viewModelScope.launch {
            nawv.installer.InstallNotificationHelper.ensureChannel(getApplication())
            InstallEventBus.setForegroundListenerActive(true)
            try {
                InstallEventBus.events.collect { result -> handleInstallSessionResult(result) }
            } finally {
                InstallEventBus.setForegroundListenerActive(false)
            }
        }
    }

    private suspend fun handleInstallSessionResult(result: InstallSessionResult) {
        val label = result.displayLabel.ifBlank { result.packageName.ifBlank { "APK" } }
        when (result.status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                _importTaskState.update { task ->
                    if (task.phase == ImportTaskPhase.INSTALLING ||
                        (task.phase == ImportTaskPhase.READY && result.packageName.isNotBlank() &&
                            task.readyPackageName == result.packageName)
                    ) {
                        task.copy(
                            phase = ImportTaskPhase.INSTALLING,
                            statusText = "Confirm installation in system prompt…"
                        )
                    } else {
                        task
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                val installedPkg = result.packageName.trim()
                if (installedPkg.isNotBlank()) {
                    settingsStore.recordInstalledByAppPackage(installedPkg)
                }
                settingsStore.incrementSignedCount()
                byoApk.refreshInstalledStatus()
                localExplorer.refresh()
                _importTaskState.update { task ->
                    if (task.phase == ImportTaskPhase.INSTALLING ||
                        (installedPkg.isNotBlank() && task.readyPackageName == installedPkg && task.isVisible)
                    ) {
                        task.copy(
                            phase = ImportTaskPhase.READY,
                            statusText = "Installed"
                        )
                    } else {
                        task
                    }
                }
                showToast("$label installed")
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                _importTaskState.update { task ->
                    if (task.phase == ImportTaskPhase.INSTALLING) {
                        task.copy(
                            phase = ImportTaskPhase.READY,
                            statusText = "Installation cancelled — tap Install to retry"
                        )
                    } else {
                        task
                    }
                }
                showToast("Installation cancelled")
            }
            else -> {
                _importTaskState.update { task ->
                    if (task.phase == ImportTaskPhase.INSTALLING) {
                        task.copy(
                            phase = ImportTaskPhase.ERROR,
                            errorMessage = result.message,
                            statusText = ""
                        )
                    } else {
                        task
                    }
                }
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
        activeGitHubFetchJob?.cancel()
        activeGitHubFetchJob = null
        activePrepareJob?.cancel()
        activePrepareJob = null
        _remoteDownloadState.value = RemoteDownloadUiState()
        _importTaskState.value = ImportTaskState()
        _gitHubImportState.update { it.copy(isFetchingRelease = false, activeRepoKey = null) }
        showToast("Download cancelled")
    }

    fun dismissImportTask() {
        if (_importTaskState.value.isBusy) return
        _importTaskState.value = ImportTaskState()
    }

    fun dismissArtifactPicker() {
        _artifactPickerState.value = null
    }

    fun dismissZipApkPicker() {
        _zipApkPickerState.value = null
    }

    fun installReadyImportTask() {
        val task = _importTaskState.value
        val path = task.readyApkPath?.takeIf { it.isNotBlank() } ?: return
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            _importTaskState.update {
                it.copy(phase = ImportTaskPhase.ERROR, errorMessage = "APK file is no longer available.")
            }
            return
        }
        if (!installManager.canRequestPackageInstalls()) {
            openInstallPermissionGuide()
            return
        }
        val label = task.readyAppName.ifBlank { task.title }.ifBlank { file.nameWithoutExtension }
        _importTaskState.update {
            it.copy(
                phase = ImportTaskPhase.INSTALLING,
                statusText = "Installing in background…",
                errorMessage = null
            )
        }
        viewModelScope.launch {
            runCatching {
                installManager.installApk(
                    apkFile = file,
                    expectedPackageName = task.readyPackageName,
                    displayLabel = label
                )
            }.onFailure { err ->
                val msg = err.message ?: "Could not launch installer."
                _importTaskState.update {
                    it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg, statusText = "")
                }
                showToast(msg)
            }
        }
    }

    fun openPatchDrawerForPath(filePath: String) {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            showToast("APK file not found")
            return
        }
        byoApk.loadApkFromUri(Uri.fromFile(file), deleteSourceAfterSign = false, openDrawer = true)
    }

    fun dismissPendingRedownload() {
        _pendingRedownload.value = null
        pendingRedownloadOnError = null
        pendingRedownloadRepoKey = null
        pendingRedownloadFromArtifact = false
    }

    fun confirmPendingRedownload() {
        val prompt = _pendingRedownload.value ?: return
        val onError = pendingRedownloadOnError ?: {}
        val repoKey = pendingRedownloadRepoKey
        val fromArtifact = pendingRedownloadFromArtifact
        _pendingRedownload.value = null
        pendingRedownloadOnError = null
        pendingRedownloadRepoKey = null
        pendingRedownloadFromArtifact = false
        downloadFromUrl(
            rawUrl = prompt.url,
            forceRedownload = true,
            expectedFileName = prompt.fileName,
            targetRepoKey = repoKey,
            isFromArtifact = fromArtifact,
            onError = onError
        )
    }

    fun openExistingPendingDownload() {
        val prompt = _pendingRedownload.value ?: return
        val onError = pendingRedownloadOnError ?: {}
        val repoKey = pendingRedownloadRepoKey
        val fromArtifact = pendingRedownloadFromArtifact
        _pendingRedownload.value = null
        pendingRedownloadOnError = null
        pendingRedownloadRepoKey = null
        pendingRedownloadFromArtifact = false
        val file = File(prompt.existingFilePath)
        if (!file.exists() || !file.isFile) {
            showToast("File no longer exists — downloading again")
            downloadFromUrl(
                rawUrl = prompt.url,
                forceRedownload = true,
                expectedFileName = prompt.fileName,
                targetRepoKey = repoKey,
                isFromArtifact = fromArtifact,
                onError = onError
            )
            return
        }
        handleReadyDownloadedFile(
            file = file,
            displayName = prompt.fileName,
            kind = prompt.kind,
            isFreshDownload = false,
            targetRepoKey = repoKey,
            isFromArtifact = fromArtifact,
            onError = onError
        )
    }

    fun downloadFromUrl(
        rawUrl: String,
        forceRedownload: Boolean = false,
        expectedFileName: String? = null,
        targetRepoKey: String? = null,
        isFromArtifact: Boolean = false,
        onDownloaded: (() -> Unit)? = null,
        onError: (String) -> Unit = {}
    ) {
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

        val app = getApplication<Application>()
        // Any GitHub URL added or downloaded is tracked by default.
        GitHubRepoRef.parseFromGitHubUrl(trimmed)?.let { ghRef ->
            viewModelScope.launch {
                val now = System.currentTimeMillis()
                settingsStore.upsertSavedGitHubRepo(
                    SavedGitHubRepo(
                        owner = ghRef.owner,
                        repo = ghRef.repo,
                        addedAtMillis = now
                    )
                )
            }
        }
        val patToken = gitHubPat.loadSavedToken()
        val hasStorage = localExplorer.hasStorageAccess()
        val targetDir = if (hasStorage) {
            localExplorer.ensureNawvDirectories()
            localExplorer.nawvDownloadDir
        } else {
            File(app.cacheDir, "downloads").apply { mkdirs() }
        }
        val folderLabel = if (hasStorage) "Nawv/Download" else "app downloads cache"

        if (!forceRedownload) {
            val duplicate = findExistingDownload(
                rawUrl = trimmed,
                targetDir = targetDir,
                expectedFileName = expectedFileName,
                folderLabel = folderLabel
            )
            if (duplicate != null) {
                pendingRedownloadOnError = onError
                pendingRedownloadRepoKey = targetRepoKey
                pendingRedownloadFromArtifact = isFromArtifact
                _pendingRedownload.value = duplicate
                return
            }
        }

        val initialName = expectedFileName?.takeIf { it.isNotBlank() }
            ?: trimmed.substringAfterLast('/').substringBefore('?').ifBlank { "Connecting…" }
        activeDownloadJob?.cancel()
        _remoteDownloadState.value = RemoteDownloadUiState(
            isDownloading = true,
            sourceUrl = trimmed,
            fileName = initialName
        )
        _importTaskState.value = ImportTaskState(
            phase = ImportTaskPhase.DOWNLOADING,
            targetRepoKey = targetRepoKey,
            title = if (isFromArtifact) "Artifact build" else "Downloading",
            fileName = initialName,
            sourceUrl = trimmed,
            statusText = "Connecting…",
            isFromArtifact = isFromArtifact
        )

        activeDownloadJob = viewModelScope.launch {
            val result = runCatching {
                RemoteUrlDownloader.download(
                    rawUrl = trimmed,
                    targetDir = targetDir,
                    overwriteExisting = forceRedownload,
                    authToken = patToken,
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
                        _importTaskState.update {
                            it.copy(
                                phase = ImportTaskPhase.DOWNLOADING,
                                fileName = name,
                                bytesRead = bytesRead,
                                totalBytes = totalBytes,
                                statusText = if (isFromArtifact) "Downloading artifact…" else "Downloading…",
                                errorMessage = null
                            )
                        }
                    }
                )
            }
            activeDownloadJob = null
            result.onSuccess { outcome ->
                _remoteDownloadState.value = RemoteDownloadUiState()
                when (outcome) {
                    is RemoteDownloadOutcome.AlreadyExists -> {
                        _importTaskState.value = ImportTaskState()
                        pendingRedownloadOnError = onError
                        pendingRedownloadRepoKey = targetRepoKey
                        pendingRedownloadFromArtifact = isFromArtifact
                        _pendingRedownload.value = PendingRedownloadPrompt(
                            url = trimmed,
                            fileName = outcome.displayName,
                            existingFilePath = outcome.existingFile.absolutePath,
                            existingSizeBytes = outcome.existingSizeBytes,
                            kind = outcome.kind,
                            folderLabel = folderLabel
                        )
                    }
                    is RemoteDownloadOutcome.Downloaded -> {
                        val downloaded = outcome.result
                        settingsStore.recordDownloadedFile(
                            rawUrl = trimmed,
                            filePath = downloaded.file.absolutePath,
                            fileName = downloaded.displayName,
                            sizeBytes = downloaded.totalBytes
                        )
                        onDownloaded?.invoke()
                        handleReadyDownloadedFile(
                            file = downloaded.file,
                            displayName = downloaded.displayName,
                            kind = downloaded.kind,
                            isFreshDownload = true,
                            targetRepoKey = targetRepoKey,
                            isFromArtifact = isFromArtifact,
                            onError = onError
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Download failed."
                _remoteDownloadState.value = RemoteDownloadUiState(errorMessage = msg)
                _importTaskState.update {
                    it.copy(
                        phase = ImportTaskPhase.ERROR,
                        errorMessage = msg,
                        statusText = ""
                    )
                }
                onError(msg)
                showToast(msg)
            }
        }
    }

    private fun findExistingDownload(
        rawUrl: String,
        targetDir: File,
        expectedFileName: String?,
        folderLabel: String
    ): PendingRedownloadPrompt? {
        val normalized = DownloadedFileRecord.normalizeUrl(rawUrl)
        val recorded = settings.value.downloadedFiles.firstOrNull {
            it.normalizedUrl == normalized
        }
        if (recorded != null) {
            val recordedFile = File(recorded.filePath)
            if (recordedFile.exists() && recordedFile.isFile && recordedFile.length() > 0L) {
                val kind = if (recordedFile.name.endsWith(".zip", ignoreCase = true)) {
                    RemoteDownloadKind.ZIP
                } else {
                    RemoteDownloadKind.APK
                }
                return PendingRedownloadPrompt(
                    url = rawUrl,
                    fileName = recordedFile.name,
                    existingFilePath = recordedFile.absolutePath,
                    existingSizeBytes = recordedFile.length(),
                    kind = kind,
                    folderLabel = folderLabel
                )
            }
        }
        val candidateName = expectedFileName?.takeIf { it.isNotBlank() }
            ?: RemoteUrlDownloader.inferQuickFileName(rawUrl)
            ?: return null
        val existing = RemoteUrlDownloader.findExistingFile(targetDir, candidateName) ?: return null
        val kind = if (existing.name.endsWith(".zip", ignoreCase = true)) {
            RemoteDownloadKind.ZIP
        } else {
            RemoteDownloadKind.APK
        }
        return PendingRedownloadPrompt(
            url = rawUrl,
            fileName = existing.name,
            existingFilePath = existing.absolutePath,
            existingSizeBytes = existing.length(),
            kind = kind,
            folderLabel = folderLabel
        )
    }

    private fun handleReadyDownloadedFile(
        file: File,
        displayName: String,
        kind: RemoteDownloadKind,
        isFreshDownload: Boolean,
        targetRepoKey: String? = null,
        isFromArtifact: Boolean = false,
        onError: (String) -> Unit
    ) {
        when (kind) {
            RemoteDownloadKind.APK -> {
                prepareAndPromptInstall(
                    apkFile = file,
                    displayName = displayName,
                    targetRepoKey = targetRepoKey,
                    isFromArtifact = isFromArtifact,
                    isFreshDownload = isFreshDownload,
                    onError = onError
                )
            }
            RemoteDownloadKind.ZIP -> {
                inspectZipAndProceed(
                    zipFile = file,
                    displayName = displayName,
                    targetRepoKey = targetRepoKey,
                    isFromArtifact = isFromArtifact,
                    onError = onError
                )
            }
        }
    }

    private fun inspectZipAndProceed(
        zipFile: File,
        displayName: String,
        targetRepoKey: String?,
        isFromArtifact: Boolean,
        onError: (String) -> Unit
    ) {
        activePrepareJob?.cancel()
        _importTaskState.value = ImportTaskState(
            phase = ImportTaskPhase.EXTRACTING,
            targetRepoKey = targetRepoKey,
            title = if (isFromArtifact) "Artifact build" else "Archive",
            fileName = displayName,
            statusText = "Inspecting archive…",
            isFromArtifact = isFromArtifact
        )
        activePrepareJob = viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) {
                ZipCentralDirectoryScanner.listApkEntries(zipFile)
            }
            if (entries.isEmpty()) {
                val msg = "No .apk files found inside $displayName."
                _importTaskState.update {
                    it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg, statusText = "")
                }
                onError(msg)
                showToast(msg)
                return@launch
            }

            val resolution = GitHubReleaseClient.resolvePreferredZipEntry(
                entries = entries,
                supportedAbis = _uiState.value.deviceAbis
            )
            val chosen = resolution.preferredEntry
            if (chosen != null && !resolution.isAmbiguous) {
                extractZipEntryAndInstall(
                    zipFile = zipFile,
                    entry = chosen,
                    targetRepoKey = targetRepoKey,
                    isFromArtifact = isFromArtifact,
                    onError = onError
                )
            } else {
                // Ambiguous multi-APK archive: open chooser drawer for user to select.
                _importTaskState.value = ImportTaskState()
                _zipApkPickerState.value = ZipApkPickerState(
                    zipFilePath = zipFile.absolutePath,
                    zipDisplayName = displayName,
                    entries = entries,
                    reason = resolution.reason,
                    targetRepoKey = targetRepoKey,
                    isFromArtifact = isFromArtifact
                )
            }
        }
    }

    fun selectZipApkEntry(entry: ZipCentralDirectoryScanner.ZipApkEntryInfo) {
        val picker = _zipApkPickerState.value ?: return
        _zipApkPickerState.value = null
        val zipFile = File(picker.zipFilePath)
        if (!zipFile.exists()) {
            showToast("Archive file is no longer available")
            return
        }
        extractZipEntryAndInstall(
            zipFile = zipFile,
            entry = entry,
            targetRepoKey = picker.targetRepoKey,
            isFromArtifact = picker.isFromArtifact,
            onError = { msg -> _gitHubImportState.update { it.copy(errorMessage = msg) } }
        )
    }

    private fun extractZipEntryAndInstall(
        zipFile: File,
        entry: ZipCentralDirectoryScanner.ZipApkEntryInfo,
        targetRepoKey: String?,
        isFromArtifact: Boolean,
        onError: (String) -> Unit
    ) {
        activePrepareJob?.cancel()
        _importTaskState.value = ImportTaskState(
            phase = ImportTaskPhase.EXTRACTING,
            targetRepoKey = targetRepoKey,
            title = if (isFromArtifact) "Artifact build" else "Archive",
            fileName = entry.leafName,
            statusText = "Extracting ${entry.leafName}…",
            isFromArtifact = isFromArtifact
        )
        activePrepareJob = viewModelScope.launch {
            val extractedResult = runCatching {
                withContext(Dispatchers.IO) {
                    val hasStorage = localExplorer.hasStorageAccess()
                    val destDir = if (hasStorage) {
                        localExplorer.ensureNawvDirectories()
                        localExplorer.nawvDownloadDir
                    } else {
                        File(getApplication<Application>().cacheDir, "downloads").apply { mkdirs() }
                    }
                    val safeLeaf = entry.leafName.replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                        .ifBlank { "extracted.apk" }
                    val destFile = File(destDir, safeLeaf)
                    ZipFile(zipFile).use { zip ->
                        val ze = zip.getEntry(entry.entryName)
                            ?: throw IllegalStateException("Entry ${entry.leafName} missing in archive.")
                        zip.getInputStream(ze).use { input ->
                            FileOutputStream(destFile).use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                            }
                        }
                    }
                    destFile
                }
            }
            extractedResult.onSuccess { apkFile ->
                localExplorer.refresh()
                prepareAndPromptInstall(
                    apkFile = apkFile,
                    displayName = apkFile.name,
                    targetRepoKey = targetRepoKey,
                    isFromArtifact = isFromArtifact,
                    isFreshDownload = true,
                    onError = onError
                )
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Failed to extract ${entry.leafName}."
                _importTaskState.update {
                    it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg, statusText = "")
                }
                onError(msg)
                showToast(msg)
            }
        }
    }

    /**
     * Inline card-driven flow: inspects signature, locally V3-signs if unsigned (without opening
     * the patching modal), and launches the Android package installer directly.
     */
    private fun prepareAndPromptInstall(
        apkFile: File,
        displayName: String,
        targetRepoKey: String?,
        isFromArtifact: Boolean,
        isFreshDownload: Boolean,
        onError: (String) -> Unit
    ) {
        activePrepareJob?.cancel()
        _importTaskState.value = ImportTaskState(
            phase = ImportTaskPhase.SIGNING,
            targetRepoKey = targetRepoKey,
            title = if (isFromArtifact) "Artifact build" else displayName,
            fileName = displayName,
            statusText = "Checking signature…",
            isFromArtifact = isFromArtifact
        )
        activePrepareJob = viewModelScope.launch {
            val outcome = runCatching {
                val sigInfo = withContext(Dispatchers.IO) { signManager.inspectApkSignature(apkFile) }
                val shouldSign = !sigInfo.isSigned && (settings.value.autoSignUnsigned || isFromArtifact)
                val readyFile: File
                var signedLocally = false
                if (shouldSign) {
                    _importTaskState.update {
                        it.copy(
                            phase = ImportTaskPhase.SIGNING,
                            statusText = "Signing (V3)…"
                        )
                    }
                    val localDir = localExplorer.localCacheDir.apply { mkdirs() }
                    val safeName = apkFile.nameWithoutExtension
                        .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                        .trim('_', '.')
                        .ifBlank { "signed_app" }
                        .take(64) + ".apk"
                    val outputFile = File(localDir, safeName)
                    val meta = installManager.readApkMetadata(apkFile)
                    val report = ByoApkPatcher.patchAndSign(
                        signManager = signManager,
                        inputApk = apkFile,
                        outputSignedApk = outputFile,
                        config = ByoApkPatchConfig(
                            appName = "",
                            applicationId = meta?.packageName.orEmpty(),
                            versionName = meta?.versionName.orEmpty(),
                            versionCode = meta?.versionCode ?: 1L,
                            originalPackageName = meta?.packageName.orEmpty(),
                            originalAppName = "",
                            originalVersionName = meta?.versionName.orEmpty(),
                            originalVersionCode = meta?.versionCode ?: 1L,
                            customIconPngBytes = null,
                            resignLocally = true
                        )
                    )
                    readyFile = report.outputApk
                    signedLocally = true
                    localExplorer.refresh()
                } else {
                    readyFile = apkFile
                    if (isFreshDownload) localExplorer.refresh()
                }

                val parsedMeta = installManager.readApkMetadata(readyFile)
                Triple(readyFile, parsedMeta, signedLocally)
            }
            outcome.onSuccess { (readyFile, parsedMeta, signedLocally) ->
                val pkg = parsedMeta?.packageName.orEmpty()
                val label = readyFile.nameWithoutExtension
                    .ifBlank { pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() } }
                val ver = parsedMeta?.versionName.orEmpty()
                _importTaskState.value = ImportTaskState(
                    phase = ImportTaskPhase.READY,
                    targetRepoKey = targetRepoKey,
                    title = label,
                    fileName = readyFile.name,
                    readyApkPath = readyFile.absolutePath,
                    readyPackageName = pkg,
                    readyAppName = label,
                    readyVersionName = ver,
                    wasSignedLocally = signedLocally,
                    isFromArtifact = isFromArtifact,
                    statusText = when {
                        signedLocally -> "Signed (V3) · Ready to install"
                        !isFreshDownload -> "Ready to install"
                        else -> "Downloaded · Ready to install"
                    }
                )
                if (!installManager.canRequestPackageInstalls()) {
                    openInstallPermissionGuide()
                    showToast("Allow \"Install unknown apps\" to install $label")
                } else {
                    _importTaskState.update {
                        it.copy(
                            phase = ImportTaskPhase.INSTALLING,
                            statusText = "Installing in background…"
                        )
                    }
                    installManager.installApk(
                        apkFile = readyFile,
                        expectedPackageName = pkg,
                        displayLabel = label
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Failed to prepare APK for install."
                _importTaskState.update {
                    it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg, statusText = "")
                }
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
        _gitHubImportState.update { it.copy(latestRelease = null, latestResolution = null) }
    }

    fun clearGitHubImportError() {
        _gitHubImportState.update { it.copy(errorMessage = null) }
    }

    fun initializeDebugSeeds(isDebugBuild: Boolean) {
        if (!isDebugBuild || hasAppliedDebugSeeds) return
        hasAppliedDebugSeeds = true
        debugSeedsEnabled = true
        localExplorer.enableDebugSeeds()
        viewModelScope.launch {
            settingsStore.ensureDebugReposSeeded()
        }
    }

    fun onImportScreenOpened() {
        if (hasCheckedTrackedReposOnImportOpen) return
        hasCheckedTrackedReposOnImportOpen = true
        checkAllTrackedReposNow(silent = true)
    }

    fun checkAllTrackedReposNow(silent: Boolean = false) {
        if (_gitHubImportState.value.isCheckingTrackedRepos) return
        viewModelScope.launch {
            _gitHubImportState.update { it.copy(isCheckingTrackedRepos = true) }
            try {
                val checked = TrackedRepoUpdateChecker.checkAll(
                    context = getApplication(),
                    supportedAbis = _uiState.value.deviceAbis
                )
                if (!silent) {
                    showToast(
                        if (checked > 0) "Checked $checked tracked ${if (checked == 1) "repo" else "repos"}"
                        else "Could not reach GitHub"
                    )
                }
            } finally {
                _gitHubImportState.update { it.copy(isCheckingTrackedRepos = false) }
            }
        }
    }

    fun checkSingleGitHubRepo(saved: SavedGitHubRepo) {
        if (_gitHubImportState.value.checkingRepoKey == saved.storageKey) return
        viewModelScope.launch {
            _gitHubImportState.update { it.copy(checkingRepoKey = saved.storageKey) }
            try {
                TrackedRepoUpdateChecker.checkSingle(
                    context = getApplication(),
                    saved = saved,
                    supportedAbis = _uiState.value.deviceAbis
                ).onSuccess { updated ->
                    val msg = when {
                        updated.lastAssetMatchKind == ReleaseAssetCompatibility.UNSUPPORTED ->
                            "${updated.repo} ${updated.lastTagName}: no compatible ABI or universal build"
                        updated.lastAssetMatchKind == ReleaseAssetCompatibility.NO_ASSETS ->
                            "${updated.repo} ${updated.lastTagName}: no APK or ZIP files"
                        updated.hasUpdateAvailable -> "Update available: ${updated.repo} ${updated.lastTagName}"
                        updated.isUpToDate -> "${updated.repo} is up to date (${updated.lastTagName})"
                        updated.lastTagName.isNotBlank() -> "${updated.repo} latest: ${updated.lastTagName}"
                        else -> "${updated.repo} checked"
                    }
                    showToast(msg)
                }.onFailure { err ->
                    showToast(err.message ?: "Failed to check ${saved.fullName}")
                }
            } finally {
                _gitHubImportState.update { state ->
                    if (state.checkingRepoKey == saved.storageKey) {
                        state.copy(checkingRepoKey = null)
                    } else {
                        state
                    }
                }
            }
        }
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
        val deviceAbis = _uiState.value.deviceAbis
        val resolution = GitHubReleaseClient.resolvePreferredAsset(release, deviceAbis)
        val classification = GitHubReleaseClient.classifyAsset(asset, deviceAbis)
        val now = System.currentTimeMillis()
        _gitHubImportState.update {
            it.copy(
                latestRelease = null,
                latestResolution = null,
                errorMessage = null
            )
        }
        val selectedMatchKind = when (classification.category) {
            AssetAbiCategory.SPLIT_ABI_MATCH -> ReleaseAssetCompatibility.SPLIT_ABI
            AssetAbiCategory.UNIVERSAL_EXPLICIT -> ReleaseAssetCompatibility.UNIVERSAL
            AssetAbiCategory.UNTAGGED -> ReleaseAssetCompatibility.UNTAGGED
            AssetAbiCategory.INCOMPATIBLE_ABI -> ReleaseAssetCompatibility.UNSUPPORTED
        }
        val selectedAbi = when (classification.category) {
            AssetAbiCategory.SPLIT_ABI_MATCH -> classification.matchedAbi
            AssetAbiCategory.UNIVERSAL_EXPLICIT -> "universal"
            AssetAbiCategory.UNTAGGED -> ""
            AssetAbiCategory.INCOMPATIBLE_ABI -> classification.detectedAbis.joinToString(" / ")
        }
        viewModelScope.launch {
            settingsStore.upsertSavedGitHubRepo(
                SavedGitHubRepo(
                    owner = release.owner,
                    repo = release.repo,
                    lastTagName = release.tagName,
                    lastAssetName = asset.name,
                    lastAssetSizeBytes = asset.sizeBytes,
                    lastPublishedAt = release.publishedAt,
                    addedAtMillis = now,
                    lastCheckedAtMillis = now,
                    lastAssetMatchKind = selectedMatchKind,
                    lastAssetAbi = selectedAbi,
                    lastReleaseAssetCount = release.assets.size,
                    lastAssetHint = if (selectedMatchKind == ReleaseAssetCompatibility.UNSUPPORTED) {
                        resolution.hintMessage
                    } else {
                        ""
                    },
                    isPrivate = release.isPrivate
                )
            )
        }
        val targetDownloadUrl = if (release.isPrivate && asset.apiUrl.isNotBlank()) {
            asset.apiUrl
        } else {
            asset.downloadUrl
        }
        val repoKey = "${release.owner.lowercase()}/${release.repo.lowercase()}"
        _prefilledImportUrl.value = asset.downloadUrl
        downloadFromUrl(
            rawUrl = targetDownloadUrl,
            expectedFileName = asset.name,
            targetRepoKey = repoKey,
            onDownloaded = {
                viewModelScope.launch {
                    settingsStore.markGitHubRepoDownloaded(
                        owner = release.owner,
                        repo = release.repo,
                        tagName = release.tagName
                    )
                }
            }
        ) { errMsg ->
            _gitHubImportState.update { it.copy(errorMessage = errMsg) }
        }
    }

    fun openArtifactsForRepo(saved: SavedGitHubRepo) {
        val ref = GitHubRepoRef.create(saved.owner, saved.repo) ?: return
        fetchAndDownloadGitHubArtifacts(
            target = GitHubActionsUrlTarget(owner = ref.owner, repo = ref.repo),
            forceOpenChooser = true,
            onError = { msg -> showToast(msg) }
        )
    }

    fun downloadGitHubArtifact(artifact: GitHubArtifact) {
        _artifactPickerState.value = null
        val repoKey = if (artifact.owner.isNotBlank() && artifact.repo.isNotBlank()) {
            "${artifact.owner.lowercase()}/${artifact.repo.lowercase()}"
        } else null
        if (artifact.owner.isNotBlank() && artifact.repo.isNotBlank()) {
            viewModelScope.launch {
                settingsStore.upsertSavedGitHubRepo(
                    SavedGitHubRepo(
                        owner = artifact.owner,
                        repo = artifact.repo,
                        addedAtMillis = System.currentTimeMillis()
                    )
                )
            }
        }
        downloadFromUrl(
            rawUrl = artifact.archiveDownloadUrl,
            expectedFileName = artifact.displayZipName,
            targetRepoKey = repoKey,
            isFromArtifact = true,
            forceRedownload = false,
            onDownloaded = {
                if (artifact.owner.isNotBlank() && artifact.repo.isNotBlank()) {
                    viewModelScope.launch {
                        val label = artifact.shortSha.ifBlank { "ci-${artifact.id}" }
                        settingsStore.markGitHubRepoDownloaded(
                            owner = artifact.owner,
                            repo = artifact.repo,
                            tagName = label
                        )
                    }
                }
            }
        ) { errMsg ->
            _gitHubImportState.update { it.copy(errorMessage = errMsg) }
        }
    }

    fun fetchAndDownloadGitHubArtifacts(
        target: GitHubActionsUrlTarget,
        forceOpenChooser: Boolean = false,
        onError: (String) -> Unit = {}
    ) {
        val ref = target.repoRef
        activeGitHubFetchJob?.cancel()
        _importTaskState.value = ImportTaskState(
            phase = ImportTaskPhase.FETCHING,
            targetRepoKey = ref.storageKey,
            title = ref.fullName,
            statusText = if (target.artifactId != null) "Preparing artifact…" else "Fetching CI artifacts…",
            isFromArtifact = true
        )
        _gitHubImportState.update {
            it.copy(
                isFetchingRelease = true,
                activeRepoKey = ref.storageKey,
                errorMessage = null
            )
        }
        activeGitHubFetchJob = viewModelScope.launch {
            settingsStore.upsertSavedGitHubRepo(
                SavedGitHubRepo(
                    owner = ref.owner,
                    repo = ref.repo,
                    addedAtMillis = System.currentTimeMillis()
                )
            )
            val patToken = gitHubPat.loadSavedToken()
            // Direct artifact URL -> download straight away
            val directZipUrl = target.apiArtifactZipUrl
            if (directZipUrl != null) {
                activeGitHubFetchJob = null
                _gitHubImportState.update { it.copy(isFetchingRelease = false, activeRepoKey = null) }
                if (patToken.isNullOrBlank()) {
                    val msg = "GitHub requires a token to download Actions artifacts. Add one in Settings."
                    _importTaskState.update { it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg) }
                    onError(msg)
                    showToast(msg)
                    return@launch
                }
                downloadFromUrl(
                    rawUrl = directZipUrl,
                    expectedFileName = "${ref.repo}_artifact_${target.artifactId}.zip",
                    targetRepoKey = ref.storageKey,
                    isFromArtifact = true,
                    onError = onError
                )
                return@launch
            }

            val result = runCatching {
                GitHubReleaseClient.fetchRepoArtifacts(
                    ref = ref,
                    authToken = patToken,
                    workflowRunId = target.workflowRunId
                )
            }
            activeGitHubFetchJob = null
            _gitHubImportState.update { it.copy(isFetchingRelease = false, activeRepoKey = null) }

            result.onSuccess { artifactsResult ->
                if (artifactsResult.artifacts.isEmpty()) {
                    val msg = "No active Actions artifacts found for ${ref.fullName}."
                    _importTaskState.update { it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg) }
                    onError(msg)
                    showToast(msg)
                    return@onSuccess
                }
                val resolution = GitHubReleaseClient.resolvePreferredArtifact(
                    artifacts = artifactsResult.artifacts,
                    supportedAbis = _uiState.value.deviceAbis
                )
                if (!forceOpenChooser && resolution.preferredArtifact != null && !resolution.isAmbiguous) {
                    downloadGitHubArtifact(resolution.preferredArtifact)
                } else {
                    _importTaskState.value = ImportTaskState()
                    _artifactPickerState.value = GitHubArtifactPickerState(
                        owner = ref.owner,
                        repo = ref.repo,
                        artifacts = artifactsResult.artifacts,
                        workflowRunId = target.workflowRunId,
                        reason = if (forceOpenChooser) {
                            "Choose an active workflow artifact to download."
                        } else {
                            resolution.reason
                        }
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Failed to load Actions artifacts."
                _importTaskState.update { it.copy(phase = ImportTaskPhase.ERROR, errorMessage = msg) }
                _gitHubImportState.update { it.copy(errorMessage = msg) }
                onError(msg)
                showToast(msg)
            }
        }
    }

    fun openDownloadedGitHubRepo(
        saved: SavedGitHubRepo,
        matchedEntry: LocalArchiveEntry?,
        knownPackageName: String? = null
    ) {
        val localFileFromEntry = matchedEntry?.filePath?.takeIf { it.isNotBlank() }?.let(::File)
            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
        if (localFileFromEntry != null) {
            val kind = if (localFileFromEntry.name.endsWith(".zip", ignoreCase = true)) {
                RemoteDownloadKind.ZIP
            } else {
                RemoteDownloadKind.APK
            }
            handleReadyDownloadedFile(
                file = localFileFromEntry,
                displayName = localFileFromEntry.name,
                kind = kind,
                isFreshDownload = false,
                targetRepoKey = saved.storageKey,
                onError = { errMsg -> _gitHubImportState.update { it.copy(errorMessage = errMsg) } }
            )
            return
        }
        val uriFromEntry = matchedEntry?.uriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (uriFromEntry != null) {
            val pkg = knownPackageName?.takeIf { it.isNotBlank() }
            if (pkg != null) {
                val launchIntent = getApplication<Application>().packageManager.getLaunchIntentForPackage(pkg)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { getApplication<Application>().startActivity(launchIntent) }
                    return
                }
            }
            byoApk.loadApkFromUri(uriFromEntry, deleteSourceAfterSign = false, openDrawer = true)
            return
        }
        val recordedFile = settings.value.downloadedFiles.firstOrNull { record ->
            (saved.lastAssetName.isNotBlank() &&
                record.fileName.equals(saved.lastAssetName, ignoreCase = true)) ||
                record.normalizedUrl.contains("/${saved.owner}/${saved.repo}/", ignoreCase = true)
        }?.let { record ->
            File(record.filePath).takeIf { it.exists() && it.isFile && it.length() > 0L }
        }
        if (recordedFile != null) {
            val kind = if (recordedFile.name.endsWith(".zip", ignoreCase = true)) {
                RemoteDownloadKind.ZIP
            } else {
                RemoteDownloadKind.APK
            }
            handleReadyDownloadedFile(
                file = recordedFile,
                displayName = recordedFile.name,
                kind = kind,
                isFreshDownload = false,
                targetRepoKey = saved.storageKey,
                onError = { errMsg -> _gitHubImportState.update { it.copy(errorMessage = errMsg) } }
            )
            return
        }
        val pkg = knownPackageName?.takeIf { it.isNotBlank() }
        if (pkg != null) {
            val launchIntent = getApplication<Application>().packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { getApplication<Application>().startActivity(launchIntent) }
                return
            }
        }
        refreshAndDownloadGitHubRepo(saved, showPickerOnly = false)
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
        val deviceAbis = _uiState.value.deviceAbis
        activeGitHubFetchJob?.cancel()
        _gitHubImportState.value = GitHubImportUiState(
            isFetchingRelease = true,
            activeRepoKey = ref.storageKey,
            latestRelease = null,
            latestResolution = null,
            deviceAbis = deviceAbis,
            errorMessage = null
        )

        activeGitHubFetchJob = viewModelScope.launch {
            val nowAdded = System.currentTimeMillis()
            // Add any GitHub repository URL to the tracking list immediately by default.
            settingsStore.upsertSavedGitHubRepo(
                SavedGitHubRepo(
                    owner = ref.owner,
                    repo = ref.repo,
                    addedAtMillis = nowAdded
                )
            )
            val patToken = gitHubPat.loadSavedToken()
            val result = runCatching { GitHubReleaseClient.fetchLatestRelease(ref, authToken = patToken) }
            activeGitHubFetchJob = null
            result.onSuccess { release ->
                val resolution = GitHubReleaseClient.resolvePreferredAsset(
                    release = release,
                    supportedAbis = deviceAbis
                )
                val preferred = resolution.preferredAsset
                val now = System.currentTimeMillis()
                settingsStore.upsertSavedGitHubRepo(
                    SavedGitHubRepo(
                        owner = release.owner,
                        repo = release.repo,
                        lastTagName = release.tagName,
                        lastAssetName = preferred?.name.orEmpty(),
                        lastAssetSizeBytes = preferred?.sizeBytes ?: 0L,
                        lastPublishedAt = release.publishedAt,
                        addedAtMillis = now,
                        lastCheckedAtMillis = now,
                        lastAssetMatchKind = resolution.matchKind,
                        lastAssetAbi = resolution.matchedAbi,
                        lastReleaseAssetCount = release.assets.size,
                        lastAssetHint = resolution.hintMessage,
                        isPrivate = release.isPrivate
                    )
                )

                if (release.assets.isEmpty()) {
                    // Fallback to GitHub Actions artifacts if a token is connected
                    if (!patToken.isNullOrBlank()) {
                        activeGitHubFetchJob = null
                        fetchAndDownloadGitHubArtifacts(
                            target = GitHubActionsUrlTarget(owner = ref.owner, repo = ref.repo),
                            forceOpenChooser = false,
                            onError = onError
                        )
                        return@onSuccess
                    }
                    val msg = "${release.fullName} ${release.tagName} has no APK or ZIP assets."
                    _gitHubImportState.value = GitHubImportUiState(
                        deviceAbis = deviceAbis,
                        errorMessage = msg
                    )
                    onError(msg)
                    showToast(msg)
                    return@onSuccess
                }

                // Always open picker when explicitly requested (if multiple assets OR unsupported so user sees the warning & chooses).
                if (showPickerOnly && (release.assets.size > 1 || !resolution.isSupported)) {
                    _gitHubImportState.value = GitHubImportUiState(
                        latestRelease = release,
                        latestResolution = resolution,
                        deviceAbis = deviceAbis
                    )
                    return@onSuccess
                }

                // If neither a matching split ABI nor universal asset is available, never auto-download.
                // Let the user explicitly pick an asset or cancel.
                if (preferred == null || !resolution.isSupported) {
                    _gitHubImportState.value = GitHubImportUiState(
                        latestRelease = release,
                        latestResolution = resolution,
                        deviceAbis = deviceAbis
                    )
                    showToast(resolution.hintMessage.ifBlank { "No compatible ABI or universal asset found." })
                    return@onSuccess
                }

                val target = preferred
                _gitHubImportState.value = GitHubImportUiState(deviceAbis = deviceAbis)
                val tagLabel = release.tagName.ifBlank { "latest" }
                val fetchMsg = when {
                    resolution.matchKind == ReleaseAssetCompatibility.SPLIT_ABI &&
                        resolution.matchedAbi.isNotBlank() ->
                        "Fetching ${release.fullName} $tagLabel (${resolution.matchedAbi})"
                    resolution.matchKind == ReleaseAssetCompatibility.UNIVERSAL &&
                        resolution.usedUniversalFallback ->
                        "No ${deviceAbis.firstOrNull().orEmpty()} split — using universal (${target.name})"
                    else ->
                        "Fetching ${release.fullName} $tagLabel (${target.name})"
                }
                showToast(fetchMsg)
                _prefilledImportUrl.value = target.downloadUrl
                val targetDownloadUrl = if (release.isPrivate && target.apiUrl.isNotBlank()) {
                    target.apiUrl
                } else {
                    target.downloadUrl
                }
                downloadFromUrl(
                    rawUrl = targetDownloadUrl,
                    expectedFileName = target.name,
                    targetRepoKey = "${release.owner.lowercase()}/${release.repo.lowercase()}",
                    onDownloaded = {
                        viewModelScope.launch {
                            settingsStore.markGitHubRepoDownloaded(
                                owner = release.owner,
                                repo = release.repo,
                                tagName = release.tagName
                            )
                        }
                    }
                ) { errMsg ->
                    _gitHubImportState.update { it.copy(errorMessage = errMsg) }
                    onError(errMsg)
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Failed to fetch latest release from GitHub."
                // If there is no latest release (common for CI-only repos), automatically check Actions artifacts.
                if (msg.contains("No latest release", ignoreCase = true) && !patToken.isNullOrBlank()) {
                    fetchAndDownloadGitHubArtifacts(
                        target = GitHubActionsUrlTarget(owner = ref.owner, repo = ref.repo),
                        forceOpenChooser = false,
                        onError = onError
                    )
                    return@onFailure
                }
                _gitHubImportState.value = GitHubImportUiState(
                    deviceAbis = deviceAbis,
                    errorMessage = msg
                )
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
        val actionsTarget = GitHubActionsUrlTarget.parse(extracted)
        val isDirectAsset = extracted.substringBefore('?').substringBefore('#').lowercase().let {
            it.contains("/releases/download/") || it.endsWith(".apk") || it.endsWith(".zip")
        }
        val ghRef = if (!isDirectAsset && actionsTarget == null) GitHubRepoRef.parseFromGitHubUrl(extracted) else null
        when {
            actionsTarget != null -> fetchAndDownloadGitHubArtifacts(actionsTarget)
            ghRef != null -> addAndDownloadGitHubRepo(ghRef.owner, ghRef.repo)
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
        gitHubPat.refreshNotificationStatus()
    }

    fun unknownSourcesIntent() = installManager.unknownSourcesSettingsIntent()

    fun fallbackAppDetailsIntent() = installManager.fallbackAppDetailsIntent()

    suspend fun listPackages(scope: PackageScope): List<ManagedPackageInfo> {
        val real = packageController.listPackages(scope)
        if (!debugSeedsEnabled) return real
        val existingIds = real.mapTo(mutableSetOf()) { it.packageId.lowercase() }
        val seeded = DebugSeedData.installedPackages(scope)
            .filterNot { it.packageId.lowercase() in existingIds }
        return (real + seeded).sortedBy { it.displayName.lowercase() }
    }

    fun executePackageAction(
        action: PackageAction,
        onComplete: ((PackageActionResult) -> Unit)? = null
    ) {
        if (debugSeedsEnabled && DebugSeedData.isDebugPackageId(action.packageId)) {
            val msg = "Sample app (debug seed)"
            showToast(msg)
            onComplete?.invoke(PackageActionResult.Success(msg))
            return
        }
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
                    keyBackup.refreshExportBundle()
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
