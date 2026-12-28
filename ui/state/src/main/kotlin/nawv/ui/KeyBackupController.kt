package nawv.ui

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import nawv.signing.ApkSignManager
import nawv.signing.KeyBackupCrypto
import nawv.signing.KeyBackupMetadata
import nawv.signing.KeystoreInfo
import nawv.signing.WrongPinException
import java.io.File
import java.io.FileOutputStream
import java.util.Arrays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DetectedKeyBackup(
    val filePath: String? = null,
    val contentUriString: String? = null,
    val locationLabel: String,
    val metadata: KeyBackupMetadata,
    val isSharedStorageFile: Boolean
)

enum class KeyBackupDialogMode {
    NONE,
    CREATE_BACKUP,
    RESTORE_BACKUP
}

data class KeyBackupUiState(
    val detectedBackup: DetectedKeyBackup? = null,
    val pendingRestoreTarget: DetectedKeyBackup? = null,
    val dialogMode: KeyBackupDialogMode = KeyBackupDialogMode.NONE,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val restoreBannerDismissed: Boolean = false,
    val backupCreatedInSession: Boolean = false,
    val failedRestoreAttempts: Int = 0
) {
    val hasBackup: Boolean get() = detectedBackup != null || backupCreatedInSession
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

    val defaultBackupFile: File
        get() = File(nawvRootDirProvider(), KeyBackupCrypto.BACKUP_FILE_NAME)

    fun refreshDetectedBackup() {
        scope.launch {
            if (!hasStorageAccessProvider()) {
                _uiState.update { it.copy(detectedBackup = null) }
                return@launch
            }
            val found = withContext(Dispatchers.IO) {
                val file = defaultBackupFile
                if (!file.exists() || !file.isFile || file.length() <= 0L) {
                    return@withContext null
                }
                runCatching {
                    val meta = KeyBackupCrypto.peekMetadata(file.readBytes())
                    DetectedKeyBackup(
                        filePath = file.absolutePath,
                        locationLabel = "Internal storage/Nawv/${KeyBackupCrypto.BACKUP_FILE_NAME}",
                        metadata = meta,
                        isSharedStorageFile = true
                    )
                }.getOrNull()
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
        _uiState.update {
            it.copy(
                dialogMode = KeyBackupDialogMode.CREATE_BACKUP,
                errorMessage = null
            )
        }
    }

    fun openRestoreBackupDialog(target: DetectedKeyBackup? = _uiState.value.detectedBackup) {
        if (target == null) return
        _uiState.update {
            it.copy(
                pendingRestoreTarget = target,
                dialogMode = KeyBackupDialogMode.RESTORE_BACKUP,
                errorMessage = null
            )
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

    fun inspectBackupFromUri(uri: Uri) {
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
                        isSharedStorageFile = false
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
     * Encrypts the active V3 signing keystore with [pin] and writes it to shared storage
     * (`Internal storage/Nawv/.nawv_key_backup.enc`) or [destinationUri] (SAF fallback).
     */
    fun createEncryptedBackup(
        pin: String,
        confirmPin: String,
        destinationUri: Uri? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        if (!KeyBackupCrypto.isValidPin(pin)) {
            _uiState.update {
                it.copy(errorMessage = "Enter a ${KeyBackupCrypto.MIN_PIN_LENGTH}–${KeyBackupCrypto.MAX_PIN_LENGTH} digit PIN.")
            }
            return
        }
        if (pin != confirmPin) {
            _uiState.update { it.copy(errorMessage = "PINs do not match.") }
            return
        }
        if (destinationUri == null && !hasStorageAccessProvider()) {
            _uiState.update {
                it.copy(errorMessage = "Grant File access or pick a backup location.")
            }
            return
        }

        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val ksInfo = signManager.ensureKeystoreInfo()
                    val shortFp = ApkSignManager.shortFingerprint(ksInfo.sha256Fingerprint)
                    val rawBytes = signManager.exportRawKeystoreBytes()
                    val pinChars = pin.toCharArray()
                    val createdAt = System.currentTimeMillis()
                    val encrypted = try {
                        KeyBackupCrypto.encryptKeystore(
                            rawKeystoreBytes = rawBytes,
                            pin = pinChars,
                            fingerprintPreview = shortFp,
                            createdAtMillis = createdAt
                        )
                    } finally {
                        Arrays.fill(pinChars, '\u0000')
                        Arrays.fill(rawBytes, 0.toByte())
                    }

                    val meta = KeyBackupMetadata(
                        createdAtMillis = createdAt,
                        fingerprintPreview = shortFp,
                        version = 1
                    )

                    if (destinationUri != null) {
                        application.contentResolver.openOutputStream(destinationUri, "w")?.use { os ->
                            os.write(encrypted)
                            os.flush()
                        } ?: throw IllegalStateException("Could not write backup to selected location.")
                        DetectedKeyBackup(
                            contentUriString = destinationUri.toString(),
                            locationLabel = "Saved backup file",
                            metadata = meta,
                            isSharedStorageFile = false
                        )
                    } else {
                        val rootDir = nawvRootDirProvider().apply { mkdirs() }
                        val target = File(rootDir, KeyBackupCrypto.BACKUP_FILE_NAME)
                        val tmp = File(rootDir, "${KeyBackupCrypto.BACKUP_FILE_NAME}.tmp")
                        FileOutputStream(tmp).use { fos ->
                            fos.write(encrypted)
                            fos.fd.sync()
                        }
                        if (!tmp.renameTo(target)) {
                            if (target.exists()) target.delete()
                            if (!tmp.renameTo(target)) {
                                tmp.copyTo(target, overwrite = true)
                                tmp.delete()
                            }
                        }
                        DetectedKeyBackup(
                            filePath = target.absolutePath,
                            locationLabel = "Internal storage/Nawv/${KeyBackupCrypto.BACKUP_FILE_NAME}",
                            metadata = meta,
                            isSharedStorageFile = true
                        )
                    }
                }
            }

            result.onSuccess { backup ->
                _uiState.update {
                    it.copy(
                        detectedBackup = if (backup.isSharedStorageFile) backup else it.detectedBackup,
                        dialogMode = KeyBackupDialogMode.NONE,
                        isBusy = false,
                        errorMessage = null,
                        backupCreatedInSession = true,
                        restoreBannerDismissed = true
                    )
                }
                onShowToast("Temporary PIN-encrypted key backup saved")
                onSuccess?.invoke()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Could not save encrypted key backup."
                    )
                }
            }
        }
    }

    /**
     * Decrypts the temporary backup with [pin], verifies the PKCS#12 keystore, swaps it in as the
     * active V3 signing key, and automatically deletes the temporary backup file on success.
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
                    onShowToast("Signing key restored · Temporary backup deleted")
                } else {
                    onShowToast("Signing key restored · Delete the backup file manually")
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
                onShowToast("Temporary key backup deleted")
            } else {
                onShowToast("Could not delete backup file")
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
