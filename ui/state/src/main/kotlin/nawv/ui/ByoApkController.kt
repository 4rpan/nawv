package nawv.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import nawv.data.model.ErrorReport
import nawv.installer.ApkInstallManager
import nawv.signing.ApkSignManager
import nawv.signing.ByoApkPatchConfig
import nawv.signing.ByoApkPatcher
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ByoApkUiState(
    val isOpen: Boolean = false,
    val isInspecting: Boolean = false,
    val isInstalling: Boolean = false,
    val apkFilePath: String = "",
    val sourceUriString: String = "",
    val sourceDisplayName: String = "",
    val deleteSourceAfterSign: Boolean = false,
    val apkDisplayName: String = "",
    val apkSizeBytes: Long = 0L,
    val apkSha256: String = "",
    val isOriginallySigned: Boolean = false,
    val isAlreadyInstalled: Boolean = false,
    val installedVersionName: String = "",
    val installedVersionCode: Long = 0L,
    val isLaunchable: Boolean = false,
    val originalPackageName: String = "",
    val originalAppName: String = "",
    val originalVersionName: String = "",
    val originalVersionCode: Long = 1L,
    val originalIconPngBytes: ByteArray? = null,
    val editedAppName: String = "",
    val editedApplicationId: String = "",
    val editedVersionName: String = "",
    val editedVersionCode: String = "1",
    val customIconPngBytes: ByteArray? = null,
    val resignLocally: Boolean = true,
    val isSelfPackage: Boolean = false,
    val apkCertSha256: String? = null,
    val installedAppCertSha256: String? = null,
    val localKeystoreSha256: String? = null,
    val isSelfSignatureMismatch: Boolean = false,
    val isExportingReinstallApk: Boolean = false,
    val exportedReinstallApkPath: String? = null,
    val exportedReinstallApkName: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val errorReport: ErrorReport? = null,
    val lastPatchNote: String? = null
) {
    val hasApk: Boolean get() = apkFilePath.isNotBlank()
    val effectiveVersionCode: Long
        get() = editedVersionCode.toLongOrNull()?.coerceAtLeast(1L) ?: originalVersionCode
    val isUpdateAvailable: Boolean
        get() = isAlreadyInstalled && effectiveVersionCode > installedVersionCode
    val shouldResign: Boolean
        get() = hasEdits || resignLocally || !isOriginallySigned
    val isSameSelfSignature: Boolean
        get() = isSelfPackage && isOriginallySigned && !isSelfSignatureMismatch && !hasEdits
    val needsSelfReinstallFlow: Boolean
        get() {
            if (!isSelfPackage) return false
            if (isSelfSignatureMismatch) return true
            val installed = installedAppCertSha256
            val localKey = localKeystoreSha256
            return shouldResign && installed != null && localKey != null &&
                !installed.equals(localKey, ignoreCase = true)
        }
    val hasEdits: Boolean
        get() = customIconPngBytes != null ||
            editedAppName.trim() != originalAppName.trim() ||
            editedApplicationId.trim() != originalPackageName.trim() ||
            editedVersionName.trim() != originalVersionName.trim() ||
            (editedVersionCode.toLongOrNull() ?: originalVersionCode) != originalVersionCode
    val isPackageIdValid: Boolean
        get() = editedApplicationId.isBlank() || ByoApkPatcher.isValidPackageId(editedApplicationId)
}

class ByoApkController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val signManager: ApkSignManager,
    private val installManager: ApkInstallManager,
    private val localCacheDirProvider: () -> File = {
        val base = application.externalCacheDir ?: application.cacheDir
        File(base, "local").apply { mkdirs() }
    },
    private val onInstalledPackage: (String) -> Unit = {},
    private val onLocalCacheChanged: () -> Unit = {},
    private val onRequestInstallPermission: () -> Unit,
    private val onShowToast: (String) -> Unit
) {
    private val _uiState = MutableStateFlow(ByoApkUiState())
    val uiState: StateFlow<ByoApkUiState> = _uiState.asStateFlow()

    private val workDir: File
        get() = File(application.cacheDir, "byo_apk").apply { mkdirs() }

    fun openDrawer() {
        _uiState.update { it.copy(isOpen = true, errorMessage = null, errorReport = null) }
    }

    fun dismissDrawer() {
        if (_uiState.value.isInstalling) return
        _uiState.update { it.copy(isOpen = false) }
    }

    fun clearSelection() {
        _uiState.update {
            ByoApkUiState(isOpen = true)
        }
    }

    fun updateAppName(value: String) {
        _uiState.update { it.copy(editedAppName = value, errorMessage = null, errorReport = null) }
    }

    fun updateApplicationId(value: String) {
        val trimmed = value.trim()
        val installed = lookupInstalledInfo(trimmed)
        val isSelf = trimmed.equals(application.packageName, ignoreCase = true)
        val installedCert = if (isSelf) signManager.getInstalledAppCertSha256(application.packageName) else null
        _uiState.update {
            it.copy(
                editedApplicationId = trimmed,
                isAlreadyInstalled = installed != null,
                installedVersionName = installed?.versionName.orEmpty(),
                installedVersionCode = installed?.versionCode ?: 0L,
                isLaunchable = installed?.isLaunchable ?: false,
                isSelfPackage = isSelf,
                installedAppCertSha256 = installedCert,
                isSelfSignatureMismatch = isSelf && it.isOriginallySigned &&
                    it.apkCertSha256 != null && installedCert != null &&
                    !it.apkCertSha256.equals(installedCert, ignoreCase = true),
                exportedReinstallApkPath = null,
                exportedReinstallApkName = null,
                errorMessage = null,
                errorReport = null
            )
        }
    }

    fun refreshInstalledStatus() {
        val pkg = _uiState.value.editedApplicationId.ifBlank { _uiState.value.originalPackageName }
        if (pkg.isBlank()) return
        val installed = lookupInstalledInfo(pkg)
        _uiState.update {
            it.copy(
                isAlreadyInstalled = installed != null,
                installedVersionName = installed?.versionName.orEmpty(),
                installedVersionCode = installed?.versionCode ?: 0L,
                isLaunchable = installed?.isLaunchable ?: false
            )
        }
    }

    fun openInstalledApp() {
        val pkg = _uiState.value.editedApplicationId.ifBlank { _uiState.value.originalPackageName }
        if (pkg.isBlank()) return
        val launchIntent = application.packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            onShowToast("This app has no launchable activity")
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            application.startActivity(launchIntent)
            _uiState.update { it.copy(isOpen = false) }
        }.onFailure { err ->
            onShowToast(err.message ?: "Could not open app")
        }
    }

    fun updateVersionName(value: String) {
        _uiState.update { it.copy(editedVersionName = value, errorMessage = null, errorReport = null) }
    }

    fun updateVersionCode(value: String) {
        val numeric = value.filter { it.isDigit() }
        _uiState.update { it.copy(editedVersionCode = numeric, errorMessage = null, errorReport = null) }
    }

    fun setResignLocally(enabled: Boolean) {
        _uiState.update { it.copy(resignLocally = enabled, errorMessage = null, errorReport = null) }
    }

    fun clearCustomIcon() {
        _uiState.update { it.copy(customIconPngBytes = null, errorMessage = null, errorReport = null) }
    }

    fun loadApkFromUri(uri: Uri, deleteSourceAfterSign: Boolean = false) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isOpen = true,
                    isInspecting = true,
                    errorMessage = null,
                    errorReport = null,
                    statusMessage = "Reading APK archive…",
                    lastPatchNote = null
                )
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val displayName = resolveDisplayName(uri) ?: "custom.apk"
                    val targetFile = File(workDir, "source.apk")
                    application.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(targetFile).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    } ?: throw IllegalStateException("Could not open selected APK file.")

                    if (targetFile.length() == 0L) {
                        throw IllegalStateException("Selected APK file is empty.")
                    }

                    val looksLikeApk = displayName.lowercase().endsWith(".apk") ||
                        runCatching {
                            application.contentResolver.getType(uri) == "application/vnd.android.package-archive"
                        }.getOrDefault(false) ||
                        runCatching {
                            ZipFile(targetFile).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
                        }.getOrDefault(false)
                    if (!looksLikeApk) {
                        runCatching { targetFile.delete() }
                        throw IllegalStateException("Please select a valid .apk file.")
                    }

                    val sha = computeFileSha256Hex(targetFile)
                    val sigInfo = signManager.inspectApkSignature(targetFile)
                    val isSigned = sigInfo.isSigned
                    val pm = application.packageManager
                    val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageArchiveInfo(
                            targetFile.absolutePath,
                            PackageManager.PackageInfoFlags.of(0L)
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageArchiveInfo(targetFile.absolutePath, 0)
                    } ?: throw IllegalStateException(
                        "Android could not parse this file as a valid APK (split bundles / .apks / corrupted files are not supported)."
                    )

                    pkgInfo.applicationInfo?.let { appInfo ->
                        appInfo.sourceDir = targetFile.absolutePath
                        appInfo.publicSourceDir = targetFile.absolutePath
                    }

                    val parsedLabel = pkgInfo.applicationInfo
                        ?.let { runCatching { it.loadLabel(pm)?.toString() }.getOrNull() }
                        ?.takeIf { it.isNotBlank() }
                        ?: pkgInfo.packageName.orEmpty().substringAfterLast('.').replaceFirstChar { it.uppercase() }
                    val parsedIconPng = pkgInfo.applicationInfo
                        ?.let { runCatching { it.loadIcon(pm) }.getOrNull() }
                        ?.let(::drawableToPngBytes)
                    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        pkgInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        pkgInfo.versionCode.toLong()
                    }
                    val packageName = pkgInfo.packageName.orEmpty()
                    val versionName = pkgInfo.versionName.orEmpty().ifBlank { "1.0.0" }
                    val installedInfo = lookupInstalledInfo(packageName)
                    val isSelfPackage = packageName.equals(application.packageName, ignoreCase = true)
                    val apkCertSha256 = sigInfo.certSha256
                    val installedCertSha256 = if (isSelfPackage) {
                        signManager.getInstalledAppCertSha256(application.packageName)
                    } else {
                        null
                    }
                    val localKeySha256 = if (isSelfPackage) {
                        runCatching { signManager.ensureKeystoreInfo().sha256Fingerprint }.getOrNull()
                    } else {
                        null
                    }
                    val selfSigMismatch = isSelfPackage && isSigned &&
                        apkCertSha256 != null && installedCertSha256 != null &&
                        !apkCertSha256.equals(installedCertSha256, ignoreCase = true)

                    ByoApkUiState(
                        isOpen = true,
                        isInspecting = false,
                        apkFilePath = targetFile.absolutePath,
                        sourceUriString = uri.toString(),
                        sourceDisplayName = displayName,
                        deleteSourceAfterSign = deleteSourceAfterSign,
                        apkDisplayName = displayName.removeSuffixIgnoreCase(".apk"),
                        apkSizeBytes = targetFile.length(),
                        apkSha256 = sha,
                        isOriginallySigned = isSigned,
                        isAlreadyInstalled = installedInfo != null,
                        installedVersionName = installedInfo?.versionName.orEmpty(),
                        installedVersionCode = installedInfo?.versionCode ?: 0L,
                        isLaunchable = installedInfo?.isLaunchable ?: false,
                        originalPackageName = packageName,
                        originalAppName = parsedLabel,
                        originalVersionName = versionName,
                        originalVersionCode = versionCode.coerceAtLeast(1L),
                        originalIconPngBytes = parsedIconPng,
                        editedAppName = parsedLabel,
                        editedApplicationId = packageName,
                        editedVersionName = versionName,
                        editedVersionCode = versionCode.coerceAtLeast(1L).toString(),
                        customIconPngBytes = null,
                        resignLocally = !isSigned,
                        isSelfPackage = isSelfPackage,
                        apkCertSha256 = apkCertSha256,
                        installedAppCertSha256 = installedCertSha256,
                        localKeystoreSha256 = localKeySha256,
                        isSelfSignatureMismatch = selfSigMismatch,
                        statusMessage = null,
                        errorMessage = null
                    )
                }
            }

            result.onSuccess { loaded ->
                _uiState.value = loaded
                onShowToast("Loaded ${loaded.originalAppName}")
            }.onFailure { err ->
                val report = ErrorReport.fromThrowable(
                    throwable = err,
                    stage = "inspect_apk",
                    fallbackMessage = "Failed to read APK file.",
                    appVersion = resolveAppVersion()
                )
                _uiState.update {
                    it.copy(
                        isInspecting = false,
                        statusMessage = null,
                        errorMessage = report.message,
                        errorReport = report
                    )
                }
            }
        }
    }

    fun loadCustomIconFromUri(uri: Uri) {
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    ByoApkPatcher.normalizeCustomIconStream(
                        openStream = { application.contentResolver.openInputStream(uri) },
                        sizePx = 192
                    ) ?: throw IllegalStateException("Selected file is not a valid image.")
                }
            }
            result.onSuccess { png ->
                _uiState.update { it.copy(customIconPngBytes = png, errorMessage = null, errorReport = null) }
                onShowToast("Custom icon ready")
            }.onFailure { err ->
                val report = ErrorReport.fromThrowable(
                    throwable = err,
                    stage = "load_icon",
                    fallbackMessage = "Could not load icon image.",
                    appVersion = resolveAppVersion()
                )
                _uiState.update { it.copy(errorMessage = report.message, errorReport = report) }
            }
        }
    }

    fun patchSignAndInstall() {
        val state = _uiState.value
        if (state.isInstalling || !state.hasApk) return
        if (!ByoApkPatcher.isValidPackageId(state.editedApplicationId)) {
            _uiState.update {
                it.copy(errorMessage = "Enter a valid Application ID (e.g. com.company.myapp).", errorReport = null)
            }
            return
        }
        if (!installManager.canRequestPackageInstalls()) {
            _uiState.update {
                it.copy(
                    isOpen = false,
                    errorMessage = "Allow \"Install unknown apps\" permission first.",
                    errorReport = null
                )
            }
            onRequestInstallPermission()
            return
        }

        scope.launch {
            val needsResign = state.shouldResign
            _uiState.update {
                it.copy(
                    isInstalling = true,
                    errorMessage = null,
                    errorReport = null,
                    statusMessage = if (needsResign) "Signing APK (V3) to Cache…" else "Preparing signed APK…"
                )
            }
            val outcome = runCatching {
                val inputFile = File(state.apkFilePath)
                val localDir = localCacheDirProvider().apply { mkdirs() }
                val baseName = state.editedAppName.ifBlank {
                    state.originalAppName.ifBlank {
                        state.apkDisplayName.ifBlank { "signed_app" }
                    }
                }
                val safeFileName = sanitizeApkFileName(baseName)
                val outputFile = File(localDir, safeFileName)
                val versionCode = state.editedVersionCode.toLongOrNull()?.coerceAtLeast(1L)
                    ?: state.originalVersionCode

                val finalApkFile: File
                val notePrefix: String
                if (!needsResign && inputFile.exists()) {
                    withContext(Dispatchers.IO) {
                        inputFile.copyTo(outputFile, overwrite = true)
                    }
                    finalApkFile = outputFile
                    notePrefix = "Installing signed APK (${outputFile.name})"
                } else {
                    val report = ByoApkPatcher.patchAndSign(
                        signManager = signManager,
                        inputApk = inputFile,
                        outputSignedApk = outputFile,
                        config = ByoApkPatchConfig(
                            appName = state.editedAppName.ifBlank { state.originalAppName },
                            applicationId = state.editedApplicationId.trim(),
                            versionName = state.editedVersionName.ifBlank { state.originalVersionName },
                            versionCode = versionCode,
                            originalPackageName = state.originalPackageName,
                            originalAppName = state.originalAppName,
                            originalVersionName = state.originalVersionName,
                            originalVersionCode = state.originalVersionCode,
                            customIconPngBytes = state.customIconPngBytes,
                            resignLocally = true
                        )
                    )
                    finalApkFile = report.outputApk
                    notePrefix = "Saved to Cache/${outputFile.name}"
                }

                var deletedSource = false
                if (state.deleteSourceAfterSign && state.sourceUriString.isNotBlank()) {
                    deletedSource = withContext(Dispatchers.IO) {
                        runCatching {
                            val srcUri = Uri.parse(state.sourceUriString)
                            if (srcUri.scheme == "file") {
                                srcUri.path?.let { File(it).delete() } ?: false
                            } else {
                                DocumentsContract.deleteDocument(application.contentResolver, srcUri)
                            }
                        }.getOrDefault(false)
                    }
                }

                // Clean up temporary staging copy after saving APK to Cache
                if (inputFile.exists() && inputFile.parentFile == workDir) {
                    runCatching { inputFile.delete() }
                }

                onLocalCacheChanged()

                _uiState.update {
                    it.copy(
                        statusMessage = if (state.isSelfPackage) "Launching nawv update…" else "Installing from Cache…"
                    )
                }
                val parsedOut = installManager.readApkMetadata(finalApkFile)
                val targetPkg = parsedOut?.packageName?.ifBlank { state.editedApplicationId.trim() }
                    ?: state.editedApplicationId.trim()
                installManager.installApk(finalApkFile, targetPkg)
                val suffix = if (deletedSource) " · Unsigned source deleted" else ""
                if (state.isSelfPackage && !needsResign) {
                    "Updating nawv to v${state.editedVersionName.ifBlank { state.originalVersionName }}…"
                } else {
                    "$notePrefix$suffix"
                }
            }

            outcome.onSuccess { note ->
                _uiState.update {
                    it.copy(
                        isInstalling = false,
                        isOpen = false,
                        statusMessage = "Installer launched",
                        lastPatchNote = note
                    )
                }
                onShowToast(note)
            }.onFailure { err ->
                val report = ErrorReport.fromThrowable(
                    throwable = err,
                    stage = "patch_and_sign",
                    apkSizeBytes = state.apkSizeBytes.takeIf { it > 0L },
                    fallbackMessage = "Sign or install failed.",
                    appVersion = resolveAppVersion()
                )
                _uiState.update {
                    it.copy(
                        isInstalling = false,
                        statusMessage = null,
                        errorMessage = report.message,
                        errorReport = report
                    )
                }
            }
        }
    }

    /**
     * Signs (if needed) and exports the loaded nawv APK to shared storage so it survives
     * replacing the currently installed nawv app when signatures differ.
     */
    fun exportSignedSelfApkToSharedStorage(
        targetDir: File,
        displayFolderLabel: String = "Internal storage/Nawv/Download",
        launchUninstallAfter: Boolean = false
    ) {
        val state = _uiState.value
        if (state.isExportingReinstallApk || state.isInstalling || !state.hasApk) return
        if (!ByoApkPatcher.isValidPackageId(state.editedApplicationId)) {
            _uiState.update { it.copy(errorMessage = "Enter a valid Application ID.") }
            return
        }

        scope.launch {
            _uiState.update {
                it.copy(
                    isExportingReinstallApk = true,
                    errorMessage = null,
                    errorReport = null,
                    statusMessage = "Saving APK…"
                )
            }
            val result = runCatching {
                val inputFile = File(state.apkFilePath)
                if (!inputFile.exists()) throw IllegalStateException("Loaded APK file is missing.")
                val versionLabel = state.editedVersionName.ifBlank { state.originalVersionName }
                    .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                val safeFileName = sanitizeApkFileName("nawv-$versionLabel")
                withContext(Dispatchers.IO) { targetDir.mkdirs() }
                val outputFile = File(targetDir, safeFileName)
                prepareSignedApkFile(state, inputFile, outputFile)
                outputFile
            }
            result.onSuccess { savedFile ->
                _uiState.update {
                    it.copy(
                        isExportingReinstallApk = false,
                        exportedReinstallApkPath = "$displayFolderLabel/${savedFile.name}",
                        exportedReinstallApkName = savedFile.name,
                        statusMessage = "Saved to $displayFolderLabel/${savedFile.name}"
                    )
                }
                onLocalCacheChanged()
                if (launchUninstallAfter) {
                    onShowToast("Saved ${savedFile.name} · uninstall to install it")
                    launchSelfUninstall()
                } else {
                    onShowToast("Saved ${savedFile.name} to Nawv/Download")
                }
            }.onFailure { err ->
                val report = ErrorReport.fromThrowable(
                    throwable = err,
                    stage = "export_apk",
                    apkSizeBytes = state.apkSizeBytes.takeIf { it > 0L },
                    fallbackMessage = "Failed to save APK.",
                    appVersion = resolveAppVersion()
                )
                _uiState.update {
                    it.copy(
                        isExportingReinstallApk = false,
                        statusMessage = null,
                        errorMessage = report.message,
                        errorReport = report
                    )
                }
            }
        }
    }

    fun exportSignedSelfApkToUri(
        destinationUri: Uri,
        displayName: String,
        launchUninstallAfter: Boolean = false
    ) {
        val state = _uiState.value
        if (state.isExportingReinstallApk || state.isInstalling || !state.hasApk) return
        scope.launch {
            _uiState.update {
                it.copy(
                    isExportingReinstallApk = true,
                    errorMessage = null,
                    errorReport = null,
                    statusMessage = "Saving APK…"
                )
            }
            val result = runCatching {
                val inputFile = File(state.apkFilePath)
                if (!inputFile.exists()) throw IllegalStateException("Loaded APK file is missing.")
                val stagedOut = File(workDir, "reinstall_export.apk")
                prepareSignedApkFile(state, inputFile, stagedOut)
                withContext(Dispatchers.IO) {
                    application.contentResolver.openOutputStream(destinationUri, "w")?.use { out ->
                        stagedOut.inputStream().use { inp -> inp.copyTo(out, bufferSize = 64 * 1024) }
                    } ?: throw IllegalStateException("Could not write to selected location.")
                    runCatching { stagedOut.delete() }
                }
                displayName
            }
            result.onSuccess { savedName ->
                _uiState.update {
                    it.copy(
                        isExportingReinstallApk = false,
                        exportedReinstallApkPath = savedName,
                        exportedReinstallApkName = savedName,
                        statusMessage = "Saved $savedName"
                    )
                }
                if (launchUninstallAfter) {
                    onShowToast("Saved $savedName · uninstall to install it")
                    launchSelfUninstall()
                } else {
                    onShowToast("Saved $savedName")
                }
            }.onFailure { err ->
                val report = ErrorReport.fromThrowable(
                    throwable = err,
                    stage = "export_apk",
                    apkSizeBytes = state.apkSizeBytes.takeIf { it > 0L },
                    fallbackMessage = "Failed to save APK.",
                    appVersion = resolveAppVersion()
                )
                _uiState.update {
                    it.copy(
                        isExportingReinstallApk = false,
                        statusMessage = null,
                        errorMessage = report.message,
                        errorReport = report
                    )
                }
            }
        }
    }

    private suspend fun prepareSignedApkFile(
        state: ByoApkUiState,
        inputFile: File,
        outputFile: File
    ): File {
        val needsResign = state.shouldResign
        return if (!needsResign) {
            withContext(Dispatchers.IO) {
                inputFile.copyTo(outputFile, overwrite = true)
            }
            outputFile
        } else {
            val versionCode = state.editedVersionCode.toLongOrNull()?.coerceAtLeast(1L)
                ?: state.originalVersionCode
            val report = ByoApkPatcher.patchAndSign(
                signManager = signManager,
                inputApk = inputFile,
                outputSignedApk = outputFile,
                config = ByoApkPatchConfig(
                    appName = state.editedAppName.ifBlank { state.originalAppName },
                    applicationId = state.editedApplicationId.trim(),
                    versionName = state.editedVersionName.ifBlank { state.originalVersionName },
                    versionCode = versionCode,
                    originalPackageName = state.originalPackageName,
                    originalAppName = state.originalAppName,
                    originalVersionName = state.originalVersionName,
                    originalVersionCode = state.originalVersionCode,
                    customIconPngBytes = state.customIconPngBytes,
                    resignLocally = true
                )
            )
            report.outputApk
        }
    }

    fun launchSelfUninstall() {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${application.packageName}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            application.startActivity(intent)
        }.onFailure {
            onShowToast("Uninstall nawv manually from Android Settings → Apps.")
        }
    }

    fun updateLocalKeystoreFingerprint(sha256: String) {
        _uiState.update { it.copy(localKeystoreSha256 = sha256) }
    }

    private fun String.removeSuffixIgnoreCase(suffix: String): String =
        if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length) else this

    private fun sanitizeApkFileName(raw: String): String {
        val cleaned = raw
            .removeSuffixIgnoreCase(".apk")
            .trim()
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_', '.')
            .ifBlank { "signed_app" }
            .take(64)
        return "$cleaned.apk"
    }

    private fun resolveDisplayName(uri: Uri): String? {
        val queried = runCatching {
            application.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    private fun drawableToPngBytes(drawable: Drawable, sizePx: Int = 192): ByteArray? = runCatching {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        ByteArrayOutputStream().use { baos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
            baos.toByteArray()
        }.also {
            bitmap.recycle()
        }
    }.getOrNull()

    private data class InstalledAppSummary(
        val versionName: String,
        val versionCode: Long,
        val isLaunchable: Boolean
    )

    private fun lookupInstalledInfo(packageName: String): InstalledAppSummary? {
        if (packageName.isBlank()) return null
        val pm = application.packageManager
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            InstalledAppSummary(
                versionName = info.versionName.orEmpty().ifBlank { "installed" },
                versionCode = code,
                isLaunchable = pm.getLaunchIntentForPackage(packageName) != null
            )
        }.getOrNull()
    }

    private fun computeFileSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun resolveAppVersion(): String = runCatching {
        val pm = application.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(application.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(application.packageName, 0)
        }
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
            @Suppress("DEPRECATION") info.versionCode.toLong()
        }
        "${info.versionName ?: "unknown"} ($code)"
    }.getOrDefault("")
}
