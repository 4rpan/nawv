package nawv.ui.screens

import android.Manifest
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.model.ErrorReport
import nawv.ui.ExploreFileFilter
import nawv.ui.ExploreFolder
import nawv.ui.ExploreFolderKind
import nawv.ui.LocalArchiveEntry
import nawv.ui.LocalEntryType
import nawv.ui.LocalExplorerUiState
import nawv.ui.components.ErrorReportBanner
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle
import java.text.DateFormat
import java.util.Date

@Composable
fun ExploreScreen(
    state: LocalExplorerUiState,
    onSelectFolder: (String) -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onLegacyStoragePermissionResult: (Boolean) -> Unit,
    onExtraFolderGranted: (Uri) -> Unit,
    onRemoveExtraFolder: (String) -> Unit,
    onSetFilter: (ExploreFileFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onUnzipEntry: (LocalArchiveEntry) -> Unit,
    onOpenApkForSigning: (Uri) -> Unit,
    onInstallLocalApkDirectly: (LocalArchiveEntry) -> Unit,
    onOpenInstalledPackage: (String) -> Unit = {},
    onDeleteInstalledApk: (LocalArchiveEntry) -> Unit = {},
    onDeleteAllInstalledApks: (List<LocalArchiveEntry>) -> Unit = {},
    onNotify: (String) -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    var pendingDeleteEntry by remember { mutableStateOf<LocalArchiveEntry?>(null) }
    var showDeleteAllDialog by remember { mutableStateOf(false) }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val allGranted = result.values.isNotEmpty() && result.values.all { it }
        onLegacyStoragePermissionResult(allGranted)
    }

    val requestStoragePermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            onRequestAllFilesAccess()
        } else {
            legacyPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    val extraFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onExtraFolderGranted(uri)
    }

    val selectedFolder = state.selectedFolder
    val filteredEntries = state.filteredEntries
    val installedApkEntries = remember(filteredEntries) {
        filteredEntries.filter { it.type == LocalEntryType.APK && it.isInstalled }
    }
    val needsStorageGrant = !state.hasStorageAccess &&
        selectedFolder?.kind != ExploreFolderKind.CUSTOM &&
        filteredEntries.isEmpty()

    pendingDeleteEntry?.let { target ->
        val sizeText = Formatter.formatShortFileSize(context, target.sizeBytes.coerceAtLeast(0L))
        AlertDialog(
            onDismissRequest = { pendingDeleteEntry = null },
            containerColor = gh.surfaceCard,
            shape = RoundedCornerShape(16.dp),
            icon = {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(gh.dangerTint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        tint = gh.danger,
                        modifier = Modifier.size(20.dp)
                    )
                }
            },
            title = {
                Text(
                    text = "Delete APK file?",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = gh.inkPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${target.rawFileName} ($sizeText)",
                        style = MonoDetailStyle.copy(fontSize = 12.sp),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = if (target.isInstalled) {
                            "The installed app stays on your device. Only this installer file will be removed."
                        } else {
                            "This APK file will be permanently deleted from storage."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteEntry = null
                        onDeleteInstalledApk(target)
                    },
                    modifier = Modifier.testTag("explore_confirm_delete_button")
                ) {
                    Text("Delete", color = gh.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteEntry = null },
                    modifier = Modifier.testTag("explore_cancel_delete_button")
                ) {
                    Text("Cancel", color = gh.inkSecondary)
                }
            }
        )
    }

    if (showDeleteAllDialog && installedApkEntries.isNotEmpty()) {
        val totalBytes = installedApkEntries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val totalSizeText = Formatter.formatShortFileSize(context, totalBytes)
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            containerColor = gh.surfaceCard,
            shape = RoundedCornerShape(16.dp),
            icon = {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(gh.dangerTint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        tint = gh.danger,
                        modifier = Modifier.size(20.dp)
                    )
                }
            },
            title = {
                Text(
                    text = "Delete ${installedApkEntries.size} installed APKs?",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = gh.inkPrimary
                )
            },
            text = {
                Text(
                    text = "Frees $totalSizeText by removing installer files for apps that are already installed. Installed apps will not be affected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val toDelete = installedApkEntries.toList()
                        showDeleteAllDialog = false
                        onDeleteAllInstalledApks(toDelete)
                    },
                    modifier = Modifier.testTag("explore_confirm_delete_all_button")
                ) {
                    Text("Delete all", color = gh.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteAllDialog = false },
                    modifier = Modifier.testTag("explore_cancel_delete_all_button")
                ) {
                    Text("Cancel", color = gh.inkSecondary)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .testTag("explore_screen_list")
    ) {
        // Minimal flat header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 14.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Explore",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp
                    ),
                    color = gh.inkPrimary
                )
                Text(
                    text = when {
                        needsStorageGrant -> "Storage access required"
                        state.isScanning -> "Scanning…"
                        selectedFolder?.kind == ExploreFolderKind.CACHE -> "Nawv/Cache · ${filteredEntries.size}"
                        selectedFolder?.kind == ExploreFolderKind.NAWV -> "Nawv · ${filteredEntries.size}"
                        selectedFolder?.kind == ExploreFolderKind.ALL -> "All folders · ${filteredEntries.size}"
                        else -> "${selectedFolder?.label ?: "Download"} · ${filteredEntries.size}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = {
                    onRefresh()
                    onNotify("Refreshed")
                },
                modifier = Modifier.testTag("explore_refresh_button")
            ) {
                if (state.isScanning) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = gh.link,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh",
                        tint = gh.inkSecondary,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }

        // Text-only underline folder strip (All, Download, nawv, Cache, custom folders, + add folder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            state.folders.forEach { folder ->
                val folderUri = folder.uriString
                FlatFolderItem(
                    folder = folder,
                    selected = folder.id == state.selectedFolderId,
                    onClick = { onSelectFolder(folder.id) },
                    onRemove = if (folder.kind == ExploreFolderKind.CUSTOM && folderUri != null) {
                        { onRemoveExtraFolder(folderUri) }
                    } else {
                        null
                    }
                )
            }
            IconButton(
                onClick = { extraFolderPicker.launch(null) },
                modifier = Modifier.testTag("explore_add_folder_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.CreateNewFolder,
                    contentDescription = "Add folder",
                    tint = gh.link,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = gh.border)

        if (!needsStorageGrant) {
            // Flat search + minimal inline text filter
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = "Search",
                    tint = gh.inkMuted,
                    modifier = Modifier.size(17.dp)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (state.searchQuery.isEmpty()) {
                        Text(
                            text = "Filter files…",
                            fontSize = 14.sp,
                            color = gh.inkMuted
                        )
                    }
                    BasicTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = gh.inkPrimary,
                            fontSize = 14.sp
                        ),
                        cursorBrush = SolidColor(gh.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("explore_search_input")
                    )
                }
                AnimatedVisibility(
                    visible = state.searchQuery.isNotEmpty(),
                    enter = fadeIn(tween(100)),
                    exit = fadeOut(tween(80))
                ) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear",
                            tint = gh.inkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                ExploreFileFilter.entries.forEach { filter ->
                    val active = state.fileFilter == filter
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { onSetFilter(filter) }
                            .padding(horizontal = 6.dp, vertical = 12.dp)
                            .testTag("explore_filter_${filter.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = filter.label,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) gh.link else gh.inkMuted
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)

            if (installedApkEntries.size >= 2) {
                val totalBytes = installedApkEntries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                val totalSizeText = Formatter.formatShortFileSize(context, totalBytes)
                val anyDeleting = installedApkEntries.any { it.id in state.deletingIds }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(gh.surfaceCard)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${installedApkEntries.size} installed APKs · $totalSizeText",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = gh.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Surface(
                        onClick = { showDeleteAllDialog = true },
                        enabled = !anyDeleting,
                        shape = RoundedCornerShape(999.dp),
                        color = gh.dangerTint,
                        border = BorderStroke(0.75.dp, gh.danger.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = 32.dp)
                            .testTag("explore_delete_all_installed_button")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (anyDeleting) "Deleting…" else "Delete all",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = gh.danger,
                                maxLines = 1
                            )
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = gh.border)
            }
        }

        state.errorMessage?.let { err ->
            ErrorReportBanner(
                report = ErrorReport.fromMessage(
                    message = err,
                    stage = "explore"
                ),
                onNotify = onNotify,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }

        if (needsStorageGrant) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = gh.inkMuted,
                    modifier = Modifier.size(40.dp)
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Grant file access",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = gh.inkPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Needed to scan Download and create Nawv/Cache & Nawv/Download in your home storage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(18.dp))
                GitHubPrimaryButton(
                    text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        "Grant All Files Access"
                    } else {
                        "Grant Storage"
                    },
                    onClick = requestStoragePermission,
                    testTag = "explore_grant_storage_button"
                )
                Spacer(modifier = Modifier.height(84.dp))
            }
        } else if (filteredEntries.isEmpty() && !state.isScanning) {
            val isCache = selectedFolder?.kind == ExploreFolderKind.CACHE
            val isNawv = selectedFolder?.kind == ExploreFolderKind.NAWV
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isCache) Icons.Outlined.Inventory2 else Icons.Outlined.FolderZip,
                    contentDescription = null,
                    tint = gh.inkMuted,
                    modifier = Modifier.size(38.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = when {
                        state.searchQuery.isNotBlank() -> "No matches"
                        isCache -> "Nawv/Cache is empty"
                        isNawv -> "Nawv folder is empty"
                        else -> "No APK or ZIP files"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = gh.inkPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = when {
                        isCache -> state.localCachePathLabel
                        isNawv -> "Internal storage/Nawv"
                        else -> "Download · Nawv · Cache"
                    },
                    style = MonoDetailStyle.copy(fontSize = 11.sp),
                    color = gh.inkMuted,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(84.dp))
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 108.dp)
            ) {
                itemsIndexed(
                    items = filteredEntries,
                    key = { _, item -> item.id }
                ) { idx, entry ->
                    val sizeLabel = Formatter.formatShortFileSize(context, entry.sizeBytes.coerceAtLeast(0L))
                    val dateLabel = if (entry.lastModifiedMillis > 0L) {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(entry.lastModifiedMillis))
                    } else {
                        ""
                    }
                    FlatArchiveRow(
                        entry = entry,
                        showFolderLabel = selectedFolder?.kind == ExploreFolderKind.ALL,
                        sizeLabel = sizeLabel,
                        dateLabel = dateLabel,
                        isUnzipping = entry.id in state.unzippingIds,
                        isInstalling = entry.id in state.installingIds,
                        isDeleting = entry.id in state.deletingIds,
                        showDivider = idx < filteredEntries.lastIndex,
                        onClick = {
                            when {
                                entry.type == LocalEntryType.ZIP -> onUnzipEntry(entry)
                                entry.isInLocalCache && !entry.isInstalled -> onInstallLocalApkDirectly(entry)
                                entry.uriString != null -> onOpenApkForSigning(Uri.parse(entry.uriString))
                            }
                        },
                        onActionClick = {
                            when {
                                entry.type == LocalEntryType.ZIP -> onUnzipEntry(entry)
                                entry.isInstalled && entry.isLaunchable && !entry.packageName.isNullOrBlank() ->
                                    onOpenInstalledPackage(entry.packageName!!)
                                entry.isInLocalCache || entry.isSigned -> onInstallLocalApkDirectly(entry)
                                entry.uriString != null -> onOpenApkForSigning(Uri.parse(entry.uriString))
                            }
                        },
                        onDeleteClick = {
                            pendingDeleteEntry = entry
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FlatFolderItem(
    folder: ExploreFolder,
    selected: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?
) {
    val gh = LocalGitHubColors.current
    val fg = if (selected) gh.inkPrimary else gh.inkMuted

    Column(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp)
            .testTag("explore_folder_chip_${folder.kind.name.lowercase()}_${folder.label.lowercase()}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.height(44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = folder.label,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = fg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (!folder.isGranted) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(gh.warning)
                )
            }
            if (onRemove != null) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Remove ${folder.label}",
                    tint = gh.inkMuted,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(15.dp)
                        .clickable(onClick = onRemove)
                )
            }
        }
        Box(
            modifier = Modifier
                .width(if (selected) 28.dp else 0.dp)
                .height(2.dp)
                .background(if (selected) gh.link else Color.Transparent)
        )
    }
}

@Composable
private fun FlatArchiveRow(
    entry: LocalArchiveEntry,
    showFolderLabel: Boolean,
    sizeLabel: String,
    dateLabel: String,
    isUnzipping: Boolean,
    isInstalling: Boolean,
    isDeleting: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onActionClick: () -> Unit = onClick,
    onDeleteClick: () -> Unit = {}
) {
    val gh = LocalGitHubColors.current
    val isApk = entry.type == LocalEntryType.APK
    val canDeleteApk = isApk
    val isBusy = isUnzipping || isInstalling || isDeleting
    val iconTint = if (isApk) gh.successFg else gh.warning
    val apkIconBitmap = if (isApk) {
        rememberResolvedAppIcon(
            filePath = entry.filePath,
            uriString = entry.uriString,
            sizeBytes = entry.sizeBytes,
            lastModifiedMillis = entry.lastModifiedMillis,
            packageName = entry.packageName,
            versionCode = entry.versionCode
        )
    } else {
        null
    }
    val meta = buildList {
        add(if (isApk) "APK" else "ZIP")
        if (isApk && entry.isInstalled) add("Installed")
        if (showFolderLabel) add(entry.folderLabel)
        if (entry.relativeSubPath.isNotBlank()) add(entry.relativeSubPath)
        add(sizeLabel)
        if (dateLabel.isNotBlank()) add(dateLabel)
    }.joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isBusy, onClick = onClick)
            .testTag("explore_entry_${entry.rawFileName}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 16.dp,
                    end = if (canDeleteApk) 6.dp else 16.dp,
                    top = 12.dp,
                    bottom = 12.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isApk) {
                AppIconBadge(
                    bitmap = apkIconBitmap,
                    contentDescription = entry.displayName,
                    size = 38.dp,
                    cornerRadius = 10.dp,
                    fallbackIconSize = 22.dp,
                    fallbackTint = gh.successFg,
                    isBusy = isBusy,
                    busyColor = if (isDeleting) gh.danger else gh.successFg
                )
            } else {
                Box(
                    modifier = Modifier.size(38.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = iconTint,
                            modifier = Modifier.size(20.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.FolderZip,
                            contentDescription = "ZIP",
                            tint = iconTint,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = entry.displayName,
                    color = gh.inkPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = meta,
                    color = gh.inkMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val actionLabel = when {
                isUnzipping || isInstalling || isDeleting -> "…"
                isApk && entry.isInstalled && entry.isLaunchable -> "Open"
                isApk && (entry.isInLocalCache || entry.isSigned) -> "Install"
                isApk -> "Sign"
                else -> "Unzip"
            }
            val actionFg = when {
                isApk && entry.isInstalled && entry.isLaunchable -> gh.successFg
                isApk && (entry.isInLocalCache || entry.isSigned) -> gh.accentBright
                isApk -> gh.inkSecondary
                else -> gh.warning
            }
            val actionBg = when {
                isApk && entry.isInstalled && entry.isLaunchable -> gh.successTint
                isApk && (entry.isInLocalCache || entry.isSigned) -> gh.accentTint
                isApk -> gh.surfaceSubtle
                else -> gh.warningTint
            }
            val actionBorder = when {
                isApk && entry.isInstalled && entry.isLaunchable -> gh.successFg.copy(alpha = 0.45f)
                isApk && (entry.isInLocalCache || entry.isSigned) -> gh.accent.copy(alpha = 0.4f)
                isApk -> gh.border
                else -> gh.warning.copy(alpha = 0.4f)
            }
            Surface(
                onClick = onActionClick,
                enabled = !isBusy,
                shape = RoundedCornerShape(999.dp),
                color = actionBg,
                border = BorderStroke(0.75.dp, actionBorder),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minHeight = 32.dp)
                    .testTag("explore_action_${entry.rawFileName}")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = actionLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = actionFg,
                        maxLines = 1
                    )
                }
            }
            if (canDeleteApk) {
                IconButton(
                    onClick = onDeleteClick,
                    enabled = !isBusy,
                    modifier = Modifier.testTag("explore_delete_${entry.rawFileName}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Delete ${entry.rawFileName}",
                        tint = if (isBusy) gh.inkMuted else gh.danger,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                thickness = 0.5.dp,
                color = gh.border
            )
        }
    }
}
