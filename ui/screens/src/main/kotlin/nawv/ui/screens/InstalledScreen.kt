package nawv.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import nawv.appops.ManagedPackageInfo
import nawv.appops.PackageAction
import nawv.appops.PackageScope
import nawv.data.model.NawvConfig
import nawv.ui.components.GitHubCard
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.NawvIcons
import nawv.ui.theme.LocalGitHubColors
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun InstalledScreen(
    onLoadPackages: suspend (PackageScope) -> List<ManagedPackageInfo>,
    onExecutePackageAction: (PackageAction, () -> Unit) -> Unit,
    onOpenByoApk: () -> Unit,
    onOpenSigningKeys: () -> Unit,
    onNotify: (String) -> Unit,
    managedOnly: Boolean = true,
    showHeaderSettingsIcon: Boolean = false,
    onExploreClick: () -> Unit = {},
    onImportClick: () -> Unit = {},
    isActive: Boolean = true
) {
    val gh = LocalGitHubColors.current
    val p = rememberAppStorePalette()
    var query by remember { mutableStateOf("") }
    var selectedScope by remember(managedOnly) {
        mutableStateOf(if (managedOnly) PackageScope.MANAGED else PackageScope.USER)
    }
    var refreshTrigger by remember { mutableStateOf(0) }
    var hasResumedOnce by remember { mutableStateOf(false) }
    var wasActive by remember { mutableStateOf(isActive) }
    val packagesByScope = remember { mutableStateMapOf<PackageScope, List<ManagedPackageInfo>>() }
    val packages = packagesByScope[selectedScope].orEmpty()

    LaunchedEffect(selectedScope, refreshTrigger) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { onLoadPackages(selectedScope) }.getOrNull()
        }
        if (loaded != null) {
            packagesByScope[selectedScope] = loaded
        }
    }

    LaunchedEffect(isActive) {
        if (isActive && !wasActive) {
            refreshTrigger++
        }
        wasActive = isActive
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (hasResumedOnce) {
            if (isActive) {
                refreshTrigger++
            }
        } else {
            hasResumedOnce = true
        }
    }

    val filteredPackages = remember(packages, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            packages
        } else {
            packages.filter { pkg ->
                pkg.displayName.lowercase().contains(q) ||
                    pkg.packageId.lowercase().contains(q) ||
                    pkg.versionName.lowercase().contains(q)
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .testTag("installed_screen_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Screen Header with Refresh + previous hexagonal icon
        item(key = "installed_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Installed",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp
                        ),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = if (managedOnly) {
                            "${packages.size} installed with nawv"
                        } else {
                            "${packages.size} ${selectedScope.label.lowercase()} · ${NawvConfig.LOCAL_SIGNATURE_LABEL}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            refreshTrigger++
                            onNotify(if (managedOnly) "Refreshed installed apps" else "Refreshed ${selectedScope.label}")
                        },
                        modifier = Modifier.testTag("installed_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh installed apps",
                            tint = gh.inkSecondary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    if (showHeaderSettingsIcon) {
                        IconButton(
                            onClick = onOpenSigningKeys,
                            modifier = Modifier.testTag("installed_signing_keys_button")
                        ) {
                            Icon(
                                imageVector = NawvIcons.HexagonSettings,
                                contentDescription = "Signing keys and permissions",
                                tint = gh.inkPrimary,
                                modifier = Modifier.size(23.dp)
                            )
                        }
                    }
                }
            }
        }

        // Local APK Sideload / Patch Card (hidden in streamlined managedOnly mode)
        if (!managedOnly) item(key = "installed_local_apk_card") {
            Surface(
                onClick = onOpenByoApk,
                shape = RoundedCornerShape(18.dp),
                color = Color.Transparent,
                border = BorderStroke(1.dp, gh.accent.copy(alpha = 0.42f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 76.dp)
                    .testTag("installed_local_apk_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    gh.accentTint,
                                    gh.surfaceCard
                                )
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = gh.accent,
                        shadowElevation = if (gh.isDark) 6.dp else 3.dp,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.UploadFile,
                                contentDescription = "Install local APK",
                                tint = Color.Black,
                                modifier = Modifier.size(23.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Install Local APK",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = gh.inkPrimary
                        )
                        Text(
                            text = "Edit name, ID, version & icon, then sign locally",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.inkSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = gh.link,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Search bar (scope tabs only shown when not in managedOnly mode)
        item(key = "installed_search_and_tabs") {
            if (managedOnly) {
                CompactSearchInput(
                    query = query,
                    onQueryChange = { query = it },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CompactSearchInput(
                        query = query,
                        onQueryChange = { query = it },
                        modifier = Modifier.weight(0.42f)
                    )

                    Row(
                        modifier = Modifier
                            .weight(0.58f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(gh.surfaceSubtle)
                            .border(0.75.dp, gh.border, RoundedCornerShape(12.dp))
                            .horizontalScroll(rememberScrollState())
                            .padding(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val scopes = listOf(
                            PackageScope.MANAGED,
                            PackageScope.USER,
                            PackageScope.SYSTEM
                        )
                        scopes.forEach { scope ->
                            val selected = selectedScope == scope
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (selected) gh.surfaceCard else Color.Transparent)
                                    .then(
                                        if (selected) {
                                            Modifier.border(0.6.dp, gh.border, RoundedCornerShape(9.dp))
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .clickable { selectedScope = scope }
                                    .padding(horizontal = 9.dp, vertical = 7.dp)
                                    .testTag("installed_tab_${scope.name.lowercase()}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = scope.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) gh.inkPrimary else gh.inkSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }

        // Filtered Package List (flat edge-to-edge on canvas)
        if (filteredPackages.isEmpty()) {
            item(key = "installed_empty") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp, horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Apps,
                        contentDescription = "No apps",
                        tint = gh.inkMuted,
                        modifier = Modifier.size(38.dp)
                    )
                    Text(
                        text = when {
                            query.isNotBlank() -> "No matching apps"
                            managedOnly -> "No apps installed with nawv"
                            else -> "No ${selectedScope.label.lowercase()} apps found"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        color = gh.inkPrimary
                    )
                    Text(
                        text = when {
                            query.isNotBlank() -> "Try clearing your search."
                            managedOnly -> "Install an APK from Explore or Import."
                            selectedScope == PackageScope.MANAGED -> "Install apps from Explore or Import."
                            else -> "Tap refresh above to reload installed apps."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            item(key = "installed_packages_section_${selectedScope.name}") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 0.5.dp, color = gh.border)
                    filteredPackages.forEachIndexed { idx, pkg ->
                        ManagedPackageRow(
                            app = pkg,
                            showBottomDivider = idx < filteredPackages.lastIndex,
                            onRowClick = {
                                when {
                                    !pkg.isEnabled -> onNotify("${pkg.displayName} is disabled")
                                    !pkg.isLaunchable -> onNotify("${pkg.displayName} cannot be opened directly")
                                    else -> onExecutePackageAction(PackageAction.Open(pkg.packageId)) {}
                                }
                            },
                            onUninstallClick = {
                                onExecutePackageAction(
                                    PackageAction.Uninstall(pkg.packageId)
                                ) { refreshTrigger++ }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSearchInput(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(gh.surfaceCard)
            .border(0.75.dp, gh.border, RoundedCornerShape(12.dp))
            .padding(start = 10.dp, end = if (query.isNotEmpty()) 2.dp else 10.dp)
            .testTag("installed_search_input"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = "Search installed apps",
            tint = gh.inkMuted,
            modifier = Modifier.size(16.dp)
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "Search…",
                    fontSize = 13.sp,
                    color = gh.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = gh.inkPrimary,
                    fontSize = 13.sp
                ),
                cursorBrush = SolidColor(gh.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
        AnimatedVisibility(
            visible = query.isNotEmpty(),
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(90))
        ) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Clear search",
                    tint = gh.inkSecondary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun ManagedPackageRow(
    app: ManagedPackageInfo,
    showBottomDivider: Boolean,
    onRowClick: () -> Unit,
    onUninstallClick: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val p = rememberAppStorePalette()
    val context = LocalContext.current
    var iconBitmap by remember(app.packageId) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(app.packageId) {
        iconBitmap = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(app.packageId)
                    .toBitmap(width = 128, height = 128)
            }.getOrNull()
        }
    }

    val initial = app.displayName.trim().firstOrNull()?.uppercase() ?: "A"
    val fallbackGrad = remember(app.displayName) {
        val pairs = listOf(
            Color(0xFF007AFF) to Color(0xFF5AC8FA),
            Color(0xFF5856D6) to Color(0xFFAF52DE),
            Color(0xFF34C759) to Color(0xFF30D158),
            Color(0xFFFF9500) to Color(0xFFFFCC00),
            Color(0xFFFF2D55) to Color(0xFFFF6482),
            Color(0xFF00C7BE) to Color(0xFF32ADE6)
        )
        pairs[abs(app.displayName.hashCode()) % pairs.size]
    }
    val iconShape = RoundedCornerShape(12.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(p.background)
            .clickable(onClick = onRowClick)
            .testTag("device_app_row_${app.packageId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(iconShape)
                    .background(Brush.linearGradient(listOf(fallbackGrad.first, fallbackGrad.second))),
                contentAlignment = Alignment.Center
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap!!.asImageBitmap(),
                        contentDescription = app.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(iconShape)
                    )
                } else {
                    Text(
                        text = initial,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = app.displayName,
                        color = p.inkPrimary,
                        fontSize = 15.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!app.isEnabled) {
                        GitHubPillBadge(
                            text = "Disabled",
                            textColor = gh.danger,
                            containerColor = gh.dangerTint,
                            borderColor = gh.danger.copy(alpha = 0.35f)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${app.packageId} · v${app.versionName}",
                    color = p.inkSecondary,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                onClick = onUninstallClick,
                shape = RoundedCornerShape(999.dp),
                color = gh.dangerTint,
                border = BorderStroke(0.75.dp, gh.danger.copy(alpha = 0.4f)),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minHeight = 34.dp)
                    .testTag("uninstall_app_${app.packageId}")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = "Uninstall",
                        color = gh.danger,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
        if (showBottomDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 74.dp, end = 14.dp),
                thickness = 0.5.dp,
                color = p.separator
            )
        }
    }
}
