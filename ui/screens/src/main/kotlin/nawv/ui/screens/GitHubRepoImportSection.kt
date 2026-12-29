package nawv.ui.screens

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Android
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.SavedGitHubRepo
import nawv.ui.GitHubImportUiState
import nawv.ui.components.GitHubCard
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@Composable
fun GitHubRepoImportSection(
    savedRepos: List<SavedGitHubRepo>,
    gitHubState: GitHubImportUiState,
    isDownloading: Boolean,
    onAddAndDownload: (owner: String, repo: String, onError: (String) -> Unit) -> Unit,
    onDownloadLatest: (SavedGitHubRepo) -> Unit,
    onPickAssets: (SavedGitHubRepo) -> Unit,
    onRemoveRepo: (owner: String, repo: String) -> Unit,
    onSelectAsset: (GitHubLatestRelease, GitHubReleaseAsset) -> Unit,
    onDismissAssetPicker: () -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    var ownerText by rememberSaveable { mutableStateOf("") }
    var repoText by rememberSaveable { mutableStateOf("") }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }

    val validatedRef = remember(ownerText, repoText) {
        GitHubRepoRef.create(ownerText, repoText)
    }
    val isBusy = isDownloading || gitHubState.isFetchingRelease
    val displayError = localError ?: gitHubState.errorMessage

    val handleOwnerChange: (String) -> Unit = { input ->
        localError = null
        onClearError()
        val parsedFull = if (input.contains('/')) GitHubRepoRef.parseFromText(input) else null
        if (parsedFull != null) {
            ownerText = parsedFull.owner
            repoText = parsedFull.repo
        } else {
            ownerText = input.trimStart()
        }
    }

    val handleRepoChange: (String) -> Unit = { input ->
        localError = null
        onClearError()
        val parsedFull = if (input.contains('/')) GitHubRepoRef.parseFromText(input) else null
        if (parsedFull != null) {
            ownerText = parsedFull.owner
            repoText = parsedFull.repo
        } else {
            repoText = input.trimStart()
        }
    }

    val handleSubmit: () -> Unit = {
        localError = null
        val ref = GitHubRepoRef.create(ownerText, repoText)
            ?: GitHubRepoRef.parseFromText(ownerText)
        if (ref == null) {
            localError = "Enter a valid GitHub username and repository name (e.g. 4rpan / nawv)."
        } else {
            ownerText = ref.owner
            repoText = ref.repo
            onAddAndDownload(ref.owner, ref.repo) { errMsg ->
                localError = errMsg
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "GITHUB REPOSITORY",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.9.sp,
                color = gh.inkMuted
            )
            AnimatedVisibility(
                visible = validatedRef != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                GitHubPillBadge(
                    text = validatedRef?.fullName.orEmpty(),
                    textColor = gh.accentBright,
                    containerColor = gh.accentTint,
                    borderColor = gh.accent.copy(alpha = 0.35f)
                )
            }
        }

        Text(
            text = "Add a public GitHub repository to download its latest release APK or ZIP automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = gh.inkMuted
        )

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val useTwoColumns = maxWidth >= 340.dp
            if (useTwoColumns) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = ownerText,
                        onValueChange = handleOwnerChange,
                        label = { Text("Username", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        placeholder = {
                            Text("e.g. 4rpan", style = MonoDetailStyle.copy(fontSize = 12.sp), color = gh.inkMuted)
                        },
                        singleLine = true,
                        enabled = !isBusy,
                        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_github_owner_input")
                    )
                    OutlinedTextField(
                        value = repoText,
                        onValueChange = handleRepoChange,
                        label = { Text("Repo name", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        placeholder = {
                            Text("e.g. nawv", style = MonoDetailStyle.copy(fontSize = 12.sp), color = gh.inkMuted)
                        },
                        singleLine = true,
                        enabled = !isBusy,
                        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_github_repo_input")
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = ownerText,
                        onValueChange = handleOwnerChange,
                        label = { Text("Username") },
                        placeholder = {
                            Text("e.g. 4rpan", style = MonoDetailStyle.copy(fontSize = 12.sp), color = gh.inkMuted)
                        },
                        singleLine = true,
                        enabled = !isBusy,
                        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_github_owner_input")
                    )
                    OutlinedTextField(
                        value = repoText,
                        onValueChange = handleRepoChange,
                        label = { Text("Repo name") },
                        placeholder = {
                            Text("e.g. nawv", style = MonoDetailStyle.copy(fontSize = 12.sp), color = gh.inkMuted)
                        },
                        singleLine = true,
                        enabled = !isBusy,
                        textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                        colors = gitHubInputColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_github_repo_input")
                    )
                }
            }
        }

        AnimatedVisibility(visible = displayError != null) {
            displayError?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.dangerTint,
                    border = BorderStroke(0.75.dp, gh.danger.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = gh.danger,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.inkPrimary
                        )
                    }
                }
            }
        }

        GitHubPrimaryButton(
            text = if (gitHubState.isFetchingRelease) "Fetching latest release…" else "Add & download latest",
            icon = if (gitHubState.isFetchingRelease) Icons.Filled.Sync else Icons.Filled.Download,
            enabled = ownerText.isNotBlank() && repoText.isNotBlank() && !isBusy,
            containerColor = gh.accent,
            onClick = handleSubmit,
            modifier = Modifier.fillMaxWidth(),
            testTag = "import_github_add_button"
        )

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SAVED REPOSITORIES",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.9.sp,
                color = gh.inkMuted
            )
            if (savedRepos.isNotEmpty()) {
                GitHubPillBadge(
                    text = "${savedRepos.size}",
                    textColor = gh.inkSecondary,
                    containerColor = gh.surfaceSubtle,
                    borderColor = gh.border
                )
            }
        }

        if (savedRepos.isEmpty()) {
            GitHubCard(
                containerColor = gh.surfaceCard,
                contentPadding = PaddingValues(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = gh.surfaceSubtle,
                        border = BorderStroke(0.75.dp, gh.border),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Code,
                                contentDescription = null,
                                tint = gh.inkMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "No repositories added yet",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = gh.inkPrimary
                        )
                        Text(
                            text = "Enter owner and repo above or open nawv://github/<owner>/<repo>",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.inkMuted
                        )
                    }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                savedRepos.forEach { repo ->
                    val isThisFetching = gitHubState.isFetchingRelease &&
                        gitHubState.activeRepoKey == repo.storageKey
                    SavedGitHubRepoCard(
                        repo = repo,
                        isFetching = isThisFetching,
                        isAnyBusy = isBusy,
                        onDownloadLatest = { onDownloadLatest(repo) },
                        onPickAssets = { onPickAssets(repo) },
                        onRemove = { onRemoveRepo(repo.owner, repo.repo) },
                        sizeLabel = if (repo.lastAssetSizeBytes > 0L) {
                            Formatter.formatShortFileSize(context, repo.lastAssetSizeBytes)
                        } else {
                            ""
                        }
                    )
                }
            }
        }

        // Deep link quick reference
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = gh.canvasDeep,
            border = BorderStroke(0.75.dp, gh.borderMuted),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "SUPPORTED nawv:// LINKS",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    color = gh.inkMuted
                )
                Text(
                    text = "nawv://github/<owner>/<repo>",
                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                    color = gh.accentBright
                )
                Text(
                    text = "nawv://download?url=https://example.com/app.apk",
                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                    color = gh.inkSecondary
                )
            }
        }
    }

    gitHubState.latestRelease?.let { release ->
        GitHubAssetPickerDialog(
            release = release,
            onSelectAsset = { asset -> onSelectAsset(release, asset) },
            onDismiss = onDismissAssetPicker
        )
    }
}

@Composable
private fun SavedGitHubRepoCard(
    repo: SavedGitHubRepo,
    isFetching: Boolean,
    isAnyBusy: Boolean,
    sizeLabel: String,
    onDownloadLatest: () -> Unit,
    onPickAssets: () -> Unit,
    onRemove: () -> Unit
) {
    val gh = LocalGitHubColors.current
    GitHubCard(
        contentPadding = PaddingValues(14.dp),
        modifier = Modifier.testTag("saved_github_repo_${repo.owner}_${repo.repo}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = gh.accentTint,
                border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.3f)),
                modifier = Modifier.size(38.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isFetching) {
                        CircularProgressIndicator(
                            color = gh.accentBright,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Code,
                            contentDescription = null,
                            tint = gh.accentBright,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = repo.fullName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = gh.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (repo.lastTagName.isNotBlank()) {
                        GitHubPillBadge(
                            text = repo.lastTagName,
                            textColor = gh.successFg,
                            containerColor = gh.successTint,
                            borderColor = gh.success.copy(alpha = 0.35f)
                        )
                    }
                    if (sizeLabel.isNotBlank()) {
                        Text(
                            text = sizeLabel,
                            style = MonoDetailStyle.copy(fontSize = 11.sp),
                            color = gh.inkMuted,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (repo.lastAssetName.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = repo.lastAssetName,
                style = MonoDetailStyle.copy(fontSize = 11.sp),
                color = gh.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            GitHubSecondaryButton(
                text = if (isFetching) "Checking…" else "Download latest",
                icon = Icons.Filled.Download,
                enabled = !isAnyBusy,
                textColor = gh.accentBright,
                borderColor = gh.accent.copy(alpha = 0.45f),
                containerColor = gh.accentTint,
                onClick = onDownloadLatest,
                modifier = Modifier.weight(1f),
                testTag = "github_download_latest_${repo.owner}_${repo.repo}"
            )
            IconButton(
                enabled = !isAnyBusy,
                onClick = onPickAssets,
                modifier = Modifier.testTag("github_pick_asset_${repo.owner}_${repo.repo}")
            ) {
                Icon(
                    imageVector = Icons.Filled.List,
                    contentDescription = "Choose release asset",
                    tint = if (isAnyBusy) gh.inkMuted else gh.inkSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                enabled = !isAnyBusy,
                onClick = onRemove,
                modifier = Modifier.testTag("github_remove_repo_${repo.owner}_${repo.repo}")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Remove repository",
                    tint = if (isAnyBusy) gh.inkMuted else gh.danger,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun GitHubAssetPickerDialog(
    release: GitHubLatestRelease,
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
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (asset.isApk) Icons.Filled.Android else Icons.Filled.FolderZip,
                                contentDescription = null,
                                tint = if (asset.isApk) gh.accentBright else gh.warning,
                                modifier = Modifier.size(20.dp)
                            )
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
