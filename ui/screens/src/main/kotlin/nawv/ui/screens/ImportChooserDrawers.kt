package nawv.ui.screens

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.model.GitHubArtifact
import nawv.ui.GitHubArtifactPickerState
import nawv.ui.GitHubReleaseClient
import nawv.ui.ImportTaskPhase
import nawv.ui.ImportTaskState
import nawv.ui.ZipApkPickerState
import nawv.ui.ZipCentralDirectoryScanner
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@Composable
internal fun InlineImportTaskCard(
    task: ImportTaskState,
    onCancel: () -> Unit,
    onInstall: () -> Unit,
    onPatch: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current

    val borderColor = when (task.phase) {
        ImportTaskPhase.ERROR -> gh.danger.copy(alpha = 0.45f)
        ImportTaskPhase.READY -> gh.successFg.copy(alpha = 0.45f)
        else -> gh.accent.copy(alpha = 0.45f)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = gh.surfaceCard,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("import_download_progress_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val (icon, tint, bg) = when (task.phase) {
                    ImportTaskPhase.READY -> Triple(Icons.Filled.CheckCircle, gh.successFg, gh.successTint)
                    ImportTaskPhase.INSTALLING -> Triple(Icons.Filled.InstallMobile, gh.accentBright, gh.accentTint)
                    ImportTaskPhase.ERROR -> Triple(Icons.Filled.ErrorOutline, gh.danger, gh.danger.copy(alpha = 0.14f))
                    ImportTaskPhase.EXTRACTING -> Triple(Icons.Filled.FolderZip, gh.accentBright, gh.accentTint)
                    ImportTaskPhase.SIGNING -> Triple(Icons.Filled.Build, gh.accentBright, gh.accentTint)
                    else -> Triple(Icons.Filled.Download, gh.accentBright, gh.accentTint)
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(bg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = when (task.phase) {
                                ImportTaskPhase.READY,
                                ImportTaskPhase.INSTALLING -> task.readyAppName.ifBlank { task.fileName }
                                else -> task.fileName.ifBlank { task.title.ifBlank { "Preparing…" } }
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = gh.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (task.isFromArtifact) {
                            GitHubPillBadge(
                                text = "Artifact",
                                textColor = gh.accentBright,
                                containerColor = gh.accentTint,
                                borderColor = gh.accent.copy(alpha = 0.35f)
                            )
                        }
                    }

                    val subtitle = when (task.phase) {
                        ImportTaskPhase.DOWNLOADING -> {
                            val readText = Formatter.formatShortFileSize(context, task.bytesRead)
                            if (task.totalBytes > 0L) {
                                val totalText = Formatter.formatShortFileSize(context, task.totalBytes)
                                val pct = ((task.progressFraction ?: 0f) * 100).toInt()
                                "$readText / $totalText · $pct%"
                            } else {
                                readText
                            }
                        }
                        ImportTaskPhase.ERROR -> task.errorMessage.orEmpty()
                        ImportTaskPhase.READY -> buildString {
                            if (task.readyVersionName.isNotBlank()) append("v${task.readyVersionName} · ")
                            append(task.statusText.ifBlank { "Ready to install" })
                        }
                        ImportTaskPhase.INSTALLING -> task.statusText.ifBlank { "Installing in background…" }
                        else -> task.statusText.ifBlank { "Working…" }
                    }
                    Text(
                        text = subtitle,
                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                        color = if (task.phase == ImportTaskPhase.ERROR) gh.danger else gh.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                when {
                    task.isBusy -> {
                        GitHubSecondaryButton(
                            text = "Cancel",
                            onClick = onCancel,
                            testTag = "import_cancel_download_button"
                        )
                    }
                    else -> {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("import_task_dismiss_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss",
                                tint = gh.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = task.isBusy || task.phase == ImportTaskPhase.INSTALLING) {
                val fraction = task.progressFraction
                if (task.phase == ImportTaskPhase.DOWNLOADING && fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        color = gh.accent,
                        trackColor = gh.surfaceSubtle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                } else {
                    LinearProgressIndicator(
                        color = gh.accent,
                        trackColor = gh.surfaceSubtle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }
            }

            val readyPath = task.readyApkPath?.takeIf { it.isNotBlank() }
            if (task.phase == ImportTaskPhase.READY && readyPath != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GitHubPrimaryButton(
                        text = "Install",
                        icon = Icons.Filled.InstallMobile,
                        containerColor = gh.success,
                        onClick = onInstall,
                        modifier = Modifier.weight(1f),
                        testTag = "import_task_install_button"
                    )
                    GitHubSecondaryButton(
                        text = "Patch",
                        icon = Icons.Filled.Tune,
                        onClick = { onPatch(readyPath) },
                        testTag = "import_task_patch_button"
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubArtifactPickerSheet(
    state: GitHubArtifactPickerState,
    onSelectArtifact: (GitHubArtifact) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
        modifier = Modifier.testTag("github_artifact_picker_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Choose Artifact",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = state.fullName + (state.workflowRunId?.let { " · Run #$it" } ?: ""),
                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                        color = gh.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("github_artifact_picker_close")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close",
                        tint = gh.inkSecondary
                    )
                }
            }

            if (state.reason.isNotBlank()) {
                Text(
                    text = state.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.artifacts.forEach { artifact ->
                    val sizeLabel = if (artifact.sizeBytes > 0L) {
                        Formatter.formatShortFileSize(context, artifact.sizeBytes)
                    } else {
                        "ZIP"
                    }
                    val meta = buildString {
                        if (artifact.headBranch.isNotBlank()) append(artifact.headBranch)
                        if (artifact.shortSha.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(artifact.shortSha)
                        }
                        if (isNotEmpty()) append(" · ")
                        append(sizeLabel)
                        append(" · Unsigned")
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = gh.surfaceSubtle,
                        border = BorderStroke(0.75.dp, gh.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectArtifact(artifact) }
                            .testTag("github_artifact_item_${artifact.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(gh.accentTint),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.FolderZip,
                                    contentDescription = null,
                                    tint = gh.accentBright,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = artifact.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = gh.inkPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = meta,
                                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                                    color = gh.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = "Download artifact",
                                tint = gh.accentBright,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZipApkPickerSheet(
    state: ZipApkPickerState,
    onSelectEntry: (ZipCentralDirectoryScanner.ZipApkEntryInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
        modifier = Modifier.testTag("zip_apk_picker_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Choose APK from Archive",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = state.zipDisplayName,
                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                        color = gh.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("zip_apk_picker_close")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close",
                        tint = gh.inkSecondary
                    )
                }
            }

            if (state.reason.isNotBlank()) {
                Text(
                    text = state.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
            }

            HorizontalDivider(thickness = 0.75.dp, color = gh.border)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.entries.forEach { entry ->
                    val abis = GitHubReleaseClient.detectAssetAbis(entry.leafName)
                    val sizeLabel = if (entry.uncompressedSizeBytes > 0L) {
                        Formatter.formatShortFileSize(context, entry.uncompressedSizeBytes)
                    } else {
                        "APK"
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = gh.surfaceSubtle,
                        border = BorderStroke(0.75.dp, gh.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectEntry(entry) }
                            .testTag("zip_apk_entry_${entry.leafName}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(gh.successTint),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Android,
                                    contentDescription = null,
                                    tint = gh.successFg,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = entry.leafName,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = gh.inkPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = sizeLabel,
                                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                                        color = gh.inkSecondary
                                    )
                                    if (abis.isNotEmpty()) {
                                        GitHubPillBadge(
                                            text = abis.joinToString("/"),
                                            textColor = gh.accentBright,
                                            containerColor = gh.accentTint,
                                            borderColor = Color.Transparent
                                        )
                                    }
                                }
                            }
                            Icon(
                                imageVector = Icons.Filled.InstallMobile,
                                contentDescription = "Extract and install",
                                tint = gh.accentBright,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
