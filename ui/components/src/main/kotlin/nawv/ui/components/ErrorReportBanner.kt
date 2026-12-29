package nawv.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import nawv.data.model.ErrorReport
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.MonoDetailStyle

/**
 * Reusable danger-tinted error card with one-tap Copy Error and pre-populated Report on GitHub actions.
 */
@Composable
fun ErrorReportBanner(
    report: ErrorReport,
    modifier: Modifier = Modifier,
    showDetailsByDefault: Boolean = false,
    onNotify: ((String) -> Unit)? = null
) {
    val gh = LocalGitHubColors.current
    val context = LocalContext.current
    var copied by remember(report) { mutableStateOf(false) }
    var detailsExpanded by remember(report) { mutableStateOf(showDetailsByDefault) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000L)
            copied = false
        }
    }

    val hasDistinctDetails = report.technicalDetails.isNotBlank() &&
        report.technicalDetails.trim() != report.message.trim()

    val handleCopy: () -> Unit = {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("nawv error report", report.toClipboardMarkdown()))
        copied = true
        if (onNotify != null) {
            onNotify("Error copied to clipboard")
        } else {
            Toast.makeText(context, "Error copied to clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    val handleReportGitHub: () -> Unit = {
        val url = report.toGitHubIssueUrl()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            val msg = "No browser found to open GitHub. Use Copy error instead."
            if (onNotify != null) {
                onNotify(msg)
            } else {
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = gh.dangerTint,
        border = BorderStroke(0.75.dp, gh.danger.copy(alpha = 0.42f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("error_report_banner")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = "Error",
                    tint = gh.danger,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (report.title.isNotBlank()) {
                        Text(
                            text = report.title,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = gh.danger
                        )
                    }
                    Text(
                        text = report.message,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                        color = gh.inkPrimary
                    )
                }
            }

            if (hasDistinctDetails) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { detailsExpanded = !detailsExpanded }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .testTag("error_details_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (detailsExpanded) "Hide technical details" else "Show technical details",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = gh.inkSecondary
                    )
                    Icon(
                        imageVector = if (detailsExpanded) {
                            Icons.Filled.KeyboardArrowUp
                        } else {
                            Icons.Filled.KeyboardArrowDown
                        },
                        contentDescription = if (detailsExpanded) "Collapse details" else "Expand details",
                        tint = gh.inkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                AnimatedVisibility(
                    visible = detailsExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 140.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(gh.canvasDeep)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            text = report.technicalDetails,
                            style = MonoDetailStyle.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = gh.inkSecondary
                        )
                    }
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val sideBySide = maxWidth >= 280.dp
                if (sideBySide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ErrorActionChipButton(
                            text = if (copied) "Copied" else "Copy error",
                            icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentColor = if (copied) gh.successFg else gh.inkPrimary,
                            borderColor = if (copied) gh.successFg.copy(alpha = 0.55f) else gh.border,
                            containerColor = if (copied) gh.successTint else gh.surfaceCard,
                            onClick = handleCopy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("error_copy_button")
                        )
                        ErrorActionChipButton(
                            text = "Report on GitHub",
                            icon = Icons.Outlined.BugReport,
                            contentColor = gh.danger,
                            borderColor = gh.danger.copy(alpha = 0.5f),
                            containerColor = gh.surfaceCard,
                            onClick = handleReportGitHub,
                            modifier = Modifier
                                .weight(1.15f)
                                .testTag("error_report_github_button")
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ErrorActionChipButton(
                            text = if (copied) "Copied" else "Copy error",
                            icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentColor = if (copied) gh.successFg else gh.inkPrimary,
                            borderColor = if (copied) gh.successFg.copy(alpha = 0.55f) else gh.border,
                            containerColor = if (copied) gh.successTint else gh.surfaceCard,
                            onClick = handleCopy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("error_copy_button")
                        )
                        ErrorActionChipButton(
                            text = "Report on GitHub",
                            icon = Icons.Outlined.BugReport,
                            contentColor = gh.danger,
                            borderColor = gh.danger.copy(alpha = 0.5f),
                            containerColor = gh.surfaceCard,
                            onClick = handleReportGitHub,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("error_report_github_button")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorActionChipButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentColor: androidx.compose.ui.graphics.Color,
    borderColor: androidx.compose.ui.graphics.Color,
    containerColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.75.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        modifier = modifier.defaultMinSize(minHeight = 48.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
