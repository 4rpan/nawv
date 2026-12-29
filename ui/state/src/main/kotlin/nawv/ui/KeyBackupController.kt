package nawv.ui

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.Arrays
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nawv.signing.ApkSignManager
import nawv.signing.KeyBackupCrypto
import nawv.signing.KeyBackupMetadata
import nawv.signing.KeystoreCredentials
import nawv.signing.KeystoreInfo
import nawv.signing.SigningEnvBackup
import nawv.signing.SigningSecretsBundle
import nawv.signing.WrongPinException

enum class DetectedBackupFormat {
    ZIP_ENV,
    LEGACY_ENC
}

data class DetectedKeyBackup(
    val filePath: String? = null,
    val contentUriString: String? = null,
    val locationLabel: String,
    val metadata: KeyBackupMetadata,
    val isSharedStorageFile: Boolean,
    val format: DetectedBackupFormat = DetectedBackupFormat.LEGACY_ENC
)

enum class KeyBackupDialogMode {
    NONE,
    RESTORE_BACKUP
}

enum class ActiveSigningDrawer {
    NONE,
    SECRETS,
    BACKUP
}

enum class SecretsDrawerTab {
    EXPORT,
    IMPORT
}

enum class KeystoreBackupTab {
    BACKUP,
    RETRIEVE
}

data class VerifiedRestorePreview(
    val bundle: SigningSecretsBundle,
    val sha256Fingerprint: String,
    val sourceLabel: String
)

data class KeyBackupUiState(
    val detectedBackup: DetectedKeyBackup? = null,
    val pendingRestoreTarget: DetectedKeyBackup? = null,
    val dialogMode: KeyBackupDialogMode = KeyBackupDialogMode.NONE,
    val activeDrawer: ActiveSigningDrawer = ActiveSigningDrawer.NONE,
    val secretsTab: SecretsDrawerTab = SecretsDrawerTab.EXPORT,
    val backupTab: KeystoreBackupTab = KeystoreBackupTab.BACKUP,
    val distinctPasswordsSupported: Boolean = true,
    val exportBundle: SigningSecretsBundle? = null,
    val exportDraftStorePassword: String = "",
    val exportDraftKeyAlias: String = "",
    val exportDraftKeyPassword: String = "",
    val importKeystoreBase64: String = "",
    val importStorePassword: String = "",
    val importKeyAlias: String = "",
    val importKeyPassword: String = "",
    val importPreviewFingerprint: String? = null,
    val lockedZipPath: String? = null,
    val lockedZipDisplayName: String? = null,
    val verifiedRestorePreview: VerifiedRestorePreview? = null,
    val isBusy: Boolean = false,
    val isLoadingExportBundle: Boolean = false,
    val isUpdatingExportCreds: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val restoreBannerDismissed: Boolean = false,
    val backupCreatedInSession: Boolean = false,
    val failedRestoreAttempts: Int = 0
) {
    val isDrawerOpen: Boolean get() = activeDrawer != ActiveSigningDrawer.NONE
    val hasBackup: Boolean get() = detectedBackup != null || backupCreatedInSession
    val hasUnsavedExportChanges: Boolean
        get() {
            val saved = exportBundle ?: return false
            return exportDraftStorePassword != saved.storePassword ||
                exportDraftKeyAlias.trim() != saved.keyAlias.trim() ||
                exportDraftKeyPassword != saved.keyPassword
        }
    val hasLinkedPasswordMismatch: Boolean
        get() = !distinctPasswordsSupported && exportDraftStorePassword != exportDraftKeyPassword
    val canCopyExportEnv: Boolean
        get() = exportBundle != null &&
            !isBusy &&
            !isLoadingExportBundle &&
            !isUpdatingExportCreds &&
            !hasUnsavedExportChanges
    val canSaveExportCredentials: Boolean
        get() = hasUnsavedExportChanges &&
            !isBusy &&
            !hasLinkedPasswordMismatch &&
            SigningEnvBackup.isValidAlias(exportDraftKeyAlias) &&
            SigningEnvBackup.isValidPassword(exportDraftStorePassword) &&
            SigningEnvBackup.isValidPassword(exportDraftKeyPassword)
    val importBundle: SigningSecretsBundle
        get() = SigningSecretsBundle(
            keystoreBase64 = importKeystoreBase64.filterNot { it.isWhitespace() },
            storePassword = importStorePassword,
            keyAlias = importKeyAlias.trim(),
            keyPassword = importKeyPassword
        )
    val canApplyImport: Boolean get() = importBundle.isComplete && !isBusy
}

class KeyBackupController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val signManager: ApkSignManager,
    private val hasStorageAccessProvider: () -> Boolean,
    private val nawvRootDirProvider: () -> File,
    private val onKeystoreRestored: (KeystoreInfo) -> Unit,
    private val onShowToast: (String) -> Unit
) {
    private val _uiState = MutableStateFlow(KeyBackupUiState())
    val uiState: StateFlow<KeyBackupUiState> = _uiState.asStateFlow()

    private var autoSaveDebounceJob: Job? = null
    private val saveExportCredsMutex = Mutex()

    val defaultZipBackupFile: File
        get() = File(nawvRootDirProvider(), SigningEnvBackup.ZIP_FILE_NAME)

    val defaultLegacyBackupFile: File
        get() = File(nawvRootDirProvider(), KeyBackupCrypto.BACKUP_FILE_NAME)

    private val workDir: File
        get() = File(application.cacheDir, "key_backup").apply { mkdirs() }

    fun openSecretsDrawer(tab: SecretsDrawerTab = SecretsDrawerTab.EXPORT) {
        _uiState.update {
            it.copy(
                activeDrawer = ActiveSigningDrawer.SECRETS,
                secretsTab = tab,
                errorMessage = null,
                statusMessage = null
            )
        }
        loadExportBundle()
    }

    fun openBackupDrawer(tab: KeystoreBackupTab = KeystoreBackupTab.BACKUP) {
        _uiState.update {
            it.copy(
                activeDrawer = ActiveSigningDrawer.BACKUP,
                backupTab = tab,
                errorMessage = null,
                statusMessage = null
            )
        }
        refreshDetectedBackup()
        if (_uiState.value.exportBundle == null) {
            loadExportBundle()
        }
    }

    fun selectSecretsTab(tab: SecretsDrawerTab) {
        _uiState.update {
            it.copy(
                secretsTab = tab,
                errorMessage = null,
                statusMessage = null
            )
        }
        if (tab == SecretsDrawerTab.EXPORT && _uiState.value.exportBundle == null) {
            loadExportBundle()
        }
    }

    fun selectBackupTab(tab: KeystoreBackupTab) {
        _uiState.update {
            it.copy(
                backupTab = tab,
                errorMessage = null,
                statusMessage = null
            )
        }
        if (tab == KeystoreBackupTab.RETRIEVE) {
            refreshDetectedBackup()
        }
    }

    fun dismissDrawer() {
        if (_uiState.value.isBusy) return
        autoSaveDebounceJob?.cancel()
        clearTempZipFile(_uiState.value.lockedZipPath)
        _uiState.update {
            it.copy(
                activeDrawer = ActiveSigningDrawer.NONE,
                isUpdatingExportCreds = false,
                lockedZipPath = null,
                lockedZipDisplayName = null,
                verifiedRestorePreview = null,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    fun refreshExportBundle() {
        loadExportBundle()
    }

    private fun loadExportBundle() {
        _uiState.update { it.copy(isLoadingExportBundle = true, errorMessage = null) }
        scope.launch {
            try {
                saveExportCredsMutex.withLock {
                    val (bundle, supportsDistinct) = signManager.exportSecretsState()
                    _uiState.update { current ->
                        // Do not clobber active unsaved edits if the user started editing while loading.
                        val keepDraft = current.isUpdatingExportCreds || current.hasUnsavedExportChanges
                        current.copy(
                            isLoadingExportBundle = false,
                            distinctPasswordsSupported = supportsDistinct,
                            exportBundle = bundle,
                            exportDraftStorePassword = if (keepDraft) current.exportDraftStorePassword else bundle.storePassword,
                            exportDraftKeyAlias = if (keepDraft) current.exportDraftKeyAlias else bundle.keyAlias,
                            exportDraftKeyPassword = if (keepDraft) current.exportDraftKeyPassword else bundle.keyPassword
                        )
                    }
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isLoadingExportBundle = false) }
                throw ce
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingExportBundle = false,
                        exportBundle = null,
                        errorMessage = err.message ?: "Could not load the active signing keystore."
                    )
                }
            }
        }
    }

    fun updateExportDraftStorePassword(value: String) {
        _uiState.update { it.copy(exportDraftStorePassword = value, errorMessage = null, statusMessage = null) }
        scheduleAutoSaveExportCredentials(immediate = false)
    }

    fun updateExportDraftKeyAlias(value: String) {
        _uiState.update { it.copy(exportDraftKeyAlias = value, errorMessage = null, statusMessage = null) }
        scheduleAutoSaveExportCredentials(immediate = false)
    }

    fun updateExportDraftKeyPassword(value: String) {
        _uiState.update { it.copy(exportDraftKeyPassword = value, errorMessage = null, statusMessage = null) }
        scheduleAutoSaveExportCredentials(immediate = false)
    }

    fun regenerateExportStorePassword() {
        val fresh = SigningEnvBackup.generateStrongPassword()
        val linked = !_uiState.value.distinctPasswordsSupported
        _uiState.update {
            it.copy(
                exportDraftStorePassword = fresh,
                exportDraftKeyPassword = if (linked) fresh else it.exportDraftKeyPassword,
                errorMessage = null,
                statusMessage = null
            )
        }
        scheduleAutoSaveExportCredentials(immediate = true, linkedNotice = linked)
    }

    fun regenerateExportKeyPassword() {
        val fresh = SigningEnvBackup.generateStrongPassword()
        val linked = !_uiState.value.distinctPasswordsSupported
        _uiState.update {
            it.copy(
                exportDraftKeyPassword = fresh,
                exportDraftStorePassword = if (linked) fresh else it.exportDraftStorePassword,
                errorMessage = null,
                statusMessage = null
            )
        }
        scheduleAutoSaveExportCredentials(immediate = true, linkedNotice = linked)
    }

    fun syncExportPasswordsToStore() {
        _uiState.update {
            it.copy(
                exportDraftKeyPassword = it.exportDraftStorePassword,
                errorMessage = null,
                statusMessage = null
            )
        }
        scheduleAutoSaveExportCredentials(immediate = true, linkedNotice = true)
    }

    fun resetExportDraft() {
        autoSaveDebounceJob?.cancel()
        val saved = _uiState.value.exportBundle ?: return
        _uiState.update {
            it.copy(
                exportDraftStorePassword = saved.storePassword,
                exportDraftKeyAlias = saved.keyAlias,
                exportDraftKeyPassword = saved.keyPassword,
                isUpdatingExportCreds = false,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    private fun scheduleAutoSaveExportCredentials(
        immediate: Boolean,
        linkedNotice: Boolean = false
    ) {
        autoSaveDebounceJob?.cancel()
        autoSaveDebounceJob = scope.launch {
            if (!immediate) {
                delay(350L)
            }
            saveExportCredsMutex.withLock {
                var snapshot = _uiState.value
                while (!snapshot.isBusy && snapshot.hasUnsavedExportChanges) {
                    val alias = snapshot.exportDraftKeyAlias.trim()
                    if (!SigningEnvBackup.isValidAlias(alias) ||
                        !SigningEnvBackup.isValidPassword(snapshot.exportDraftStorePassword) ||
                        !SigningEnvBackup.isValidPassword(snapshot.exportDraftKeyPassword)
                    ) {
                        return@withLock
                    }
                    if (!snapshot.distinctPasswordsSupported &&
                        snapshot.exportDraftStorePassword != snapshot.exportDraftKeyPassword
                    ) {
                        _uiState.update {
                            it.copy(
                                errorMessage = "This Android PKCS#12 provider requires matching store and key passwords."
                            )
                        }
                        return@withLock
                    }
                    val continued = performSaveExportCredentialsLocked(
                        silent = true,
                        linkedNotice = linkedNotice
                    )
                    if (!continued) return@withLock
                    snapshot = _uiState.value
                }
            }
        }
    }

    fun saveExportCredentials() {
        autoSaveDebounceJob?.cancel()
        scope.launch {
            saveExportCredsMutex.withLock {
                performSaveExportCredentialsLocked(silent = false, linkedNotice = false)
            }
        }
    }

    /**
     * Returns true when a follow-up save should run because the draft changed mid-repack.
     */
    private suspend fun performSaveExportCredentialsLocked(
        silent: Boolean,
        linkedNotice: Boolean
    ): Boolean {
        val snapshot = _uiState.value
        val newCreds = KeystoreCredentials(
            storePassword = snapshot.exportDraftStorePassword,
            keyAlias = snapshot.exportDraftKeyAlias.trim(),
            keyPassword = snapshot.exportDraftKeyPassword
        )
        if (!SigningEnvBackup.isValidAlias(newCreds.keyAlias)) {
            if (!silent) {
                _uiState.update { it.copy(errorMessage = "Enter a valid alias (no spaces or control characters).") }
            }
            return false
        }
        if (!SigningEnvBackup.isValidPassword(newCreds.storePassword) ||
            !SigningEnvBackup.isValidPassword(newCreds.keyPassword)
        ) {
            if (!silent) {
                _uiState.update {
                    it.copy(errorMessage = "Passwords must be at least ${SigningEnvBackup.MIN_PASSWORD_LENGTH} characters.")
                }
            }
            return false
        }
        _uiState.update {
            it.copy(
                isBusy = if (silent) it.isBusy else true,
                isUpdatingExportCreds = true,
                errorMessage = null,
                statusMessage = if (silent) it.statusMessage else "Repacking keystore…"
            )
        }
        return try {
            val previousB64 = snapshot.exportBundle?.keystoreBase64
            val updated = signManager.updateKeystoreCredentials(newCreds)
            val b64Changed = previousB64 != null && previousB64 != updated.keystoreBase64
            val checksum = SigningEnvBackup.base64Checksum(updated.keystoreBase64)
            var needsFollowUpSave = false
            _uiState.update { current ->
                val draftUnchanged =
                    current.exportDraftStorePassword == newCreds.storePassword &&
                        current.exportDraftKeyAlias.trim() == newCreds.keyAlias &&
                        current.exportDraftKeyPassword == newCreds.keyPassword
                needsFollowUpSave = !draftUnchanged
                val msg = when {
                    !silent -> "Updated keystore · base64 #$checksum"
                    linkedNotice -> "Store & key passwords synced (PKCS#12) · base64 #$checksum"
                    b64Changed -> "Keystore repacked · base64 #$checksum"
                    else -> null
                }
                current.copy(
                    isBusy = if (silent) current.isBusy else false,
                    isUpdatingExportCreds = false,
                    exportBundle = updated,
                    exportDraftStorePassword = if (draftUnchanged) updated.storePassword else current.exportDraftStorePassword,
                    exportDraftKeyAlias = if (draftUnchanged) updated.keyAlias else current.exportDraftKeyAlias,
                    exportDraftKeyPassword = if (draftUnchanged) updated.keyPassword else current.exportDraftKeyPassword,
                    errorMessage = null,
                    statusMessage = msg
                )
            }
            if (!silent) {
                onShowToast("Keystore updated")
            }
            needsFollowUpSave
        } catch (ce: CancellationException) {
            _uiState.update {
                it.copy(
                    isBusy = if (silent) it.isBusy else false,
                    isUpdatingExportCreds = false
                )
            }
            throw ce
        } catch (err: Exception) {
            _uiState.update {
                it.copy(
                    isBusy = if (silent) it.isBusy else false,
                    isUpdatingExportCreds = false,
                    errorMessage = err.message ?: "Could not update keystore credentials.",
                    statusMessage = null
                )
            }
            false
        }
    }

    fun refreshDetectedBackup() {
        scope.launch {
            if (!hasStorageAccessProvider()) {
                _uiState.update { it.copy(detectedBackup = null) }
                return@launch
            }
            val found = withContext(Dispatchers.IO) {
                val zipFile = defaultZipBackupFile
                if (zipFile.exists() && zipFile.isFile && zipFile.length() > 0L) {
                    runCatching {
                        SigningEnvBackup.inspectZip(zipFile)
                        DetectedKeyBackup(
                            filePath = zipFile.absolutePath,
                            locationLabel = "Internal storage/Nawv/${SigningEnvBackup.ZIP_FILE_NAME}",
                            metadata = KeyBackupMetadata(
                                createdAtMillis = zipFile.lastModified(),
                                fingerprintPreview = "signing.env (.zip)",
                                version = 2
                            ),
                            isSharedStorageFile = true,
                            format = DetectedBackupFormat.ZIP_ENV
                        )
                    }.getOrNull()?.let { return@withContext it }
                }
                val legacy = defaultLegacyBackupFile
                if (legacy.exists() && legacy.isFile && legacy.length() > 0L) {
                    runCatching {
                        val meta = KeyBackupCrypto.peekMetadata(legacy.readBytes())
                        DetectedKeyBackup(
                            filePath = legacy.absolutePath,
                            locationLabel = "Internal storage/Nawv/${KeyBackupCrypto.BACKUP_FILE_NAME}",
                            metadata = meta,
                            isSharedStorageFile = true,
                            format = DetectedBackupFormat.LEGACY_ENC
                        )
                    }.getOrNull()
                } else {
                    null
                }
            }
            _uiState.update { current ->
                current.copy(
                    detectedBackup = found,
                    backupCreatedInSession = if (found != null) current.backupCreatedInSession else false
                )
            }
        }
    }

    fun openCreateBackupDialog() {
        openBackupDrawer(KeystoreBackupTab.BACKUP)
    }

    fun openRestoreBackupDialog(target: DetectedKeyBackup? = _uiState.value.detectedBackup) {
        if (target == null) return
        if (target.format == DetectedBackupFormat.ZIP_ENV) {
            openZipBackupInDrawer(target)
            return
        }
        _uiState.update {
            it.copy(
                pendingRestoreTarget = target,
                dialogMode = KeyBackupDialogMode.RESTORE_BACKUP,
                errorMessage = null
            )
        }
    }

    private fun openZipBackupInDrawer(target: DetectedKeyBackup) {
        scope.launch {
            _uiState.update {
                it.copy(
                    activeDrawer = ActiveSigningDrawer.BACKUP,
                    backupTab = KeystoreBackupTab.RETRIEVE,
                    verifiedRestorePreview = null,
                    isBusy = true,
                    errorMessage = null,
                    statusMessage = null
                )
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val tempZip = File(workDir, "import_pending.zip")
                    if (!target.filePath.isNullOrBlank()) {
                        File(target.filePath).copyTo(tempZip, overwrite = true)
                    } else if (!target.contentUriString.isNullOrBlank()) {
                        copyUriToFile(Uri.parse(target.contentUriString), tempZip)
                    } else {
                        throw IllegalStateException("Backup file not found.")
                    }
                    val inspection = SigningEnvBackup.inspectZip(tempZip)
                    tempZip to inspection
                }
            }
            result.onSuccess { (tempZip, inspection) ->
                val label = target.locationLabel.substringAfterLast('/')
                if (inspection.isEncrypted) {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            lockedZipPath = tempZip.absolutePath,
                            lockedZipDisplayName = label,
                            statusMessage = "Enter archive password to unlock ${inspection.envEntryName}"
                        )
                    }
                } else {
                    extractAndPreviewBundle(
                        zipFile = tempZip,
                        sourceLabel = label,
                        password = null,
                        deleteAfter = true
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not open backup archive."
                    )
                }
            }
        }
    }

    fun dismissDialog() {
        if (_uiState.value.isBusy) return
        _uiState.update {
            it.copy(
                dialogMode = KeyBackupDialogMode.NONE,
                pendingRestoreTarget = null,
                errorMessage = null
            )
        }
    }

    fun dismissRestoreBanner() {
        _uiState.update { it.copy(restoreBannerDismissed = true) }
    }

    fun updateImportKeystoreBase64(value: String) {
        _uiState.update { it.copy(importKeystoreBase64 = value, importPreviewFingerprint = null, errorMessage = null) }
    }

    fun updateImportStorePassword(value: String) {
        _uiState.update { it.copy(importStorePassword = value, importPreviewFingerprint = null, errorMessage = null) }
    }

    fun updateImportKeyAlias(value: String) {
        _uiState.update { it.copy(importKeyAlias = value, importPreviewFingerprint = null, errorMessage = null) }
    }

    fun updateImportKeyPassword(value: String) {
        _uiState.update { it.copy(importKeyPassword = value, importPreviewFingerprint = null, errorMessage = null) }
    }

    fun pasteEnvIntoImport(rawText: String) {
        val parsed = SigningEnvBackup.parseEnv(rawText)
        val hasAny = parsed.keystoreBase64.isNotBlank() ||
            parsed.storePassword.isNotEmpty() ||
            parsed.keyAlias.isNotBlank() ||
            parsed.keyPassword.isNotEmpty()
        if (!hasAny) {
            _uiState.update { it.copy(errorMessage = "Clipboard does not contain SIGNING_* .env keys.") }
            return
        }
        _uiState.update {
            it.copy(
                importKeystoreBase64 = parsed.keystoreBase64.ifBlank { it.importKeystoreBase64 },
                importStorePassword = parsed.storePassword.ifEmpty { it.importStorePassword },
                importKeyAlias = parsed.keyAlias.ifBlank { it.importKeyAlias },
                importKeyPassword = parsed.keyPassword.ifEmpty { it.importKeyPassword },
                importPreviewFingerprint = null,
                errorMessage = null,
                statusMessage = if (parsed.isComplete) "Loaded all 4 secrets from .env" else "Loaded partial .env — fill remaining fields"
            )
        }
        if (parsed.isComplete) {
            previewImportBundle()
        }
    }

    fun clearLockedZip() {
        clearTempZipFile(_uiState.value.lockedZipPath)
        _uiState.update {
            it.copy(
                lockedZipPath = null,
                lockedZipDisplayName = null,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    fun clearRestorePreview() {
        _uiState.update {
            it.copy(
                verifiedRestorePreview = null,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    fun openImportZipUri(uri: Uri) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    verifiedRestorePreview = null,
                    errorMessage = null,
                    statusMessage = "Inspecting archive…"
                )
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val tempZip = File(workDir, "import_pending.zip")
                    copyUriToFile(uri, tempZip)
                    val displayName = resolveDisplayName(uri) ?: SigningEnvBackup.ZIP_FILE_NAME
                    val inspection = SigningEnvBackup.inspectZip(tempZip)
                    Triple(tempZip, displayName, inspection)
                }
            }
            result.onSuccess { (tempZip, displayName, inspection) ->
                if (inspection.isEncrypted) {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            activeDrawer = ActiveSigningDrawer.BACKUP,
                            backupTab = KeystoreBackupTab.RETRIEVE,
                            lockedZipPath = tempZip.absolutePath,
                            lockedZipDisplayName = displayName,
                            statusMessage = "Enter archive password to unlock ${inspection.envEntryName}"
                        )
                    }
                } else {
                    extractAndPreviewBundle(
                        zipFile = tempZip,
                        sourceLabel = displayName,
                        password = null,
                        deleteAfter = true
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not open .zip archive.",
                        statusMessage = null
                    )
                }
            }
        }
    }

    fun unlockLockedZip(password: String) {
        val path = _uiState.value.lockedZipPath ?: return
        val label = _uiState.value.lockedZipDisplayName ?: SigningEnvBackup.ZIP_FILE_NAME
        if (password.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter the archive password.") }
            return
        }
        extractAndPreviewBundle(
            zipFile = File(path),
            sourceLabel = label,
            password = password.toCharArray(),
            deleteAfter = true
        )
    }

    private fun extractAndPreviewBundle(
        zipFile: File,
        sourceLabel: String,
        password: CharArray?,
        deleteAfter: Boolean
    ) {
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = "Unlocking archive…") }
            val result = runCatching {
                val bundle = withContext(Dispatchers.IO) {
                    try {
                        SigningEnvBackup.readBundleFromZip(zipFile, password)
                    } finally {
                        if (password != null) Arrays.fill(password, '\u0000')
                    }
                }
                val fp = signManager.previewSecretsBundle(bundle)
                bundle to fp
            }
            if (deleteAfter && result.isSuccess) {
                clearTempZipFile(zipFile.absolutePath)
            }
            result.onSuccess { (bundle, fp) ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        activeDrawer = ActiveSigningDrawer.BACKUP,
                        backupTab = KeystoreBackupTab.RETRIEVE,
                        lockedZipPath = null,
                        lockedZipDisplayName = null,
                        verifiedRestorePreview = VerifiedRestorePreview(
                            bundle = bundle,
                            sha256Fingerprint = fp,
                            sourceLabel = sourceLabel
                        ),
                        errorMessage = null,
                        statusMessage = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not decrypt archive.",
                        statusMessage = null
                    )
                }
            }
        }
    }

    fun openImportEnvUri(uri: Uri) {
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = "Reading .env file…") }
            val result = runCatching {
                val text = withContext(Dispatchers.IO) {
                    application.contentResolver.openInputStream(uri)?.use { it.bufferedReader(Charsets.UTF_8).readText() }
                        ?: throw IllegalStateException("Could not read selected .env file.")
                }
                val bundle = SigningEnvBackup.parseEnv(text)
                if (!bundle.isComplete) {
                    throw IllegalArgumentException("File is missing one or more required SIGNING_* keys.")
                }
                val fp = signManager.previewSecretsBundle(bundle)
                bundle to fp
            }
            result.onSuccess { (bundle, fp) ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        activeDrawer = ActiveSigningDrawer.SECRETS,
                        secretsTab = SecretsDrawerTab.IMPORT,
                        importKeystoreBase64 = bundle.keystoreBase64,
                        importStorePassword = bundle.storePassword,
                        importKeyAlias = bundle.keyAlias,
                        importKeyPassword = bundle.keyPassword,
                        importPreviewFingerprint = fp,
                        errorMessage = null,
                        statusMessage = "Verified .env · tap Apply to switch signing key"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not read .env file.",
                        statusMessage = null
                    )
                }
            }
        }
    }

    private fun previewImportBundle() {
        val bundle = _uiState.value.importBundle
        if (!bundle.isComplete) return
        scope.launch {
            runCatching { signManager.previewSecretsBundle(bundle) }
                .onSuccess { fp ->
                    _uiState.update { it.copy(importPreviewFingerprint = fp, errorMessage = null) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(importPreviewFingerprint = null, errorMessage = err.message) }
                }
        }
    }

    fun applyImportedSecrets() {
        val bundle = _uiState.value.importBundle
        if (!bundle.isComplete) {
            _uiState.update { it.copy(errorMessage = "Fill in all 4 SIGNING_* fields.") }
            return
        }
        applySecretsBundleInternal(bundle, successToast = "Signing key updated")
    }

    fun applyRestorePreview() {
        val preview = _uiState.value.verifiedRestorePreview ?: return
        applySecretsBundleInternal(preview.bundle, successToast = "Signing key restored")
    }

    private fun applySecretsBundleInternal(bundle: SigningSecretsBundle, successToast: String) {
        autoSaveDebounceJob?.cancel()
        scope.launch {
            _uiState.update { it.copy(isBusy = true, isUpdatingExportCreds = false, errorMessage = null, statusMessage = "Verifying & applying key…") }
            val result = runCatching { signManager.importSecretsBundle(bundle) }
            result.onSuccess { info ->
                onKeystoreRestored(info)
                val refreshedExport = runCatching { signManager.exportSecretsBundle() }.getOrNull()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        activeDrawer = ActiveSigningDrawer.NONE,
                        exportBundle = refreshedExport ?: it.exportBundle,
                        exportDraftStorePassword = refreshedExport?.storePassword ?: it.exportDraftStorePassword,
                        exportDraftKeyAlias = refreshedExport?.keyAlias ?: it.exportDraftKeyAlias,
                        exportDraftKeyPassword = refreshedExport?.keyPassword ?: it.exportDraftKeyPassword,
                        importKeystoreBase64 = "",
                        importStorePassword = "",
                        importKeyAlias = "",
                        importKeyPassword = "",
                        importPreviewFingerprint = null,
                        lockedZipPath = null,
                        lockedZipDisplayName = null,
                        verifiedRestorePreview = null,
                        restoreBannerDismissed = true,
                        errorMessage = null,
                        statusMessage = null
                    )
                }
                onShowToast(successToast)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not import signing key.",
                        statusMessage = null
                    )
                }
            }
        }
    }

    fun exportZipBackup(
        password: String,
        confirmPassword: String,
        destinationUri: Uri? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        if (!SigningEnvBackup.isValidPassword(password)) {
            _uiState.update {
                it.copy(errorMessage = "Use a password of at least ${SigningEnvBackup.MIN_PASSWORD_LENGTH} characters.")
            }
            return
        }
        if (password != confirmPassword) {
            _uiState.update { it.copy(errorMessage = "Passwords do not match.") }
            return
        }
        if (destinationUri == null && !hasStorageAccessProvider()) {
            _uiState.update { it.copy(errorMessage = "Choose a save location or grant file access.") }
            return
        }

        autoSaveDebounceJob?.cancel()
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = "Creating encrypted .zip…") }
            val result = runCatching {
                val bundle = saveExportCredsMutex.withLock {
                    val snapshot = _uiState.value
                    val resolved = if (snapshot.hasUnsavedExportChanges) {
                        signManager.updateKeystoreCredentials(
                            KeystoreCredentials(
                                storePassword = snapshot.exportDraftStorePassword,
                                keyAlias = snapshot.exportDraftKeyAlias.trim(),
                                keyPassword = snapshot.exportDraftKeyPassword
                            )
                        )
                    } else {
                        signManager.exportSecretsBundle()
                    }
                    _uiState.update {
                        it.copy(
                            exportBundle = resolved,
                            exportDraftStorePassword = resolved.storePassword,
                            exportDraftKeyAlias = resolved.keyAlias,
                            exportDraftKeyPassword = resolved.keyPassword
                        )
                    }
                    resolved
                }
                val pwChars = password.toCharArray()
                val stagedZip = File(workDir, SigningEnvBackup.ZIP_FILE_NAME)
                try {
                    withContext(Dispatchers.IO) {
                        SigningEnvBackup.createEncryptedZip(stagedZip, bundle, pwChars)
                        if (destinationUri != null) {
                            application.contentResolver.openOutputStream(destinationUri, "w")?.use { out ->
                                stagedZip.inputStream().use { inp -> inp.copyTo(out, bufferSize = 64 * 1024) }
                            } ?: throw IllegalStateException("Could not write .zip to selected location.")
                            stagedZip.delete()
                            DetectedKeyBackup(
                                contentUriString = destinationUri.toString(),
                                locationLabel = SigningEnvBackup.ZIP_FILE_NAME,
                                metadata = KeyBackupMetadata(
                                    createdAtMillis = System.currentTimeMillis(),
                                    fingerprintPreview = "signing.env (.zip)",
                                    version = 2
                                ),
                                isSharedStorageFile = false,
                                format = DetectedBackupFormat.ZIP_ENV
                            )
                        } else {
                            val rootDir = nawvRootDirProvider().apply { mkdirs() }
                            val target = File(rootDir, SigningEnvBackup.ZIP_FILE_NAME)
                            val tmp = File(rootDir, "${SigningEnvBackup.ZIP_FILE_NAME}.tmp")
                            stagedZip.inputStream().use { inp ->
                                FileOutputStream(tmp).use { fos ->
                                    inp.copyTo(fos, bufferSize = 64 * 1024)
                                    fos.fd.sync()
                                }
                            }
                            stagedZip.delete()
                            if (!tmp.renameTo(target)) {
                                if (target.exists()) target.delete()
                                if (!tmp.renameTo(target)) {
                                    tmp.copyTo(target, overwrite = true)
                                    tmp.delete()
                                }
                            }
                            DetectedKeyBackup(
                                filePath = target.absolutePath,
                                locationLabel = "Internal storage/Nawv/${SigningEnvBackup.ZIP_FILE_NAME}",
                                metadata = KeyBackupMetadata(
                                    createdAtMillis = System.currentTimeMillis(),
                                    fingerprintPreview = "signing.env (.zip)",
                                    version = 2
                                ),
                                isSharedStorageFile = true,
                                format = DetectedBackupFormat.ZIP_ENV
                            )
                        }
                    }
                } finally {
                    Arrays.fill(pwChars, '\u0000')
                }
            }

            result.onSuccess { saved ->
                _uiState.update {
                    it.copy(
                        detectedBackup = if (saved.isSharedStorageFile) saved else it.detectedBackup,
                        isBusy = false,
                        errorMessage = null,
                        statusMessage = "Saved ${saved.locationLabel}",
                        backupCreatedInSession = true,
                        restoreBannerDismissed = true
                    )
                }
                onShowToast("Encrypted .zip saved (${SigningEnvBackup.ENV_ENTRY_NAME})")
                onSuccess?.invoke()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not export encrypted .zip.",
                        statusMessage = null
                    )
                }
            }
        }
    }

    fun inspectBackupFromUri(uri: Uri) {
        val display = resolveDisplayName(uri).orEmpty().lowercase()
        if (display.endsWith(".zip")) {
            openBackupDrawer(KeystoreBackupTab.RETRIEVE)
            openImportZipUri(uri)
            return
        }
        if (display.endsWith(".env")) {
            openSecretsDrawer(SecretsDrawerTab.IMPORT)
            openImportEnvUri(uri)
            return
        }
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = application.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Could not read selected backup file.")
                    val meta = KeyBackupCrypto.peekMetadata(bytes)
                    DetectedKeyBackup(
                        contentUriString = uri.toString(),
                        locationLabel = "Selected backup file",
                        metadata = meta,
                        isSharedStorageFile = false,
                        format = DetectedBackupFormat.LEGACY_ENC
                    )
                }
            }
            result.onSuccess { detected ->
                openRestoreBackupDialog(detected)
            }.onFailure { err ->
                onShowToast(err.message ?: "Invalid key backup file.")
            }
        }
    }

    /**
     * Kept for backward compatibility with legacy `.nawv_key_backup.enc` files.
     */
    fun createEncryptedBackup(
        pin: String,
        confirmPin: String,
        destinationUri: Uri? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        exportZipBackup(
            password = pin,
            confirmPassword = confirmPin,
            destinationUri = destinationUri,
            onSuccess = onSuccess
        )
    }

    /**
     * Decrypts a legacy `.nawv_key_backup.enc` backup and deletes it on success.
     */
    fun restoreEncryptedBackup(pin: String) {
        val target = _uiState.value.pendingRestoreTarget ?: _uiState.value.detectedBackup
        if (target == null) {
            _uiState.update { it.copy(errorMessage = "No backup file selected.") }
            return
        }
        if (!KeyBackupCrypto.isValidPin(pin)) {
            _uiState.update {
                it.copy(errorMessage = "Enter a ${KeyBackupCrypto.MIN_PIN_LENGTH}–${KeyBackupCrypto.MAX_PIN_LENGTH} digit PIN.")
            }
            return
        }

        scope.launch {
            val attempts = _uiState.value.failedRestoreAttempts
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            if (attempts >= 2) {
                delay(((attempts - 1).coerceAtMost(4)) * 500L)
            }

            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val envelopeBytes = readBackupBytes(target)
                    val pinChars = pin.toCharArray()
                    val decryptedRaw = try {
                        KeyBackupCrypto.decryptKeystore(envelopeBytes, pinChars)
                    } finally {
                        Arrays.fill(pinChars, '\u0000')
                    }
                    val restoredInfo = try {
                        signManager.importVerifiedKeystoreBytes(decryptedRaw)
                    } finally {
                        Arrays.fill(decryptedRaw, 0.toByte())
                    }
                    val deleted = deleteBackupTarget(target)
                    restoredInfo to deleted
                }
            }

            result.onSuccess { (restoredInfo, deleted) ->
                onKeystoreRestored(restoredInfo)
                loadExportBundle()
                _uiState.update {
                    it.copy(
                        detectedBackup = if (target.isSharedStorageFile && deleted) null else it.detectedBackup,
                        pendingRestoreTarget = null,
                        dialogMode = KeyBackupDialogMode.NONE,
                        isBusy = false,
                        errorMessage = null,
                        restoreBannerDismissed = true,
                        backupCreatedInSession = false,
                        failedRestoreAttempts = 0
                    )
                }
                if (deleted) {
                    onShowToast("Signing key restored · Backup deleted")
                } else {
                    onShowToast("Signing key restored")
                }
            }.onFailure { err ->
                val isPinError = err is WrongPinException
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not restore signing key.",
                        failedRestoreAttempts = if (isPinError) it.failedRestoreAttempts + 1 else it.failedRestoreAttempts
                    )
                }
            }
        }
    }

    fun deleteDetectedBackup() {
        val target = _uiState.value.detectedBackup ?: return
        scope.launch {
            val deleted = withContext(Dispatchers.IO) { deleteBackupTarget(target) }
            if (deleted) {
                _uiState.update {
                    it.copy(
                        detectedBackup = null,
                        backupCreatedInSession = false,
                        restoreBannerDismissed = true
                    )
                }
                onShowToast("Key backup deleted")
            } else {
                onShowToast("Could not delete backup file")
            }
        }
    }

    private fun copyUriToFile(uri: Uri, target: File) {
        target.parentFile?.mkdirs()
        application.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: throw IllegalStateException("Could not open selected file.")
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            application.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun clearTempZipFile(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            if (file.exists() && file.parentFile == workDir) {
                file.delete()
            }
        }
    }

    private fun readBackupBytes(target: DetectedKeyBackup): ByteArray {
        if (!target.filePath.isNullOrBlank()) {
            val file = File(target.filePath)
            if (!file.exists()) throw IllegalStateException("Backup file was moved or deleted.")
            return file.readBytes()
        }
        val uriStr = target.contentUriString
            ?: throw IllegalStateException("Backup source is missing.")
        val uri = Uri.parse(uriStr)
        return application.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Could not open backup file.")
    }

    private fun deleteBackupTarget(target: DetectedKeyBackup): Boolean {
        return runCatching {
            if (!target.filePath.isNullOrBlank()) {
                val file = File(target.filePath)
                if (!file.exists()) true else file.delete()
            } else if (!target.contentUriString.isNullOrBlank()) {
                DocumentsContract.deleteDocument(
                    application.contentResolver,
                    Uri.parse(target.contentUriString)
                )
            } else {
                false
            }
        }.getOrDefault(false)
    }
}
