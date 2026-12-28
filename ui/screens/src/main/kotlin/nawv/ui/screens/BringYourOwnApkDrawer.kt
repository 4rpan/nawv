package nawv.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.ui.ByoApkUiState
import nawv.ui.components.GitHubCard
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BringYourOwnApkDrawer(
    state: ByoApkUiState,
    keystoreSha256: String,
    hasKeyBackup: Boolean,
    hasStorageAccess: Boolean,
    onPickApk: (android.net.Uri) -> Unit,
    onPickCustomIcon: (android.net.Uri) -> Unit,
    onClearCustomIcon: () -> Unit,
    onUpdateAppName: (String) -> Unit,
    onUpdateApplicationId: (String) -> Unit,
    onUpdateVersionName: (String) -> Unit,
    onUpdateVersionCode: (String) -> Unit,
    onToggleResignLocally: (Boolean) -> Unit,
    onClearApk: () -> Unit,
    onInstall: () -> Unit,
    onOpenInstalled: () -> Unit = {},
    onBackupKey: () -> Unit = {},
    onExportSelfApkToShared: () -> Unit = {},
    onExportSelfApkToUri: (android.net.Uri, String) -> Unit = { _, _ -> },
    onUninstallSelf: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val apkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPickApk(uri)
    }

    val iconPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onPickCustomIcon(uri)
    }

    val suggestedSelfExportName = remember(state.editedVersionName, state.originalVersionName) {
        val v = state.editedVersionName.ifBlank { state.originalVersionName }
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
        "nawv_reinstall_v$v.apk"
    }

    val selfApkExportPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { uri ->
        if (uri != null) {
            onExportSelfApkToUri(uri, suggestedSelfExportName)
        }
    }

    val iconBytes = state.customIconPngBytes ?: state.originalIconPngBytes
    val previewBitmap = remember(iconBytes) {
        iconBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = gh.surfaceCard,
        contentColor = gh.inkPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = Modifier.testTag("byo_apk_drawer")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (state.hasApk && state.isOriginallySigned && !state.shouldResign) {
                                "Signed APK"
                            } else {
                                "Sign & Install"
                            },
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.3).sp
                            ),
                            color = gh.inkPrimary
                        )
                        if (state.hasEdits) {
                            GitHubPillBadge(
                                text = "Modified",
                                textColor = gh.warning,
                                containerColor = gh.warningTint
                            )
                        } else if (state.hasApk && state.isAlreadyInstalled) {
                            GitHubPillBadge(
                                text = "Installed",
                                textColor = gh.successFg,
                                containerColor = gh.successTint,
                                borderColor = gh.successFg.copy(alpha = 0.4f)
                            )
                        }
                    }
                    Text(
                        text = when {
                            state.hasApk && state.isAlreadyInstalled && !state.isUpdateAvailable ->
                                "Installed v${state.installedVersionName} · Ready to open"
                            state.hasApk && state.isUpdateAvailable ->
                                "Update available (v${state.installedVersionName} → v${state.editedVersionName})"
                            state.hasApk && state.isOriginallySigned && !state.shouldResign ->
                                "Already signed · ready to install directly"
                            else -> "V3 signing · saves to Cache & installs"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    enabled = !state.isInstalling,
                    modifier = Modifier.testTag("byo_drawer_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close",
                        tint = gh.inkSecondary
                    )
                }
            }

            ByoSectionLabel("APK Source")

            // Pick APK Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = gh.accentTint,
                border = BorderStroke(1.dp, gh.accent.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !state.isInstalling && !state.isInspecting) {
                        apkPicker.launch(
                            arrayOf(
                                "application/vnd.android.package-archive",
                                "application/octet-stream"
                            )
                        )
                    }
                    .testTag("byo_pick_apk_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(gh.accent),
                        contentAlignment = Alignment.Center
                    ) {
                        if (state.isInspecting) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = Color.Black,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.UploadFile,
                                contentDescription = "Pick local APK",
                                tint = Color.Black,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.hasApk) state.apkDisplayName else "Choose local .apk file",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = gh.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (state.hasApk) {
                                "${formatBytes(state.apkSizeBytes)} · ${if (state.isOriginallySigned) "Signed" else "Unsigned"} · Tap to replace"
                            } else {
                                "Uses Android document picker (no storage permission)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.inkSecondary
                        )
                    }
                    if (state.hasApk && !state.isInstalling) {
                        IconButton(
                            onClick = onClearApk,
                            modifier = Modifier.testTag("byo_clear_apk_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Clear selected APK",
                                tint = gh.link,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            if (state.hasApk) {
                ByoSectionLabel("Live Preview & Icon")

                // Live Preview & Icon Editor Card
                GitHubCard(cornerRadius = 16.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = gh.surfaceSubtle,
                            border = BorderStroke(0.75.dp, gh.border),
                            shadowElevation = if (gh.isDark) 4.dp else 2.dp,
                            modifier = Modifier.size(64.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (previewBitmap != null) {
                                    Image(
                                        bitmap = previewBitmap,
                                        contentDescription = "App icon preview",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.Android,
                                        contentDescription = "Default icon",
                                        tint = gh.link,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = state.editedAppName.ifBlank { state.originalAppName.ifBlank { "Unnamed App" } },
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = gh.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.editedApplicationId.ifBlank { state.originalPackageName },
                                style = MonoDetailStyle.copy(fontSize = 11.sp),
                                color = gh.link,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "v${state.editedVersionName.ifBlank { state.originalVersionName }} (${state.editedVersionCode.ifBlank { state.originalVersionCode.toString() }})" +
                                    if (state.customIconPngBytes != null) " · Custom icon" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = gh.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GitHubSecondaryButton(
                            text = if (state.customIconPngBytes != null) "Change Icon" else "Edit Icon",
                            icon = Icons.Filled.Image,
                            enabled = !state.isInstalling,
                            onClick = {
                                iconPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.weight(1f),
                            testTag = "byo_pick_icon_button"
                        )
                        if (state.customIconPngBytes != null) {
                            GitHubSecondaryButton(
                                text = "Reset",
                                enabled = !state.isInstalling,
                                onClick = onClearCustomIcon,
                                testTag = "byo_reset_icon_button"
                            )
                        }
                    }
                }

                ByoSectionLabel("Identity")

                // Metadata Editor
                OutlinedTextField(
                    value = state.editedAppName,
                    onValueChange = onUpdateAppName,
                    label = { Text("App Name") },
                    singleLine = true,
                    enabled = !state.isInstalling,
                    colors = gitHubInputColors(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("byo_app_name_input")
                )

                OutlinedTextField(
                    value = state.editedApplicationId,
                    onValueChange = onUpdateApplicationId,
                    label = { Text("Application ID (Package Name)") },
                    supportingText = {
                        Text(
                            text = if (!state.isPackageIdValid) {
                                "Use dot-separated format, e.g. com.company.app"
                            } else {
                                "Original: ${state.originalPackageName}"
                            },
                            color = if (!state.isPackageIdValid) gh.danger else gh.inkMuted
                        )
                    },
                    isError = !state.isPackageIdValid,
                    singleLine = true,
                    enabled = !state.isInstalling,
                    textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                    colors = gitHubInputColors(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("byo_app_id_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = state.editedVersionName,
                        onValueChange = onUpdateVersionName,
                        label = { Text("Version Name") },
                        singleLine = true,
                        enabled = !state.isInstalling,
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).testTag("byo_version_name_input")
                    )
                    OutlinedTextField(
                        value = state.editedVersionCode,
                        onValueChange = onUpdateVersionCode,
                        label = { Text("Version Code") },
                        singleLine = true,
                        enabled = !state.isInstalling,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).testTag("byo_version_code_input")
                    )
                }

                ByoSectionLabel("Local Signing")

                // Local Signing Option
                GitHubCard(cornerRadius = 14.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Re-sign locally (V3 only)",
                                style = MaterialTheme.typography.labelLarge,
                                color = gh.inkPrimary
                            )
                            Text(
                                text = if (keystoreSha256.isNotBlank()) {
                                    "Key: ${keystoreSha256.take(18)}…"
                                } else {
                                    "Signs with your on-device keystore"
                                },
                                style = MonoDetailStyle.copy(fontSize = 11.sp),
                                color = gh.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = state.shouldResign,
                            enabled = !state.isInstalling && !state.hasEdits && state.isOriginallySigned,
                            onCheckedChange = onToggleResignLocally,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = gh.accent,
                                uncheckedThumbColor = gh.inkSecondary,
                                uncheckedTrackColor = gh.surfaceSubtle,
                                uncheckedBorderColor = gh.border
                            ),
                            modifier = Modifier.testTag("byo_resign_switch")
                        )
                    }
                    if (!state.isOriginallySigned) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Unsigned APK — V3 local signing is required before installing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.warning
                        )
                    } else if (!state.shouldResign) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "APK is already signed — will install without re-signing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.successFg
                        )
                    } else if (state.deleteSourceAfterSign) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Saves V3-signed APK to Cache & deletes unsigned source.",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.inkMuted
                        )
                    }
                    if (state.apkSha256.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        HorizontalDivider(thickness = 0.5.dp, color = gh.border)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GitHubPillBadge(
                                text = "SHA-256 ${state.apkSha256.take(10)}…",
                                textColor = gh.inkSecondary,
                                containerColor = gh.surfaceSubtle,
                                borderColor = gh.border
                            )
                            GitHubPillBadge(
                                text = if (state.isOriginallySigned) "Signed" else "Unsigned",
                                textColor = if (state.isOriginallySigned) gh.successFg else gh.warning,
                                containerColor = if (state.isOriginallySigned) gh.successTint else gh.warningTint,
                                borderColor = (if (state.isOriginallySigned) gh.successFg else gh.warning).copy(alpha = 0.4f)
                            )
                            if (state.hasEdits) {
                                GitHubPillBadge(
                                    text = "Modified",
                                    textColor = gh.warning,
                                    containerColor = gh.warningTint
                                )
                            }
                        }
                    }
                }
            }

            // Self-reinstall assistant when installing a mismatched nawv APK
            AnimatedVisibility(visible = state.hasApk && state.needsSelfReinstallFlow) {
                SelfReinstallAssistantCard(
                    hasBackup = hasKeyBackup,
                    isExporting = state.isExportingReinstallApk,
                    exportedApkPath = state.exportedReinstallApkPath,
                    onBackupKey = onBackupKey,
                    onExportSignedApk = {
                        if (hasStorageAccess) {
                            onExportSelfApkToShared()
                        } else {
                            selfApkExportPicker.launch(suggestedSelfExportName)
                        }
                    },
                    onUninstallSelf = onUninstallSelf
                )
            }

            // Status / Error banners
            AnimatedVisibility(visible = !state.statusMessage.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    if (state.isInstalling || state.isInspecting) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = gh.accent,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = gh.successFg,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = state.statusMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                }
            }

            state.lastPatchNote?.let { note ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.successTint,
                    border = BorderStroke(0.75.dp, gh.successFg.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = note,
                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                        color = gh.successFg,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.dangerTint,
                    border = BorderStroke(0.75.dp, gh.danger.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = "Error",
                            tint = gh.danger,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.danger
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val canOpenInstalled = state.hasApk && state.isAlreadyInstalled && state.isLaunchable && !state.hasEdits
            val installActionEnabled = state.hasApk && state.isPackageIdValid && !state.isInstalling && !state.isInspecting
            val installActionLabel = when {
                state.isInstalling && state.hasEdits -> "Patching & Signing…"
                state.isInstalling && state.shouldResign -> "Signing & Installing…"
                state.isInstalling -> "Installing…"
                state.hasEdits -> "Patch, Sign & Install"
                state.isUpdateAvailable && state.shouldResign -> "Sign & Update"
                state.isUpdateAvailable -> "Update"
                state.isAlreadyInstalled && state.shouldResign -> "Sign & Reinstall"
                state.isAlreadyInstalled -> "Reinstall"
                state.shouldResign -> "Sign & Install"
                else -> "Install"
            }
            val installActionIcon = if (state.isUpdateAvailable) {
                Icons.Filled.SystemUpdate
            } else {
                Icons.Filled.InstallMobile
            }

            if (canOpenInstalled && !state.isUpdateAvailable) {
                // Already installed (same or newer version): primary action is Open
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GitHubSecondaryButton(
                        text = installActionLabel,
                        enabled = installActionEnabled,
                        onClick = onInstall,
                        modifier = Modifier.weight(0.48f),
                        testTag = "byo_install_button"
                    )
                    GitHubPrimaryButton(
                        text = "Open",
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        enabled = !state.isInstalling && !state.isInspecting,
                        containerColor = gh.success,
                        onClick = onOpenInstalled,
                        modifier = Modifier.weight(0.52f),
                        testTag = "byo_open_button"
                    )
                }
            } else if (canOpenInstalled && state.isUpdateAvailable) {
                // Installed with older version: primary is Update, secondary is Open
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GitHubSecondaryButton(
                        text = "Open",
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        enabled = !state.isInstalling && !state.isInspecting,
                        onClick = onOpenInstalled,
                        modifier = Modifier.weight(0.42f),
                        testTag = "byo_open_button"
                    )
                    GitHubPrimaryButton(
                        text = installActionLabel,
                        icon = installActionIcon,
                        enabled = installActionEnabled,
                        containerColor = gh.accent,
                        onClick = onInstall,
                        modifier = Modifier.weight(0.58f),
                        testTag = "byo_install_button"
                    )
                }
            } else {
                GitHubPrimaryButton(
                    text = installActionLabel,
                    icon = installActionIcon,
                    enabled = installActionEnabled,
                    containerColor = gh.accent,
                    onClick = onInstall,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "byo_install_button"
                )
            }
        }
    }
}

@Composable
private fun ByoSectionLabel(text: String) {
    val gh = LocalGitHubColors.current
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp
        ),
        color = gh.inkMuted,
        modifier = Modifier.padding(top = 4.dp, start = 2.dp)
    )
}
