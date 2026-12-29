package nawv.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.signing.ApkSignManager
import nawv.signing.KeystoreInfo
import nawv.signing.SecretProtectionStatus
import nawv.signing.SigningEnvBackup
import nawv.ui.DetectedKeyBackup
import nawv.ui.KeyBackupUiState
import nawv.ui.KeystoreBackupTab
import nawv.ui.VerifiedRestorePreview
import nawv.ui.components.GitHubCard
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeystoreBackupDrawer(
    state: KeyBackupUiState,
    keystoreInfo: KeystoreInfo?,
    keyProtectionStatus: SecretProtectionStatus,
    isRotatingKey: Boolean,
    hasStorageAccess: Boolean,
    onSelectTab: (KeystoreBackupTab) -> Unit,
    onExportZip: (password: String, confirmPassword: String, destinationUri: Uri?) -> Unit,
    onOpenImportZip: (Uri) -> Unit,
    onUnlockLockedZip: (String) -> Unit,
    onClearLockedZip: () -> Unit,
    onRestoreDetectedBackup: (DetectedKeyBackup) -> Unit,
    onDeleteDetectedBackup: () -> Unit,
    onApplyRestorePreview: () -> Unit,
    onClearRestorePreview: () -> Unit,
    onRotateKey: () -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var exportPassword by remember { mutableStateOf("") }
    var exportConfirm by remember { mutableStateOf("") }
    var showExportPassword by remember { mutableStateOf(false) }
    var zipUnlockPassword by remember { mutableStateOf("") }
    var showZipUnlockPassword by remember { mutableStateOf(false) }
    var showRotateConfirm by remember { mutableStateOf(false) }
    var pendingSavePasswords by remember { mutableStateOf<Pair<String, String>?>(null) }

    val zipSavePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val pws = pendingSavePasswords
        pendingSavePasswords = null
        if (uri != null && pws != null) {
            onExportZip(pws.first, pws.second, uri)
        }
    }

    val zipOpenPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            zipUnlockPassword = ""
            onOpenImportZip(uri)
        }
    }

    if (showRotateConfirm) {
        AlertDialog(
            onDismissRequest = { showRotateConfirm = false },
            containerColor = gh.surfaceCard,
            shape = RoundedCornerShape(16.dp),
            title = {
                Text(
                    text = "Rotate V3 signing key?",
                    style = MaterialTheme.typography.titleLarge,
                    color = gh.inkPrimary
                )
            },
            text = {
                Text(
                    text = "Apps signed with the old key must be uninstalled before updating with the new key. Create a backup first if you want to keep it.",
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = gh.surfaceCard,
        contentColor = gh.inkPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = Modifier.testTag("keystore_backup_drawer")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SigningDrawerHeader(
                title = "Backup & Retrieve",
                keystoreInfo = keystoreInfo,
                keyProtectionStatus = keyProtectionStatus,
                closeEnabled = !state.isBusy,
                closeTestTag = "backup_drawer_close_button",
                onDismiss = onDismiss
            )

            Surface(
                shape = CircleShape,
                color = gh.canvasDeep,
                border = BorderStroke(0.75.dp, gh.border.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    DrawerSegmentButton(
                        label = "Backup",
                        selected = state.backupTab == KeystoreBackupTab.BACKUP,
                        onClick = { onSelectTab(KeystoreBackupTab.BACKUP) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("backup_drawer_tab_backup")
                    )
                    DrawerSegmentButton(
                        label = "Retrieve",
                        selected = state.backupTab == KeystoreBackupTab.RETRIEVE,
                        onClick = { onSelectTab(KeystoreBackupTab.RETRIEVE) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("backup_drawer_tab_retrieve")
                    )
                }
            }

            if (state.backupTab == KeystoreBackupTab.BACKUP) {
                val pwValid = SigningEnvBackup.isValidPassword(exportPassword)
                val pwsMatch = pwValid && exportPassword == exportConfirm

                GitHubCard(cornerRadius = 14.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FolderZip,
                                contentDescription = null,
                                tint = gh.accentBright,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "ENCRYPTED .ZIP ARCHIVE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                                color = gh.inkMuted
                            )
                        }
                        if (hasStorageAccess) {
                            TextButton(
                                enabled = pwsMatch && !state.isBusy,
                                onClick = {
                                    pendingSavePasswords = exportPassword to exportConfirm
                                    zipSavePicker.launch(SigningEnvBackup.ZIP_FILE_NAME)
                                },
                                modifier = Modifier.testTag("signing_export_zip_pick_location")
                            ) {
                                Text(
                                    text = "Save to…",
                                    fontSize = 12.sp,
                                    color = if (pwsMatch && !state.isBusy) gh.link else gh.inkMuted
                                )
                            }
                        }
                    }

                    Text(
                        text = "Locks your signing key in an AES-256 password-protected .zip archive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )

                    Spacer(modifier = Modifier.height(2.dp))

                    OutlinedTextField(
                        value = exportPassword,
                        onValueChange = { exportPassword = it },
                        label = { Text("Archive password (4+ chars)") },
                        singleLine = true,
                        enabled = !state.isBusy,
                        visualTransformation = if (showExportPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        val generated = SigningEnvBackup.generateStrongPassword()
                                        exportPassword = generated
                                        exportConfirm = generated
                                        showExportPassword = true
                                    },
                                    enabled = !state.isBusy,
                                    modifier = Modifier.testTag("signing_export_zip_regen_password_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "Generate random archive password",
                                        tint = gh.accentBright,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(onClick = { showExportPassword = !showExportPassword }) {
                                    Icon(
                                        imageVector = if (showExportPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (showExportPassword) "Hide password" else "Show password",
                                        tint = gh.inkSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("signing_export_zip_password_input")
                    )

                    OutlinedTextField(
                        value = exportConfirm,
                        onValueChange = { exportConfirm = it },
                        label = { Text("Confirm password") },
                        singleLine = true,
                        enabled = !state.isBusy,
                        isError = exportConfirm.isNotEmpty() && exportPassword != exportConfirm,
                        visualTransformation = if (showExportPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("signing_export_zip_confirm_input")
                    )

                    Spacer(modifier = Modifier.height(2.dp))

                    GitHubPrimaryButton(
                        text = when {
                            state.isBusy -> "Saving backup…"
                            hasStorageAccess -> "Save backup .zip"
                            else -> "Choose save location"
                        },
                        icon = Icons.Filled.FolderZip,
                        enabled = pwsMatch && !state.isBusy,
                        containerColor = gh.accent,
                        onClick = {
                            if (hasStorageAccess) {
                                onExportZip(exportPassword, exportConfirm, null)
                            } else {
                                pendingSavePasswords = exportPassword to exportConfirm
                                zipSavePicker.launch(SigningEnvBackup.ZIP_FILE_NAME)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "signing_export_zip_button"
                    )
                }

                DrawerFeedbackBanner(
                    statusMessage = state.statusMessage,
                    errorMessage = state.errorMessage
                )

                HorizontalDivider(thickness = 0.5.dp, color = gh.border)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Rotate signing key",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = gh.inkPrimary
                        )
                        Text(
                            text = "Generates a new V3 certificate",
                            style = MaterialTheme.typography.labelSmall,
                            color = gh.inkMuted
                        )
                    }
                    TextButton(
                        enabled = !isRotatingKey && !state.isBusy,
                        onClick = { showRotateConfirm = true },
                        modifier = Modifier.testTag("settings_rotate_key_button")
                    ) {
                        Text(
                            text = if (isRotatingKey) "Rotating…" else "Rotate",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isRotatingKey || state.isBusy) gh.inkMuted else gh.danger
                        )
                    }
                }
            } else {
                // RETRIEVE TAB
                state.detectedBackup?.let { detected ->
                    DetectedKeyBackupCard(
                        backup = detected,
                        onRestoreClick = { onRestoreDetectedBackup(detected) },
                        onDeleteClick = onDeleteDetectedBackup
                    )
                }

                GitHubSecondaryButton(
                    text = "Choose backup archive (.zip)",
                    icon = Icons.Filled.FolderZip,
                    enabled = !state.isBusy,
                    onClick = {
                        zipOpenPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "signing_import_open_zip_button"
                )

                AnimatedVisibility(visible = !state.lockedZipPath.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = gh.accentTint,
                        border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = gh.accentBright,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = state.lockedZipDisplayName ?: SigningEnvBackup.ZIP_FILE_NAME,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = gh.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            OutlinedTextField(
                                value = zipUnlockPassword,
                                onValueChange = { zipUnlockPassword = it },
                                label = { Text("Archive password") },
                                singleLine = true,
                                enabled = !state.isBusy,
                                visualTransformation = if (showZipUnlockPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                trailingIcon = {
                                    IconButton(onClick = { showZipUnlockPassword = !showZipUnlockPassword }) {
                                        Icon(
                                            imageVector = if (showZipUnlockPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = if (showZipUnlockPassword) "Hide password" else "Show password",
                                            tint = gh.inkSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                },
                                colors = gitHubInputColors(),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("signing_zip_unlock_password_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                GitHubSecondaryButton(
                                    text = "Cancel",
                                    enabled = !state.isBusy,
                                    onClick = {
                                        zipUnlockPassword = ""
                                        onClearLockedZip()
                                    },
                                    modifier = Modifier.weight(0.4f),
                                    testTag = "signing_zip_unlock_cancel_button"
                                )
                                GitHubPrimaryButton(
                                    text = if (state.isBusy) "Unlocking…" else "Unlock",
                                    enabled = zipUnlockPassword.isNotEmpty() && !state.isBusy,
                                    containerColor = gh.accent,
                                    onClick = { onUnlockLockedZip(zipUnlockPassword) },
                                    modifier = Modifier.weight(0.6f),
                                    testTag = "signing_zip_unlock_button"
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = state.verifiedRestorePreview != null) {
                    state.verifiedRestorePreview?.let { preview ->
                        RestorePreviewCard(
                            preview = preview,
                            currentFingerprint = keystoreInfo?.sha256Fingerprint,
                            isBusy = state.isBusy,
                            onCancel = onClearRestorePreview,
                            onRestore = onApplyRestorePreview
                        )
                    }
                }

                DrawerFeedbackBanner(
                    statusMessage = state.statusMessage,
                    errorMessage = state.errorMessage
                )
            }
        }
    }
}

@Composable
private fun RestorePreviewCard(
    preview: VerifiedRestorePreview,
    currentFingerprint: String?,
    isBusy: Boolean,
    onCancel: () -> Unit,
    onRestore: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val matchesCurrent = !currentFingerprint.isNullOrBlank() &&
        currentFingerprint.equals(preview.sha256Fingerprint, ignoreCase = true)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = gh.successTint,
        border = BorderStroke(0.75.dp, gh.successFg.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("restore_preview_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = gh.successFg,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = preview.sourceLabel,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = gh.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (matchesCurrent) "Matches current key" else "Replaces current signing key",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (matchesCurrent) gh.successFg else gh.inkSecondary
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Alias: ${preview.bundle.keyAlias}",
                    style = MonoDetailStyle.copy(fontSize = 11.5.sp),
                    color = gh.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = ApkSignManager.shortFingerprint(preview.sha256Fingerprint),
                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                    color = gh.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GitHubSecondaryButton(
                    text = "Cancel",
                    enabled = !isBusy,
                    onClick = onCancel,
                    modifier = Modifier.weight(0.38f),
                    testTag = "restore_preview_cancel_button"
                )
                GitHubPrimaryButton(
                    text = if (isBusy) "Restoring…" else "Restore key",
                    icon = Icons.Filled.VerifiedUser,
                    enabled = !isBusy,
                    containerColor = gh.accent,
                    onClick = onRestore,
                    modifier = Modifier.weight(0.62f),
                    testTag = "signing_import_apply_button"
                )
            }
        }
    }
}
