package nawv.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.signing.KeyBackupCrypto
import nawv.ui.DetectedKeyBackup
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CreateKeyBackupDialog(
    isBusy: Boolean,
    errorMessage: String?,
    hasStorageAccess: Boolean,
    onConfirm: (pin: String, confirmPin: String) -> Unit,
    onPickLocation: (pin: String, confirmPin: String) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }

    val pinValid = KeyBackupCrypto.isValidPin(pin)
    val pinsMatch = pin == confirmPin && pinValid

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = gh.surfaceCard,
        shape = RoundedCornerShape(16.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(gh.accentTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = gh.accentBright,
                    modifier = Modifier.size(20.dp)
                )
            }
        },
        title = {
            Text(
                text = "Back up signing key",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = gh.inkPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (hasStorageAccess) {
                        "Encrypt your V3 signing key with a temporary PIN (4–8 digits, 6+ recommended). It saves to Internal storage/Nawv and auto-deletes after you restore."
                    } else {
                        "Encrypt your V3 signing key with a temporary PIN (4–8 digits, 6+ recommended). Choose where to save it so it survives uninstalling nawv."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { raw ->
                        pin = raw.filter { it.isDigit() }.take(KeyBackupCrypto.MAX_PIN_LENGTH)
                    },
                    label = { Text("Create PIN (4–8 digits)") },
                    singleLine = true,
                    enabled = !isBusy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = gitHubInputColors(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("key_backup_create_pin_input")
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { raw ->
                        confirmPin = raw.filter { it.isDigit() }.take(KeyBackupCrypto.MAX_PIN_LENGTH)
                    },
                    label = { Text("Confirm PIN") },
                    singleLine = true,
                    enabled = !isBusy,
                    isError = confirmPin.isNotEmpty() && pin != confirmPin,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = gitHubInputColors(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("key_backup_confirm_pin_input")
                )
                if (confirmPin.isNotEmpty() && pin != confirmPin) {
                    Text(
                        text = "PINs do not match.",
                        style = MaterialTheme.typography.labelSmall,
                        color = gh.danger
                    )
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.danger
                    )
                }
                Text(
                    text = "Only the V3 signing key is backed up. Keep your PIN until you reopen nawv.",
                    style = MaterialTheme.typography.labelSmall,
                    color = gh.inkMuted
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = pinsMatch && !isBusy,
                onClick = {
                    if (hasStorageAccess) {
                        onConfirm(pin, confirmPin)
                    } else {
                        onPickLocation(pin, confirmPin)
                    }
                },
                modifier = Modifier.testTag("key_backup_create_confirm_button")
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = gh.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = if (hasStorageAccess) "Save backup" else "Choose location",
                    color = if (pinsMatch && !isBusy) gh.accentBright else gh.inkMuted,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isBusy,
                onClick = onDismiss,
                modifier = Modifier.testTag("key_backup_create_cancel_button")
            ) {
                Text("Cancel", color = gh.inkSecondary)
            }
        }
    )
}

@Composable
fun RestoreKeyBackupDialog(
    target: DetectedKeyBackup,
    isBusy: Boolean,
    errorMessage: String?,
    onRestore: (pin: String) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    var pin by remember { mutableStateOf("") }
    val pinValid = KeyBackupCrypto.isValidPin(pin)
    val dateLabel = remember(target.metadata.createdAtMillis) {
        formatBackupTimestamp(target.metadata.createdAtMillis)
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = gh.surfaceCard,
        shape = RoundedCornerShape(16.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(gh.accentTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Key,
                    contentDescription = null,
                    tint = gh.accentBright,
                    modifier = Modifier.size(20.dp)
                )
            }
        },
        title = {
            Text(
                text = "Restore signing key",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = gh.inkPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.surfaceSubtle,
                    border = BorderStroke(0.75.dp, gh.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = target.metadata.fingerprintPreview.ifBlank { "Encrypted V3 key" },
                            style = MonoDetailStyle.copy(fontSize = 11.sp),
                            color = gh.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Created $dateLabel · ${target.locationLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = gh.inkMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = "Enter your PIN to restore this V3 signing key. The temporary backup file will be deleted automatically right after restoring.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { raw ->
                        pin = raw.filter { it.isDigit() }.take(KeyBackupCrypto.MAX_PIN_LENGTH)
                    },
                    label = { Text("Backup PIN") },
                    singleLine = true,
                    enabled = !isBusy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = gitHubInputColors(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("key_backup_restore_pin_input")
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.danger
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pinValid && !isBusy,
                onClick = { onRestore(pin) },
                modifier = Modifier.testTag("key_backup_restore_confirm_button")
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = gh.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = "Restore & delete",
                    color = if (pinValid && !isBusy) gh.accentBright else gh.inkMuted,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isBusy,
                onClick = onDismiss,
                modifier = Modifier.testTag("key_backup_restore_cancel_button")
            ) {
                Text("Cancel", color = gh.inkSecondary)
            }
        }
    )
}

@Composable
fun DetectedKeyBackupCard(
    backup: DetectedKeyBackup,
    onRestoreClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissClick: (() -> Unit)? = null
) {
    val gh = LocalGitHubColors.current
    val dateLabel = remember(backup.metadata.createdAtMillis) {
        formatBackupTimestamp(backup.metadata.createdAtMillis)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = gh.accentTint,
        border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.4f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("detected_key_backup_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(gh.accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = null,
                        tint = gh.accentBright,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Temporary key backup found",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "${backup.metadata.fingerprintPreview} · $dateLabel",
                        style = MonoDetailStyle.copy(fontSize = 10.5.sp),
                        color = gh.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.testTag("detected_backup_delete_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Delete temporary key backup",
                        tint = gh.danger,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Text(
                text = "Restore your previous V3 signing key with your PIN. The backup auto-deletes right after.",
                style = MaterialTheme.typography.bodySmall,
                color = gh.inkSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onDismissClick != null) {
                    GitHubSecondaryButton(
                        text = "Later",
                        onClick = onDismissClick,
                        containerColor = gh.surfaceSubtle,
                        borderColor = gh.border,
                        textColor = gh.inkSecondary,
                        modifier = Modifier.weight(0.38f),
                        testTag = "detected_backup_dismiss_button"
                    )
                }
                GitHubPrimaryButton(
                    text = "Restore with PIN",
                    icon = Icons.Filled.Lock,
                    onClick = onRestoreClick,
                    containerColor = gh.accent,
                    modifier = Modifier.weight(if (onDismissClick != null) 0.62f else 1f),
                    testTag = "detected_backup_restore_button"
                )
            }
        }
    }
}

@Composable
fun SelfReinstallAssistantCard(
    hasBackup: Boolean,
    isExporting: Boolean,
    exportedApkPath: String?,
    onBackupKey: () -> Unit,
    onExportSignedApk: () -> Unit,
    onUninstallSelf: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val exported = !exportedApkPath.isNullOrBlank()

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = gh.warningTint,
        border = BorderStroke(1.dp, gh.warning.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("self_reinstall_assistant_card")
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
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = "Signature mismatch",
                    tint = gh.warning,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Manual reinstall needed for nawv",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = gh.warning
                    )
                    Text(
                        text = "This APK has a different signature than the installed nawv app. Follow these steps to keep your V3 signing key:",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                }
            }

            ReinstallStepRow(
                stepNumber = "1",
                title = if (hasBackup) "V3 signing key backed up" else "Back up V3 signing key (PIN)",
                subtitle = if (hasBackup) {
                    "Encrypted temporary backup ready · auto-deletes after restore"
                } else {
                    "Protects your signing key while uninstalling nawv"
                },
                completed = hasBackup,
                actionLabel = if (hasBackup) "Update" else "Back up",
                enabled = !isExporting,
                onAction = onBackupKey,
                testTag = "self_reinstall_step_backup_button"
            )

            ReinstallStepRow(
                stepNumber = "2",
                title = if (exported) "Signed APK saved" else "Save signed APK to Nawv/Download",
                subtitle = exportedApkPath ?: "Stored outside app cache so it survives uninstall",
                completed = exported,
                actionLabel = when {
                    isExporting -> "Saving…"
                    exported -> "Save again"
                    else -> "Save APK"
                },
                enabled = !isExporting,
                onAction = onExportSignedApk,
                isBusy = isExporting,
                testTag = "self_reinstall_step_export_button"
            )

            ReinstallStepRow(
                stepNumber = "3",
                title = "Uninstall nawv & install saved APK",
                subtitle = "After uninstalling, open your file manager, install the APK from Nawv/Download, then reopen nawv to restore your key.",
                completed = false,
                actionLabel = "Uninstall",
                enabled = exported && !isExporting,
                isDestructive = true,
                onAction = onUninstallSelf,
                testTag = "self_reinstall_step_uninstall_button"
            )

            if (!hasBackup && exported) {
                Text(
                    text = "Tip: Back up your V3 key in Step 1 first if you want existing nawv-signed apps to keep updating in place.",
                    style = MaterialTheme.typography.labelSmall,
                    color = gh.warning
                )
            }
        }
    }
}

@Composable
private fun ReinstallStepRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    completed: Boolean,
    actionLabel: String,
    enabled: Boolean,
    onAction: () -> Unit,
    testTag: String,
    isBusy: Boolean = false,
    isDestructive: Boolean = false
) {
    val gh = LocalGitHubColors.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = gh.surfaceCard,
        border = BorderStroke(
            0.75.dp,
            if (completed) gh.successFg.copy(alpha = 0.4f) else gh.border
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(if (completed) gh.successTint else gh.surfaceSubtle),
                contentAlignment = Alignment.Center
            ) {
                if (completed) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "Done",
                        tint = gh.successFg,
                        modifier = Modifier.size(15.dp)
                    )
                } else {
                    Text(
                        text = stepNumber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = gh.inkSecondary
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = gh.inkPrimary
                )
                Text(
                    text = subtitle,
                    style = MonoDetailStyle.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                    color = if (completed) gh.successFg else gh.inkMuted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val btnTextColor = when {
                !enabled -> gh.inkMuted
                isDestructive -> gh.danger
                completed -> gh.inkSecondary
                else -> Color.Black
            }
            val btnBg = when {
                !enabled -> gh.surfaceSubtle
                isDestructive -> gh.dangerTint
                completed -> gh.surfaceSubtle
                else -> gh.accent
            }
            Surface(
                onClick = onAction,
                enabled = enabled,
                shape = RoundedCornerShape(9.dp),
                color = btnBg,
                border = if (isDestructive && enabled) {
                    BorderStroke(0.75.dp, gh.danger.copy(alpha = 0.45f))
                } else if (completed || !enabled) {
                    BorderStroke(0.75.dp, gh.border)
                } else {
                    null
                },
                modifier = Modifier.testTag(testTag)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            strokeWidth = 1.8.dp,
                            color = gh.inkPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                    } else if (!completed && !isDestructive && stepNumber == "2") {
                        Icon(
                            imageVector = Icons.Outlined.SaveAlt,
                            contentDescription = null,
                            tint = btnTextColor,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = actionLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = btnTextColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun formatBackupTimestamp(millis: Long): String {
    if (millis <= 0L) return "Unknown date"
    return SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(millis))
}
