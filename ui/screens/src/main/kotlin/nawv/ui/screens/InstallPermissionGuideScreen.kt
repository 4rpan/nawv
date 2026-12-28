package nawv.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.ui.components.GitHubCard
import nawv.ui.components.GitHubPillBadge
import nawv.ui.components.GitHubPrimaryButton
import nawv.ui.components.GitHubSecondaryButton
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

@Composable
fun InstallPermissionGuideScreen(
    pendingAppName: String?,
    openedSettings: Boolean,
    stillOffHint: Boolean,
    onOpenSettings: () -> Unit,
    onCheckAgain: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    val gh = LocalGitHubColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(gh.canvas)
            .testTag("install_permission_guide_screen")
    ) {
        NawvSubScreenTopBar(
            title = "Allow app installs",
            subtitle = "One-time Android setup",
            onBack = onDismiss
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero explanation card
            GitHubCard(
                cornerRadius = 16.dp,
                containerColor = gh.surfaceCard,
                borderColor = gh.warning.copy(alpha = 0.45f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(gh.warningTint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = "Install permission required",
                            tint = gh.warning,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "One-time permission needed",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = gh.inkPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        GitHubPillBadge(
                            text = if (openedSettings) "Waiting to return" else "Permission off",
                            textColor = if (openedSettings) gh.link else gh.warning,
                            containerColor = if (openedSettings) gh.accentTint else gh.warningTint,
                            borderColor = (if (openedSettings) gh.link else gh.warning).copy(alpha = 0.35f)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = if (!pendingAppName.isNullOrBlank()) {
                        "Android blocks apps from installing APKs until you allow it once. Enable it for nawv and $pendingAppName will download, sign (V3), and install automatically."
                    } else {
                        "Android blocks apps from installing APKs until you allow it once. Enable it for nawv so local and downloaded APKs can be installed automatically."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = gh.inkSecondary
                )
            }

            // Step-by-step instructions
            GitHubCard(
                cornerRadius = 16.dp,
                containerColor = gh.surfaceCard,
                borderColor = gh.border
            ) {
                Text(
                    text = "Step-by-step instructions",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = gh.inkPrimary
                )
                Spacer(modifier = Modifier.height(12.dp))

                PermissionStepRow(
                    stepNumber = 1,
                    title = "Open Install unknown apps",
                    body = "Tap \"Open Android Settings\" below to jump directly to nawv's permission page.",
                    highlighted = !openedSettings
                )
                StepDivider()
                PermissionStepRow(
                    stepNumber = 2,
                    title = "Turn on \"Allow from this source\"",
                    body = "Flip the toggle switch ON. If your phone opens App info instead, tap \"Install unknown apps\" → toggle ON.",
                    highlighted = openedSettings
                )
                Spacer(modifier = Modifier.height(10.dp))
                // Mini visual cue mimicking the Android toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(gh.canvas)
                        .border(1.dp, gh.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Allow from this source",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = gh.inkPrimary
                    )
                    Icon(
                        imageVector = Icons.Filled.ToggleOn,
                        contentDescription = "Toggle on",
                        tint = gh.successFg,
                        modifier = Modifier.size(28.dp)
                    )
                }
                StepDivider()
                PermissionStepRow(
                    stepNumber = 3,
                    title = "Come back to nawv",
                    body = if (!pendingAppName.isNullOrBlank()) {
                        "Press Back to return here — nawv detects it automatically and resumes installing $pendingAppName."
                    } else {
                        "Press Back to return here — nawv detects it automatically so you can install any app or game."
                    },
                    highlighted = false
                )
            }

            AnimatedVisibility(visible = stillOffHint) {
                GitHubCard(
                    cornerRadius = 12.dp,
                    containerColor = gh.dangerTint,
                    borderColor = gh.danger.copy(alpha = 0.4f)
                ) {
                    Text(
                        text = "Still turned off. Open Settings again, make sure \"Allow from this source\" is toggled ON for nawv, then return here.",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = gh.danger
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }

        // Sticky bottom actions
        HorizontalDivider(thickness = 0.5.dp, color = gh.border)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(gh.surfaceCard)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GitHubPrimaryButton(
                text = "Open Android Settings",
                icon = Icons.Filled.OpenInNew,
                containerColor = gh.accent,
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                testTag = "install_permission_open_settings_button"
            )
            GitHubSecondaryButton(
                text = "I've enabled it — Check now",
                icon = if (openedSettings) Icons.Filled.CheckCircle else Icons.Filled.Refresh,
                onClick = onCheckAgain,
                modifier = Modifier.fillMaxWidth(),
                testTag = "install_permission_recheck_button"
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("install_permission_not_now_button")
            ) {
                Text(
                    text = "Not now",
                    style = MaterialTheme.typography.labelLarge,
                    color = gh.inkSecondary
                )
            }
        }
    }
}

@Composable
private fun PermissionStepRow(
    stepNumber: Int,
    title: String,
    body: String,
    highlighted: Boolean
) {
    val gh = LocalGitHubColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (highlighted) gh.accent else gh.surfaceSubtle)
                .border(1.dp, if (highlighted) gh.accent else gh.border, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stepNumber.toString(),
                style = MonoDetailStyle.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                ),
                color = if (highlighted) Color.Black else gh.inkPrimary
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = gh.inkPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = gh.inkSecondary
            )
        }
    }
}

@Composable
private fun StepDivider() {
    val gh = LocalGitHubColors.current
    HorizontalDivider(
        thickness = 1.dp,
        color = gh.borderMuted,
        modifier = Modifier.padding(start = 42.dp, top = 12.dp, bottom = 12.dp)
    )
}
