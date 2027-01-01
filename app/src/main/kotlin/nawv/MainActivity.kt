package nawv

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import nawv.data.model.NawvConfig
import nawv.data.model.NawvHomeTab
import nawv.ui.ActiveSigningDrawer
import nawv.ui.KeyBackupDialogMode
import nawv.ui.KeystoreBackupTab
import nawv.ui.MainViewModel
import nawv.ui.SecretsDrawerTab
import nawv.ui.TrackedRepoUpdateNotifier
import nawv.ui.components.FloatingIslandBottomBar
import nawv.ui.components.NawvAdaptiveNavRail
import nawv.ui.components.WarmTabHost
import nawv.ui.screens.BringYourOwnApkDrawer
import nawv.ui.screens.DetectedKeyBackupCard
import nawv.ui.screens.ExploreScreen
import nawv.ui.screens.GitHubArtifactPickerSheet
import nawv.ui.screens.GitHubPatDrawer
import nawv.ui.screens.ImportScreen
import nawv.ui.screens.InstallPermissionGuideScreen
import nawv.ui.screens.InstalledScreen
import nawv.ui.screens.InstallerSettingsScreen
import nawv.ui.screens.KeystoreBackupDrawer
import nawv.ui.screens.RestoreKeyBackupDialog
import nawv.ui.screens.SecretsDrawer
import nawv.ui.screens.StartupPermissionsScreen
import nawv.ui.screens.ZipApkPickerSheet
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.NawvTheme

private sealed interface IncomingSharePayload {
    data class NawvDeepLink(val uri: Uri) : IncomingSharePayload
    data class RepoUpdateInstall(val owner: String, val repo: String) : IncomingSharePayload
    data class ApkViewUri(val uri: Uri) : IncomingSharePayload
    data class SharedStreamUri(val uri: Uri) : IncomingSharePayload
    data class SharedText(val text: String) : IncomingSharePayload
}

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private var pendingPayload by mutableStateOf<IncomingSharePayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkSystemBars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = darkSystemBars, navigationBarStyle = darkSystemBars)
        if (savedInstanceState == null) {
            captureIncomingIntent(intent)
        }
        setContent {
            NawvApp(
                viewModel = viewModel,
                pendingPayload = pendingPayload,
                onConsumePayload = { pendingPayload = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureIncomingIntent(intent)
    }

    private fun captureIncomingIntent(incomingIntent: Intent?) {
        if (incomingIntent == null) return
        when (incomingIntent.action) {
            TrackedRepoUpdateNotifier.ACTION_INSTALL_REPO_UPDATE -> {
                val owner = incomingIntent.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_OWNER).orEmpty()
                val repo = incomingIntent.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_REPO).orEmpty()
                if (owner.isNotBlank() && repo.isNotBlank()) {
                    pendingPayload = IncomingSharePayload.RepoUpdateInstall(owner, repo)
                } else {
                    incomingIntent.data?.takeIf {
                        it.scheme?.equals("nawv", ignoreCase = true) == true
                    }?.let { uri ->
                        pendingPayload = IncomingSharePayload.NawvDeepLink(uri)
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = incomingIntent.data ?: return
                when {
                    uri.scheme?.equals("nawv", ignoreCase = true) == true -> {
                        pendingPayload = IncomingSharePayload.NawvDeepLink(uri)
                    }
                    isIncomingApkIntent(incomingIntent, uri) -> {
                        pendingPayload = IncomingSharePayload.ApkViewUri(uri)
                    }
                }
            }
            Intent.ACTION_SEND -> {
                val streamUri = IntentCompat.getParcelableExtra(
                    incomingIntent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                )
                if (streamUri != null) {
                    pendingPayload = IncomingSharePayload.SharedStreamUri(streamUri)
                    return
                }
                val sharedText = incomingIntent.getStringExtra(Intent.EXTRA_TEXT)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                if (sharedText != null) {
                    pendingPayload = IncomingSharePayload.SharedText(sharedText)
                }
            }
        }
    }

    private fun isIncomingApkIntent(incomingIntent: Intent, uri: Uri): Boolean {
        if (incomingIntent.action != Intent.ACTION_VIEW) return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") return false
        val explicitMime = incomingIntent.type?.lowercase().orEmpty()
        val resolvedMime = if (explicitMime.isBlank() && scheme == "content") {
            runCatching { contentResolver.getType(uri)?.lowercase().orEmpty() }.getOrDefault("")
        } else {
            explicitMime
        }
        if (resolvedMime == "application/vnd.android.package-archive") return true
        val path = uri.lastPathSegment.orEmpty().ifBlank { uri.path.orEmpty() }
        return path.endsWith(".apk", ignoreCase = true)
    }
}

private enum class RootGate {
    LOADING,
    STARTUP_PERMISSIONS,
    PERMISSION_GUIDE,
    MAIN
}

@Composable
private fun NawvApp(
    viewModel: MainViewModel = viewModel(),
    pendingPayload: IncomingSharePayload? = null,
    onConsumePayload: () -> Unit = {}
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val activeHomeTab by viewModel.activeHomeTab.collectAsStateWithLifecycle()
    val byoApkState by viewModel.byoApk.uiState.collectAsStateWithLifecycle()
    val explorerState by viewModel.localExplorer.uiState.collectAsStateWithLifecycle()
    val remoteDownloadState by viewModel.remoteDownloadState.collectAsStateWithLifecycle()
    val importTaskState by viewModel.importTaskState.collectAsStateWithLifecycle()
    val artifactPickerState by viewModel.artifactPickerState.collectAsStateWithLifecycle()
    val zipApkPickerState by viewModel.zipApkPickerState.collectAsStateWithLifecycle()
    val prefilledImportUrl by viewModel.prefilledImportUrl.collectAsStateWithLifecycle()
    val gitHubImportState by viewModel.gitHubImportState.collectAsStateWithLifecycle()
    val pendingRedownload by viewModel.pendingRedownload.collectAsStateWithLifecycle()
    val keyBackupState by viewModel.keyBackup.uiState.collectAsStateWithLifecycle()
    val gitHubPatState by viewModel.gitHubPat.uiState.collectAsStateWithLifecycle()
    var startupPermissionsDismissed by rememberSaveable { mutableStateOf(false) }
    var needsStartupOnboarding by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val context = LocalContext.current

    val openGitHubRepo: () -> Unit = {
        viewModel.openExternalHttpsUrl(NawvConfig.GITHUB_REPO_URL)
    }

    val openInstallPermissionSettings: () -> Unit = {
        val opened = runCatching {
            context.startActivity(viewModel.unknownSourcesIntent())
        }.isSuccess
        if (!opened) {
            runCatching {
                context.startActivity(viewModel.fallbackAppDetailsIntent())
            }.onFailure {
                viewModel.showToast("Open Android Settings → Apps → nawv → Install unknown apps")
            }
        }
    }

    val requestAllFilesAccess: () -> Unit = {
        val opened = runCatching {
            context.startActivity(viewModel.localExplorer.storageAccessSettingsIntent())
        }.isSuccess
        if (!opened) {
            runCatching { context.startActivity(viewModel.localExplorer.fallbackAllFilesIntent()) }
                .onFailure { viewModel.showToast("Open Android Settings → Special app access → All files access") }
        }
    }

    LaunchedEffect(viewModel, context) {
        var activeToast: Toast? = null
        viewModel.toastEvents.collect { message ->
            activeToast?.cancel()
            activeToast = Toast.makeText(context, message, Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    LaunchedEffect(uiState.settingsLoaded) {
        if (uiState.settingsLoaded && needsStartupOnboarding == null) {
            val missingNotifications = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !gitHubPatState.hasNotificationPermission
            needsStartupOnboarding = !explorerState.hasStorageAccess ||
                !uiState.canInstallUnknownApps ||
                missingNotifications
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissionState()
        viewModel.localExplorer.onPermissionCheckResume()
    }

    LaunchedEffect(Unit) {
        viewModel.initializeDebugSeeds(BuildConfig.DEBUG)
    }

    LaunchedEffect(pendingPayload, uiState.settingsLoaded) {
        val payload = pendingPayload ?: return@LaunchedEffect
        if (!uiState.settingsLoaded) return@LaunchedEffect
        onConsumePayload()
        startupPermissionsDismissed = true
        when (payload) {
            is IncomingSharePayload.NawvDeepLink -> {
                viewModel.handleNawvUrl(payload.uri.toString())
            }
            is IncomingSharePayload.RepoUpdateInstall -> {
                viewModel.selectHomeTab(NawvHomeTab.IMPORT)
                viewModel.addAndDownloadGitHubRepo(payload.owner, payload.repo)
            }
            is IncomingSharePayload.ApkViewUri -> {
                viewModel.byoApk.loadApkFromUri(payload.uri, deleteSourceAfterSign = false)
            }
            is IncomingSharePayload.SharedStreamUri -> {
                viewModel.handleSharedFileUri(payload.uri)
            }
            is IncomingSharePayload.SharedText -> {
                viewModel.handleSharedText(payload.text)
            }
        }
    }

    NawvTheme {
        val gh = LocalGitHubColors.current
        val backdropBrush = remember(gh) {
            Brush.verticalGradient(
                listOf(gh.canvas, gh.canvas, gh.canvasDeep)
            )
        }

        val showStartupPermissions = needsStartupOnboarding == true && !startupPermissionsDismissed
        val rootGate = when {
            !uiState.settingsLoaded || needsStartupOnboarding == null -> RootGate.LOADING
            showStartupPermissions -> RootGate.STARTUP_PERMISSIONS
            uiState.showInstallPermissionGuide -> RootGate.PERMISSION_GUIDE
            else -> RootGate.MAIN
        }

        if ((rootGate == RootGate.STARTUP_PERMISSIONS || rootGate == RootGate.MAIN) && gitHubPatState.isOpen) {
            GitHubPatDrawer(
                state = gitHubPatState,
                settings = settings,
                onUpdateTokenInput = viewModel.gitHubPat::updateTokenInput,
                onVerifyAndSave = { viewModel.gitHubPat.verifyAndSaveToken() },
                onRefreshAccount = viewModel.gitHubPat::refreshConnectedAccount,
                onDisconnect = viewModel.gitHubPat::disconnectToken,
                onNotificationPermissionResult = viewModel.gitHubPat::refreshNotificationStatus,
                onNotify = viewModel::showToast,
                onDismiss = viewModel.gitHubPat::dismissDrawer
            )
        }

        if (rootGate == RootGate.MAIN) {
            artifactPickerState?.let { picker ->
                GitHubArtifactPickerSheet(
                    state = picker,
                    onSelectArtifact = viewModel::downloadGitHubArtifact,
                    onDismiss = viewModel::dismissArtifactPicker
                )
            }
            zipApkPickerState?.let { picker ->
                ZipApkPickerSheet(
                    state = picker,
                    onSelectEntry = viewModel::selectZipApkEntry,
                    onDismiss = viewModel::dismissZipApkPicker
                )
            }
        }

        if (rootGate == RootGate.MAIN && byoApkState.isOpen) {
            BringYourOwnApkDrawer(
                state = byoApkState,
                keystoreSha256 = uiState.keystoreInfo?.sha256Fingerprint.orEmpty(),
                onPickApk = { uri -> viewModel.byoApk.loadApkFromUri(uri, deleteSourceAfterSign = false) },
                onPickCustomIcon = viewModel.byoApk::loadCustomIconFromUri,
                onClearCustomIcon = viewModel.byoApk::clearCustomIcon,
                onUpdateAppName = viewModel.byoApk::updateAppName,
                onUpdateApplicationId = viewModel.byoApk::updateApplicationId,
                onUpdateVersionName = viewModel.byoApk::updateVersionName,
                onUpdateVersionCode = viewModel.byoApk::updateVersionCode,
                onToggleResignLocally = viewModel.byoApk::setResignLocally,
                onClearApk = viewModel.byoApk::clearSelection,
                onInstall = viewModel.byoApk::patchSignAndInstall,
                onOpenInstalled = viewModel.byoApk::openInstalledApp,
                onDismiss = viewModel.byoApk::dismissDrawer
            )
        }

        if (rootGate == RootGate.MAIN && keyBackupState.activeDrawer == ActiveSigningDrawer.SECRETS) {
            SecretsDrawer(
                state = keyBackupState,
                keystoreInfo = uiState.keystoreInfo,
                keyProtectionStatus = uiState.keyProtectionStatus,
                onSelectTab = viewModel.keyBackup::selectSecretsTab,
                onUpdateExportStorePass = viewModel.keyBackup::updateExportDraftStorePassword,
                onUpdateExportKeyAlias = viewModel.keyBackup::updateExportDraftKeyAlias,
                onUpdateExportKeyPass = viewModel.keyBackup::updateExportDraftKeyPassword,
                onRegenerateExportStorePass = viewModel.keyBackup::regenerateExportStorePassword,
                onRegenerateExportKeyPass = viewModel.keyBackup::regenerateExportKeyPassword,
                onSyncExportPasswords = viewModel.keyBackup::syncExportPasswordsToStore,
                onOpenImportEnv = viewModel.keyBackup::openImportEnvUri,
                onUpdateImportBase64 = viewModel.keyBackup::updateImportKeystoreBase64,
                onUpdateImportStorePass = viewModel.keyBackup::updateImportStorePassword,
                onUpdateImportKeyAlias = viewModel.keyBackup::updateImportKeyAlias,
                onUpdateImportKeyPass = viewModel.keyBackup::updateImportKeyPassword,
                onPasteEnv = viewModel.keyBackup::pasteEnvIntoImport,
                onApplyImport = viewModel.keyBackup::applyImportedSecrets,
                onNotify = viewModel::showToast,
                onDismiss = viewModel.keyBackup::dismissDrawer
            )
        }

        if (rootGate == RootGate.MAIN && keyBackupState.activeDrawer == ActiveSigningDrawer.BACKUP) {
            KeystoreBackupDrawer(
                state = keyBackupState,
                keystoreInfo = uiState.keystoreInfo,
                keyProtectionStatus = uiState.keyProtectionStatus,
                isRotatingKey = uiState.isRotatingKey,
                hasStorageAccess = explorerState.hasStorageAccess,
                onSelectTab = viewModel.keyBackup::selectBackupTab,
                onExportZip = { password, confirmPassword, destinationUri ->
                    viewModel.keyBackup.exportZipBackup(
                        password = password,
                        confirmPassword = confirmPassword,
                        destinationUri = destinationUri
                    )
                },
                onOpenImportZip = viewModel.keyBackup::openImportZipUri,
                onUnlockLockedZip = viewModel.keyBackup::unlockLockedZip,
                onClearLockedZip = viewModel.keyBackup::clearLockedZip,
                onRestoreDetectedBackup = { detected ->
                    viewModel.keyBackup.openRestoreBackupDialog(detected)
                },
                onDeleteDetectedBackup = viewModel.keyBackup::deleteDetectedBackup,
                onApplyRestorePreview = viewModel.keyBackup::applyRestorePreview,
                onClearRestorePreview = viewModel.keyBackup::clearRestorePreview,
                onRotateKey = viewModel::rotateSigningKey,
                onDismiss = viewModel.keyBackup::dismissDrawer
            )
        }

        if (rootGate == RootGate.MAIN) {
            when (keyBackupState.dialogMode) {
                KeyBackupDialogMode.RESTORE_BACKUP -> {
                    val target = keyBackupState.pendingRestoreTarget ?: keyBackupState.detectedBackup
                    if (target != null) {
                        RestoreKeyBackupDialog(
                            target = target,
                            isBusy = keyBackupState.isBusy,
                            errorMessage = keyBackupState.errorMessage,
                            onRestore = viewModel.keyBackup::restoreEncryptedBackup,
                            onDismiss = viewModel.keyBackup::dismissDialog
                        )
                    }
                }
                KeyBackupDialogMode.NONE -> Unit
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(backdropBrush)
        ) {
            val useSideRail = maxWidth >= 840.dp
            val showNavChrome = rootGate == RootGate.LOADING || rootGate == RootGate.MAIN
            val navActiveTab: NawvHomeTab? = if (rootGate == RootGate.MAIN) activeHomeTab else null

            Row(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = useSideRail && showNavChrome,
                    enter = fadeIn(tween(200, easing = FastOutSlowInEasing)),
                    exit = fadeOut(tween(180, easing = FastOutSlowInEasing))
                ) {
                    NawvAdaptiveNavRail(
                        activeTab = navActiveTab,
                        onSelectTab = viewModel::selectHomeTab
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    AnimatedContent(
                        targetState = rootGate,
                        transitionSpec = {
                            if (targetState == RootGate.MAIN && initialState == RootGate.LOADING) {
                                val enter = fadeIn(tween(320, easing = FastOutSlowInEasing)) +
                                    slideInVertically(
                                        animationSpec = tween(360, easing = FastOutSlowInEasing),
                                        initialOffsetY = { (it * 0.035f).toInt() }
                                    ) +
                                    scaleIn(
                                        animationSpec = tween(360, easing = FastOutSlowInEasing),
                                        initialScale = 0.985f
                                    )
                                val exit = fadeOut(tween(120, easing = FastOutSlowInEasing))
                                enter togetherWith exit
                            } else {
                                val enter = fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                    scaleIn(
                                        tween(260, easing = FastOutSlowInEasing),
                                        initialScale = 0.97f
                                    )
                                val exit = fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                    scaleOut(
                                        tween(180, easing = FastOutSlowInEasing),
                                        targetScale = 0.97f
                                    )
                                enter togetherWith exit
                            }
                        },
                        label = "root_gate_transition",
                        modifier = Modifier.fillMaxSize()
                    ) { gate ->
                        when (gate) {
                            RootGate.LOADING -> Box(modifier = Modifier.fillMaxSize())
                            RootGate.STARTUP_PERMISSIONS -> StartupPermissionsScreen(
                                hasStorageAccess = explorerState.hasStorageAccess,
                                canInstallUnknownApps = uiState.canInstallUnknownApps,
                                hasNotificationPermission = gitHubPatState.hasNotificationPermission,
                                gitHubPatConnected = settings.gitHubPatConnected,
                                gitHubUsername = settings.gitHubUsername,
                                onRequestAllFilesAccess = requestAllFilesAccess,
                                onLegacyStoragePermissionResult = viewModel.localExplorer::onLegacyPermissionsResult,
                                onRequestInstallPermission = openInstallPermissionSettings,
                                onNotificationPermissionResult = viewModel.gitHubPat::refreshNotificationStatus,
                                onConnectGitHub = viewModel.gitHubPat::openDrawer,
                                onContinue = { startupPermissionsDismissed = true },
                                appIcon = {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(colorResource(id = R.color.nawv_icon_background)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_launcher_foreground_art),
                                            contentDescription = stringResource(id = R.string.app_name),
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            )
                            RootGate.PERMISSION_GUIDE -> InstallPermissionGuideScreen(
                                pendingAppName = null,
                                openedSettings = uiState.installPermissionOpenedSettings,
                                stillOffHint = uiState.installPermissionStillOffHint,
                                onOpenSettings = {
                                    viewModel.markInstallPermissionSettingsOpened()
                                    openInstallPermissionSettings()
                                },
                                onCheckAgain = {
                                    viewModel.refreshPermissionState(fromManualCheck = true)
                                },
                                onDismiss = viewModel::dismissInstallPermissionGuide
                            )
                            RootGate.MAIN -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .widthIn(max = 920.dp)
                                            .fillMaxSize()
                                            .statusBarsPadding()
                                    ) {
                                        val bannerBackup = keyBackupState.detectedBackup
                                        AnimatedVisibility(
                                            visible = bannerBackup != null &&
                                                !keyBackupState.restoreBannerDismissed &&
                                                !byoApkState.isOpen &&
                                                !keyBackupState.isDrawerOpen &&
                                                keyBackupState.dialogMode == KeyBackupDialogMode.NONE &&
                                                activeHomeTab != NawvHomeTab.SETTINGS
                                        ) {
                                            if (bannerBackup != null) {
                                                DetectedKeyBackupCard(
                                                    backup = bannerBackup,
                                                    onRestoreClick = { viewModel.keyBackup.openRestoreBackupDialog(bannerBackup) },
                                                    onDeleteClick = viewModel.keyBackup::deleteDetectedBackup,
                                                    onDismissClick = viewModel.keyBackup::dismissRestoreBanner,
                                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                                )
                                            }
                                        }

                                        WarmTabHost(
                                            activeTab = activeHomeTab,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth()
                                        ) { tab, isActive ->
                                            when (tab) {
                                                NawvHomeTab.EXPLORE -> ExploreScreen(
                                                    state = explorerState,
                                                    onSelectFolder = viewModel.localExplorer::selectFolder,
                                                    onRequestAllFilesAccess = requestAllFilesAccess,
                                                    onLegacyStoragePermissionResult = viewModel.localExplorer::onLegacyPermissionsResult,
                                                    onExtraFolderGranted = viewModel.localExplorer::onExtraFolderGranted,
                                                    onRemoveExtraFolder = viewModel.localExplorer::removeExtraFolder,
                                                    onSetFilter = viewModel.localExplorer::setFileFilter,
                                                    onSearchQueryChange = viewModel.localExplorer::updateSearchQuery,
                                                    onRefresh = viewModel.localExplorer::refresh,
                                                    onUnzipEntry = viewModel.localExplorer::unzipEntry,
                                                    onOpenApkForSigning = { uri ->
                                                        viewModel.byoApk.loadApkFromUri(uri, deleteSourceAfterSign = true)
                                                    },
                                                    onInstallLocalApkDirectly = viewModel.localExplorer::installLocalApkDirectly,
                                                    onOpenInstalledPackage = viewModel.localExplorer::openInstalledPackage,
                                                    onDeleteInstalledApk = viewModel.localExplorer::deleteInstalledApk,
                                                    onDeleteAllInstalledApks = viewModel.localExplorer::deleteInstalledApks,
                                                    onNotify = viewModel::showToast
                                                )
                                                NawvHomeTab.IMPORT -> {
                                                    LaunchedEffect(isActive) {
                                                        if (isActive) {
                                                            viewModel.onImportScreenOpened()
                                                        }
                                                    }
                                                    ImportScreen(
                                                        isExtractingZip = explorerState.isImportingZip,
                                                        remoteDownload = remoteDownloadState,
                                                        importTask = importTaskState,
                                                        prefilledUrl = prefilledImportUrl,
                                                        savedGitHubRepos = settings.savedGitHubRepos,
                                                        gitHubImportState = gitHubImportState,
                                                        gitHubPatConnected = settings.gitHubPatConnected,
                                                        gitHubUsername = settings.gitHubUsername,
                                                        gitHubRateLimitRemaining = settings.gitHubRateLimitRemaining,
                                                        gitHubRateLimitLimit = settings.gitHubRateLimitLimit,
                                                        exploreEntries = explorerState.entries,
                                                        downloadedFiles = settings.downloadedFiles,
                                                        pendingRedownload = pendingRedownload,
                                                        onConfirmRedownload = viewModel::confirmPendingRedownload,
                                                        onOpenExistingDownload = viewModel::openExistingPendingDownload,
                                                        onDismissRedownload = viewModel::dismissPendingRedownload,
                                                        onConsumePrefilledUrl = viewModel::consumePrefilledImportUrl,
                                                        onPickLocalApk = { uri ->
                                                            viewModel.byoApk.loadApkFromUri(uri, deleteSourceAfterSign = false, openDrawer = true)
                                                        },
                                                        onImportZipFile = { zipFile, onError ->
                                                            viewModel.localExplorer.importZipFromFile(
                                                                zipFile = zipFile,
                                                                onError = onError,
                                                                onSuccess = {
                                                                    viewModel.selectHomeTab(NawvHomeTab.EXPLORE)
                                                                }
                                                            )
                                                        },
                                                        onDownloadRemoteUrl = { url, onError ->
                                                            viewModel.downloadFromUrl(rawUrl = url, onError = onError)
                                                        },
                                                        onOpenNawvUrl = viewModel::handleNawvUrl,
                                                        onAddAndDownloadGitHubRepo = viewModel::addAndDownloadGitHubRepo,
                                                        onFetchGitHubActions = { target, onError ->
                                                            viewModel.fetchAndDownloadGitHubArtifacts(target = target, onError = onError)
                                                        },
                                                        onDownloadLatestGitHubRepo = { repo ->
                                                            viewModel.refreshAndDownloadGitHubRepo(repo, showPickerOnly = false)
                                                        },
                                                        onOpenDownloadedGitHubRepo = viewModel::openDownloadedGitHubRepo,
                                                        onPickGitHubAssets = { repo ->
                                                            viewModel.refreshAndDownloadGitHubRepo(repo, showPickerOnly = true)
                                                        },
                                                        onOpenGitHubArtifacts = viewModel::openArtifactsForRepo,
                                                        onCheckGitHubRepo = viewModel::checkSingleGitHubRepo,
                                                        onCheckAllGitHubRepos = { viewModel.checkAllTrackedReposNow(silent = false) },
                                                        onRemoveGitHubRepo = viewModel::removeSavedGitHubRepo,
                                                        onSelectGitHubAsset = viewModel::downloadGitHubAsset,
                                                        onDismissGitHubAssetPicker = viewModel::dismissGitHubAssetPicker,
                                                        onClearGitHubError = viewModel::clearGitHubImportError,
                                                        onCancelRemoteDownload = viewModel::cancelRemoteDownload,
                                                        onInstallReadyTask = viewModel::installReadyImportTask,
                                                        onPatchApkPath = viewModel::openPatchDrawerForPath,
                                                        onDismissImportTask = viewModel::dismissImportTask,
                                                        onOpenGitHubPatDrawer = viewModel.gitHubPat::openDrawer,
                                                        onNotify = viewModel::showToast
                                                    )
                                                }
                                                NawvHomeTab.SETTINGS -> InstallerSettingsScreen(
                                                    settings = settings,
                                                    keystoreInfo = uiState.keystoreInfo,
                                                    keyProtectionStatus = uiState.keyProtectionStatus,
                                                    canInstallUnknownApps = uiState.canInstallUnknownApps,
                                                    hasNotificationPermission = gitHubPatState.hasNotificationPermission,
                                                    hasDetectedBackup = keyBackupState.detectedBackup != null,
                                                    explorerState = explorerState,
                                                    onToggleAutoSign = viewModel::setAutoSignUnsigned,
                                                    onOpenSecretsDrawer = {
                                                        viewModel.keyBackup.openSecretsDrawer(SecretsDrawerTab.EXPORT)
                                                    },
                                                    onOpenBackupDrawer = {
                                                        viewModel.keyBackup.openBackupDrawer(KeystoreBackupTab.BACKUP)
                                                    },
                                                    onOpenGitHubPatDrawer = viewModel.gitHubPat::openDrawer,
                                                    onNotificationPermissionResult = viewModel.gitHubPat::refreshNotificationStatus,
                                                    onOpenGitHub = openGitHubRepo,
                                                    onSetupInstallPermission = openInstallPermissionSettings,
                                                    onRequestAllFilesAccess = requestAllFilesAccess,
                                                    onLegacyStoragePermissionResult = viewModel.localExplorer::onLegacyPermissionsResult,
                                                    onExtraFolderGranted = viewModel.localExplorer::onExtraFolderGranted,
                                                    onRemoveExtraFolder = viewModel.localExplorer::removeExtraFolder,
                                                    onNotify = viewModel::showToast
                                                )
                                                NawvHomeTab.INSTALLED -> InstalledScreen(
                                                    onLoadPackages = viewModel::listPackages,
                                                    onExecutePackageAction = { action, onDone ->
                                                        viewModel.executePackageAction(action) { onDone() }
                                                    },
                                                    onOpenByoApk = viewModel.byoApk::openDrawer,
                                                    onOpenSigningKeys = {
                                                        viewModel.selectHomeTab(NawvHomeTab.SETTINGS)
                                                    },
                                                    onNotify = viewModel::showToast,
                                                    managedOnly = true,
                                                    showHeaderSettingsIcon = false,
                                                    onExploreClick = { viewModel.selectHomeTab(NawvHomeTab.EXPLORE) },
                                                    onImportClick = { viewModel.selectHomeTab(NawvHomeTab.IMPORT) },
                                                    isActive = isActive
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = !useSideRail && showNavChrome,
                enter = fadeIn(tween(180, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(180, easing = FastOutSlowInEasing)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                FloatingIslandBottomBar(
                    activeTab = navActiveTab,
                    onSelectTab = viewModel::selectHomeTab
                )
            }
        }
    }
}
