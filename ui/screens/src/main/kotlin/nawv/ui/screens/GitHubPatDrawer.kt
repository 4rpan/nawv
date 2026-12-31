package nawv.ui.screens

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.local.NawvSettings
import nawv.data.model.GitHubPatTokenType
import nawv.ui.GitHubPatDrawerState
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.components.gitHubInputColors
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

private data class BrowserOption(
    val label: String,
    val packageName: String,
    val activityName: String,
    val iconBitmap: Bitmap?
)

private fun queryInstalledBrowsers(context: Context, targetUrl: String): List<BrowserOption> {
    if (!targetUrl.startsWith("https://", ignoreCase = true)) return emptyList()
    val pm = context.packageManager
    val probeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
    }
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        PackageManager.MATCH_ALL
    } else {
        0
    }
    val resolved = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                probeIntent,
                PackageManager.ResolveInfoFlags.of(flags.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(probeIntent, flags)
        }
    }.getOrDefault(emptyList())

    return resolved
        .mapNotNull { info ->
            val activityInfo = info.activityInfo ?: return@mapNotNull null
            if (activityInfo.packageName == context.packageName) return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }
                .getOrDefault(activityInfo.packageName)
            val iconBmp = runCatching {
                drawableToBitmap(info.loadIcon(pm), sizePx = 96)
            }.getOrNull()
            BrowserOption(
                label = label,
                packageName = activityInfo.packageName,
                activityName = activityInfo.name,
                iconBitmap = iconBmp
            )
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
}

private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bmp
}

private fun launchUrlWithExplicitBrowser(
    context: Context,
    url: String,
    browser: BrowserOption,
    onNotify: (String) -> Unit
) {
    if (!url.startsWith("https://", ignoreCase = true)) {
        onNotify("Only secure https:// links can be opened.")
        return
    }
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        setClassName(browser.packageName, browser.activityName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(intent)
    }.onFailure {
        onNotify("Could not open ${browser.label}.")
    }
}

private fun launchUrlWithSystemChooser(
    context: Context,
    url: String,
    onNotify: (String) -> Unit
) {
    if (!url.startsWith("https://", ignoreCase = true)) {
        onNotify("Only secure https:// links can be opened.")
        return
    }
    val baseIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
    }
    val chooser = Intent.createChooser(baseIntent, "Choose a browser").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(chooser)
    }.onFailure {
        onNotify("No browser found to open link.")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubPatDrawer(
    state: GitHubPatDrawerState,
    settings: NawvSettings,
    onSelectTokenType: (GitHubPatTokenType) -> Unit,
    onUpdateTokenInput: (String) -> Unit,
    onVerifyAndSave: () -> Unit,
    onRefreshAccount: () -> Unit,
    onDisconnect: () -> Unit,
    onNotificationPermissionResult: () -> Unit,
    onNotify: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showToken by remember { mutableStateOf(false) }
    var browserPickerUrl by remember { mutableStateOf<String?>(null) }
    var browserOptions by remember { mutableStateOf<List<BrowserOption>>(emptyList()) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onNotificationPermissionResult()
    }

    val openBrowserChooser: (String) -> Unit = { url ->
        val found = queryInstalledBrowsers(context, url)
        if (found.isEmpty()) {
            launchUrlWithSystemChooser(context, url, onNotify)
        } else {
            browserOptions = found
            browserPickerUrl = url
        }
    }

    browserPickerUrl?.let { targetUrl ->
        AlertDialog(
            onDismissRequest = { browserPickerUrl = null },
            containerColor = gh.surfaceOverlay,
            titleContentColor = gh.inkPrimary,
            textContentColor = gh.inkSecondary,
            shape = RoundedCornerShape(16.dp),
            title = {
                Text(
                    text = "Choose a browser",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Select which browser should open GitHub token setup:",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    browserOptions.forEach { option ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = gh.surfaceCard,
                            border = BorderStroke(0.75.dp, gh.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    browserPickerUrl = null
                                    launchUrlWithExplicitBrowser(context, targetUrl, option, onNotify)
                                }
                                .testTag("browser_option_${option.packageName}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (option.iconBitmap != null) {
                                    Image(
                                        bitmap = option.iconBitmap.asImageBitmap(),
                                        contentDescription = option.label,
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        tint = gh.accentBright,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = option.label,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = gh.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = option.packageName,
                                        style = MonoDetailStyle.copy(fontSize = 10.5.sp),
                                        color = gh.inkMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { browserPickerUrl = null },
                    modifier = Modifier.testTag("browser_picker_cancel")
                ) {
                    Text(text = "Cancel", color = gh.inkSecondary)
                }
            }
        )
    }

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
        modifier = Modifier.testTag("github_pat_drawer")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (settings.gitHubPatConnected) gh.successTint else gh.accentTint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (settings.gitHubPatConnected) Icons.Filled.CheckCircle else Icons.Filled.Key,
                            contentDescription = null,
                            tint = if (settings.gitHubPatConnected) gh.successFg else gh.accentBright,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Connect GitHub (PAT)",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = gh.inkPrimary
                        )
                        Text(
                            text = "GraphQL API · Private repos · 15m checks",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.inkMuted
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    enabled = !state.isVerifying,
                    modifier = Modifier.testTag("github_pat_drawer_close")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close GitHub PAT setup",
                        tint = gh.inkSecondary
                    )
                }
            }

            // Connected account summary card
            if (settings.gitHubPatConnected && settings.gitHubUsername.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = gh.successTint.copy(alpha = 0.55f),
                    border = BorderStroke(0.75.dp, gh.successFg.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("github_pat_connected_card")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(gh.surfaceCard),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = gh.successFg,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (settings.gitHubDisplayName.isNotBlank() &&
                                        !settings.gitHubDisplayName.equals(settings.gitHubUsername, ignoreCase = true)
                                    ) {
                                        settings.gitHubDisplayName
                                    } else {
                                        "@${settings.gitHubUsername}"
                                    },
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = gh.inkPrimary
                                )
                                Text(
                                    text = "@${settings.gitHubUsername}",
                                    style = MonoDetailStyle.copy(fontSize = 11.5.sp),
                                    color = gh.successFg
                                )
                            }
                            GitHubPillBadge(
                                text = "Connected",
                                textColor = gh.successFg,
                                containerColor = gh.successTint,
                                borderColor = gh.successFg.copy(alpha = 0.45f)
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                tint = gh.successFg,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = buildString {
                                    append(state.protectionStatus.label)
                                    if (settings.gitHubRateLimitRemaining >= 0 && settings.gitHubRateLimitLimit > 0) {
                                        append(" · ${settings.gitHubRateLimitRemaining}/${settings.gitHubRateLimitLimit} req/hr")
                                    }
                                },
                                style = MonoDetailStyle.copy(fontSize = 11.sp),
                                color = gh.inkSecondary
                            )
                        }

                        Text(
                            text = "Batched GraphQL API active. Checks tracked repos every 15 minutes and notifies when updates are available.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                            color = gh.inkSecondary
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GitHubSecondaryButton(
                                text = if (state.isVerifying) "Checking…" else "Verify again",
                                icon = Icons.Filled.Refresh,
                                enabled = !state.isVerifying,
                                onClick = onRefreshAccount,
                                modifier = Modifier.weight(1f),
                                testTag = "github_pat_refresh_button"
                            )
                            GitHubSecondaryButton(
                                text = "Disconnect",
                                enabled = !state.isVerifying,
                                textColor = gh.danger,
                                borderColor = gh.danger.copy(alpha = 0.4f),
                                containerColor = gh.surfaceCard,
                                onClick = onDisconnect,
                                modifier = Modifier.weight(1f),
                                testTag = "github_pat_disconnect_button"
                            )
                        }
                    }
                }
            }

            // Notification permission reminder on Android 13+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !state.hasNotificationPermission) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = gh.warningTint,
                    border = BorderStroke(0.75.dp, gh.warning.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = gh.warning,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Enable update notifications",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = gh.warning
                            )
                            Text(
                                text = "Needed to alert you with an Install button when updates drop.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = gh.inkSecondary
                            )
                        }
                        TextButton(
                            onClick = {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                            modifier = Modifier.testTag("github_pat_allow_notifications_button")
                        ) {
                            Text("Allow", color = gh.warning, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Rate limit & benefit note
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = gh.canvasDeep,
                border = BorderStroke(0.75.dp, gh.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Why connect a PAT?",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = gh.inkPrimary
                    )
                    Text(
                        text = "• Unauthenticated GitHub limits requests to 60/hour per IP.\n• With a PAT, nawv uses one optimized GraphQL query for all tracked repos (5,000 req/hr).\n• Unlocks private repo tracking & 15-minute update notifications.",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                        color = gh.inkSecondary
                    )
                }
            }

            // Token type selector (Fine-grained vs Classic)
            Surface(
                shape = CircleShape,
                color = gh.canvasDeep,
                border = BorderStroke(0.75.dp, gh.border.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    GitHubPatTokenType.entries.forEach { type ->
                        val selected = state.selectedTokenType == type
                        DrawerSegmentButton(
                            label = type.label,
                            selected = selected,
                            onClick = { onSelectTokenType(type) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("github_pat_type_${type.name.lowercase()}")
                        )
                    }
                }
            }

            // Step-by-step instructions with auto-populated URL & explicit browser chooser
            val tokenType = state.selectedTokenType
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "STEPS",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    color = gh.inkMuted
                )
                Text(
                    text = if (tokenType == GitHubPatTokenType.FINE_GRAINED) {
                        "1. Open the pre-filled link below in your browser.\n2. Under Repository access, select repos to track.\n3. Under Repository permissions, set Contents → Read-only.\n4. Generate the token and paste it below."
                    } else {
                        "1. Open the pre-filled link below in your browser.\n2. Scope \"repo\" is pre-selected for public & private releases.\n3. Generate the token and paste it below."
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = gh.inkSecondary
                )

                // Auto-populated URL box
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.canvasDeep,
                    border = BorderStroke(0.75.dp, gh.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Link,
                            contentDescription = null,
                            tint = gh.link,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = tokenType.createUrl,
                            style = MonoDetailStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
                            color = gh.link,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("github_pat_prefilled_url")
                        )
                        IconButton(
                            onClick = {
                                copyTextToClipboard(context, "GitHub PAT URL", tokenType.createUrl)
                                onNotify("Token setup URL copied")
                            },
                            modifier = Modifier.testTag("github_pat_copy_url_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Copy token setup URL",
                                tint = gh.inkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                GitHubSecondaryButton(
                    text = "Open in browser (choose browser)",
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    containerColor = gh.surfaceSubtle,
                    borderColor = gh.accent.copy(alpha = 0.45f),
                    textColor = gh.accentBright,
                    onClick = { openBrowserChooser(tokenType.createUrl) },
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "github_pat_open_browser_button"
                )
            }

            HorizontalDivider(thickness = 0.75.dp, color = gh.border)

            // Token Input
            Text(
                text = if (settings.gitHubPatConnected) "REPLACE TOKEN" else "PASTE PERSONAL ACCESS TOKEN",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
                color = gh.inkMuted
            )

            OutlinedTextField(
                value = state.tokenInput,
                onValueChange = onUpdateTokenInput,
                placeholder = {
                    Text(
                        text = if (tokenType == GitHubPatTokenType.FINE_GRAINED) "github_pat_..." else "ghp_...",
                        style = MonoDetailStyle.copy(fontSize = 12.sp),
                        color = gh.inkMuted
                    )
                },
                singleLine = true,
                enabled = !state.isVerifying,
                isError = state.errorMessage != null,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                textStyle = MonoDetailStyle.copy(color = gh.inkPrimary, fontSize = 13.sp),
                colors = gitHubInputColors(),
                shape = RoundedCornerShape(12.dp),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { showToken = !showToken },
                            modifier = Modifier.testTag("github_pat_toggle_visibility")
                        ) {
                            Icon(
                                imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showToken) "Hide token" else "Show token",
                                tint = gh.inkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (state.tokenInput.isNotEmpty()) {
                            IconButton(
                                onClick = { onUpdateTokenInput("") },
                                modifier = Modifier.testTag("github_pat_clear_input")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Clear token",
                                    tint = gh.inkSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                    if (pasted.isNotEmpty()) {
                                        onUpdateTokenInput(pasted)
                                    } else {
                                        onNotify("Clipboard is empty")
                                    }
                                },
                                modifier = Modifier.testTag("github_pat_paste_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ContentPaste,
                                    contentDescription = "Paste token",
                                    tint = gh.inkSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_pat_token_input")
            )

            AnimatedVisibility(visible = state.errorMessage != null) {
                state.errorMessage?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(gh.warningTint)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = gh.warning,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = gh.warning
                        )
                    }
                }
            }

            AnimatedVisibility(visible = state.statusMessage != null && state.errorMessage == null) {
                state.statusMessage?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(gh.successTint)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = gh.successFg,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = gh.successFg
                        )
                    }
                }
            }

            GitHubPrimaryButton(
                text = if (state.isVerifying) "Verifying…" else if (settings.gitHubPatConnected) "Update & Verify Token" else "Verify & Connect",
                icon = if (state.isVerifying) null else Icons.Filled.CheckCircle,
                enabled = state.tokenInput.isNotBlank() && !state.isVerifying,
                containerColor = gh.success,
                onClick = onVerifyAndSave,
                modifier = Modifier.fillMaxWidth(),
                testTag = "github_pat_save_button"
            )

            if (state.isVerifying) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        color = gh.accentBright,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Checking account via GitHub GraphQL API…",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
            }

            Text(
                text = "Stored encrypted with Android Keystore on this device only. Excluded from backups and never logged.",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                color = gh.inkMuted
            )
        }
    }
}
