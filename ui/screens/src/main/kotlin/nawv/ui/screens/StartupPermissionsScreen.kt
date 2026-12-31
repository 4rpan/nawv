package nawv.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.theme.LocalGitHubColors

@Composable
fun StartupPermissionsScreen(
    hasStorageAccess: Boolean,
    canInstallUnknownApps: Boolean,
    gitHubPatConnected: Boolean = false,
    gitHubUsername: String = "",
    onRequestAllFilesAccess: () -> Unit,
    onLegacyStoragePermissionResult: (Boolean) -> Unit,
    onRequestInstallPermission: () -> Unit,
    onConnectGitHub: () -> Unit = {},
    onContinue: () -> Unit,
    appIcon: @Composable () -> Unit = {}
) {
    val gh = LocalGitHubColors.current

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

    val grantedCount = (if (hasStorageAccess) 1 else 0) + (if (canInstallUnknownApps) 1 else 0)
    val bothGranted = grantedCount == 2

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
            .navigationBarsPadding()
            .testTag("startup_permissions_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // Branded onboarding header with app icon & tagline
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    gh.accent.copy(alpha = 0.08f),
                                    Color.Transparent
                                )
                            )
                        )
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .border(1.dp, gh.accent.copy(alpha = 0.35f), RoundedCornerShape(22.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        appIcon()
                    }
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = "nawv",
                        style = MaterialTheme.typography.displayMedium.copy(
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp
                        ),
                        color = gh.inkPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Ship your vibe coded apps with ease.\nSign, Install, Update!",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            lineHeight = 21.sp
                        ),
                        color = gh.inkSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = gh.border)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "PERMISSIONS",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp
                        ),
                        color = gh.inkMuted
                    )
                    Text(
                        text = "Grant access to scan folders, sign APKs, and install updates.",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = gh.border)

                StartupPermissionRow(
                    icon = Icons.Outlined.FolderOpen,
                    title = "File access",
                    subtitle = "Scan Downloads & manage Nawv folders",
                    granted = hasStorageAccess,
                    onClick = requestStoragePermission,
                    testTag = "startup_permission_storage_row"
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = gh.border,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                StartupPermissionRow(
                    icon = Icons.Outlined.InstallMobile,
                    title = "Install unknown apps",
                    subtitle = "Required to install and update APKs",
                    granted = canInstallUnknownApps,
                    onClick = onRequestInstallPermission,
                    testTag = "startup_permission_install_row"
                )
                HorizontalDivider(thickness = 0.5.dp, color = gh.border)

                // Optional GitHub PAT Setup section
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "GITHUB",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp
                            ),
                            color = gh.inkMuted
                        )
                        GitHubPillBadge(
                            text = "Optional",
                            textColor = gh.inkSecondary,
                            containerColor = gh.surfaceSubtle,
                            borderColor = gh.border
                        )
                    }
                    Text(
                        text = "Track private repos, use GraphQL API (5,000 req/hr), and get 15-min update alerts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = gh.inkSecondary
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = gh.border)

                StartupPermissionRow(
                    icon = Icons.Outlined.Key,
                    title = "Connect GitHub (w/ PAT)",
                    subtitle = if (gitHubPatConnected && gitHubUsername.isNotBlank()) {
                        "Connected as @$gitHubUsername · 15m checks active"
                    } else {
                        "Optional · Private repos & optimized GraphQL API"
                    },
                    granted = gitHubPatConnected,
                    grantedLabel = "Connected",
                    actionLabel = "Connect",
                    allowClickWhenGranted = true,
                    badgeText = if (!gitHubPatConnected) "Optional" else null,
                    onClick = onConnectGitHub,
                    testTag = "startup_connect_github_row"
                )
                HorizontalDivider(thickness = 0.5.dp, color = gh.border)
            }

            HorizontalDivider(thickness = 0.5.dp, color = gh.border)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(gh.surfaceCard)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (bothGranted) {
                        "All set — 2 of 2 permissions granted"
                    } else {
                        "$grantedCount of 2 permissions granted"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (bothGranted) gh.successFg else gh.inkMuted
                )
                if (bothGranted) {
                    GitHubPrimaryButton(
                        text = "Continue",
                        icon = Icons.AutoMirrored.Filled.ArrowForward,
                        containerColor = gh.success,
                        onClick = onContinue,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "startup_permissions_continue_button"
                    )
                } else {
                    GitHubSecondaryButton(
                        text = "Skip for now",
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

@Composable
private fun StartupPermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit,
    testTag: String,
    grantedLabel: String = "Granted",
    actionLabel: String = "Grant",
    allowClickWhenGranted: Boolean = false,
    badgeText: String? = null
) {
    val gh = LocalGitHubColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 72.dp)
            .clickable(enabled = !granted || allowClickWhenGranted, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (granted) gh.successTint else gh.surfaceSubtle)
                .border(
                    width = 0.75.dp,
                    color = if (granted) gh.successFg.copy(alpha = 0.35f) else gh.border,
                    shape = RoundedCornerShape(10.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (granted) Icons.Filled.Check else icon,
                contentDescription = null,
                tint = if (granted) gh.successFg else gh.inkSecondary,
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
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = gh.inkPrimary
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
                style = MaterialTheme.typography.bodySmall,
                color = gh.inkMuted
            )
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (granted) gh.successTint else gh.surfaceSubtle,
            border = BorderStroke(
                width = 0.75.dp,
                color = if (granted) gh.successFg.copy(alpha = 0.45f) else gh.border
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (granted) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = gh.successFg,
                        modifier = Modifier.size(13.dp)
                    )
                }
                Text(
                    text = if (granted) grantedLabel else actionLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (granted) gh.successFg else gh.inkSecondary
                )
            }
        }
    }
}
