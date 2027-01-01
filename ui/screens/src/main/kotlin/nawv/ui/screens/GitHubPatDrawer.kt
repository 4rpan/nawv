package nawv.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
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

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

private fun openUrlInBrowser(
    context: Context,
    url: String,
    onNotify: (String) -> Unit
) {
    val trimmed = url.trim()
    if (!trimmed.startsWith("https://", ignoreCase = true)) {
        onNotify("Only https:// links can be opened.")
        return
    }
    val uri = Uri.parse(trimmed)
    val activity = context.findHostActivity()
    val launchContext = activity ?: context
    val needsNewTask = activity == null

    val browserProbe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
    }
    val browserActivities = runCatching {
        val pm = context.packageManager
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                browserProbe,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(browserProbe, PackageManager.MATCH_ALL)
        }
        resolved
            .mapNotNull { it.activityInfo }
            .filter { it.exported }
            .distinctBy { "${it.packageName}/${it.name}" }
    }.getOrDefault(emptyList())

    val chooser = if (browserActivities.size >= 2) {
        val explicitIntents = browserActivities.map { info ->
            Intent(Intent.ACTION_VIEW, uri).apply {
                component = ComponentName(info.packageName, info.name)
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        Intent.createChooser(explicitIntents.first(), "Open with").apply {
            putExtra(Intent.EXTRA_INITIAL_INTENTS, explicitIntents.drop(1).toTypedArray())
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } else {
        val baseIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        Intent.createChooser(baseIntent, "Open with").apply {
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    if (runCatching { launchContext.startActivity(chooser) }.isSuccess) {
        return
    }

    val fallbackChooser = Intent.createChooser(
        Intent(Intent.ACTION_VIEW, uri).apply {
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        },
        "Open with"
    ).apply {
        if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    if (runCatching { launchContext.startActivity(fallbackChooser) }.isSuccess) {
        return
    }

    copyTextToClipboard(context, "GitHub Token URL", trimmed)
    onNotify("No browser found — link copied to clipboard")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubPatDrawer(
    state: GitHubPatDrawerState,
    settings: NawvSettings,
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
    var selectedTokenType by remember { mutableStateOf(GitHubPatTokenType.FINE_GRAINED) }
    val tokenUrl = selectedTokenType.createUrl

    var showToken by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onNotificationPermissionResult()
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
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (settings.gitHubPatConnected) gh.successTint else gh.accentTint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (settings.gitHubPatConnected) Icons.Filled.CheckCircle else Icons.Filled.Key,
                            contentDescription = null,
                            tint = if (settings.gitHubPatConnected) gh.successFg else gh.accentBright,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "GitHub Token",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = gh.inkPrimary
                        )
                        Text(
                            text = "Private repos · CI artifacts · Update checks",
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
                        contentDescription = "Close",
                        tint = gh.inkSecondary
                    )
                }
            }

            // Connected account summary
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
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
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
                                    text = buildString {
                                        append("@${settings.gitHubUsername}")
                                        if (settings.gitHubRateLimitRemaining >= 0 && settings.gitHubRateLimitLimit > 0) {
                                            append(" · ${settings.gitHubRateLimitRemaining}/${settings.gitHubRateLimitLimit}")
                                        }
                                    },
                                    style = MonoDetailStyle.copy(fontSize = 11.sp),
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GitHubSecondaryButton(
                                text = if (state.isVerifying) "Checking…" else "Verify",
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

            // Compact notification permission prompt (Android 13+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !state.hasNotificationPermission) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = gh.warningTint,
                    border = BorderStroke(0.75.dp, gh.warning.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = gh.warning,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Allow notifications for update alerts",
                            style = MaterialTheme.typography.bodySmall,
                            color = gh.warning,
                            modifier = Modifier.weight(1f)
                        )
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

            // Step 1: Generate token
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "1. GENERATE TOKEN",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    color = gh.inkMuted
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GitHubPatTokenType.entries.forEach { tokenType ->
                        val isSelected = selectedTokenType == tokenType
                        Surface(
                            onClick = { selectedTokenType = tokenType },
                            shape = RoundedCornerShape(999.dp),
                            color = if (isSelected) gh.accentTint else gh.surfaceSubtle,
                            border = BorderStroke(
                                0.75.dp,
                                if (isSelected) gh.accent.copy(alpha = 0.55f) else gh.border
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("github_pat_type_${tokenType.name.lowercase()}")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = tokenType.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) gh.accentBright else gh.inkSecondary
                                )
                            }
                        }
                    }
                }
                Text(
                    text = selectedTokenType.expirationHint + " Click Generate token, copy it, and paste below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gh.inkSecondary
                )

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
                            text = tokenUrl,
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
                                copyTextToClipboard(context, "GitHub Token URL", tokenUrl)
                                onNotify("URL copied")
                            },
                            modifier = Modifier.testTag("github_pat_copy_url_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Copy URL",
                                tint = gh.inkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                GitHubSecondaryButton(
                    text = "Open in browser",
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    containerColor = gh.surfaceSubtle,
                    borderColor = gh.accent.copy(alpha = 0.45f),
                    textColor = gh.accentBright,
                    onClick = { openUrlInBrowser(context, tokenUrl, onNotify) },
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "github_pat_open_browser_button"
                )
            }

            HorizontalDivider(thickness = 0.75.dp, color = gh.border)

            // Step 2: Paste & connect
            Text(
                text = if (settings.gitHubPatConnected) "2. REPLACE & DONE" else "2. PASTE & DONE",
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
                        text = "ghp_...",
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
                text = if (state.isVerifying) "Verifying…" else if (settings.gitHubPatConnected) "Update Token" else "Connect",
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
                        text = "Verifying…",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkMuted
                    )
                }
            }

            Text(
                text = "Encrypted with Android Keystore.",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = gh.inkMuted
            )
        }
    }
}
