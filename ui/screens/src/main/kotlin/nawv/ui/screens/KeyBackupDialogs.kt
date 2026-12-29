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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.signing.KeyBackupCrypto
import nawv.ui.DetectedKeyBackup
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                    text = "Enter your passcode to restore this V3 signing key. The backup file is removed right after.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { raw ->
                        pin = raw.filter { it.isDigit() }.take(KeyBackupCrypto.MAX_PIN_LENGTH)
                    },
                    label = { Text("Backup passcode") },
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
                    text = "Restore",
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
        shape = RoundedCornerShape(12.dp),
        color = gh.surfaceSubtle,
        border = BorderStroke(0.75.dp, gh.border),
        modifier = modifier
            .fillMaxWidth()
            .testTag("detected_key_backup_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(gh.accentTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Key,
                    contentDescription = null,
                    tint = gh.accentBright,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Key backup available",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = gh.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${backup.metadata.fingerprintPreview} · $dateLabel",
                    style = MonoDetailStyle.copy(fontSize = 10.5.sp),
                    color = gh.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = onRestoreClick,
                modifier = Modifier.testTag("detected_backup_restore_button")
            ) {
                Text(
                    text = "Restore",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = gh.accentBright
                )
            }
            if (onDismissClick != null) {
                TextButton(
                    onClick = onDismissClick,
                    modifier = Modifier.testTag("detected_backup_dismiss_button")
                ) {
                    Text(
                        text = "Hide",
                        fontSize = 12.sp,
                        color = gh.inkMuted
                    )
                }
            }
            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.testTag("detected_backup_delete_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Delete backup file",
                    tint = gh.inkMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun SelfReplaceInfoCard(
    hasBackup: Boolean,
    isExporting: Boolean,
    exportedApkPath: String?,
    onBackupKey: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val exported = !exportedApkPath.isNullOrBlank()

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = gh.surfaceSubtle,
        border = BorderStroke(0.75.dp, gh.border),
        modifier = modifier
            .fillMaxWidth()
            .testTag("self_reinstall_assistant_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (exported) {
                    "Saved to $exportedApkPath. Remove the current build, then tap the saved APK to finish."
                } else {
                    "This release uses a different signing certificate than your current install, so Android needs a clean replace."
                },
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = gh.inkSecondary
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = gh.surfaceCard,
                border = BorderStroke(0.75.dp, gh.border),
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
                        imageVector = if (hasBackup) Icons.Filled.Check else Icons.Filled.Key,
                        contentDescription = null,
                        tint = if (hasBackup) gh.successFg else gh.inkMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (hasBackup) {
                            "Signing key backup saved"
                        } else {
                            "Optional: keep current signing key"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasBackup) gh.successFg else gh.inkSecondary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(
                        enabled = !isExporting,
                        onClick = onBackupKey,
                        modifier = Modifier.testTag("self_reinstall_step_backup_button")
                    ) {
                        Text(
                            text = if (hasBackup) "Saved" else "Export",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasBackup) gh.successFg else gh.accentBright
                        )
                    }
                }
            }
        }
    }
}

private fun formatBackupTimestamp(millis: Long): String {
    if (millis <= 0L) return "Unknown date"
    return SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(millis))
}
