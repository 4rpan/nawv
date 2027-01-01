package nawv.ui

import android.Manifest
import android.app.Application
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import nawv.data.local.NawvSettings
import nawv.data.local.SettingsDataStore
import nawv.installer.ApkInstallManager
import nawv.signing.ApkSignManager
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LocalEntryType {
    APK,
    ZIP
}

enum class ExploreFileFilter(val label: String) {
    ALL("All"),
    APK("APK"),
    ZIP("ZIP")
}

enum class ExploreFolderKind {
    ALL,
    DOWNLOADS,
    NAWV,
    CACHE,
    CUSTOM
}

data class ExploreFolder(
    val id: String,
    val label: String,
    val kind: ExploreFolderKind,
    val uriString: String? = null,
    val pathString: String? = null,
    val isGranted: Boolean = true
)

data class LocalArchiveEntry(
    val id: String,
    val rawFileName: String,
    val displayName: String,
    val type: LocalEntryType,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val folderId: String,
    val folderLabel: String,
    val relativeSubPath: String,
    val uriString: String? = null,
    val filePath: String? = null,
    val parentDocUriString: String? = null,
    val treeUriString: String? = null,
    val isInLocalCache: Boolean = false,
    val packageName: String? = null,
    val versionCode: Long = 0L,
    val isSigned: Boolean = false,
    val isInstalled: Boolean = false,
    val isLaunchable: Boolean = false
)

data class LocalExplorerUiState(
    val hasStorageAccess: Boolean = false,
    val folders: List<ExploreFolder> = listOf(
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_ALL,
            label = "All",
            kind = ExploreFolderKind.ALL,
            isGranted = false
        ),
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_DOWNLOADS,
            label = "Download",
            kind = ExploreFolderKind.DOWNLOADS,
            isGranted = false
        ),
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_CACHE,
            label = "Cache",
            kind = ExploreFolderKind.CACHE,
            isGranted = false
        ),
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_NAWV,
            label = "nawv",
            kind = ExploreFolderKind.NAWV,
            isGranted = false
        )
    ),
    val selectedFolderId: String = LocalExplorerController.FOLDER_ID_ALL,
    val entries: List<LocalArchiveEntry> = emptyList(),
    val fileFilter: ExploreFileFilter = ExploreFileFilter.ALL,
    val searchQuery: String = "",
    val isScanning: Boolean = false,
    val unzippingIds: Set<String> = emptySet(),
    val isImportingZip: Boolean = false,
    val installingIds: Set<String> = emptySet(),
    val deletingIds: Set<String> = emptySet(),
    val showStartupPermissionPrompt: Boolean = false,
    val localCachePathLabel: String = "",
    val nawvDownloadPathLabel: String = "",
    val statusMessage: String? = null,
    val errorMessage: String? = null
) {
    val selectedFolder: ExploreFolder?
        get() = folders.firstOrNull { it.id == selectedFolderId }

    val downloadsFolder: ExploreFolder
        get() = folders.first { it.kind == ExploreFolderKind.DOWNLOADS }

    val filteredEntries: List<LocalArchiveEntry>
        get() {
            val q = searchQuery.trim().lowercase()
            return entries.filter { item ->
                val matchesFolder = selectedFolderId == LocalExplorerController.FOLDER_ID_ALL ||
                    item.folderId == selectedFolderId
                val matchesType = when (fileFilter) {
                    ExploreFileFilter.ALL -> true
                    ExploreFileFilter.APK -> item.type == LocalEntryType.APK
                    ExploreFileFilter.ZIP -> item.type == LocalEntryType.ZIP
                }
                val matchesQuery = q.isEmpty() ||
                    item.displayName.lowercase().contains(q) ||
                    item.rawFileName.lowercase().contains(q) ||
                    item.relativeSubPath.lowercase().contains(q)
                matchesFolder && matchesType && matchesQuery
            }
        }
}

class LocalExplorerController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val settingsStore: SettingsDataStore,
    private val installManager: ApkInstallManager,
    private val signManager: ApkSignManager,
    private val onRequestInstallPermission: () -> Unit,
    private val onShowToast: (String) -> Unit
) {
    private val _uiState = MutableStateFlow(
        LocalExplorerUiState(
            hasStorageAccess = hasStorageAccess(),
            localCachePathLabel = DISPLAY_CACHE_PATH,
            nawvDownloadPathLabel = DISPLAY_DOWNLOAD_PATH
        )
    )
    val uiState: StateFlow<LocalExplorerUiState> = _uiState.asStateFlow()

    private var startupPromptShown = false
    private var debugSeedsEnabled = false
    private val dismissedDebugEntryIds = mutableSetOf<String>()
    private val dismissedDebugFolderIds = mutableSetOf<String>()
    private var latestSettings: NawvSettings = NawvSettings()
    private var settingsInitialized = false
    private var activeScanJob: Job? = null
    private val zipApkPresenceCache = ConcurrentHashMap<ZipScanCacheKey, Boolean>()
    private val apkMetaCache = ConcurrentHashMap<ZipScanCacheKey, ApkScanMeta>()

    private data class ZipScanCacheKey(
        val id: String,
        val sizeBytes: Long,
        val lastModifiedMillis: Long
    )

    private data class ApkScanMeta(
        val packageName: String,
        val versionCode: Long,
        val isSigned: Boolean
    )

    val homeStorageRoot: File
        get() = Environment.getExternalStorageDirectory()

    val nawvRootDir: File
        get() = File(homeStorageRoot, "Nawv")

    val nawvCacheDir: File
        get() = File(nawvRootDir, "Cache")

    val nawvDownloadDir: File
        get() = File(nawvRootDir, "Download")

    val deviceDownloadsDir: File
        get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /**
     * Points directly to /storage/emulated/0/Nawv/Cache once storage access is granted
     * (never Android/data). Falls back to internal cacheDir/local only before permission is granted.
     */
    val localCacheDir: File
        get() = if (hasStorageAccess()) {
            ensureNawvDirectories()
            nawvCacheDir
        } else {
            File(application.cacheDir, "local").apply { mkdirs() }
        }

    init {
        if (hasStorageAccess()) {
            ensureNawvDirectories()
        }
        scope.launch {
            settingsStore.settingsFlow.collectLatest { settings ->
                val foldersChanged = !settingsInitialized ||
                    settings.extraScanFolderUris != latestSettings.extraScanFolderUris ||
                    settings.downloadsFolderUri != latestSettings.downloadsFolderUri
                latestSettings = settings
                settingsInitialized = true
                if (foldersChanged) {
                    rebuildFoldersAndRefresh(settings)
                }
            }
        }
    }

    fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readOk = ContextCompat.checkSelfPermission(
                application,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            val writeOk = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(
                    application,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            readOk && writeOk
        }
    }

    fun storageAccessSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${application.packageName}")
            )
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${application.packageName}")
            )
        }
    }

    fun fallbackAllFilesIntent(): Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    } else {
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${application.packageName}")
        )
    }

    fun ensureNawvDirectories() {
        runCatching {
            if (!nawvRootDir.exists()) nawvRootDir.mkdirs()
            if (!nawvCacheDir.exists()) nawvCacheDir.mkdirs()
            if (!nawvDownloadDir.exists()) nawvDownloadDir.mkdirs()
        }
    }

    fun onPermissionCheckResume() {
        val grantedNow = hasStorageAccess()
        val wasGranted = _uiState.value.hasStorageAccess
        if (grantedNow) {
            ensureNawvDirectories()
        }
        if (grantedNow != wasGranted) {
            rebuildFoldersAndRefresh(latestSettings)
        } else if (grantedNow) {
            refresh()
        }
    }

    fun onLegacyPermissionsResult(granted: Boolean) {
        if (granted) {
            ensureNawvDirectories()
            _uiState.update { it.copy(showStartupPermissionPrompt = false, errorMessage = null) }
            onShowToast("Created Nawv/Cache & Nawv/Download")
        }
        rebuildFoldersAndRefresh(latestSettings)
    }

    fun dismissStartupPrompt() {
        _uiState.update { it.copy(showStartupPermissionPrompt = false) }
    }

    fun openStoragePermissionPrompt() {
        _uiState.update { it.copy(showStartupPermissionPrompt = true) }
    }

    fun selectFolder(folderId: String) {
        _uiState.update {
            it.copy(
                selectedFolderId = folderId,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    fun setFileFilter(filter: ExploreFileFilter) {
        _uiState.update { it.copy(fileFilter = filter) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun onExtraFolderGranted(uri: Uri) {
        val uriStr = uri.toString()
        persistTreePermission(uri)
        val resolvedFile = resolvePrimaryStorageFile(uri)
        if (resolvedFile != null) {
            val resolvedCanonical = runCatching { resolvedFile.canonicalPath }.getOrNull()
            val dlCanonical = runCatching { deviceDownloadsDir.canonicalPath }.getOrNull()
            val nawvRootCanonical = runCatching { nawvRootDir.canonicalPath }.getOrNull()
            val nawvDlCanonical = runCatching { nawvDownloadDir.canonicalPath }.getOrNull()
            val nawvCacheCanonical = runCatching { nawvCacheDir.canonicalPath }.getOrNull()
            when (resolvedCanonical) {
                dlCanonical -> {
                    onShowToast("Already included in Download")
                    selectFolder(FOLDER_ID_DOWNLOADS)
                    return
                }
                nawvRootCanonical, nawvDlCanonical -> {
                    onShowToast("Already included in nawv")
                    selectFolder(FOLDER_ID_NAWV)
                    return
                }
                nawvCacheCanonical -> {
                    onShowToast("Already included in Cache")
                    selectFolder(FOLDER_ID_CACHE)
                    return
                }
            }
        }
        scope.launch {
            settingsStore.addExtraScanFolderUri(uriStr)
            _uiState.update {
                it.copy(
                    selectedFolderId = customFolderId(uriStr),
                    errorMessage = null
                )
            }
            val name = resolveFolderLabel(uri)
            onShowToast("Added $name")
        }
    }

    fun removeExtraFolder(uriString: String) {
        if (uriString == DebugSeedData.DEBUG_FOLDER_URI_PROJECTS) {
            dismissedDebugFolderIds.add(DebugSeedData.DEBUG_FOLDER_ID_PROJECTS)
            _uiState.update { state ->
                val removedId = DebugSeedData.DEBUG_FOLDER_ID_PROJECTS
                state.copy(
                    folders = state.folders.filterNot { it.id == removedId },
                    entries = state.entries.filterNot { it.folderId == removedId },
                    selectedFolderId = if (state.selectedFolderId == removedId) {
                        FOLDER_ID_ALL
                    } else {
                        state.selectedFolderId
                    }
                )
            }
            onShowToast("Folder removed")
            return
        }
        scope.launch {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                application.contentResolver.releasePersistableUriPermission(Uri.parse(uriString), flags)
            }
            settingsStore.removeExtraScanFolderUri(uriString)
            _uiState.update { state ->
                val removedId = customFolderId(uriString)
                state.copy(
                    selectedFolderId = if (state.selectedFolderId == removedId) {
                        FOLDER_ID_ALL
                    } else {
                        state.selectedFolderId
                    }
                )
            }
            onShowToast("Folder removed")
        }
    }

    fun enableDebugSeeds() {
        if (debugSeedsEnabled) return
        debugSeedsEnabled = true
        rebuildFoldersAndRefresh(latestSettings)
    }

    fun refresh() {
        if (hasStorageAccess()) {
            ensureNawvDirectories()
        }
        triggerScan(_uiState.value.folders)
    }

    private fun triggerScan(folders: List<ExploreFolder>) {
        activeScanJob?.cancel()
        activeScanJob = scope.launch {
            scanFolders(folders)
        }
    }

    fun unzipEntry(entry: LocalArchiveEntry) {
        if (entry.type != LocalEntryType.ZIP) return
        if (DebugSeedData.isDebugId(entry.id)) {
            onShowToast("Sample archive (debug seed)")
            return
        }
        if (entry.id in _uiState.value.unzippingIds) return

        scope.launch {
            _uiState.update {
                it.copy(
                    unzippingIds = it.unzippingIds + entry.id,
                    errorMessage = null,
                    statusMessage = "Unzipping ${entry.rawFileName}…"
                )
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    if (entry.filePath != null) {
                        unzipFileArchive(File(entry.filePath))
                    } else if (entry.uriString != null) {
                        unzipSafArchive(entry)
                    } else {
                        throw IllegalStateException("Archive location is unavailable.")
                    }
                }
            }
            _uiState.update { it.copy(unzippingIds = it.unzippingIds - entry.id) }
            result.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        statusMessage = outcome.message,
                        errorMessage = null
                    )
                }
                onShowToast(outcome.message)
                scanFolders(_uiState.value.folders)
            }.onFailure { err ->
                val msg = err.message ?: "Failed to unzip archive."
                _uiState.update {
                    it.copy(
                        statusMessage = null,
                        errorMessage = msg
                    )
                }
                onShowToast(msg)
            }
        }
    }

    fun importZipFromFile(
        zipFile: File,
        onError: (String) -> Unit,
        onSuccess: () -> Unit
    ) {
        if (_uiState.value.isImportingZip) return
        scope.launch {
            _uiState.update {
                it.copy(
                    isImportingZip = true,
                    errorMessage = null,
                    statusMessage = "Extracting ${zipFile.name} to Nawv/Download…"
                )
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    if (!zipFile.exists()) {
                        throw IllegalStateException("File not found: ${zipFile.absolutePath}")
                    }
                    if (!zipFile.isFile) {
                        throw IllegalStateException("Path is a folder, not a ZIP file.")
                    }
                    if (!zipFile.canRead()) {
                        throw IllegalStateException("Cannot read file — check storage permission.")
                    }
                    if (!ZipCentralDirectoryScanner.containsApkEntry(zipFile)) {
                        return@withContext UnzipOutcome(
                            extractedApkCount = 0,
                            zipDeleted = false,
                            message = "No APK inside ${zipFile.name}"
                        )
                    }
                    ensureNawvDirectories()
                    val targetDir = nawvDownloadDir.apply { mkdirs() }
                    unzipFileArchive(
                        zipFile = zipFile,
                        destinationDir = targetDir,
                        deleteSourceZip = false
                    )
                }
            }
            _uiState.update { it.copy(isImportingZip = false) }
            result.onSuccess { outcome ->
                if (outcome.extractedApkCount > 0) {
                    _uiState.update {
                        it.copy(
                            selectedFolderId = FOLDER_ID_NAWV,
                            statusMessage = outcome.message,
                            errorMessage = null
                        )
                    }
                    onShowToast("Extracted ${outcome.extractedApkCount} APK${if (outcome.extractedApkCount > 1) "s" else ""} to Nawv/Download")
                    scanFolders(_uiState.value.folders)
                    onSuccess()
                } else {
                    val msg = "No APK found inside ${zipFile.name}"
                    _uiState.update { it.copy(statusMessage = null, errorMessage = msg) }
                    onError(msg)
                    onShowToast(msg)
                }
            }.onFailure { err ->
                val msg = err.message ?: "Failed to extract ZIP archive."
                _uiState.update { it.copy(statusMessage = null, errorMessage = msg) }
                onError(msg)
                onShowToast(msg)
            }
        }
    }

    fun openInstalledPackage(packageName: String) {
        if (packageName.isBlank()) return
        val intent = application.packageManager.getLaunchIntentForPackage(packageName)
        if (intent == null) {
            onShowToast("This app has no launchable activity")
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            application.startActivity(intent)
        }.onFailure { err ->
            onShowToast(err.message ?: "Could not open app")
        }
    }

    /**
     * Installs an APK directly with zero re-signing — used for Cache APKs
     * and already-signed APKs when the user taps "Install".
     */
    fun installLocalApkDirectly(entry: LocalArchiveEntry) {
        if (DebugSeedData.isDebugId(entry.id)) {
            onShowToast("Sample APK (debug seed)")
            return
        }
        val path = entry.filePath
        val uriStr = entry.uriString
        if (path == null && uriStr == null) return
        if (!installManager.canRequestPackageInstalls()) {
            onRequestInstallPermission()
            return
        }
        if (entry.id in _uiState.value.installingIds) return

        scope.launch {
            _uiState.update {
                it.copy(
                    installingIds = it.installingIds + entry.id,
                    errorMessage = null
                )
            }
            val outcome = runCatching {
                val targetFile = withContext(Dispatchers.IO) {
                    if (path != null) {
                        val f = File(path)
                        if (!f.exists()) throw IllegalStateException("APK file is missing")
                        f
                    } else {
                        val stagingDir = File(application.cacheDir, "direct_install").apply { mkdirs() }
                        val staged = File(stagingDir, "install.apk")
                        application.contentResolver.openInputStream(Uri.parse(uriStr!!))?.use { input ->
                            FileOutputStream(staged).use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                            }
                        } ?: throw IllegalStateException("Could not open APK file")
                        staged
                    }
                }
                installManager.installApk(
                    apkFile = targetFile,
                    expectedPackageName = entry.packageName.orEmpty(),
                    displayLabel = entry.displayName
                )
            }
            _uiState.update { it.copy(installingIds = it.installingIds - entry.id) }
            outcome.onFailure { err ->
                val msg = err.message ?: "Could not start installer."
                _uiState.update { it.copy(errorMessage = msg) }
                onShowToast(msg)
                refresh()
            }
        }
    }

    /**
     * Deletes a single APK file from storage.
     */
    fun deleteInstalledApk(entry: LocalArchiveEntry) {
        if (entry.type != LocalEntryType.APK) return
        if (DebugSeedData.isDebugId(entry.id)) {
            dismissedDebugEntryIds.add(entry.id)
            _uiState.update { state ->
                state.copy(entries = state.entries.filterNot { it.id == entry.id })
            }
            onShowToast("Deleted ${entry.rawFileName}")
            return
        }
        if (entry.id in _uiState.value.deletingIds) return

        scope.launch {
            _uiState.update {
                it.copy(
                    deletingIds = it.deletingIds + entry.id,
                    errorMessage = null
                )
            }
            val deleted = withContext(Dispatchers.IO) {
                deleteApkEntryFile(entry)
            }
            _uiState.update { state ->
                state.copy(
                    deletingIds = state.deletingIds - entry.id,
                    entries = if (deleted) {
                        state.entries.filterNot { it.id == entry.id }
                    } else {
                        state.entries
                    },
                    errorMessage = if (deleted) state.errorMessage else "Could not delete ${entry.rawFileName}"
                )
            }
            if (deleted) {
                onShowToast("Deleted ${entry.rawFileName}")
            } else {
                onShowToast("Could not delete ${entry.rawFileName}")
            }
        }
    }

    /**
     * Bulk-deletes multiple installed APK installer files from storage.
     */
    fun deleteInstalledApks(targets: List<LocalArchiveEntry>) {
        val currentDeleting = _uiState.value.deletingIds
        val validTargets = targets.filter {
            it.type == LocalEntryType.APK && it.isInstalled && it.id !in currentDeleting
        }
        if (validTargets.isEmpty()) return
        val targetIds = validTargets.mapTo(mutableSetOf()) { it.id }

        scope.launch {
            _uiState.update {
                it.copy(
                    deletingIds = it.deletingIds + targetIds,
                    errorMessage = null
                )
            }
            val (deletedIds, failedCount) = withContext(Dispatchers.IO) {
                val removed = mutableSetOf<String>()
                var failed = 0
                for (entry in validTargets) {
                    if (DebugSeedData.isDebugId(entry.id)) {
                        dismissedDebugEntryIds.add(entry.id)
                        removed.add(entry.id)
                    } else if (deleteApkEntryFile(entry)) {
                        removed.add(entry.id)
                    } else {
                        failed++
                    }
                }
                removed to failed
            }
            _uiState.update { state ->
                state.copy(
                    deletingIds = state.deletingIds - targetIds,
                    entries = if (deletedIds.isNotEmpty()) {
                        state.entries.filterNot { it.id in deletedIds }
                    } else {
                        state.entries
                    },
                    errorMessage = when {
                        deletedIds.isEmpty() -> "Could not delete selected APKs"
                        failedCount > 0 -> "$failedCount APK${if (failedCount > 1) "s" else ""} could not be deleted"
                        else -> state.errorMessage
                    }
                )
            }
            val deletedCount = deletedIds.size
            val msg = when {
                deletedCount == 0 -> "Could not delete selected APKs"
                failedCount > 0 -> "Deleted $deletedCount · $failedCount failed"
                else -> "Deleted $deletedCount installed APK${if (deletedCount > 1) "s" else ""}"
            }
            onShowToast(msg)
        }
    }

    private fun deleteApkEntryFile(entry: LocalArchiveEntry): Boolean {
        if (entry.type != LocalEntryType.APK) return false
        val path = entry.filePath
        if (path != null) {
            val file = File(path)
            if (!file.exists()) return true
            if (!file.isFile || !file.name.endsWith(".apk", ignoreCase = true)) return false
            return runCatching { file.delete() }.getOrDefault(false)
        }
        val uriStr = entry.uriString ?: return false
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return false
        return when (uri.scheme?.lowercase()) {
            "content" -> {
                if (!entry.rawFileName.endsWith(".apk", ignoreCase = true)) return false
                val docDeleted = runCatching {
                    DocumentsContract.deleteDocument(application.contentResolver, uri)
                }.getOrDefault(false)
                if (docDeleted) true else runCatching {
                    application.contentResolver.delete(uri, null, null) > 0
                }.getOrDefault(false)
            }
            "file" -> {
                val filePath = uri.path ?: return false
                val file = File(filePath)
                if (!file.exists()) return true
                if (!file.isFile || !file.name.endsWith(".apk", ignoreCase = true)) return false
                runCatching { file.delete() }.getOrDefault(false)
            }
            else -> false
        }
    }

    /**
     * Reads a shared file URI (ACTION_SEND EXTRA_STREAM) via contentResolver.openInputStream(uri),
     * detects whether it is an APK or ZIP archive, and routes it to the signer drawer or ZIP extractor.
     */
    fun importSharedStreamUri(
        uri: Uri,
        onApkReady: (Uri) -> Unit,
        onZipExtracted: () -> Unit
    ) {
        scope.launch {
            val classified = runCatching {
                withContext(Dispatchers.IO) {
                    val shareDir = File(application.cacheDir, "shared_in").apply { mkdirs() }
                    val tempFile = File(shareDir, "shared_${System.currentTimeMillis()}.bin")
                    application.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tempFile).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    } ?: throw IllegalStateException("Could not read shared file.")

                    if (tempFile.length() == 0L) {
                        tempFile.delete()
                        throw IllegalStateException("Shared file is empty.")
                    }

                    val hasManifest = runCatching {
                        ZipFile(tempFile).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
                    }.getOrDefault(false)
                    if (hasManifest) {
                        val apkFile = File(shareDir, "shared_${System.currentTimeMillis()}.apk")
                        tempFile.renameTo(apkFile)
                        return@withContext RemoteDownloadKind.APK to apkFile
                    }
                    if (ZipCentralDirectoryScanner.containsApkEntry(tempFile)) {
                        val zipFile = File(shareDir, "shared_${System.currentTimeMillis()}.zip")
                        tempFile.renameTo(zipFile)
                        return@withContext RemoteDownloadKind.ZIP to zipFile
                    }
                    tempFile.delete()
                    throw IllegalStateException("Shared file is not a valid APK or APK-containing ZIP.")
                }
            }

            classified.onSuccess { (kind, file) ->
                when (kind) {
                    RemoteDownloadKind.APK -> onApkReady(Uri.fromFile(file))
                    RemoteDownloadKind.ZIP -> importZipFromFile(
                        zipFile = file,
                        onError = { msg -> onShowToast(msg) },
                        onSuccess = {
                            runCatching { file.delete() }
                            onZipExtracted()
                        }
                    )
                }
            }.onFailure { err ->
                onShowToast(err.message ?: "Failed to open shared file")
            }
        }
    }

    private fun rebuildFoldersAndRefresh(settings: NawvSettings) {
        val storageGranted = hasStorageAccess()
        if (storageGranted) {
            ensureNawvDirectories()
        }

        val persistedUris = application.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()

        val allEntry = ExploreFolder(
            id = FOLDER_ID_ALL,
            label = "All",
            kind = ExploreFolderKind.ALL,
            isGranted = storageGranted
        )
        val persistedDownloadsUri = settings.downloadsFolderUri
            .takeIf { it.isNotBlank() && it in persistedUris }
        val downloadsFolder = ExploreFolder(
            id = FOLDER_ID_DOWNLOADS,
            label = "Download",
            kind = ExploreFolderKind.DOWNLOADS,
            uriString = persistedDownloadsUri,
            pathString = deviceDownloadsDir.absolutePath,
            isGranted = storageGranted || persistedDownloadsUri != null
        )
        val nawvFolder = ExploreFolder(
            id = FOLDER_ID_NAWV,
            label = "nawv",
            kind = ExploreFolderKind.NAWV,
            pathString = nawvRootDir.absolutePath,
            isGranted = storageGranted
        )
        val cacheFolder = ExploreFolder(
            id = FOLDER_ID_CACHE,
            label = "Cache",
            kind = ExploreFolderKind.CACHE,
            pathString = nawvCacheDir.absolutePath,
            isGranted = storageGranted
        )
        val customFolders = settings.extraScanFolderUris
            .filter { it.isNotBlank() && it in persistedUris }
            .sorted()
            .map { uriStr ->
                val uri = Uri.parse(uriStr)
                val resolvedPath = if (storageGranted) resolvePrimaryStorageFile(uri)?.absolutePath else null
                ExploreFolder(
                    id = customFolderId(uriStr),
                    label = resolveFolderLabel(uri),
                    kind = ExploreFolderKind.CUSTOM,
                    uriString = uriStr,
                    pathString = resolvedPath,
                    isGranted = true
                )
            }

        val debugFolders = if (debugSeedsEnabled) {
            DebugSeedData.customFolders().filterNot { it.id in dismissedDebugFolderIds }
        } else {
            emptyList()
        }
        val allFolders = listOf(allEntry, downloadsFolder, cacheFolder) + customFolders + debugFolders + listOf(nawvFolder)
        val shouldPrompt = !storageGranted && !startupPromptShown
        if (shouldPrompt) startupPromptShown = true

        _uiState.update { state ->
            val keepSelected = allFolders.any { it.id == state.selectedFolderId }
            state.copy(
                hasStorageAccess = storageGranted,
                folders = allFolders,
                selectedFolderId = if (keepSelected) state.selectedFolderId else FOLDER_ID_ALL,
                showStartupPermissionPrompt = if (storageGranted) {
                    false
                } else {
                    state.showStartupPermissionPrompt || shouldPrompt
                },
                localCachePathLabel = DISPLAY_CACHE_PATH,
                nawvDownloadPathLabel = DISPLAY_DOWNLOAD_PATH
            )
        }
        triggerScan(allFolders)
    }

    private suspend fun scanFolders(folders: List<ExploreFolder>) {
        val storageGranted = hasStorageAccess()
        _uiState.update { it.copy(isScanning = true, errorMessage = null, hasStorageAccess = storageGranted) }
        val collected = withContext(Dispatchers.IO) {
            val results = mutableListOf<LocalArchiveEntry>()
            val seenPaths = mutableSetOf<String>()
            val activeZipKeys = mutableSetOf<ZipScanCacheKey>()
            val activeApkKeys = mutableSetOf<ZipScanCacheKey>()
            val installedLookup = buildInstalledPackagesLookup()

            // Scan Cache first so any overlapping path stays tagged as direct-install Cache entry.
            val orderedFolders = folders.sortedBy {
                when (it.kind) {
                    ExploreFolderKind.CACHE -> 0
                    ExploreFolderKind.NAWV -> 1
                    ExploreFolderKind.DOWNLOADS -> 2
                    ExploreFolderKind.CUSTOM -> 3
                    ExploreFolderKind.ALL -> 4
                }
            }

            for (folder in orderedFolders) {
                when (folder.kind) {
                    ExploreFolderKind.ALL -> continue
                    ExploreFolderKind.DOWNLOADS -> {
                        val beforeCount = results.size
                        if (storageGranted) {
                            val candidateDirs = listOf(
                                deviceDownloadsDir,
                                File(homeStorageRoot, "Download"),
                                File(homeStorageRoot, "Downloads")
                            ).distinctBy { dir ->
                                runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                            }
                            for (dir in candidateDirs) {
                                if (dir.exists() && dir.isDirectory) {
                                    runCatching {
                                        scanFileDirectoryRecursively(
                                            root = dir,
                                            folder = folder,
                                            isInLocalCache = false,
                                            subPathPrefix = "",
                                            seenPaths = seenPaths,
                                            activeZipKeys = activeZipKeys,
                                            activeApkKeys = activeApkKeys,
                                            installedLookup = installedLookup
                                        )
                                    }.getOrDefault(emptyList()).let(results::addAll)
                                }
                            }
                        }
                        if (results.size == beforeCount) {
                            val safUriStr = folder.uriString
                            if (!safUriStr.isNullOrBlank()) {
                                results += runCatching {
                                    scanSafTreeRecursively(folder, Uri.parse(safUriStr), activeZipKeys)
                                }.getOrDefault(emptyList())
                            }
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && results.size == beforeCount) {
                            results += runCatching {
                                scanMediaStoreDownloads(folder, seenPaths, activeZipKeys)
                            }.getOrDefault(emptyList())
                        }
                    }
                    ExploreFolderKind.NAWV -> {
                        if (!storageGranted) continue
                        if (nawvRootDir.exists()) {
                            scanFileDirectoryRecursively(
                                root = nawvRootDir,
                                folder = folder,
                                isInLocalCache = false,
                                subPathPrefix = "",
                                seenPaths = seenPaths,
                                activeZipKeys = activeZipKeys,
                                activeApkKeys = activeApkKeys,
                                installedLookup = installedLookup,
                                excludeDir = nawvCacheDir
                            ).let(results::addAll)
                        }
                    }
                    ExploreFolderKind.CACHE -> {
                        if (!storageGranted) continue
                        if (nawvCacheDir.exists()) {
                            scanFileDirectoryRecursively(
                                root = nawvCacheDir,
                                folder = folder,
                                isInLocalCache = true,
                                subPathPrefix = "",
                                seenPaths = seenPaths,
                                activeZipKeys = activeZipKeys,
                                activeApkKeys = activeApkKeys,
                                installedLookup = installedLookup
                            ).let(results::addAll)
                        }
                    }
                    ExploreFolderKind.CUSTOM -> {
                        val filePath = folder.pathString
                        if (storageGranted && !filePath.isNullOrBlank()) {
                            val dir = File(filePath)
                            if (dir.exists()) {
                                scanFileDirectoryRecursively(
                                    root = dir,
                                    folder = folder,
                                    isInLocalCache = false,
                                    subPathPrefix = "",
                                    seenPaths = seenPaths,
                                    activeZipKeys = activeZipKeys,
                                    activeApkKeys = activeApkKeys,
                                    installedLookup = installedLookup
                                ).let(results::addAll)
                                continue
                            }
                        }
                        val treeUriStr = folder.uriString ?: continue
                        results += runCatching {
                            scanSafTreeRecursively(folder, Uri.parse(treeUriStr), activeZipKeys)
                        }.getOrDefault(emptyList())
                    }
                }
            }
            zipApkPresenceCache.keys.retainAll(activeZipKeys)
            apkMetaCache.keys.retainAll(activeApkKeys)
            if (debugSeedsEnabled) {
                val activeFolderIds = folders.mapTo(mutableSetOf()) { it.id }
                val existingNames = results.mapTo(mutableSetOf()) { it.rawFileName.lowercase() }
                val debugSeeds = DebugSeedData.exploreEntries()
                    .filter { it.id !in dismissedDebugEntryIds }
                    .filter { it.folderId in activeFolderIds }
                    .filter { it.rawFileName.lowercase() !in existingNames }
                results.addAll(debugSeeds)
            }
            results.sortedWith(
                compareBy<LocalArchiveEntry>(
                    { it.type != LocalEntryType.APK },
                    { -it.lastModifiedMillis },
                    { it.displayName.lowercase() }
                )
            )
        }
        _uiState.update { it.copy(entries = collected, isScanning = false) }
    }

    private fun buildInstalledPackagesLookup(): Map<String, Pair<Long, Boolean>> {
        val pm = application.packageManager
        val list = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
        }.getOrDefault(emptyList())
        return list.mapNotNull { info ->
            val pkg = info.packageName ?: return@mapNotNull null
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val launchable = pm.getLaunchIntentForPackage(pkg) != null
            pkg to (code to launchable)
        }.toMap()
    }

    private fun inspectApkFile(file: File, isInLocalCache: Boolean): ApkScanMeta? {
        val parsed = installManager.readApkMetadata(file) ?: return null
        val signed = isInLocalCache || signManager.isApkSigned(file)
        return ApkScanMeta(
            packageName = parsed.packageName,
            versionCode = parsed.versionCode,
            isSigned = signed
        )
    }

    private fun scanFileDirectoryRecursively(
        root: File,
        folder: ExploreFolder,
        isInLocalCache: Boolean,
        subPathPrefix: String,
        seenPaths: MutableSet<String>,
        activeZipKeys: MutableSet<ZipScanCacheKey>,
        activeApkKeys: MutableSet<ZipScanCacheKey>,
        installedLookup: Map<String, Pair<Long, Boolean>>,
        excludeDir: File? = null
    ): List<LocalArchiveEntry> {
        val entries = mutableListOf<LocalArchiveEntry>()
        val excludeCanonical = excludeDir?.let { runCatching { it.canonicalPath }.getOrNull() }
        root.walkTopDown()
            .onEnter { dir ->
                if (dir.name.startsWith(".")) return@onEnter false
                if (excludeCanonical != null) {
                    val dirCanonical = runCatching { dir.canonicalPath }.getOrNull()
                    if (dirCanonical == excludeCanonical) return@onEnter false
                }
                true
            }
            .onFail { _, _ -> }
            .maxDepth(MAX_SCAN_DEPTH)
            .forEach { file ->
                if (entries.size >= MAX_ENTRIES_PER_FOLDER) return@forEach
                if (!file.isFile) return@forEach
                val type = classifyFileName(file.name) ?: return@forEach
                val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                if (!seenPaths.add(canonical)) return@forEach

                val sizeBytes = file.length()
                val lastModifiedMillis = file.lastModified()
                var apkMeta: ApkScanMeta? = null
                if (type == LocalEntryType.ZIP) {
                    val key = ZipScanCacheKey("file:$canonical", sizeBytes, lastModifiedMillis)
                    activeZipKeys.add(key)
                    val hasApk = zipApkPresenceCache.getOrPut(key) {
                        ZipCentralDirectoryScanner.containsApkEntry(file)
                    }
                    if (!hasApk) return@forEach
                } else {
                    val key = ZipScanCacheKey("apk:$canonical", sizeBytes, lastModifiedMillis)
                    activeApkKeys.add(key)
                    apkMeta = apkMetaCache.getOrPut(key) {
                        inspectApkFile(file, isInLocalCache) ?: ApkScanMeta("", 0L, isInLocalCache)
                    }
                }

                val rel = file.parentFile
                    ?.relativeToOrNull(root)
                    ?.path
                    ?.takeIf { it.isNotBlank() && it != "." }
                    .orEmpty()
                val fullRel = when {
                    subPathPrefix.isNotBlank() && rel.isNotBlank() -> "$subPathPrefix/$rel"
                    subPathPrefix.isNotBlank() -> subPathPrefix
                    else -> rel
                }
                val pkg = apkMeta?.packageName?.takeIf { it.isNotBlank() }
                val installedInfo = pkg?.let { installedLookup[it] }
                entries += LocalArchiveEntry(
                    id = "file:${file.absolutePath}",
                    rawFileName = file.name,
                    displayName = formatDisplayName(file.name, type),
                    type = type,
                    sizeBytes = sizeBytes,
                    lastModifiedMillis = lastModifiedMillis,
                    folderId = folder.id,
                    folderLabel = folder.label,
                    relativeSubPath = fullRel,
                    uriString = Uri.fromFile(file).toString(),
                    filePath = file.absolutePath,
                    isInLocalCache = isInLocalCache,
                    packageName = pkg,
                    versionCode = apkMeta?.versionCode ?: 0L,
                    isSigned = apkMeta?.isSigned ?: isInLocalCache,
                    isInstalled = installedInfo != null,
                    isLaunchable = installedInfo?.second ?: false
                )
            }
        return entries
    }

    private fun scanSafTreeRecursively(
        folder: ExploreFolder,
        treeUri: Uri,
        activeZipKeys: MutableSet<ZipScanCacheKey>
    ): List<LocalArchiveEntry> {
        val resolver = application.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootDocId to "")
        val results = mutableListOf<LocalArchiveEntry>()
        val visited = mutableSetOf<String>()

        while (queue.isNotEmpty() && results.size < MAX_ENTRIES_PER_FOLDER) {
            val (currentDocId, relPath) = queue.removeFirst()
            if (!visited.add(currentDocId)) continue
            val depth = if (relPath.isEmpty()) 0 else relPath.count { it == '/' } + 1
            if (depth > MAX_SCAN_DEPTH) continue

            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )

            runCatching {
                resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext()) {
                        if (results.size >= MAX_ENTRIES_PER_FOLDER) break
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (name.startsWith(".")) continue
                            val nextRel = if (relPath.isEmpty()) name else "$relPath/$name"
                            queue.add(docId to nextRel)
                        } else {
                            val type = classifyFileName(name) ?: continue
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            if (type == LocalEntryType.ZIP) {
                                val key = ZipScanCacheKey("saf:$docUri", size, mod)
                                activeZipKeys.add(key)
                                val hasApk = zipApkPresenceCache.getOrPut(key) {
                                    ZipCentralDirectoryScanner.containsApkEntry(resolver, docUri)
                                }
                                if (!hasApk) continue
                            }
                            results += LocalArchiveEntry(
                                id = "saf:$docUri",
                                rawFileName = name,
                                displayName = formatDisplayName(name, type),
                                type = type,
                                sizeBytes = size,
                                lastModifiedMillis = mod,
                                folderId = folder.id,
                                folderLabel = folder.label,
                                relativeSubPath = relPath,
                                uriString = docUri.toString(),
                                parentDocUriString = parentDocUri.toString(),
                                treeUriString = treeUri.toString(),
                                isInLocalCache = false
                            )
                        }
                    }
                }
            }
        }
        return results
    }

    private fun scanMediaStoreDownloads(
        folder: ExploreFolder,
        seenPaths: MutableSet<String>,
        activeZipKeys: MutableSet<ZipScanCacheKey>
    ): List<LocalArchiveEntry> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val resolver = application.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.RELATIVE_PATH
        )
        val results = mutableListOf<LocalArchiveEntry>()
        val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"
        runCatching {
            resolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.Downloads._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Downloads.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.Downloads.DATE_MODIFIED)
                val relIdx = cursor.getColumnIndex(MediaStore.Downloads.RELATIVE_PATH)

                while (cursor.moveToNext() && results.size < MAX_ENTRIES_PER_FOLDER) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else continue
                    val type = classifyFileName(name) ?: continue
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val modMillis = modSec * 1000L
                    val rawRel = if (relIdx >= 0) cursor.getString(relIdx).orEmpty() else ""
                    val subPath = rawRel
                        .removePrefix("Download/")
                        .removePrefix("Downloads/")
                        .trim('/')

                    val contentUri = ContentUris.withAppendedId(collection, id)
                    val dedupKey = "ms:${subPath.lowercase()}/${name.lowercase()}:$size"
                    if (!seenPaths.add(dedupKey)) continue

                    if (type == LocalEntryType.ZIP) {
                        val key = ZipScanCacheKey("ms:$contentUri", size, modMillis)
                        activeZipKeys.add(key)
                        val hasApk = zipApkPresenceCache.getOrPut(key) {
                            ZipCentralDirectoryScanner.containsApkEntry(resolver, contentUri)
                        }
                        if (!hasApk) continue
                    }

                    results += LocalArchiveEntry(
                        id = "ms:$contentUri",
                        rawFileName = name,
                        displayName = formatDisplayName(name, type),
                        type = type,
                        sizeBytes = size,
                        lastModifiedMillis = modMillis,
                        folderId = folder.id,
                        folderLabel = folder.label,
                        relativeSubPath = subPath,
                        uriString = contentUri.toString(),
                        isInLocalCache = false
                    )
                }
            }
        }
        return results
    }

    private data class UnzipOutcome(
        val extractedApkCount: Int,
        val zipDeleted: Boolean,
        val message: String
    )

    private fun unzipSafArchive(entry: LocalArchiveEntry): UnzipOutcome {
        val resolver = application.contentResolver
        val zipUri = Uri.parse(entry.uriString ?: error("Missing archive URI"))
        if (!ZipCentralDirectoryScanner.containsApkEntry(resolver, zipUri)) {
            return UnzipOutcome(0, false, "No APK inside ${entry.rawFileName} — zip kept")
        }
        val parentDocUri = entry.parentDocUriString?.let(Uri::parse)
            ?: error("Missing parent folder URI for extraction")
        var apkCount = 0

        resolver.openInputStream(zipUri)?.use { rawIn ->
            ZipInputStream(rawIn).use { zis ->
                while (true) {
                    val zipEntry = zis.nextEntry ?: break
                    if (zipEntry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val safeLeaf = ZipCentralDirectoryScanner.sanitizeZipEntryLeaf(zipEntry.name)
                    if (safeLeaf == null || !safeLeaf.lowercase().endsWith(".apk")) {
                        zis.closeEntry()
                        continue
                    }
                    val newDocUri = DocumentsContract.createDocument(
                        resolver,
                        parentDocUri,
                        APK_MIME_TYPE,
                        safeLeaf
                    ) ?: throw IllegalStateException(
                        "Cannot write extracted APK to ${entry.folderLabel}."
                    )
                    try {
                        resolver.openOutputStream(newDocUri)?.use { out ->
                            zis.copyTo(out, bufferSize = 64 * 1024)
                        } ?: throw IllegalStateException("Could not open output stream for $safeLeaf")
                        apkCount++
                    } catch (t: Throwable) {
                        runCatching { DocumentsContract.deleteDocument(resolver, newDocUri) }
                        throw t
                    } finally {
                        zis.closeEntry()
                    }
                }
            }
        } ?: throw IllegalStateException("Could not open ${entry.rawFileName}")

        val deleted = if (apkCount > 0) {
            runCatching { DocumentsContract.deleteDocument(resolver, zipUri) }.getOrDefault(false)
        } else {
            false
        }
        val msg = when {
            apkCount == 0 -> "No APK inside ${entry.rawFileName} — zip kept"
            deleted -> "Extracted $apkCount APK${if (apkCount > 1) "s" else ""} · zip deleted"
            else -> "Extracted $apkCount APK${if (apkCount > 1) "s" else ""} · could not delete zip"
        }
        return UnzipOutcome(apkCount, deleted, msg)
    }

    private fun unzipFileArchive(
        zipFile: File,
        destinationDir: File? = null,
        deleteSourceZip: Boolean = true
    ): UnzipOutcome {
        if (!ZipCentralDirectoryScanner.containsApkEntry(zipFile)) {
            return UnzipOutcome(0, false, "No APK inside ${zipFile.name} — zip kept")
        }
        val targetDir = destinationDir ?: zipFile.parentFile ?: nawvDownloadDir
        if (!targetDir.exists()) targetDir.mkdirs()
        val canonicalRoot = targetDir.canonicalPath
        var apkCount = 0

        zipFile.inputStream().use { rawIn ->
            ZipInputStream(rawIn).use { zis ->
                while (true) {
                    val zipEntry = zis.nextEntry ?: break
                    if (zipEntry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val safeLeaf = ZipCentralDirectoryScanner.sanitizeZipEntryLeaf(zipEntry.name)
                    if (safeLeaf == null || !safeLeaf.lowercase().endsWith(".apk")) {
                        zis.closeEntry()
                        continue
                    }
                    val outFile = uniqueFile(targetDir, safeLeaf)
                    if (!outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                        zis.closeEntry()
                        continue
                    }
                    FileOutputStream(outFile).use { out ->
                        zis.copyTo(out, bufferSize = 64 * 1024)
                    }
                    apkCount++
                    zis.closeEntry()
                }
            }
        }

        val deleted = if (deleteSourceZip && apkCount > 0) zipFile.delete() else false
        val msg = when {
            apkCount == 0 -> "No APK inside ${zipFile.name} — zip kept"
            deleted -> "Extracted $apkCount APK${if (apkCount > 1) "s" else ""} · zip deleted"
            else -> "Extracted $apkCount APK${if (apkCount > 1) "s" else ""}"
        }
        return UnzipOutcome(apkCount, deleted, msg)
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var i = 1
        while (i < 500) {
            val next = File(dir, "${base}_$i$ext")
            if (!next.exists()) return next
            i++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun resolvePrimaryStorageFile(treeUri: Uri): File? {
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val parts = docId.split(':', limit = 2)
        if (parts.isEmpty() || !parts[0].equals("primary", ignoreCase = true)) return null
        val rel = parts.getOrNull(1).orEmpty().trim('/')
        return if (rel.isEmpty()) homeStorageRoot else File(homeStorageRoot, rel)
    }

    private fun persistTreePermission(uri: Uri) {
        val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val rwGranted = runCatching {
            application.contentResolver.takePersistableUriPermission(uri, rwFlags)
        }.isSuccess
        if (!rwGranted) {
            runCatching {
                application.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    private fun resolveFolderLabel(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
        val raw = docId.substringAfter(':').trimEnd('/').substringAfterLast('/')
        return raw.ifBlank { "Folder" }
    }

    private fun classifyFileName(name: String): LocalEntryType? {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".apk") -> LocalEntryType.APK
            lower.endsWith(".zip") -> LocalEntryType.ZIP
            else -> null
        }
    }

    private fun formatDisplayName(fileName: String, type: LocalEntryType): String = when (type) {
        LocalEntryType.APK -> if (fileName.endsWith(".apk", ignoreCase = true)) {
            fileName.dropLast(4)
        } else {
            fileName
        }
        LocalEntryType.ZIP -> fileName
    }

    private fun customFolderId(uriString: String): String = "custom:$uriString"

    companion object {
        const val FOLDER_ID_ALL = "all"
        const val FOLDER_ID_DOWNLOADS = "downloads"
        const val FOLDER_ID_NAWV = "nawv"
        const val FOLDER_ID_CACHE = "cache"
        const val DISPLAY_CACHE_PATH = "Internal storage/Nawv/Cache"
        const val DISPLAY_DOWNLOAD_PATH = "Internal storage/Nawv/Download"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val MAX_SCAN_DEPTH = 6
        private const val MAX_ENTRIES_PER_FOLDER = 500
    }
}
