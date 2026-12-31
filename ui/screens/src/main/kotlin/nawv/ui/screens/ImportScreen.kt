package nawv.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import nawv.data.local.DownloadedFileRecord
import nawv.data.model.ErrorReport
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.GitHubRepoRef
import nawv.data.model.SavedGitHubRepo
import nawv.ui.GitHubImportUiState
import nawv.ui.LocalArchiveEntry
import nawv.ui.NawvDeepLink
import nawv.ui.NawvDeepLinkParser
import nawv.ui.PendingRedownloadPrompt
import nawv.ui.RemoteDownloadKind
import nawv.ui.RemoteDownloadUiState
import nawv.ui.components.ErrorReportBanner
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle
import java.io.File

private enum class LinkPrefix(
    val label: String,
    val defaultScheme: String,
    val placeholder: String
) {
    WEB("http/https", "https://", "example.com/app.apk"),
    GITHUB("https://github.com/", "https://github.com/", "owner/repo")
}

private enum class ImportProtocol {
    NONE,
    NAWV,
    HTTP,
    GITHUB_REPO,
    UNIMPLEMENTED
}

private data class ParsedImportLink(
    val protocol: ImportProtocol,
    val resolvedUrl: String,
    val badgeLabel: String,
    val gitHubRepoRef: GitHubRepoRef? = null
)

private fun isDirectGitHubAssetUrl(rawUrl: String): Boolean {
    val cleanPath = rawUrl.substringBefore('?').substringBefore('#').lowercase()
    return cleanPath.contains("/releases/download/") ||
        cleanPath.endsWith(".apk") ||
        cleanPath.endsWith(".zip")
}

private fun isSpecialUnprefixedScheme(raw: String): Boolean {
    val lower = raw.trim().lowercase()
    return lower.startsWith("nawv://") ||
        lower.startsWith("ftp://") ||
        lower.startsWith("magnet:?")
}

private data class SplitPrefixResult(
    val prefix: LinkPrefix,
    val body: String,
    val isExplicitHttp: Boolean? = null
)

private fun splitPrefixFromInput(
    raw: String,
    currentPrefix: LinkPrefix
): SplitPrefixResult {
    val trimmed = raw.trimStart()
    val lower = trimmed.lowercase()
    return when {
        lower.startsWith("https://github.com/") ->
            SplitPrefixResult(LinkPrefix.GITHUB, trimmed.substring("https://github.com/".length), false)
        lower.startsWith("https://www.github.com/") ->
            SplitPrefixResult(LinkPrefix.GITHUB, trimmed.substring("https://www.github.com/".length), false)
        lower.startsWith("http://github.com/") ->
            SplitPrefixResult(LinkPrefix.GITHUB, trimmed.substring("http://github.com/".length), true)
        lower.startsWith("http://www.github.com/") ->
            SplitPrefixResult(LinkPrefix.GITHUB, trimmed.substring("http://www.github.com/".length), true)
        currentPrefix == LinkPrefix.WEB && lower.startsWith("github.com/") ->
            SplitPrefixResult(LinkPrefix.GITHUB, trimmed.substring("github.com/".length), false)
        currentPrefix == LinkPrefix.WEB && lower.startsWith("www.github.com/") ->
            SplitPrefixResult(LinkPrefix.GITHUB, trimmed.substring("www.github.com/".length), false)
        lower.startsWith("https://") ->
            SplitPrefixResult(LinkPrefix.WEB, trimmed.substring("https://".length), false)
        lower.startsWith("http://") ->
            SplitPrefixResult(LinkPrefix.WEB, trimmed.substring("http://".length), true)
        else -> SplitPrefixResult(currentPrefix, raw, null)
    }
}

private fun buildFullLink(
    prefix: LinkPrefix,
    body: String,
    explicitHttp: Boolean
): String {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return ""
    if (isSpecialUnprefixedScheme(trimmed)) return trimmed
    val split = splitPrefixFromInput(trimmed, prefix)
    val cleanBody = split.body.trim()
    if (cleanBody.isEmpty()) return ""
    val useHttp = split.isExplicitHttp ?: explicitHttp
    val scheme = when (split.prefix) {
        LinkPrefix.GITHUB -> if (useHttp) "http://github.com/" else "https://github.com/"
        LinkPrefix.WEB -> if (useHttp) "http://" else "https://"
    }
    return "$scheme$cleanBody"
}

private fun parseImportLink(
    prefix: LinkPrefix,
    body: String,
    explicitHttp: Boolean
): ParsedImportLink {
    val trimmedBody = body.trim()
    if (trimmedBody.isEmpty()) {
        return ParsedImportLink(ImportProtocol.NONE, "", "")
    }
    val fullUrl = buildFullLink(prefix, trimmedBody, explicitHttp)
    val lower = fullUrl.lowercase()
    return when {
        lower.startsWith("nawv://") -> {
            val label = when (NawvDeepLinkParser.parse(fullUrl)) {
                is NawvDeepLink.GitHubRepoLatest -> "NAWV · GITHUB"
                is NawvDeepLink.DownloadUrl -> "NAWV · DOWNLOAD"
                is NawvDeepLink.OpenTab -> "NAWV · NAV"
                is NawvDeepLink.Invalid -> "NAWV · INVALID"
            }
            ParsedImportLink(ImportProtocol.NAWV, fullUrl, label)
        }
        lower.startsWith("https://github.com/") || lower.startsWith("http://github.com/") -> {
            val directAsset = isDirectGitHubAssetUrl(fullUrl)
            val repoRef = if (!directAsset) GitHubRepoRef.parseFromText(fullUrl) else null
            if (repoRef != null) {
                ParsedImportLink(
                    protocol = ImportProtocol.GITHUB_REPO,
                    resolvedUrl = fullUrl,
                    badgeLabel = "GITHUB · ${repoRef.fullName}",
                    gitHubRepoRef = repoRef
                )
            } else {
                ParsedImportLink(
                    protocol = ImportProtocol.HTTP,
                    resolvedUrl = fullUrl,
                    badgeLabel = if (directAsset) "GITHUB · ASSET" else "GITHUB"
                )
            }
        }
        lower.startsWith("https://") -> ParsedImportLink(ImportProtocol.HTTP, fullUrl, "HTTPS")
        lower.startsWith("http://") -> ParsedImportLink(ImportProtocol.HTTP, fullUrl, "HTTP")
        lower.startsWith("ftp://") -> ParsedImportLink(ImportProtocol.UNIMPLEMENTED, fullUrl, "FTP · Unsupported")
        lower.startsWith("magnet:?") -> ParsedImportLink(ImportProtocol.UNIMPLEMENTED, fullUrl, "MAGNET · Unsupported")
        else -> ParsedImportLink(ImportProtocol.NONE, fullUrl, "")
    }
}

@Composable
fun ImportScreen(
    isExtractingZip: Boolean = false,
    remoteDownload: RemoteDownloadUiState = RemoteDownloadUiState(),
    prefilledUrl: String? = null,
    savedGitHubRepos: List<SavedGitHubRepo> = emptyList(),
    gitHubImportState: GitHubImportUiState = GitHubImportUiState(),
    gitHubPatConnected: Boolean = false,
    gitHubUsername: String = "",
    gitHubRateLimitRemaining: Int = -1,
    gitHubRateLimitLimit: Int = -1,
    exploreEntries: List<LocalArchiveEntry> = emptyList(),
    downloadedFiles: List<DownloadedFileRecord> = emptyList(),
    pendingRedownload: PendingRedownloadPrompt? = null,
    onConfirmRedownload: () -> Unit = {},
    onOpenExistingDownload: () -> Unit = {},
    onDismissRedownload: () -> Unit = {},
    onConsumePrefilledUrl: () -> Unit = {},
    onPickLocalApk: (Uri) -> Unit,
    onImportZipFile: (file: File, onError: (String) -> Unit) -> Unit = { _, _ -> },
    onDownloadRemoteUrl: (url: String, onError: (String) -> Unit) -> Unit = { _, _ -> },
    onOpenNawvUrl: (url: String, onError: (String) -> Unit) -> Unit = { _, _ -> },
    onAddAndDownloadGitHubRepo: (owner: String, repo: String, onError: (String) -> Unit) -> Unit = { _, _, _ -> },
    onDownloadLatestGitHubRepo: (SavedGitHubRepo) -> Unit = {},
    onOpenDownloadedGitHubRepo: (SavedGitHubRepo, LocalArchiveEntry?, String?) -> Unit = { repo, _, _ ->
        onDownloadLatestGitHubRepo(repo)
    },
    onPickGitHubAssets: (SavedGitHubRepo) -> Unit = {},
    onCheckGitHubRepo: (SavedGitHubRepo) -> Unit = {},
    onCheckAllGitHubRepos: () -> Unit = {},
    onRemoveGitHubRepo: (owner: String, repo: String) -> Unit = { _, _ -> },
    onSelectGitHubAsset: (GitHubLatestRelease, GitHubReleaseAsset) -> Unit = { _, _ -> },
    onDismissGitHubAssetPicker: () -> Unit = {},
    onClearGitHubError: () -> Unit = {},
    onCancelRemoteDownload: () -> Unit = {},
    onOpenGitHubPatDrawer: () -> Unit = {},
    onNotify: (String) -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current

    var selectedPrefixName by rememberSaveable { mutableStateOf(LinkPrefix.WEB.name) }
    val selectedPrefix = remember(selectedPrefixName) {
        LinkPrefix.entries.firstOrNull { it.name == selectedPrefixName } ?: LinkPrefix.WEB
    }
    var explicitHttpScheme by rememberSaveable { mutableStateOf(false) }
    var urlText by rememberSaveable { mutableStateOf("") }
    var inlineError by rememberSaveable { mutableStateOf<String?>(null) }

    val parsedLink = remember(selectedPrefix, urlText, explicitHttpScheme) {
        parseImportLink(selectedPrefix, urlText, explicitHttpScheme)
    }
    val isNawvLink = parsedLink.protocol == ImportProtocol.NAWV
    val isUnimplemented = parsedLink.protocol == ImportProtocol.UNIMPLEMENTED
    val isBusy = isExtractingZip || remoteDownload.isDownloading || gitHubImportState.isFetchingRelease
    val activeError = inlineError ?: gitHubImportState.errorMessage

    val selectPrefix: (LinkPrefix) -> Unit = { next ->
        val previous = selectedPrefix
        selectedPrefixName = next.name
        inlineError = null
        onClearGitHubError()
        val trimmed = urlText.trim()
        if (trimmed.isNotEmpty() && !isSpecialUnprefixedScheme(trimmed)) {
            val split = splitPrefixFromInput(trimmed, previous)
            urlText = split.body
            split.isExplicitHttp?.let { explicitHttpScheme = it }
        }
    }

    val applyRawLinkText: (String) -> Unit = { incoming ->
        inlineError = null
        onClearGitHubError()
        if (incoming.isBlank()) {
            urlText = ""
            explicitHttpScheme = false
        } else if (isSpecialUnprefixedScheme(incoming)) {
            urlText = incoming
            explicitHttpScheme = false
        } else {
            val split = splitPrefixFromInput(incoming, selectedPrefix)
            urlText = split.body
            split.isExplicitHttp?.let { explicitHttpScheme = it }
            if (split.prefix != selectedPrefix) {
                selectedPrefixName = split.prefix.name
            }
        }
    }

    LaunchedEffect(prefilledUrl) {
        if (!prefilledUrl.isNullOrBlank()) {
            applyRawLinkText(prefilledUrl)
            onConsumePrefilledUrl()
        }
    }

    LaunchedEffect(remoteDownload.errorMessage) {
        if (!remoteDownload.errorMessage.isNullOrBlank()) {
            inlineError = remoteDownload.errorMessage
        }
    }

    val actionLabel = when {
        remoteDownload.isDownloading -> "Downloading…"
        gitHubImportState.isFetchingRelease -> "Fetching…"
        isExtractingZip -> "Extracting…"
        isNawvLink -> "Open"
        else -> "Download"
    }
    val actionIcon = if (gitHubImportState.isFetchingRelease) {
        Icons.Filled.Sync
    } else {
        Icons.Filled.Download
    }

    val apkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            inlineError = null
            onPickLocalApk(uri)
        }
    }

    val handleSubmit: () -> Unit = {
        inlineError = null
        onClearGitHubError()
        when (parsedLink.protocol) {
            ImportProtocol.NAWV -> {
                onOpenNawvUrl(parsedLink.resolvedUrl) { errMsg ->
                    inlineError = errMsg
                }
            }
            ImportProtocol.GITHUB_REPO -> {
                val ref = parsedLink.gitHubRepoRef
                if (ref != null) {
                    onAddAndDownloadGitHubRepo(ref.owner, ref.repo) { errMsg ->
                        inlineError = errMsg
                    }
                } else {
                    val msg = "Enter a valid GitHub repository (owner/repo)."
                    inlineError = msg
                    onNotify(msg)
                }
            }
            ImportProtocol.HTTP -> {
                onDownloadRemoteUrl(parsedLink.resolvedUrl) { errMsg ->
                    inlineError = errMsg
                }
            }
            ImportProtocol.UNIMPLEMENTED -> {
                val msg = if (parsedLink.resolvedUrl.lowercase().startsWith("ftp://")) {
                    "FTP downloads are not implemented yet."
                } else {
                    "Magnet links are not implemented yet."
                }
                inlineError = msg
                onNotify(msg)
            }
            ImportProtocol.NONE -> {
                val msg = "Enter a valid link or GitHub repository."
                inlineError = msg
                onNotify(msg)
            }
        }
    }

    pendingRedownload?.let { prompt ->
        val sizeLabel = if (prompt.existingSizeBytes > 0L) {
            Formatter.formatShortFileSize(context, prompt.existingSizeBytes)
        } else {
            ""
        }
        val existingLabel = if (prompt.kind == RemoteDownloadKind.ZIP) {
            "Extract existing file"
        } else {
            "Open existing file"
        }
        AlertDialog(
            onDismissRequest = onDismissRedownload,
            containerColor = gh.surfaceOverlay,
            titleContentColor = gh.inkPrimary,
            textContentColor = gh.inkSecondary,
            shape = RoundedCornerShape(16.dp),
            title = {
                Text(
                    text = "Already downloaded",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = buildString {
                            append(prompt.fileName)
                            if (sizeLabel.isNotEmpty()) append(" ($sizeLabel)")
                            append(" is already saved in ${prompt.folderLabel}.")
                        },
                        style = MonoDetailStyle.copy(fontSize = 12.sp),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "Do you want to download it again?",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    GitHubPrimaryButton(
                        text = "Download again",
                        icon = Icons.Filled.Download,
                        containerColor = gh.accent,
                        onClick = onConfirmRedownload,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "import_confirm_redownload_button"
                    )
                    GitHubSecondaryButton(
                        text = existingLabel,
                        icon = Icons.Filled.FileOpen,
                        onClick = onOpenExistingDownload,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "import_open_existing_button"
                    )
                    TextButton(
                        onClick = onDismissRedownload,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_cancel_redownload_button")
                    ) {
                        Text(text = "Cancel", color = gh.inkMuted)
                    }
                }
            },
            confirmButton = {}
        )
    }

    gitHubImportState.latestRelease?.let { release ->
        GitHubAssetPickerDialog(
            release = release,
            resolution = gitHubImportState.latestResolution,
            deviceAbis = gitHubImportState.deviceAbis,
            exploreEntries = exploreEntries,
            onSelectAsset = { asset -> onSelectGitHubAsset(release, asset) },
            onDismiss = onDismissGitHubAssetPicker
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = 104.dp)
            .testTag("import_screen_list")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(
                text = "Import",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp
                ),
                color = gh.inkPrimary
            )
            Text(
                text = "Local APK or download from a link",
                style = MaterialTheme.typography.bodySmall,
                color = gh.inkMuted
            )
        }
        HorizontalDivider(thickness = 0.75.dp, color = gh.border)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !isBusy) {
                    apkPicker.launch(arrayOf("application/vnd.android.package-archive"))
                }
                .padding(horizontal = 16.dp, vertical = 16.dp)
                .testTag("import_pick_apk_button"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = gh.accentTint,
                border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.32f)),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.UploadFile,
                        contentDescription = "Pick local APK",
                        tint = gh.accentBright,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Pick local APK",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = gh.inkPrimary
                )
                Text(
                    text = "Opens in Sign & Install drawer",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkMuted
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = gh.inkMuted
            )
        }
        HorizontalDivider(thickness = 0.75.dp, color = gh.border)

        // Unified "Download from Link" section
        Column(
            modifier = Modifier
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
                    text = "Download from Link",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = gh.inkPrimary
                )
                AnimatedVisibility(
                    visible = parsedLink.badgeLabel.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    val isWarning = parsedLink.protocol == ImportProtocol.UNIMPLEMENTED ||
                        parsedLink.badgeLabel == "NAWV · INVALID"
                    GitHubPillBadge(
                        text = parsedLink.badgeLabel,
                        textColor = if (isWarning) gh.warning else gh.accentBright,
                        containerColor = if (isWarning) gh.warningTint else gh.accentTint,
                        borderColor = (if (isWarning) gh.warning else gh.accent).copy(alpha = 0.35f)
                    )
                }
            }

            // Two-pill mode selector: http/https or https://github.com/
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(999.dp))
                    .background(gh.canvasDeep)
                    .padding(4.dp)
                    .testTag("import_prefix_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LinkPrefix.entries.forEach { prefix ->
                    val isSelected = selectedPrefix == prefix
                    Surface(
                        onClick = { selectPrefix(prefix) },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(999.dp),
                        color = if (isSelected) gh.accentTint else gh.surfaceSubtle.copy(alpha = 0.45f),
                        border = BorderStroke(
                            width = 0.75.dp,
                            color = if (isSelected) gh.accent.copy(alpha = 0.55f) else gh.borderMuted
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("import_prefix_${prefix.name.lowercase()}")
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = prefix.label,
                                style = MonoDetailStyle.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (isSelected) gh.accentBright else gh.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = urlText,
                onValueChange = { incoming ->
                    applyRawLinkText(incoming)
                },
                placeholder = {
                    Text(
                        text = selectedPrefix.placeholder,
                        style = MonoDetailStyle.copy(fontSize = 12.sp),
                        color = gh.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                enabled = !isBusy,
                isError = activeError != null,
                textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                colors = gitHubInputColors(),
                shape = RoundedCornerShape(12.dp),
                trailingIcon = if (urlText.isNotEmpty() && !isBusy) {
                    {
                        IconButton(
                            onClick = {
                                urlText = ""
                                explicitHttpScheme = false
                                inlineError = null
                                onClearGitHubError()
                            },
                            modifier = Modifier.testTag("import_clear_url_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear link",
                                tint = gh.inkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("import_url_input")
            )

            AnimatedVisibility(
                visible = selectedPrefix == LinkPrefix.GITHUB ||
                    parsedLink.protocol == ImportProtocol.GITHUB_REPO
            ) {
                Text(
                    text = if (gitHubPatConnected) {
                        "Tip: Any GitHub URL (public or private) is automatically added to your tracking list."
                    } else {
                        "Tip: Any GitHub URL or owner/repo is automatically added to your tracking list."
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = gh.inkSecondary,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .testTag("import_github_tip")
                )
            }

            // GitHub rate limit & GraphQL PAT prompt (or connected status pill)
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
                                text = "GitHub limits 60 req/hr per IP",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = gh.inkPrimary
                            )
                            Text(
                                text = "Set up a PAT to use optimized GraphQL API requests, private repos & 15m checks.",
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
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.successTint.copy(alpha = 0.45f),
                    border = BorderStroke(0.75.dp, gh.successFg.copy(alpha = 0.3f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenGitHubPatDrawer() }
                        .testTag("import_github_connected_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = gh.successFg,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = buildString {
                                append("GitHub connected")
                                if (gitHubUsername.isNotBlank()) append(" as @$gitHubUsername")
                                append(" · GraphQL")
                                if (gitHubRateLimitRemaining >= 0 && gitHubRateLimitLimit > 0) {
                                    append(" ($gitHubRateLimitRemaining/$gitHubRateLimitLimit)")
                                }
                            },
                            style = MonoDetailStyle.copy(fontSize = 11.sp),
                            color = gh.successFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Active download progress card
            AnimatedVisibility(visible = remoteDownload.isDownloading) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = gh.surfaceCard,
                    border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.4f)),
                    modifier = Modifier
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
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            ) {
                                Text(
                                    text = remoteDownload.fileName.ifBlank { "Downloading…" },
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = gh.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val readText = Formatter.formatShortFileSize(context, remoteDownload.bytesRead)
                                val sizeSummary = if (remoteDownload.totalBytes > 0L) {
                                    val totalText = Formatter.formatShortFileSize(context, remoteDownload.totalBytes)
                                    val pct = ((remoteDownload.progressFraction ?: 0f) * 100).toInt()
                                    "$readText / $totalText · $pct%"
                                } else {
                                    readText
                                }
                                Text(
                                    text = sizeSummary,
                                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                                    color = gh.inkSecondary
                                )
                            }
                            GitHubSecondaryButton(
                                text = "Cancel",
                                onClick = onCancelRemoteDownload,
                                testTag = "import_cancel_download_button"
                            )
                        }
                        val fraction = remoteDownload.progressFraction
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                color = gh.accent,
                                trackColor = gh.surfaceSubtle,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                            )
                        } else {
                            LinearProgressIndicator(
                                color = gh.accent,
                                trackColor = gh.surfaceSubtle,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = activeError != null) {
                activeError?.let { message ->
                    ErrorReportBanner(
                        report = ErrorReport.fromMessage(
                            message = message,
                            stage = if (parsedLink.protocol == ImportProtocol.GITHUB_REPO) "github_release" else "import_url"
                        ),
                        onNotify = onNotify
                    )
                }
            }

            // Action row: small paste icon button + big download button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val pasted = cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                        if (pasted.isNotEmpty()) {
                            applyRawLinkText(pasted)
                        } else {
                            onNotify("Clipboard is empty")
                        }
                    },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(12.dp),
                    color = gh.surfaceSubtle,
                    border = BorderStroke(0.75.dp, if (!isBusy) gh.border else gh.borderMuted),
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("import_paste_url_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.ContentPaste,
                            contentDescription = "Paste link",
                            tint = if (!isBusy) gh.inkPrimary else gh.inkMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (isUnimplemented) {
                    GitHubSecondaryButton(
                        text = "Not supported yet",
                        icon = actionIcon,
                        enabled = urlText.isNotBlank() && !isBusy,
                        textColor = gh.warning,
                        borderColor = gh.warning.copy(alpha = 0.4f),
                        containerColor = gh.warningTint,
                        onClick = handleSubmit,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        testTag = "import_submit_url_button"
                    )
                } else {
                    GitHubPrimaryButton(
                        text = actionLabel,
                        icon = actionIcon,
                        enabled = urlText.isNotBlank() && !isBusy,
                        containerColor = gh.accent,
                        onClick = handleSubmit,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        testTag = "import_submit_url_button"
                    )
                }
            }
        }

        if (savedGitHubRepos.isNotEmpty()) {
            HorizontalDivider(thickness = 0.75.dp, color = gh.border)
            SavedGitHubReposSection(
                savedRepos = savedGitHubRepos,
                gitHubState = gitHubImportState,
                isDownloading = remoteDownload.isDownloading || isExtractingZip,
                gitHubPatConnected = gitHubPatConnected,
                gitHubUsername = gitHubUsername,
                exploreEntries = exploreEntries,
                downloadedFiles = downloadedFiles,
                onDownloadLatest = onDownloadLatestGitHubRepo,
                onOpenDownloaded = onOpenDownloadedGitHubRepo,
                onPickAssets = onPickGitHubAssets,
                onCheckRepo = onCheckGitHubRepo,
                onCheckAll = onCheckAllGitHubRepos,
                onRemoveRepo = onRemoveGitHubRepo
            )
        }
    }
}
