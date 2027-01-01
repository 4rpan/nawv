package nawv.ui.screens

import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import nawv.data.local.DownloadedFileRecord
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.ReleaseAssetCompatibility
import nawv.data.model.SavedGitHubRepo
import nawv.ui.AssetAbiCategory
import nawv.ui.GitHubAssetResolution
import nawv.ui.GitHubImportUiState
import nawv.ui.GitHubReleaseClient
import nawv.ui.ImportTaskState
import nawv.ui.LocalArchiveEntry
import nawv.ui.LocalEntryType
import nawv.ui.components.GitHubPillBadge
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@Composable
internal fun SavedGitHubReposSection(
    savedRepos: List<SavedGitHubRepo>,
    gitHubState: GitHubImportUiState,
    importTask: ImportTaskState = ImportTaskState(),
    isDownloading: Boolean,
    gitHubPatConnected: Boolean = false,
    gitHubUsername: String = "",
    exploreEntries: List<LocalArchiveEntry> = emptyList(),
    downloadedFiles: List<DownloadedFileRecord> = emptyList(),
    onDownloadLatest: (SavedGitHubRepo) -> Unit,
    onOpenDownloaded: (SavedGitHubRepo, LocalArchiveEntry?, String?) -> Unit = { repo, _, _ -> onDownloadLatest(repo) },
    onPickAssets: (SavedGitHubRepo) -> Unit,
    onOpenArtifacts: (SavedGitHubRepo) -> Unit = {},
    onOpenGitHubPatDrawer: () -> Unit = {},
    onCancelTask: () -> Unit = {},
    onInstallReadyTask: () -> Unit = {},
    onPatchApkPath: (String) -> Unit = {},
    onDismissTask: () -> Unit = {},
    onCheckRepo: (SavedGitHubRepo) -> Unit,
    onCheckAll: () -> Unit,
    onRemoveRepo: (owner: String, repo: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val isBusy = isDownloading || gitHubState.isFetchingRelease || importTask.isBusy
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
                    text = if (gitHubPatConnected) {
                        "Auto-checks every 15m"
                    } else {
                        "Auto-checks every 8h"
                    },
                    fontSize = 11.sp,
                    color = if (gitHubPatConnected) gh.inkMuted else gh.inkMuted.copy(alpha = 0.78f)
                )
            }
            if (savedRepos.isNotEmpty()) {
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
        }

        if (!gitHubPatConnected) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = gh.surfaceCard,
                border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenGitHubPatDrawer() }
                    .testTag("import_github_pat_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(gh.accentTint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Key,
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
                            text = "Connect GitHub token",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = gh.inkPrimary
                        )
                        Text(
                            text = "Faster 15m checks, private repos & Actions artifacts.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = gh.inkSecondary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = gh.accentTint,
                        border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "Setup",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = gh.accentBright,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        savedRepos.forEach { repo ->
            val isThisFetching = gitHubState.isFetchingRelease &&
                gitHubState.activeRepoKey == repo.storageKey
            val isThisChecking = isCheckingAny || gitHubState.checkingRepoKey == repo.storageKey
            val matchedApk = remember(repo, exploreEntries) {
                findMatchingApkForRepo(repo, exploreEntries)
            }
            val exactMatchedApk = remember(repo, matchedApk) {
                if (matchedApk != null && repo.lastAssetName.isNotBlank()) {
                    val nameMatches = matchedApk.rawFileName.equals(repo.lastAssetName, ignoreCase = true)
                    val sizeMatches = repo.lastAssetSizeBytes <= 0L ||
                        matchedApk.sizeBytes <= 0L ||
                        matchedApk.sizeBytes == repo.lastAssetSizeBytes
                    matchedApk.takeIf { nameMatches && sizeMatches }
                } else {
                    null
                }
            }
            val hasDownloadedRecord = remember(repo, downloadedFiles) {
                if (repo.lastAssetName.isBlank()) {
                    false
                } else {
                    downloadedFiles.any { record ->
                        val file = File(record.filePath)
                        if (!file.exists() || !file.isFile || file.length() <= 0L) return@any false
                        val nameMatches = record.fileName.equals(repo.lastAssetName, ignoreCase = true)
                        val sizeMatches = repo.lastAssetSizeBytes <= 0L ||
                            record.sizeBytes <= 0L ||
                            record.sizeBytes == repo.lastAssetSizeBytes
                        nameMatches && sizeMatches
                    }
                }
            }
            val isLatestDownloaded = repo.lastTagName.isNotBlank() && (
                (repo.isUpToDate && !repo.hasUpdateAvailable) ||
                    exactMatchedApk != null ||
                    hasDownloadedRecord
                )
            val repoTask = importTask.takeIf { it.isVisible && it.targetRepoKey == repo.storageKey }
            val localPatchPath = (exactMatchedApk ?: matchedApk)?.filePath?.takeIf {
                it.isNotBlank() && it.endsWith(".apk", ignoreCase = true) && File(it).exists()
            }
            TrackedRepoCard(
                repo = repo,
                matchedApk = matchedApk,
                repoTask = repoTask,
                isLatestDownloaded = isLatestDownloaded,
                isFetching = isThisFetching,
                isChecking = isThisChecking,
                isAnyBusy = isBusy,
                showArtifactsButton = gitHubPatConnected,
                localPatchPath = localPatchPath,
                onPrimaryAction = { knownPkg ->
                    when {
                        repo.lastTagName.isBlank() -> onCheckRepo(repo)
                        isLatestDownloaded -> onOpenDownloaded(repo, exactMatchedApk ?: matchedApk, knownPkg)
                        else -> onDownloadLatest(repo)
                    }
                },
                onCheck = { onCheckRepo(repo) },
                onPickFiles = { onPickAssets(repo) },
                onOpenArtifacts = { onOpenArtifacts(repo) },
                onCancelTask = onCancelTask,
                onInstallReadyTask = onInstallReadyTask,
                onPatchApkPath = onPatchApkPath,
                onDismissTask = onDismissTask,
                onRemove = { onRemoveRepo(repo.owner, repo.repo) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackedRepoCard(
    repo: SavedGitHubRepo,
    matchedApk: LocalArchiveEntry?,
    repoTask: ImportTaskState?,
    isLatestDownloaded: Boolean,
    isFetching: Boolean,
    isChecking: Boolean,
    isAnyBusy: Boolean,
    showArtifactsButton: Boolean,
    localPatchPath: String?,
    onPrimaryAction: (knownPackageName: String?) -> Unit,
    onCheck: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenArtifacts: () -> Unit,
    onCancelTask: () -> Unit,
    onInstallReadyTask: () -> Unit,
    onPatchApkPath: (String) -> Unit,
    onDismissTask: () -> Unit,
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
    val hasNoAssets = hasReleaseInfo && repo.lastAssetMatchKind == ReleaseAssetCompatibility.NO_ASSETS
    val isAssetUnsupported = repo.isAssetUnsupported
    val canPickFiles = repo.canPickAssetsManually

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
    val abiLabel = remember(repo.lastAssetMatchKind, repo.lastAssetAbi) {
        when (repo.lastAssetMatchKind) {
            ReleaseAssetCompatibility.SPLIT_ABI -> repo.lastAssetAbi
            ReleaseAssetCompatibility.UNIVERSAL ->
                if (repo.lastAssetAbi.equals("universal", ignoreCase = true)) "Universal" else ""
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

    val cardBorderColor = when {
        isAssetUnsupported -> gh.warning.copy(alpha = 0.48f)
        hasUpdate -> gh.accent.copy(alpha = 0.55f)
        else -> gh.inkMuted.copy(alpha = 0.30f)
    }

    val primaryLabel = when {
        isFetching -> "Fetching…"
        isLatestDownloaded -> "Open"
        hasUpdate -> "Update"
        hasReleaseInfo -> "Download"
        else -> "Check"
    }
    val primaryEnabled = !isAnyBusy && !isChecking && !isAssetUnsupported
    val primaryEmphasized = primaryEnabled && (hasUpdate || !isUpToDate)
    val hintText = when {
        isAssetUnsupported -> repo.lastAssetHint.ifBlank {
            if (hasNoAssets) {
                "No APK or ZIP files attached to this release."
            } else {
                "No compatible ABI or universal build found. Tap Files to pick manually."
            }
        }
        (repo.lastAssetMatchKind == ReleaseAssetCompatibility.UNIVERSAL ||
            repo.lastAssetMatchKind == ReleaseAssetCompatibility.UNTAGGED) &&
            repo.lastAssetHint.isNotBlank() ->
            repo.lastAssetHint
        else -> ""
    }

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
                    verticalArrangement = Arrangement.spacedBy(3.dp)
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
                            hasReleaseInfo = hasReleaseInfo,
                            isAssetUnsupported = isAssetUnsupported,
                            hasNoAssets = hasNoAssets
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (hasUpdate) {
                            RepoMetaChip(
                                text = "${repo.downloadedTagName} → ${repo.lastTagName}",
                                textColor = gh.accentBright,
                                containerColor = gh.accentTint,
                                borderColor = gh.accent.copy(alpha = 0.35f),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        } else if (repo.lastTagName.isNotBlank()) {
                            RepoMetaChip(
                                text = repo.lastTagName,
                                textColor = gh.inkPrimary,
                                containerColor = gh.surfaceSubtle,
                                borderColor = gh.border,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        }
                        if (timeLabel.isNotBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.align(Alignment.CenterVertically)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = gh.inkMuted,
                                    modifier = Modifier.size(11.5.dp)
                                )
                                Text(
                                    text = timeLabel,
                                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                                    color = gh.inkMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        if (!hasUpdate && repo.lastTagName.isBlank() && timeLabel.isBlank()) {
                            Text(
                                text = "No release info yet",
                                style = MonoDetailStyle.copy(fontSize = 11.sp),
                                color = gh.inkMuted,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        }
                    }

                    if (repo.isPrivate || abiLabel.isNotBlank() || sizeLabel.isNotBlank() || assetKind.isNotBlank()) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (repo.isPrivate) {
                                RepoMetaChip(
                                    text = "Private",
                                    textColor = gh.warning,
                                    containerColor = gh.warningTint,
                                    borderColor = gh.warning.copy(alpha = 0.35f),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (abiLabel.isNotBlank()) {
                                val isSplit = repo.lastAssetMatchKind == ReleaseAssetCompatibility.SPLIT_ABI
                                RepoMetaChip(
                                    text = abiLabel,
                                    textColor = if (isSplit) gh.successFg else gh.accentBright,
                                    containerColor = if (isSplit) gh.successTint else gh.accentTint,
                                    borderColor = (if (isSplit) gh.successFg else gh.accent).copy(alpha = 0.35f),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (sizeLabel.isNotBlank()) {
                                RepoMetaChip(
                                    text = sizeLabel,
                                    textColor = gh.inkSecondary,
                                    containerColor = gh.surfaceSubtle,
                                    borderColor = gh.border,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            if (assetKind.isNotBlank()) {
                                RepoMetaChip(
                                    text = assetKind,
                                    textColor = gh.inkMuted,
                                    containerColor = Color.Transparent,
                                    borderColor = gh.borderMuted,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }

            if (hintText.isNotBlank()) {
                val isWarningHint = isAssetUnsupported
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isWarningHint) gh.warningTint else gh.surfaceSubtle)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                        .testTag(
                            if (isWarningHint) "github_unsupported_hint_${repo.owner}_${repo.repo}"
                            else "github_abi_hint_${repo.owner}_${repo.repo}"
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        imageVector = if (isWarningHint) Icons.Filled.WarningAmber else Icons.Outlined.Info,
                        contentDescription = null,
                        tint = if (isWarningHint) gh.warning else gh.inkSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = hintText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp
                        ),
                        color = if (isWarningHint) gh.warning else gh.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (repoTask != null) {
                InlineImportTaskCard(
                    task = repoTask,
                    onCancel = onCancelTask,
                    onInstall = onInstallReadyTask,
                    onPatch = onPatchApkPath,
                    onDismiss = onDismissTask,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                )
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
                        enabled = primaryEnabled,
                        textColor = when {
                            !primaryEnabled -> gh.inkMuted.copy(alpha = if (isAssetUnsupported) 0.72f else 1f)
                            primaryEmphasized -> Color.Black
                            else -> gh.inkPrimary
                        },
                        containerColor = when {
                            !primaryEnabled -> gh.surfaceSubtle
                            primaryEmphasized -> gh.accent
                            else -> gh.surfaceSubtle
                        },
                        borderColor = when {
                            !primaryEnabled -> gh.borderMuted
                            primaryEmphasized -> Color.Transparent
                            else -> gh.border
                        },
                        fontWeight = FontWeight.SemiBold,
                        horizontalPadding = 12.dp,
                        onClick = { onPrimaryAction(knownPackageName) },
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
                    val filesEnabled = !isAnyBusy && canPickFiles
                    val emphasizeFiles = filesEnabled && isAssetUnsupported
                    RepoPillButton(
                        text = "Files",
                        enabled = filesEnabled,
                        textColor = when {
                            !filesEnabled -> gh.inkMuted.copy(alpha = 0.72f)
                            emphasizeFiles -> gh.warning
                            else -> gh.inkSecondary
                        },
                        containerColor = if (emphasizeFiles) gh.warningTint else gh.surfaceSubtle,
                        borderColor = when {
                            !filesEnabled -> gh.borderMuted
                            emphasizeFiles -> gh.warning.copy(alpha = 0.45f)
                            else -> gh.border
                        },
                        fontWeight = if (emphasizeFiles) FontWeight.SemiBold else FontWeight.Medium,
                        horizontalPadding = 10.dp,
                        onClick = onPickFiles,
                        testTag = "github_pick_asset_${repo.owner}_${repo.repo}"
                    )
                    if (showArtifactsButton) {
                        RepoPillButton(
                            text = "CI",
                            enabled = !isAnyBusy,
                            textColor = if (isAnyBusy) gh.inkMuted else gh.inkSecondary,
                            containerColor = gh.surfaceSubtle,
                            borderColor = gh.border,
                            fontWeight = FontWeight.Medium,
                            horizontalPadding = 10.dp,
                            onClick = onOpenArtifacts,
                            testTag = "github_artifacts_${repo.owner}_${repo.repo}"
                        )
                    }
                    if (!localPatchPath.isNullOrBlank()) {
                        RepoPillButton(
                            text = "Patch",
                            enabled = !isAnyBusy,
                            textColor = if (isAnyBusy) gh.inkMuted else gh.inkSecondary,
                            containerColor = gh.surfaceSubtle,
                            borderColor = gh.border,
                            fontWeight = FontWeight.Medium,
                            horizontalPadding = 10.dp,
                            onClick = { onPatchApkPath(localPatchPath) },
                            testTag = "github_patch_${repo.owner}_${repo.repo}"
                        )
                    }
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
    hasReleaseInfo: Boolean,
    isAssetUnsupported: Boolean,
    hasNoAssets: Boolean
) {
    val gh = LocalGitHubColors.current
    val (dotColor, label, textColor) = when {
        isChecking -> Triple(gh.accentBright, "Checking…", gh.accentBright)
        hasNoAssets -> Triple(gh.warning, "No files", gh.warning)
        isAssetUnsupported -> Triple(gh.warning, "Unsupported", gh.warning)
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
            fontWeight = if (hasUpdate || isAssetUnsupported) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun RepoMetaChip(
    text: String,
    textColor: Color,
    containerColor: Color,
    borderColor: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
        border = BorderStroke(0.65.dp, borderColor)
    ) {
        Text(
            text = text,
            style = MonoDetailStyle.copy(
                fontSize = 10.5.sp,
                fontWeight = fontWeight,
                lineHeight = 13.sp
            ),
            color = textColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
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
    resolution: GitHubAssetResolution? = null,
    deviceAbis: List<String> = emptyList(),
    exploreEntries: List<LocalArchiveEntry> = emptyList(),
    onSelectAsset: (GitHubReleaseAsset) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    val effectiveAbis = remember(deviceAbis) {
        deviceAbis.ifEmpty { Build.SUPPORTED_ABIS?.toList().orEmpty() }
    }
    val effectiveResolution = remember(release, resolution, effectiveAbis) {
        resolution ?: GitHubReleaseClient.resolvePreferredAsset(release, effectiveAbis)
    }
    val isUnsupportedRelease = !effectiveResolution.isSupported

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
                        textColor = if (isUnsupportedRelease) gh.warning else gh.successFg,
                        containerColor = if (isUnsupportedRelease) gh.warningTint else gh.successTint,
                        borderColor = (if (isUnsupportedRelease) gh.warning else gh.success).copy(alpha = 0.35f)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isUnsupportedRelease) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(gh.warningTint)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                            .testTag("github_picker_unsupported_banner"),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = gh.warning,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(16.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "No matching ABI or universal build",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = gh.warning
                            )
                            Text(
                                text = "Pick a file below if you still want to try installing it, or tap Not now.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                                color = gh.inkSecondary
                            )
                        }
                    }
                } else if (effectiveResolution.usedUniversalFallback && effectiveResolution.hintMessage.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(gh.surfaceSubtle)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = gh.inkSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = effectiveResolution.hintMessage,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = gh.inkSecondary
                        )
                    }
                }

                Text(
                    text = if (isUnsupportedRelease) {
                        "Available release files:"
                    } else {
                        "Select a release file to download:"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkMuted
                )

                release.assets.forEach { asset ->
                    val classification = remember(asset, effectiveAbis) {
                        GitHubReleaseClient.classifyAsset(asset, effectiveAbis)
                    }
                    val isRecommended = effectiveResolution.preferredAsset?.downloadUrl == asset.downloadUrl
                    val rowBorderColor = when {
                        isRecommended && classification.category == AssetAbiCategory.SPLIT_ABI_MATCH ->
                            gh.success.copy(alpha = 0.45f)
                        isRecommended ->
                            gh.accent.copy(alpha = 0.4f)
                        classification.category == AssetAbiCategory.INCOMPATIBLE_ABI ->
                            gh.warning.copy(alpha = 0.28f)
                        else -> gh.border
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = gh.surfaceCard,
                        border = BorderStroke(0.75.dp, rowBorderColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectAsset(asset) }
                            .testTag("github_asset_option_${asset.name}")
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
                                    fallbackTint = if (classification.isSupported) gh.accentBright else gh.warning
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
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = asset.name,
                                    style = MonoDetailStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                    color = gh.inkPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val abiBadgeText = when (classification.category) {
                                    AssetAbiCategory.INCOMPATIBLE_ABI ->
                                        "${classification.abiBadgeLabel} · Not supported"
                                    else -> classification.abiBadgeLabel
                                }
                                if (classification.category == AssetAbiCategory.INCOMPATIBLE_ABI) {
                                    Text(
                                        text = Formatter.formatShortFileSize(context, asset.sizeBytes),
                                        style = MonoDetailStyle.copy(fontSize = 11.sp),
                                        color = gh.inkMuted
                                    )
                                    if (abiBadgeText.isNotBlank()) {
                                        GitHubPillBadge(
                                            text = abiBadgeText,
                                            textColor = gh.warning,
                                            containerColor = gh.warningTint,
                                            borderColor = gh.warning.copy(alpha = 0.35f)
                                        )
                                    }
                                } else {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = Formatter.formatShortFileSize(context, asset.sizeBytes),
                                            style = MonoDetailStyle.copy(fontSize = 11.sp),
                                            color = gh.inkMuted
                                        )
                                        if (abiBadgeText.isNotBlank()) {
                                            val (badgeColor, badgeBg) = when (classification.category) {
                                                AssetAbiCategory.SPLIT_ABI_MATCH -> gh.successFg to gh.successTint
                                                AssetAbiCategory.UNIVERSAL_EXPLICIT -> gh.accentBright to gh.accentTint
                                                else -> gh.inkSecondary to gh.surfaceSubtle
                                            }
                                            GitHubPillBadge(
                                                text = abiBadgeText,
                                                textColor = badgeColor,
                                                containerColor = badgeBg,
                                                borderColor = badgeColor.copy(alpha = 0.35f)
                                            )
                                        }
                                    }
                                }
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
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("github_asset_picker_dismiss")
            ) {
                Text(
                    text = if (isUnsupportedRelease) "Not now" else "Cancel",
                    color = gh.inkSecondary
                )
            }
        }
    )
}
