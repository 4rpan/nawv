package nawv.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import nawv.ui.KeyBackupUiState
import nawv.ui.SecretsDrawerTab
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretsDrawer(
    state: KeyBackupUiState,
    keystoreInfo: KeystoreInfo?,
    keyProtectionStatus: SecretProtectionStatus,
    onSelectTab: (SecretsDrawerTab) -> Unit,
    onUpdateExportStorePass: (String) -> Unit,
    onUpdateExportKeyAlias: (String) -> Unit,
    onUpdateExportKeyPass: (String) -> Unit,
    onRegenerateExportStorePass: () -> Unit,
    onRegenerateExportKeyPass: () -> Unit,
    onSyncExportPasswords: () -> Unit,
    onOpenImportEnv: (Uri) -> Unit,
    onUpdateImportBase64: (String) -> Unit,
    onUpdateImportStorePass: (String) -> Unit,
    onUpdateImportKeyAlias: (String) -> Unit,
    onUpdateImportKeyPass: (String) -> Unit,
    onPasteEnv: (String) -> Unit,
    onApplyImport: () -> Unit,
    onNotify: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showSecretsPasswords by remember { mutableStateOf(false) }
    var showImportPasswords by remember { mutableStateOf(false) }

    val envOpenPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onOpenImportEnv(uri)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = gh.surfaceCard,
        contentColor = gh.inkPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                width = 36.dp,
                height = 4.dp,
                color = gh.border,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
        },
        modifier = Modifier.testTag("secrets_drawer")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SigningDrawerHeader(
                title = "Secret Import & Export",
                keystoreInfo = keystoreInfo,
                keyProtectionStatus = keyProtectionStatus,
                closeEnabled = !state.isBusy,
                closeTestTag = "secrets_drawer_close_button",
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
                        label = "Export",
                        selected = state.secretsTab == SecretsDrawerTab.EXPORT,
                        onClick = { onSelectTab(SecretsDrawerTab.EXPORT) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("secrets_drawer_tab_export")
                    )
                    DrawerSegmentButton(
                        label = "Import",
                        selected = state.secretsTab == SecretsDrawerTab.IMPORT,
                        onClick = { onSelectTab(SecretsDrawerTab.IMPORT) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("secrets_drawer_tab_import")
                    )
                }
            }

            if (state.secretsTab == SecretsDrawerTab.EXPORT) {
                SecretsExportSection(
                    state = state,
                    showPasswords = showSecretsPasswords,
                    onToggleShowPasswords = { showSecretsPasswords = !showSecretsPasswords },
                    onUpdateExportStorePass = onUpdateExportStorePass,
                    onUpdateExportKeyAlias = onUpdateExportKeyAlias,
                    onUpdateExportKeyPass = onUpdateExportKeyPass,
                    onRegenerateExportStorePass = {
                        showSecretsPasswords = true
                        onRegenerateExportStorePass()
                    },
                    onRegenerateExportKeyPass = {
                        showSecretsPasswords = true
                        onRegenerateExportKeyPass()
                    },
                    onSyncExportPasswords = onSyncExportPasswords,
                    onCopyText = { label, value, msg ->
                        copyTextToClipboard(context, label, value)
                        onNotify(msg)
                    }
                )
            } else {
                SecretsImportSection(
                    state = state,
                    showPasswords = showImportPasswords,
                    onToggleShowPasswords = { showImportPasswords = !showImportPasswords },
                    onOpenEnvPicker = {
                        envOpenPicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
                    },
                    onPasteEnv = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (text.isBlank()) {
                            onNotify("Clipboard is empty")
                        } else {
                            onPasteEnv(text)
                        }
                    },
                    onUpdateImportBase64 = onUpdateImportBase64,
                    onUpdateImportStorePass = onUpdateImportStorePass,
                    onUpdateImportKeyAlias = onUpdateImportKeyAlias,
                    onUpdateImportKeyPass = onUpdateImportKeyPass,
                    onApplyImport = onApplyImport
                )
            }

            DrawerFeedbackBanner(
                statusMessage = state.statusMessage,
                errorMessage = state.errorMessage
            )
        }
    }
}

@Composable
private fun SecretsExportSection(
    state: KeyBackupUiState,
    showPasswords: Boolean,
    onToggleShowPasswords: () -> Unit,
    onUpdateExportStorePass: (String) -> Unit,
    onUpdateExportKeyAlias: (String) -> Unit,
    onUpdateExportKeyPass: (String) -> Unit,
    onRegenerateExportStorePass: () -> Unit,
    onRegenerateExportKeyPass: () -> Unit,
    onSyncExportPasswords: () -> Unit,
    onCopyText: (label: String, value: String, toastMessage: String) -> Unit
) {
    val gh = LocalGitHubColors.current
    val bundle = state.exportBundle

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "GITHUB SECRETS · .ENV",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    color = gh.inkMuted
                )
                if (state.isLoadingExportBundle || state.isUpdatingExportCreds) {
                    CircularProgressIndicator(
                        strokeWidth = 1.75.dp,
                        color = gh.accentBright,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleShowPasswords,
                    modifier = Modifier.testTag("signing_secrets_toggle_visibility")
                ) {
                    Icon(
                        imageVector = if (showPasswords) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showPasswords) "Hide passwords" else "Show passwords",
                        tint = gh.inkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                TextButton(
                    enabled = state.canCopyExportEnv,
                    onClick = {
                        if (bundle != null) {
                            onCopyText("nawv signing.env", bundle.toEnvText(), "Copied full .env block")
                        }
                    },
                    modifier = Modifier.testTag("signing_copy_all_env_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        tint = if (state.canCopyExportEnv) gh.accentBright else gh.inkMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (state.isLoadingExportBundle || state.isUpdatingExportCreds) "Syncing…" else "Copy .env",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.canCopyExportEnv) gh.accentBright else gh.inkMuted
                    )
                }
            }
        }

        if (bundle == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                if (state.errorMessage == null) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = gh.accent,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Text(
                        text = "Unable to load current signing secrets.",
                        color = gh.danger,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            val b64Checksum = remember(bundle.keystoreBase64) {
                SigningEnvBackup.base64Checksum(bundle.keystoreBase64)
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = "${bundle.keystoreBase64.take(22)}…${bundle.keystoreBase64.takeLast(10)}",
                    onValueChange = {},
                    label = { Text(SigningEnvBackup.KEY_STORE_B64) },
                    supportingText = {
                        Text(
                            text = "sha256 #$b64Checksum · ${bundle.keystoreBase64.length} chars",
                            style = MonoDetailStyle.copy(fontSize = 10.5.sp),
                            color = gh.inkMuted
                        )
                    },
                    singleLine = true,
                    enabled = false,
                    readOnly = true,
                    textStyle = MonoDetailStyle.copy(color = gh.inkSecondary, fontSize = 12.sp),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                onCopyText(
                                    SigningEnvBackup.KEY_STORE_B64,
                                    bundle.keystoreBase64,
                                    "Copied ${SigningEnvBackup.KEY_STORE_B64}"
                                )
                            },
                            enabled = !state.isLoadingExportBundle &&
                                !state.isUpdatingExportCreds &&
                                !state.hasUnsavedExportChanges,
                            modifier = Modifier.testTag("signing_copy_b64_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Copy ${SigningEnvBackup.KEY_STORE_B64}",
                                tint = if (!state.isLoadingExportBundle &&
                                    !state.isUpdatingExportCreds &&
                                    !state.hasUnsavedExportChanges
                                ) {
                                    gh.inkSecondary
                                } else {
                                    gh.inkMuted
                                },
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = gh.accentBright,
                        unfocusedBorderColor = gh.border,
                        disabledBorderColor = gh.border,
                        focusedLabelColor = gh.accentBright,
                        unfocusedLabelColor = gh.inkSecondary,
                        disabledLabelColor = gh.inkMuted,
                        disabledTextColor = gh.inkSecondary,
                        disabledContainerColor = gh.canvasDeep,
                        disabledTrailingIconColor = gh.inkSecondary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signing_export_b64_input")
                )

                OutlinedTextField(
                    value = state.exportDraftKeyAlias,
                    onValueChange = onUpdateExportKeyAlias,
                    label = { Text(SigningEnvBackup.KEY_ALIAS) },
                    singleLine = true,
                    enabled = !state.isBusy,
                    isError = state.exportDraftKeyAlias.isNotEmpty() &&
                        !SigningEnvBackup.isValidAlias(state.exportDraftKeyAlias),
                    textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 12.5.sp),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                onCopyText(
                                    SigningEnvBackup.KEY_ALIAS,
                                    state.exportDraftKeyAlias.trim(),
                                    "Copied ${SigningEnvBackup.KEY_ALIAS}"
                                )
                            },
                            enabled = state.exportDraftKeyAlias.isNotBlank(),
                            modifier = Modifier.testTag("signing_copy_alias_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Copy ${SigningEnvBackup.KEY_ALIAS}",
                                tint = gh.inkSecondary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    },
                    colors = gitHubInputColors(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signing_export_alias_input")
                )

                SecretPasswordField(
                    value = state.exportDraftStorePassword,
                    label = SigningEnvBackup.KEY_STORE_PASSWORD,
                    enabled = !state.isBusy,
                    isError = state.exportDraftStorePassword.isNotEmpty() &&
                        !SigningEnvBackup.isValidPassword(state.exportDraftStorePassword),
                    showPassword = showPasswords,
                    regenContentDescription = "Generate random ${SigningEnvBackup.KEY_STORE_PASSWORD}",
                    copyContentDescription = "Copy ${SigningEnvBackup.KEY_STORE_PASSWORD}",
                    inputTestTag = "signing_export_store_pass_input",
                    regenTestTag = "signing_regen_store_pass_button",
                    copyTestTag = "signing_copy_store_pass_button",
                    onValueChange = onUpdateExportStorePass,
                    onRegenerate = onRegenerateExportStorePass,
                    onCopy = {
                        onCopyText(
                            SigningEnvBackup.KEY_STORE_PASSWORD,
                            state.exportDraftStorePassword,
                            "Copied ${SigningEnvBackup.KEY_STORE_PASSWORD}"
                        )
                    }
                )

                SecretPasswordField(
                    value = state.exportDraftKeyPassword,
                    label = SigningEnvBackup.KEY_PASSWORD,
                    enabled = !state.isBusy,
                    isError = state.exportDraftKeyPassword.isNotEmpty() &&
                        (!SigningEnvBackup.isValidPassword(state.exportDraftKeyPassword) ||
                            state.hasLinkedPasswordMismatch),
                    showPassword = showPasswords,
                    regenContentDescription = "Generate random ${SigningEnvBackup.KEY_PASSWORD}",
                    copyContentDescription = "Copy ${SigningEnvBackup.KEY_PASSWORD}",
                    inputTestTag = "signing_export_key_pass_input",
                    regenTestTag = "signing_regen_key_pass_button",
                    copyTestTag = "signing_copy_key_pass_button",
                    onValueChange = onUpdateExportKeyPass,
                    onRegenerate = onRegenerateExportKeyPass,
                    onCopy = {
                        onCopyText(
                            SigningEnvBackup.KEY_PASSWORD,
                            state.exportDraftKeyPassword,
                            "Copied ${SigningEnvBackup.KEY_PASSWORD}"
                        )
                    }
                )

                AnimatedVisibility(visible = !state.distinctPasswordsSupported) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (state.hasLinkedPasswordMismatch) gh.danger.copy(alpha = 0.1f) else gh.surfaceSubtle,
                        border = BorderStroke(
                            0.75.dp,
                            if (state.hasLinkedPasswordMismatch) gh.danger.copy(alpha = 0.4f) else gh.border
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Link,
                                contentDescription = null,
                                tint = if (state.hasLinkedPasswordMismatch) gh.danger else gh.inkMuted,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (state.hasLinkedPasswordMismatch) {
                                    "Store & key passwords must match on this Android version."
                                } else {
                                    "Store & key passwords stay linked (PKCS#12 on this device)."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.hasLinkedPasswordMismatch) gh.danger else gh.inkSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.hasLinkedPasswordMismatch) {
                                TextButton(
                                    onClick = onSyncExportPasswords,
                                    enabled = !state.isBusy,
                                    modifier = Modifier.testTag("signing_sync_passwords_button")
                                ) {
                                    Text(
                                        text = "Sync",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = gh.accentBright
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

@Composable
private fun SecretsImportSection(
    state: KeyBackupUiState,
    showPasswords: Boolean,
    onToggleShowPasswords: () -> Unit,
    onOpenEnvPicker: () -> Unit,
    onPasteEnv: () -> Unit,
    onUpdateImportBase64: (String) -> Unit,
    onUpdateImportStorePass: (String) -> Unit,
    onUpdateImportKeyAlias: (String) -> Unit,
    onUpdateImportKeyPass: (String) -> Unit,
    onApplyImport: () -> Unit
) {
    val gh = LocalGitHubColors.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        GitHubSecondaryButton(
            text = "Open .env",
            icon = Icons.Filled.Description,
            enabled = !state.isBusy,
            onClick = onOpenEnvPicker,
            modifier = Modifier.weight(1f),
            testTag = "signing_import_open_env_button"
        )
        GitHubSecondaryButton(
            text = "Paste .env",
            icon = Icons.Filled.ContentPaste,
            enabled = !state.isBusy,
            onClick = onPasteEnv,
            modifier = Modifier.weight(1f),
            testTag = "signing_import_paste_env_button"
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "SIGNING_* FIELDS",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = gh.inkMuted
        )
        IconButton(onClick = onToggleShowPasswords) {
            Icon(
                imageVector = if (showPasswords) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                contentDescription = if (showPasswords) "Hide passwords" else "Show passwords",
                tint = gh.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }

    OutlinedTextField(
        value = state.importKeystoreBase64,
        onValueChange = onUpdateImportBase64,
        label = { Text(SigningEnvBackup.KEY_STORE_B64) },
        singleLine = true,
        enabled = !state.isBusy,
        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 12.sp),
        colors = gitHubInputColors(),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signing_import_b64_input")
    )
    OutlinedTextField(
        value = state.importStorePassword,
        onValueChange = onUpdateImportStorePass,
        label = { Text(SigningEnvBackup.KEY_STORE_PASSWORD) },
        singleLine = true,
        enabled = !state.isBusy,
        visualTransformation = if (showPasswords) VisualTransformation.None else PasswordVisualTransformation(),
        colors = gitHubInputColors(),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signing_import_store_pass_input")
    )
    OutlinedTextField(
        value = state.importKeyAlias,
        onValueChange = onUpdateImportKeyAlias,
        label = { Text(SigningEnvBackup.KEY_ALIAS) },
        singleLine = true,
        enabled = !state.isBusy,
        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 12.5.sp),
        colors = gitHubInputColors(),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signing_import_alias_input")
    )
    OutlinedTextField(
        value = state.importKeyPassword,
        onValueChange = onUpdateImportKeyPass,
        label = { Text(SigningEnvBackup.KEY_PASSWORD) },
        singleLine = true,
        enabled = !state.isBusy,
        visualTransformation = if (showPasswords) VisualTransformation.None else PasswordVisualTransformation(),
        colors = gitHubInputColors(),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signing_import_key_pass_input")
    )

    state.importPreviewFingerprint?.let { fp ->
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = gh.successTint,
            border = BorderStroke(0.75.dp, gh.successFg.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = gh.successFg,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Verified · ${ApkSignManager.shortFingerprint(fp)}",
                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                    color = gh.successFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    GitHubPrimaryButton(
        text = if (state.isBusy) "Applying…" else "Apply signing key",
        icon = Icons.Filled.VerifiedUser,
        enabled = state.canApplyImport,
        containerColor = gh.accent,
        onClick = onApplyImport,
        modifier = Modifier.fillMaxWidth(),
        testTag = "signing_import_apply_button"
    )
}

@Composable
private fun SecretPasswordField(
    value: String,
    label: String,
    enabled: Boolean,
    isError: Boolean,
    showPassword: Boolean,
    regenContentDescription: String,
    copyContentDescription: String,
    inputTestTag: String,
    regenTestTag: String,
    copyTestTag: String,
    onValueChange: (String) -> Unit,
    onRegenerate: () -> Unit,
    onCopy: () -> Unit
) {
    val gh = LocalGitHubColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 12.sp),
        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRegenerate,
                    enabled = enabled,
                    modifier = Modifier.testTag(regenTestTag)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = regenContentDescription,
                        tint = gh.accentBright,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onCopy,
                    enabled = value.isNotEmpty(),
                    modifier = Modifier.testTag(copyTestTag)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = copyContentDescription,
                        tint = gh.inkSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        },
        colors = gitHubInputColors(),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(inputTestTag)
    )
}

@Composable
internal fun SigningDrawerHeader(
    title: String,
    keystoreInfo: KeystoreInfo?,
    keyProtectionStatus: SecretProtectionStatus,
    closeEnabled: Boolean,
    closeTestTag: String,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                ),
                color = gh.inkPrimary
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = gh.successFg,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = buildString {
                        append(keyProtectionStatus.label)
                        keystoreInfo?.sha256Fingerprint?.takeIf { it.isNotBlank() }?.let {
                            append(" · ")
                            append(ApkSignManager.shortFingerprint(it))
                        }
                    },
                    style = MonoDetailStyle.copy(fontSize = 10.5.sp),
                    color = gh.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(
            onClick = onDismiss,
            enabled = closeEnabled,
            modifier = Modifier.testTag(closeTestTag)
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Close",
                tint = gh.inkSecondary
            )
        }
    }
}

@Composable
internal fun DrawerSegmentButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) gh.accentTint else Color.Transparent,
        border = if (selected) BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.45f)) else null,
        modifier = modifier
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) gh.accentBright else gh.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun DrawerFeedbackBanner(
    statusMessage: String?,
    errorMessage: String?
) {
    val gh = LocalGitHubColors.current
    if (!statusMessage.isNullOrBlank()) {
        Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = gh.successFg
        )
    }
    if (!errorMessage.isNullOrBlank()) {
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = gh.danger
        )
    }
}
