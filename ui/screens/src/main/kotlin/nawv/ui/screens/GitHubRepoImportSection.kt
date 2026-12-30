package nawv.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.SavedGitHubRepo
import nawv.ui.GitHubImportUiState
import nawv.ui.LocalArchiveEntry
import nawv.ui.LocalEntryType
import nawv.ui.components.GitHubPillBadge
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@Composable
internal fun SavedGitHubReposSection(
    savedRepos: List<SavedGitHubRepo>,
    gitHubState: GitHubImportUiState,
    isDownloading: Boolean,
    exploreEntries: List<LocalArchiveEntry> = emptyList(),
    onDownloadLatest: (SavedGitHubRepo) -> Unit,
    onPickAssets: (SavedGitHubRepo) -> Unit,
    onCheckRepo: (SavedGitHubRepo) -> Unit,
    onCheckAll: () -> Unit,
    onRemoveRepo: (owner: String, repo: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val isBusy = isDownloading || gitHubState.isFetchingRelease
    val isCheckingAny = gitHubState.isCheckingTrackedRepos

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = "TRACKED REPOSITORIES",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.9.sp,
                    color = gh.inkMuted
                )
                Text(
                    text = "Auto-checks every 8h",
                    fontSize = 11.sp,
                    color = gh.inkMuted.copy(alpha = 0.78f)
                )
            }
            RepoPillButton(
                text = if (isCheckingAny) "Checking…" else "Check all",
                enabled = !isCheckingAny && !isBusy,
                textColor = if (isCheckingAny) gh.accentBright else gh.inkPrimary,
                containerColor = if (isCheckingAny) gh.accentTint else gh.surfaceSubtle,
                borderColor = if (isCheckingAny) gh.accent.copy(alpha = 0.4f) else gh.border,
                fontWeight = FontWeight.Medium,
                onClick = onCheckAll,
                horizontalPadding = 12.dp,
                testTag = "github_check_all_button"
            )
        }

        savedRepos.forEach { repo ->
            val isThisFetching = gitHubState.isFetchingRelease &&
                gitHubState.activeRepoKey == repo.storageKey
            val isThisChecking = isCheckingAny || gitHubState.checkingRepoKey == repo.storageKey
            val matchedApk = remember(repo, exploreEntries) {
                findMatchingApkForRepo(repo, exploreEntries)
            }
            TrackedRepoCard(
                repo = repo,
                matchedApk = matchedApk,
                isFetching = isThisFetching,
                isChecking = isThisChecking,
                isAnyBusy = isBusy,
                onPrimaryAction = {
                    if (repo.lastTagName.isBlank()) {
                        onCheckRepo(repo)
                    } else {
                        onDownloadLatest(repo)
                    }
                },
                onCheck = { onCheckRepo(repo) },
                onPickFiles = { onPickAssets(repo) },
                onRemove = { onRemoveRepo(repo.owner, repo.repo) }
            )
        }
    }
}

@Composable
private fun TrackedRepoCard(
    repo: SavedGitHubRepo,
    matchedApk: LocalArchiveEntry?,
    isFetching: Boolean,
    isChecking: Boolean,
    isAnyBusy: Boolean,
    onPrimaryAction: () -> Unit,
    onCheck: () -> Unit,
    onPickFiles: () -> Unit,
    onRemove: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    val knownPackageName = remember(repo.owner, repo.repo, matchedApk?.packageName, context) {
        resolveKnownRepoPackageName(context, repo, matchedApk)
    }
    val repoIconBitmap = rememberResolvedAppIcon(
        filePath = matchedApk?.filePath,
        uriString = matchedApk?.uriString,
        sizeBytes = matchedApk?.sizeBytes ?: 0L,
        lastModifiedMillis = matchedApk?.lastModifiedMillis ?: 0L,
        packageName = knownPackageName,
        versionCode = matchedApk?.versionCode ?: 0L
    )

    val hasUpdate = repo.hasUpdateAvailable
    val isUpToDate = repo.isUpToDate
    val hasReleaseInfo = repo.lastTagName.isNotBlank()

    val sizeLabel = remember(repo.lastAssetSizeBytes, context) {
        if (repo.lastAssetSizeBytes > 0L) {
            Formatter.formatShortFileSize(context, repo.lastAssetSizeBytes)
        } else {
            ""
        }
    }
    val assetKind = remember(repo.lastAssetName) {
        when {
            repo.lastAssetName.endsWith(".apk", ignoreCase = true) -> "APK"
            repo.lastAssetName.endsWith(".zip", ignoreCase = true) -> "ZIP"
            else -> ""
        }
    }
    val timeLabel = remember(repo.lastPublishedAt, repo.lastCheckedAtMillis) {
        val publishedMillis = parseIsoUtcMillis(repo.lastPublishedAt)
        when {
            publishedMillis != null -> formatRelativeTime(publishedMillis)
            repo.lastCheckedAtMillis > 0L -> "Checked ${formatRelativeTime(repo.lastCheckedAtMillis)}"
            else -> ""
        }
    }

    val titleText = remember(repo.owner, repo.repo, gh) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = gh.inkMuted, fontWeight = FontWeight.Normal)) {
                append("${repo.owner}/")
            }
            withStyle(SpanStyle(color = gh.inkPrimary, fontWeight = FontWeight.SemiBold)) {
                append(repo.repo)
            }
        }
    }

    val metaText = remember(repo.downloadedTagName, repo.lastTagName, hasUpdate, sizeLabel, assetKind, timeLabel, gh) {
        buildAnnotatedString {
            val parts = mutableListOf<Pair<String, Color>>()
            if (hasUpdate) {
                parts.add("${repo.downloadedTagName} → ${repo.lastTagName}" to gh.accentBright)
            } else if (repo.lastTagName.isNotBlank()) {
                parts.add(repo.lastTagName to gh.inkPrimary)
            }
            if (sizeLabel.isNotBlank()) {
                val combined = if (assetKind.isNotBlank()) "$sizeLabel $assetKind" else sizeLabel
                parts.add(combined to gh.inkSecondary)
            }
            if (timeLabel.isNotBlank()) {
                parts.add(timeLabel to gh.inkMuted)
            }
            if (parts.isEmpty()) {
                withStyle(SpanStyle(color = gh.inkMuted)) {
                    append("No release info yet")
                }
            } else {
                parts.forEachIndexed { index, (label, color) ->
                    if (index > 0) {
                        withStyle(SpanStyle(color = gh.inkMuted.copy(alpha = 0.6f))) {
                            append("  ·  ")
                        }
                    }
                    withStyle(SpanStyle(color = color)) {
                        append(label)
                    }
                }
            }
        }
    }

    val cardBorderColor = when {
        hasUpdate -> gh.accent.copy(alpha = 0.55f)
        else -> gh.inkMuted.copy(alpha = 0.30f)
    }

    val primaryLabel = when {
        isFetching -> "Fetching…"
        hasUpdate -> "Update"
        hasReleaseInfo -> "Download"
        else -> "Check"
    }
    val primaryEmphasized = hasUpdate || !isUpToDate

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = gh.surfaceCard,
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("saved_github_repo_${repo.owner}_${repo.repo}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top info section: app icon, repo identity, clear status, and key release metadata
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AppIconBadge(
                    bitmap = repoIconBitmap,
                    contentDescription = repo.fullName,
                    size = 40.dp,
                    cornerRadius = 10.dp,
                    fallbackIconSize = 22.dp,
                    fallbackTint = gh.successFg
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 14.5.sp,
                                letterSpacing = (-0.1).sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                        )
                        StatusIndicator(
                            isChecking = isChecking,
                            hasUpdate = hasUpdate,
                            isUpToDate = isUpToDate,
                            hasReleaseInfo = hasReleaseInfo
                        )
                    }

                    Text(
                        text = metaText,
                        style = MonoDetailStyle.copy(
                            fontSize = 11.5.sp,
                            fontWeight = if (hasUpdate) FontWeight.Medium else FontWeight.Normal
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = gh.border)

            // Bottom action bar: self-explanatory pill text buttons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(gh.canvasDeep.copy(alpha = 0.45f))
                    .padding(horizontal = 10.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RepoPillButton(
                        text = primaryLabel,
                        enabled = !isAnyBusy && !isChecking,
                        textColor = when {
                            isAnyBusy || isChecking -> gh.inkMuted
                            primaryEmphasized -> Color.Black
                            else -> gh.inkPrimary
                        },
                        containerColor = when {
                            isAnyBusy || isChecking -> gh.surfaceSubtle
                            primaryEmphasized -> gh.accent
                            else -> gh.surfaceSubtle
                        },
                        borderColor = when {
                            isAnyBusy || isChecking -> gh.border
                            primaryEmphasized -> Color.Transparent
                            else -> gh.border
                        },
                        fontWeight = FontWeight.SemiBold,
                        horizontalPadding = 12.dp,
                        onClick = onPrimaryAction,
                        testTag = "github_download_latest_${repo.owner}_${repo.repo}"
                    )
                    if (hasReleaseInfo) {
                        RepoPillButton(
                            text = if (isChecking) "…" else "Check",
                            enabled = !isAnyBusy && !isChecking,
                            textColor = if (isAnyBusy || isChecking) gh.inkMuted else gh.inkSecondary,
                            containerColor = gh.surfaceSubtle,
                            borderColor = gh.border,
                            fontWeight = FontWeight.Medium,
                            horizontalPadding = 10.dp,
                            onClick = onCheck,
                            testTag = "github_check_repo_${repo.owner}_${repo.repo}"
                        )
                    }
                    RepoPillButton(
                        text = "Files",
                        enabled = !isAnyBusy,
                        textColor = if (isAnyBusy) gh.inkMuted else gh.inkSecondary,
                        containerColor = gh.surfaceSubtle,
                        borderColor = gh.border,
                        fontWeight = FontWeight.Medium,
                        horizontalPadding = 10.dp,
                        onClick = onPickFiles,
                        testTag = "github_pick_asset_${repo.owner}_${repo.repo}"
                    )
                }

                RepoPillButton(
                    text = "Remove",
                    enabled = !isAnyBusy,
                    textColor = if (isAnyBusy) gh.inkMuted.copy(alpha = 0.6f) else gh.inkMuted,
                    containerColor = Color.Transparent,
                    borderColor = gh.border,
                    fontWeight = FontWeight.Medium,
                    horizontalPadding = 10.dp,
                    onClick = onRemove,
                    testTag = "github_remove_repo_${repo.owner}_${repo.repo}"
                )
            }
        }
    }
}

@Composable
private fun StatusIndicator(
    isChecking: Boolean,
    hasUpdate: Boolean,
    isUpToDate: Boolean,
    hasReleaseInfo: Boolean
) {
    val gh = LocalGitHubColors.current
    val (dotColor, label, textColor) = when {
        isChecking -> Triple(gh.accentBright, "Checking…", gh.accentBright)
        hasUpdate -> Triple(gh.accentBright, "Update available", gh.accentBright)
        isUpToDate -> Triple(gh.successFg.copy(alpha = 0.7f), "Up to date", gh.inkMuted)
        hasReleaseInfo -> return
        else -> Triple(gh.inkMuted.copy(alpha = 0.55f), "Unchecked", gh.inkMuted)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (hasUpdate) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun RepoPillButton(
    text: String,
    enabled: Boolean,
    textColor: Color,
    containerColor: Color,
    borderColor: Color,
    fontWeight: FontWeight,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    testTag: String
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable(
                enabled = enabled,
                indication = ripple(bounded = true),
                interactionSource = null,
                onClick = onClick
            )
            .testTag(testTag)
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            border = if (borderColor == Color.Transparent) null else BorderStroke(0.75.dp, borderColor)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 6.dp)
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 11.5.sp,
                        fontWeight = fontWeight,
                        letterSpacing = 0.1.sp
                    ),
                    color = textColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

private fun parseIsoUtcMillis(iso: String): Long? {
    val trimmed = iso.trim()
    if (trimmed.isEmpty()) return null
    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"
    )
    for (pattern in patterns) {
        val parsed = runCatching {
            val fmt = SimpleDateFormat(pattern, Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            fmt.parse(trimmed)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return null
}

private fun formatRelativeTime(epochMillis: Long): String {
    val diffMs = (System.currentTimeMillis() - epochMillis).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> "just now"
        minutes < 60L -> "${minutes}m ago"
        hours < 24L -> "${hours}h ago"
        days < 30L -> "${days}d ago"
        else -> "${days / 30L}mo ago"
    }
}

@Composable
internal fun GitHubAssetPickerDialog(
    release: GitHubLatestRelease,
    exploreEntries: List<LocalArchiveEntry> = emptyList(),
    onSelectAsset: (GitHubReleaseAsset) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = gh.surfaceOverlay,
        titleContentColor = gh.inkPrimary,
        textContentColor = gh.inkSecondary,
        shape = RoundedCornerShape(16.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = release.fullName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (release.tagName.isNotBlank()) {
                    GitHubPillBadge(
                        text = release.tagName,
                        textColor = gh.successFg,
                        containerColor = gh.successTint,
                        borderColor = gh.success.copy(alpha = 0.35f)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Select a release file to download:",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkMuted
                )
                release.assets.forEach { asset ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = gh.surfaceCard,
                        border = BorderStroke(0.75.dp, gh.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectAsset(asset) }
                    ) {
                        val matchedAssetEntry = if (asset.isApk) {
                            remember(asset.name, exploreEntries) {
                                exploreEntries.firstOrNull {
                                    it.type == LocalEntryType.APK &&
                                        it.rawFileName.equals(asset.name, ignoreCase = true)
                                }
                            }
                        } else {
                            null
                        }
                        val assetIconBitmap = if (asset.isApk) {
                            rememberResolvedAppIcon(
                                filePath = matchedAssetEntry?.filePath,
                                uriString = matchedAssetEntry?.uriString,
                                sizeBytes = matchedAssetEntry?.sizeBytes ?: 0L,
                                lastModifiedMillis = matchedAssetEntry?.lastModifiedMillis ?: 0L,
                                packageName = matchedAssetEntry?.packageName,
                                versionCode = matchedAssetEntry?.versionCode ?: 0L
                            )
                        } else {
                            null
                        }
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (asset.isApk) {
                                AppIconBadge(
                                    bitmap = assetIconBitmap,
                                    contentDescription = asset.name,
                                    size = 30.dp,
                                    cornerRadius = 8.dp,
                                    fallbackIconSize = 18.dp,
                                    fallbackTint = gh.accentBright
                                )
                            } else {
                                Box(
                                    modifier = Modifier.size(30.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.FolderZip,
                                        contentDescription = null,
                                        tint = gh.warning,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = asset.name,
                                    style = MonoDetailStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                    color = gh.inkPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = Formatter.formatShortFileSize(context, asset.sizeBytes),
                                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                                    color = gh.inkMuted
                                )
                            }
                            GitHubPillBadge(
                                text = if (asset.isApk) "APK" else "ZIP",
                                textColor = if (asset.isApk) gh.accentBright else gh.warning,
                                containerColor = if (asset.isApk) gh.accentTint else gh.warningTint,
                                borderColor = (if (asset.isApk) gh.accent else gh.warning).copy(alpha = 0.35f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = gh.inkSecondary)
            }
        }
    )
}
