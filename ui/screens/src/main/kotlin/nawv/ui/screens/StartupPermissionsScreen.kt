package nawv.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.theme.LocalGitHubColors

@Composable
fun StartupPermissionsScreen(
    hasStorageAccess: Boolean,
    canInstallUnknownApps: Boolean,
    hasNotificationPermission: Boolean = true,
    gitHubPatConnected: Boolean = false,
    gitHubUsername: String = "",
    onRequestAllFilesAccess: () -> Unit,
    onLegacyStoragePermissionResult: (Boolean) -> Unit,
    onRequestInstallPermission: () -> Unit,
    onNotificationPermissionResult: () -> Unit = {},
    onConnectGitHub: () -> Unit = {},
    onContinue: () -> Unit,
    appIcon: @Composable () -> Unit = {}
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    var notificationPromptAttempted by rememberSaveable { mutableStateOf(false) }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val allGranted = result.values.isNotEmpty() && result.values.all { it }
        onLegacyStoragePermissionResult(allGranted)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onNotificationPermissionResult()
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

    val requestNotificationPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context.findActivity()
            val showRationale = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            if (!notificationPromptAttempted || showRationale) {
                notificationPromptAttempted = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openAppNotificationSettings(context)
            }
        } else {
            openAppNotificationSettings(context)
        }
    }

    val showNotificationsRow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || !hasNotificationPermission
    val totalCount = if (showNotificationsRow) 3 else 2
    val grantedCount = (if (hasStorageAccess) 1 else 0) +
        (if (canInstallUnknownApps) 1 else 0) +
        (if (showNotificationsRow && hasNotificationPermission) 1 else 0)
    val requiredGranted = hasStorageAccess && canInstallUnknownApps

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        gh.canvasDeep,
                        gh.canvas,
                        gh.canvasDeep
                    )
                )
            )
            .statusBarsPadding()
            .testTag("startup_permissions_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(36.dp))

                // Branded hero mark with subtle radial glow
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        gh.accent.copy(alpha = 0.22f),
                                        Color.Transparent
                                    ),
                                    center = Offset(size.width / 2f, size.height / 2f),
                                    radius = size.maxDimension * 1.15f
                                ),
                                radius = size.maxDimension * 1.15f
                            )
                        }
                        .clip(RoundedCornerShape(20.dp))
                        .border(
                            width = 0.75.dp,
                            color = gh.accent.copy(alpha = 0.30f),
                            shape = RoundedCornerShape(20.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    appIcon()
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = stringResource(id = nawv.ui.screens.R.string.onboarding_title),
                    style = MaterialTheme.typography.displayMedium.copy(
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp
                    ),
                    color = gh.inkPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(id = nawv.ui.screens.R.string.onboarding_subtitle),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    ),
                    color = gh.inkSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(28.dp))

                // Section header with segmented progress indicator
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(id = nawv.ui.screens.R.string.onboarding_permissions_label),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp
                        ),
                        color = gh.inkMuted
                    )
                    ProgressSegments(
                        total = totalCount,
                        completed = grantedCount
                    )
                }

                // Single grouped card for permissions
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = gh.surfaceCard,
                    border = BorderStroke(0.75.dp, gh.border)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        OnboardingPermissionRow(
                            icon = Icons.Outlined.FolderOpen,
                            title = stringResource(id = nawv.ui.screens.R.string.onboarding_storage_title),
                            subtitle = stringResource(id = nawv.ui.screens.R.string.onboarding_storage_subtitle),
                            granted = hasStorageAccess,
                            onClick = requestStoragePermission,
                            testTag = "startup_permission_storage_row"
                        )

                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = gh.borderMuted,
                            modifier = Modifier.padding(start = 68.dp, end = 16.dp)
                        )

                        OnboardingPermissionRow(
                            icon = Icons.Outlined.InstallMobile,
                            title = stringResource(id = nawv.ui.screens.R.string.onboarding_install_title),
                            subtitle = stringResource(id = nawv.ui.screens.R.string.onboarding_install_subtitle),
                            granted = canInstallUnknownApps,
                            onClick = onRequestInstallPermission,
                            testTag = "startup_permission_install_row"
                        )

                        if (showNotificationsRow) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = gh.borderMuted,
                                modifier = Modifier.padding(start = 68.dp, end = 16.dp)
                            )

                            OnboardingPermissionRow(
                                icon = Icons.Outlined.Notifications,
                                title = stringResource(id = nawv.ui.screens.R.string.onboarding_notifications_title),
                                subtitle = stringResource(id = nawv.ui.screens.R.string.onboarding_notifications_subtitle),
                                granted = hasNotificationPermission,
                                onClick = requestNotificationPermission,
                                testTag = "startup_permission_notifications_row"
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Compact standalone optional GitHub card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = gh.surfaceCard,
                    border = BorderStroke(
                        width = 0.75.dp,
                        color = if (gitHubPatConnected) gh.successFg.copy(alpha = 0.35f) else gh.border
                    )
                ) {
                    OnboardingPermissionRow(
                        icon = Icons.Outlined.Key,
                        title = stringResource(id = nawv.ui.screens.R.string.onboarding_github_title),
                        subtitle = if (gitHubPatConnected && gitHubUsername.isNotBlank()) {
                            "@$gitHubUsername · 5,000 req/hr"
                        } else {
                            stringResource(id = nawv.ui.screens.R.string.onboarding_github_subtitle)
                        },
                        granted = gitHubPatConnected,
                        grantedLabel = stringResource(id = nawv.ui.screens.R.string.onboarding_connected),
                        actionLabel = stringResource(id = nawv.ui.screens.R.string.onboarding_connect),
                        allowClickWhenGranted = true,
                        badgeText = if (!gitHubPatConnected) {
                            stringResource(id = nawv.ui.screens.R.string.onboarding_optional)
                        } else {
                            null
                        },
                        onClick = onConnectGitHub,
                        testTag = "startup_connect_github_row"
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }

            // Docked bottom action section
            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(gh.surfaceCard)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val allGranted = grantedCount == totalCount
                Text(
                    text = if (allGranted) {
                        stringResource(
                            id = nawv.ui.screens.R.string.onboarding_status_all_granted,
                            grantedCount,
                            totalCount
                        )
                    } else {
                        stringResource(
                            id = nawv.ui.screens.R.string.onboarding_status_progress,
                            grantedCount,
                            totalCount
                        )
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (allGranted) gh.successFg else gh.inkMuted,
                    textAlign = TextAlign.Center
                )
                AnimatedContent(
                    targetState = requiredGranted,
                    transitionSpec = {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                    },
                    label = "onboarding_cta_transition",
                    modifier = Modifier.fillMaxWidth()
                ) { ready ->
                    if (ready) {
                        GitHubPrimaryButton(
                            text = stringResource(id = nawv.ui.screens.R.string.onboarding_continue),
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            containerColor = gh.success,
                            onClick = onContinue,
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "startup_permissions_continue_button"
                        )
                    } else {
                        GitHubSecondaryButton(
                            text = stringResource(id = nawv.ui.screens.R.string.onboarding_skip),
                            onClick = onContinue,
                            containerColor = gh.surfaceSubtle,
                            borderColor = gh.border,
                            textColor = gh.inkSecondary,
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "startup_permissions_continue_button"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressSegments(
    total: Int,
    completed: Int
) {
    val gh = LocalGitHubColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics {
            contentDescription = "$completed of $total permissions allowed"
        }
    ) {
        repeat(total) { index ->
            val color by animateColorAsState(
                targetValue = if (index < completed) gh.successFg else gh.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "progress_segment_$index"
            )
            Box(
                modifier = Modifier
                    .size(width = 14.dp, height = 3.5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color)
            )
        }
    }
}

@Composable
private fun OnboardingPermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit,
    testTag: String,
    grantedLabel: String = stringResource(id = nawv.ui.screens.R.string.onboarding_allowed),
    actionLabel: String = stringResource(id = nawv.ui.screens.R.string.onboarding_allow),
    allowClickWhenGranted: Boolean = false,
    badgeText: String? = null
) {
    val gh = LocalGitHubColors.current
    val iconBg by animateColorAsState(
        targetValue = if (granted) gh.successTint else gh.surfaceSubtle,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "perm_icon_bg"
    )
    val iconTint by animateColorAsState(
        targetValue = if (granted) gh.successFg else gh.inkSecondary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "perm_icon_tint"
    )
    val iconBorder by animateColorAsState(
        targetValue = if (granted) gh.successFg.copy(alpha = 0.30f) else gh.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "perm_icon_border"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .clickable(
                enabled = !granted || allowClickWhenGranted,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(iconBg)
                .border(0.75.dp, iconBorder, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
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
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = gh.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!badgeText.isNullOrBlank()) {
                    GitHubPillBadge(
                        text = badgeText,
                        textColor = gh.inkMuted,
                        containerColor = gh.surfaceSubtle,
                        borderColor = gh.border
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp
                ),
                color = gh.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        StatusActionChip(
            granted = granted,
            grantedLabel = grantedLabel,
            actionLabel = actionLabel
        )
    }
}

@Composable
private fun StatusActionChip(
    granted: Boolean,
    grantedLabel: String,
    actionLabel: String
) {
    val gh = LocalGitHubColors.current
    val bg by animateColorAsState(
        targetValue = if (granted) gh.successTint else gh.surfaceSubtle,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chip_bg"
    )
    val border by animateColorAsState(
        targetValue = if (granted) gh.successFg.copy(alpha = 0.40f) else gh.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chip_border"
    )
    val fg by animateColorAsState(
        targetValue = if (granted) gh.successFg else gh.inkPrimary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chip_fg"
    )

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bg,
        border = BorderStroke(0.75.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (granted) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = if (granted) grantedLabel else actionLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openAppNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    }
    val opened = runCatching { context.startActivity(intent) }.isSuccess
    if (!opened) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                }
            )
        }
    }
}
