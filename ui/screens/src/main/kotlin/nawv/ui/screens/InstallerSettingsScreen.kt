package nawv.ui.screens

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.local.NawvSettings
import nawv.data.model.NawvConfig
import nawv.signing.KeystoreInfo
import nawv.ui.ExploreFolderKind
import nawv.ui.KeyBackupUiState
import nawv.ui.LocalExplorerUiState
import nawv.ui.components.PermissionStatusPill
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@Composable
fun InstallerSettingsScreen(
    settings: NawvSettings,
    keystoreInfo: KeystoreInfo?,
    isRotatingKey: Boolean,
    canInstallUnknownApps: Boolean,
    explorerState: LocalExplorerUiState,
    keyBackupState: KeyBackupUiState,
    onToggleAutoSign: (Boolean) -> Unit,
    onRotateKey: () -> Unit,
    onOpenCreateBackup: () -> Unit,
    onOpenRestoreBackup: () -> Unit,
    onRestoreBackupFromUri: (Uri) -> Unit,
    onDeleteBackup: () -> Unit,
    onOpenGitHub: () -> Unit,
    onSetupInstallPermission: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onLegacyStoragePermissionResult: (Boolean) -> Unit,
    onExtraFolderGranted: (Uri) -> Unit,
    onRemoveExtraFolder: (String) -> Unit,
    onNotify: (String) -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    var showRotateConfirm by remember { mutableStateOf(false) }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val allGranted = result.values.isNotEmpty() && result.values.all { it }
        onLegacyStoragePermissionResult(allGranted)
    }

    val requestStoragePermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            onRequestAllFilesAccess()
        } else {
            legacyPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    val extraFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onExtraFolderGranted(uri)
    }

    val backupFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onRestoreBackupFromUri(uri)
    }

    if (showRotateConfirm) {
        AlertDialog(
            onDismissRequest = { showRotateConfirm = false },
            containerColor = gh.surfaceCard,
            shape = RoundedCornerShape(14.dp),
            title = {
                Text(
                    text = "Rotate V3 signing key?",
                    style = MaterialTheme.typography.titleLarge,
                    color = gh.inkPrimary
                )
            },
            text = {
                Text(
                    text = "Apps signed with the old key must be uninstalled before updating with the new key.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = gh.inkSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRotateConfirm = false
                        onRotateKey()
                    },
                    modifier = Modifier.testTag("settings_confirm_rotate_key_button")
                ) {
                    Text("Rotate", color = gh.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRotateConfirm = false }) {
                    Text("Cancel", color = gh.inkSecondary)
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .testTag("installer_settings_screen"),
        contentPadding = PaddingValues(bottom = 108.dp)
    ) {
        // Minimal flat header
        item(key = "settings_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp
                    ),
                    color = gh.inkPrimary
                )
                Text(
                    text = "V3 signing key, permissions & folders",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkMuted
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
        }

        // Section: Signing Key (V3 only)
        item(key = "settings_signing_header") {
            SettingsSectionLabel("SIGNING KEY · V3 ONLY")
        }

        item(key = "settings_fingerprint_row") {
            val fingerprint = keystoreInfo?.sha256Fingerprint.orEmpty().ifBlank { "Generating key…" }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = keystoreInfo?.algorithm ?: "RSA 2048 · APK Sig v3",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = fingerprint,
                        style = MonoDetailStyle.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = gh.inkMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = {
                        if (keystoreInfo != null) {
                            copyTextToClipboard(context, "nawv V3 key", keystoreInfo.sha256Fingerprint)
                            onNotify("Fingerprint copied")
                        }
                    },
                    modifier = Modifier.testTag("settings_copy_fingerprint_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "Copy fingerprint",
                        tint = gh.inkSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border, modifier = Modifier.padding(horizontal = 16.dp))
        }

        item(key = "settings_auto_sign_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "Auto-sign unsigned APKs",
                        fontSize = 15.sp,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "APK Signature Scheme v3 only",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
                Switch(
                    checked = settings.autoSignUnsigned,
                    onCheckedChange = onToggleAutoSign,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = gh.accent,
                        uncheckedThumbColor = gh.inkSecondary,
                        uncheckedTrackColor = gh.surfaceSubtle,
                        uncheckedBorderColor = gh.border
                    ),
                    modifier = Modifier.testTag("settings_auto_sign_switch")
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border, modifier = Modifier.padding(horizontal = 16.dp))
        }

        keyBackupState.detectedBackup?.let { detected ->
            item(key = "settings_detected_backup_card") {
                DetectedKeyBackupCard(
                    backup = detected,
                    onRestoreClick = onOpenRestoreBackup,
                    onDeleteClick = onDeleteBackup,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }

        item(key = "settings_backup_key_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !keyBackupState.isBusy) { onOpenCreateBackup() }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("settings_backup_key_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Back up signing key (PIN)",
                        fontSize = 15.sp,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "Temporary encrypted backup for reinstalling nawv",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border, modifier = Modifier.padding(horizontal = 16.dp))
        }

        item(key = "settings_restore_key_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !keyBackupState.isBusy) {
                        if (keyBackupState.detectedBackup != null) {
                            onOpenRestoreBackup()
                        } else {
                            backupFilePicker.launch(arrayOf("*/*"))
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("settings_restore_key_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Restore signing key",
                        fontSize = 15.sp,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "Decrypts with PIN and auto-deletes the backup file",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border, modifier = Modifier.padding(horizontal = 16.dp))
        }

        item(key = "settings_rotate_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !isRotatingKey) { showRotateConfirm = true }
                    .padding(horizontal = 16.dp, vertical = 15.dp)
                    .testTag("settings_rotate_key_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (isRotatingKey) "Rotating signing key…" else "Rotate signing key",
                    fontSize = 15.sp,
                    color = if (isRotatingKey) gh.inkMuted else gh.danger
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
        }

        // Section: Permissions (ONLY Install unknown apps + File access)
        item(key = "settings_permissions_header") {
            SettingsSectionLabel("PERMISSIONS")
        }

        item(key = "settings_unknown_apps_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSetupInstallPermission() }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("settings_install_permission_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Install unknown apps",
                        fontSize = 15.sp,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "Required to install APKs",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
                PermissionStatusPill(granted = canInstallUnknownApps)
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border, modifier = Modifier.padding(horizontal = 16.dp))
        }

        item(key = "settings_storage_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { requestStoragePermission() }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("settings_grant_storage_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "File access",
                        fontSize = 15.sp,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "Scan Download & manage Nawv folders",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
                PermissionStatusPill(granted = explorerState.hasStorageAccess)
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
        }

        // Section: Folders
        item(key = "settings_folders_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 16.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "FOLDERS",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    color = gh.inkMuted
                )
                IconButton(
                    onClick = { extraFolderPicker.launch(null) },
                    modifier = Modifier.testTag("settings_add_folder_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CreateNewFolder,
                        contentDescription = "Add folder",
                        tint = gh.link,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        val realFolders = explorerState.folders.filter { it.kind != ExploreFolderKind.ALL }
        realFolders.forEachIndexed { idx, folder ->
            item(key = "settings_folder_${folder.id}") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp,
                            end = if (folder.kind == ExploreFolderKind.CUSTOM) 6.dp else 16.dp,
                            top = 12.dp,
                            bottom = 12.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = folder.label,
                            fontSize = 15.sp,
                            color = gh.inkPrimary
                        )
                        Text(
                            text = when (folder.kind) {
                                ExploreFolderKind.ALL -> ""
                                ExploreFolderKind.DOWNLOADS -> "Internal storage/Download"
                                ExploreFolderKind.NAWV -> "Internal storage/Nawv"
                                ExploreFolderKind.CACHE -> explorerState.localCachePathLabel
                                ExploreFolderKind.CUSTOM -> "Custom folder"
                            },
                            style = MonoDetailStyle.copy(fontSize = 11.sp),
                            color = gh.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (folder.kind == ExploreFolderKind.CUSTOM) {
                        IconButton(
                            onClick = { folder.uriString?.let(onRemoveExtraFolder) },
                            modifier = Modifier.testTag("settings_remove_folder_${folder.label.lowercase()}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Remove ${folder.label}",
                                tint = gh.danger,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
                if (idx < realFolders.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = gh.border,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
        }
        item(key = "settings_about_divider") {
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
        }

        // Section: About · Open Source
        item(key = "settings_about_header") {
            SettingsSectionLabel("ABOUT · OPEN SOURCE")
        }

        item(key = "settings_open_source_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenGitHub() }
                    .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)
                    .testTag("settings_github_repo_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Code,
                    contentDescription = null,
                    tint = gh.accentBright,
                    modifier = Modifier.size(20.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Fully open source on GitHub",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = NawvConfig.GITHUB_REPO_DISPLAY,
                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                        color = gh.link,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = {
                        copyTextToClipboard(context, "nawv GitHub", NawvConfig.GITHUB_REPO_URL)
                        onNotify("GitHub URL copied")
                    },
                    modifier = Modifier.testTag("settings_copy_github_url_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "Copy GitHub URL",
                        tint = gh.inkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onOpenGitHub,
                    modifier = Modifier.testTag("settings_open_github_icon_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Open GitHub repository",
                        tint = gh.link,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
        }

        item(key = "settings_bottom_spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    val gh = LocalGitHubColors.current
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = gh.inkMuted,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp)
    )
}
