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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.model.GitHubLatestRelease
import nawv.data.model.GitHubReleaseAsset
import nawv.data.model.SavedGitHubRepo
import nawv.ui.GitHubImportUiState
import nawv.ui.NawvDeepLink
import nawv.ui.NawvDeepLinkParser
import nawv.ui.RemoteDownloadUiState
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle
import java.io.File
import java.net.URI

private enum class ImportProtocol {
    NONE,
    NAWV,
    FILE,
    HTTP,
    UNIMPLEMENTED
}

private data class ParsedImportLink(
    val protocol: ImportProtocol,
    val badgeLabel: String,
    val isApk: Boolean = false,
    val isZip: Boolean = false
)

private fun parseImportLink(raw: String): ParsedImportLink {
    val trimmed = raw.trim()
    val lower = trimmed.lowercase()
    return when {
        lower.startsWith("nawv://") -> {
            val label = when (NawvDeepLinkParser.parse(trimmed)) {
                is NawvDeepLink.GitHubRepoLatest -> "NAWV · GITHUB"
                is NawvDeepLink.DownloadUrl -> "NAWV · DOWNLOAD"
                is NawvDeepLink.OpenTab -> "NAWV · NAV"
                is NawvDeepLink.Invalid -> "NAWV · INVALID"
            }
            ParsedImportLink(ImportProtocol.NAWV, label)
        }
        lower.startsWith("file://") -> {
            val pathPart = lower.substringBefore('?').substringBefore('#')
            when {
                pathPart.endsWith(".apk") -> ParsedImportLink(
                    protocol = ImportProtocol.FILE,
                    badgeLabel = "FILE · APK",
                    isApk = true
                )
                pathPart.endsWith(".zip") -> ParsedImportLink(
                    protocol = ImportProtocol.FILE,
                    badgeLabel = "FILE · ZIP",
                    isZip = true
                )
                else -> ParsedImportLink(
                    protocol = ImportProtocol.FILE,
                    badgeLabel = "FILE"
                )
            }
        }
        lower.startsWith("https://") -> ParsedImportLink(ImportProtocol.HTTP, "HTTPS")
        lower.startsWith("http://") -> ParsedImportLink(ImportProtocol.HTTP, "HTTP")
        lower.startsWith("ftp://") -> ParsedImportLink(ImportProtocol.UNIMPLEMENTED, "FTP · Unimplemented")
        lower.startsWith("magnet:?") -> ParsedImportLink(ImportProtocol.UNIMPLEMENTED, "MAGNET · Unimplemented")
        else -> ParsedImportLink(ImportProtocol.NONE, "")
    }
}

private fun resolveFileUriToFile(raw: String): Result<File> = runCatching {
    val trimmed = raw.trim()
    val parsedUri = Uri.parse(trimmed)
    val decodedPath = when {
        !parsedUri.path.isNullOrBlank() -> parsedUri.path.orEmpty()
        else -> runCatching { URI(trimmed).path }.getOrNull().orEmpty()
    }.ifBlank {
        throw IllegalArgumentException("Invalid file:// path.")
    }
    File(decodedPath)
}

@Composable
fun ImportScreen(
    isExtractingZip: Boolean = false,
    remoteDownload: RemoteDownloadUiState = RemoteDownloadUiState(),
    prefilledUrl: String? = null,
    savedGitHubRepos: List<SavedGitHubRepo> = emptyList(),
    gitHubImportState: GitHubImportUiState = GitHubImportUiState(),
    onConsumePrefilledUrl: () -> Unit = {},
    onPickLocalApk: (Uri) -> Unit,
    onImportZipFile: (file: File, onError: (String) -> Unit) -> Unit = { _, _ -> },
    onDownloadRemoteUrl: (url: String, onError: (String) -> Unit) -> Unit = { _, _ -> },
    onOpenNawvUrl: (url: String, onError: (String) -> Unit) -> Unit = { _, _ -> },
    onAddAndDownloadGitHubRepo: (owner: String, repo: String, onError: (String) -> Unit) -> Unit = { _, _, _ -> },
    onDownloadLatestGitHubRepo: (SavedGitHubRepo) -> Unit = {},
    onPickGitHubAssets: (SavedGitHubRepo) -> Unit = {},
    onRemoveGitHubRepo: (owner: String, repo: String) -> Unit = { _, _ -> },
    onSelectGitHubAsset: (GitHubLatestRelease, GitHubReleaseAsset) -> Unit = { _, _ -> },
    onDismissGitHubAssetPicker: () -> Unit = {},
    onClearGitHubError: () -> Unit = {},
    onCancelRemoteDownload: () -> Unit = {},
    onNotify: (String) -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    var urlText by rememberSaveable { mutableStateOf("") }
    var inlineError by rememberSaveable { mutableStateOf<String?>(null) }
    val parsedLink = remember(urlText) { parseImportLink(urlText) }
    val isHttpLink = parsedLink.protocol == ImportProtocol.HTTP
    val isNawvLink = parsedLink.protocol == ImportProtocol.NAWV
    val isUnimplemented = parsedLink.protocol == ImportProtocol.UNIMPLEMENTED
    val isBusy = isExtractingZip || remoteDownload.isDownloading || gitHubImportState.isFetchingRelease

    LaunchedEffect(prefilledUrl) {
        if (!prefilledUrl.isNullOrBlank()) {
            urlText = prefilledUrl
            inlineError = null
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
        isHttpLink || isUnimplemented -> "Download"
        else -> "Import"
    }
    val actionIcon = if (isHttpLink || isUnimplemented || isNawvLink) Icons.Filled.Download else Icons.Filled.FileOpen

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
        val trimmed = urlText.trim()
        when (parsedLink.protocol) {
            ImportProtocol.FILE -> {
                resolveFileUriToFile(trimmed)
                    .onFailure { err ->
                        val msg = err.message ?: "Invalid file:// URI."
                        inlineError = msg
                        onNotify(msg)
                    }
                    .onSuccess { file ->
                        when {
                            !file.exists() -> {
                                val msg = "File not found: ${file.absolutePath}"
                                inlineError = msg
                                onNotify(msg)
                            }
                            !file.isFile -> {
                                val msg = "Path points to a folder, not an APK or ZIP file."
                                inlineError = msg
                                onNotify(msg)
                            }
                            !file.canRead() -> {
                                val msg = "Cannot read file. Check storage access permission."
                                inlineError = msg
                                onNotify(msg)
                            }
                            parsedLink.isApk -> {
                                onPickLocalApk(Uri.fromFile(file))
                            }
                            parsedLink.isZip -> {
                                onImportZipFile(file) { errMsg ->
                                    inlineError = errMsg
                                }
                            }
                            else -> {
                                val msg = "Only .apk and .zip files are supported for file:// links."
                                inlineError = msg
                                onNotify(msg)
                            }
                        }
                    }
            }
            ImportProtocol.NAWV -> {
                onOpenNawvUrl(trimmed) { errMsg ->
                    inlineError = errMsg
                }
            }
            ImportProtocol.HTTP -> {
                onDownloadRemoteUrl(trimmed) { errMsg ->
                    inlineError = errMsg
                }
            }
            ImportProtocol.UNIMPLEMENTED -> {
                val msg = if (trimmed.lowercase().startsWith("ftp://")) {
                    "FTP downloads are not implemented yet."
                } else {
                    "Magnet links are not implemented yet."
                }
                inlineError = msg
                onNotify(msg)
            }
            ImportProtocol.NONE -> {
                val msg = "Enter a valid nawv://, http://, https://, or file:// link."
                inlineError = msg
                onNotify(msg)
            }
        }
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
                text = "Local .apk, nawv://, GitHub repo, file://, or http/https link",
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
                .padding(horizontal = 16.dp, vertical = 18.dp)
                .testTag("import_pick_apk_button"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = gh.accentTint,
                border = BorderStroke(0.75.dp, gh.accent.copy(alpha = 0.32f)),
                modifier = Modifier.size(44.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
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
                    text = "Opens in V3 signer drawer · saves to Nawv/Cache",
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
                    text = "PASTE LINK",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.9.sp,
                    color = gh.inkMuted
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

            OutlinedTextField(
                value = urlText,
                onValueChange = {
                    urlText = it
                    inlineError = null
                },
                placeholder = {
                    Text(
                        text = "nawv://, https://, http://, or file:// link",
                        style = MonoDetailStyle.copy(fontSize = 12.sp),
                        color = gh.inkMuted
                    )
                },
                singleLine = true,
                enabled = !isBusy,
                isError = inlineError != null,
                textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                colors = gitHubInputColors(),
                shape = RoundedCornerShape(12.dp),
                trailingIcon = if (urlText.isNotEmpty() && !isBusy) {
                    {
                        IconButton(
                            onClick = {
                                urlText = ""
                                inlineError = null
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

            // Active HTTP/HTTPS download progress card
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
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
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
                                modifier = Modifier.fillMaxWidth().height(4.dp)
                            )
                        } else {
                            LinearProgressIndicator(
                                color = gh.accent,
                                trackColor = gh.surfaceSubtle,
                                modifier = Modifier.fillMaxWidth().height(4.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = inlineError != null) {
                inlineError?.let { message ->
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
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = gh.inkPrimary
                            )
                        }
                    }
                }
            }

            if (parsedLink.isZip) {
                Text(
                    text = "ZIP archives extract .apk files into Nawv/Download and open Explore.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
            } else if (isHttpLink && !remoteDownload.isDownloading) {
                Text(
                    text = "Downloads directly over HTTP/HTTPS into Nawv/Download and opens in Sign & Install.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
            } else if (isNawvLink && !remoteDownload.isDownloading && !gitHubImportState.isFetchingRelease) {
                Text(
                    text = "Opens nawv:// deep link — supports GitHub repos, direct HTTP/HTTPS downloads, and app tabs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GitHubSecondaryButton(
                    text = "Paste",
                    icon = Icons.Filled.ContentPaste,
                    enabled = !isBusy,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val pasted = cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                        if (pasted.isNotEmpty()) {
                            urlText = pasted
                            inlineError = null
                        } else {
                            onNotify("Clipboard is empty")
                        }
                    },
                    modifier = Modifier.weight(0.42f),
                    testTag = "import_paste_url_button"
                )

                if (isUnimplemented) {
                    GitHubSecondaryButton(
                        text = "Not supported yet",
                        icon = actionIcon,
                        enabled = urlText.isNotBlank() && !isBusy,
                        textColor = gh.warning,
                        borderColor = gh.warning.copy(alpha = 0.4f),
                        containerColor = gh.warningTint,
                        onClick = handleSubmit,
                        modifier = Modifier.weight(0.58f),
                        testTag = "import_submit_url_button"
                    )
                } else {
                    GitHubPrimaryButton(
                        text = actionLabel,
                        icon = actionIcon,
                        enabled = urlText.isNotBlank() && !isBusy,
                        containerColor = gh.accent,
                        onClick = handleSubmit,
                        modifier = Modifier.weight(0.58f),
                        testTag = "import_submit_url_button"
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.75.dp, color = gh.border)

        GitHubRepoImportSection(
            savedRepos = savedGitHubRepos,
            gitHubState = gitHubImportState,
            isDownloading = remoteDownload.isDownloading || isExtractingZip,
            onAddAndDownload = onAddAndDownloadGitHubRepo,
            onDownloadLatest = onDownloadLatestGitHubRepo,
            onPickAssets = onPickGitHubAssets,
            onRemoveRepo = onRemoveGitHubRepo,
            onSelectAsset = onSelectGitHubAsset,
            onDismissAssetPicker = onDismissGitHubAssetPicker,
            onClearError = onClearGitHubError
        )
    }
}
