package nawv.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.model.NawvHomeTab
import nawv.ui.theme.LocalGitHubColors

private data class NavTabVisual(
    val tab: NawvHomeTab,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val NawvNavTabs = listOf(
    NavTabVisual(
        tab = NawvHomeTab.EXPLORE,
        selectedIcon = Icons.Filled.FolderZip,
        unselectedIcon = Icons.Outlined.FolderZip
    ),
    NavTabVisual(
        tab = NawvHomeTab.IMPORT,
        selectedIcon = Icons.Filled.FileDownload,
        unselectedIcon = Icons.Outlined.FileDownload
    ),
    NavTabVisual(
        tab = NawvHomeTab.SETTINGS,
        selectedIcon = NawvIcons.HexagonSettings,
        unselectedIcon = NawvIcons.HexagonSettings
    ),
    NavTabVisual(
        tab = NawvHomeTab.INSTALLED,
        selectedIcon = Icons.Filled.InstallMobile,
        unselectedIcon = Icons.Outlined.InstallMobile
    )
)

/**
 * Optical frosted-glass floating-island bottom navigation bar with zero-readback
 * GPU-composited animations and support for an unselected initial state (`activeTab = null`).
 */
@Composable
fun FloatingIslandBottomBar(
    activeTab: NawvHomeTab?,
    onSelectTab: (NawvHomeTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val islandShape = RoundedCornerShape(32.dp)
    val selectedIndex = if (activeTab != null) {
        NawvNavTabs.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)
    } else {
        null
    }

    val indicatorSlot = remember { Animatable(selectedIndex?.toFloat() ?: 0f) }
    var hadSelection by remember { mutableStateOf(selectedIndex != null) }

    LaunchedEffect(selectedIndex) {
        if (selectedIndex == null) {
            hadSelection = false
            return@LaunchedEffect
        }
        if (!hadSelection) {
            // Snap directly to the initial target slot (e.g. Explore) so it fades/scales in place.
            indicatorSlot.snapTo(selectedIndex.toFloat())
            hadSelection = true
        } else {
            indicatorSlot.animateTo(
                targetValue = selectedIndex.toFloat(),
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = 440f
                )
            )
        }
    }

    val indicatorAlpha by animateFloatAsState(
        targetValue = if (selectedIndex != null) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "island_indicator_alpha"
    )
    val indicatorScale by animateFloatAsState(
        targetValue = if (selectedIndex != null) 1f else 0.86f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 380f
        ),
        label = "island_indicator_scale"
    )

    val topHighlight = Color.White.copy(alpha = 0.22f)
    val outerBorder = gh.border.copy(alpha = 0.68f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .height(64.dp)
                .shadow(
                    elevation = 16.dp,
                    shape = islandShape,
                    ambientColor = Color.Black.copy(alpha = 0.50f),
                    spotColor = Color.Black.copy(alpha = 0.44f)
                )
                .clip(islandShape)
        ) {
            // Layered translucent dark glass fill (zero GPU->CPU readback stalls)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                gh.surfaceOverlay.copy(alpha = 0.88f),
                                gh.canvasDeep.copy(alpha = 0.94f)
                            )
                        )
                    )
            )

            // Subtle upper specular sheen for crisp optical glass depth
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = 0.10f),
                            0.42f to Color.White.copy(alpha = 0.015f),
                            1.0f to Color.Transparent
                        )
                    )
            )

            Surface(
                modifier = Modifier.matchParentSize(),
                shape = islandShape,
                color = Color.Transparent,
                border = BorderStroke(
                    width = 0.85.dp,
                    brush = Brush.verticalGradient(listOf(topHighlight, outerBorder))
                )
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 6.dp, vertical = 5.dp)
                ) {
                    val density = LocalDensity.current
                    val tabCount = NawvNavTabs.size.coerceAtLeast(1)
                    val slotWidth = maxWidth / tabCount
                    val slotWidthPx = with(density) { slotWidth.toPx() }

                    // Pure GPU-translated sliding pill indicator (never triggers relayout)
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationX = indicatorSlot.value * slotWidthPx
                                alpha = indicatorAlpha
                                scaleX = indicatorScale
                                scaleY = indicatorScale
                            }
                            .width(slotWidth)
                            .fillMaxHeight()
                            .padding(horizontal = 2.dp)
                            .clip(RoundedCornerShape(26.dp))
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        gh.accent.copy(alpha = 0.18f),
                                        gh.accent.copy(alpha = 0.08f)
                                    )
                                )
                            )
                            .border(
                                width = 0.85.dp,
                                brush = Brush.verticalGradient(
                                    listOf(
                                        gh.accent.copy(alpha = 0.46f),
                                        gh.inkSecondary.copy(alpha = 0.16f)
                                    )
                                ),
                                shape = RoundedCornerShape(26.dp)
                            )
                    )

                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NawvNavTabs.forEach { item ->
                            val isSelected = activeTab == item.tab
                            FloatingIslandNavItem(
                                visual = item,
                                isSelected = isSelected,
                                onClick = { onSelectTab(item.tab) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingIslandNavItem(
    visual: NavTabVisual,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) gh.inkPrimary else gh.inkMuted,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "island_item_fg"
    )
    val iconColor by animateColorAsState(
        targetValue = if (isSelected) gh.accentBright else gh.inkMuted,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "island_icon_fg"
    )
    val itemScale by animateFloatAsState(
        targetValue = if (isPressed) 0.91f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "island_item_scale"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (isSelected) 1.08f else 1f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 420f
        ),
        label = "island_icon_scale"
    )

    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 2.dp)
            .graphicsLayer {
                scaleX = itemScale
                scaleY = itemScale
            }
            .clip(RoundedCornerShape(26.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = gh.accentBright.copy(alpha = 0.28f)),
                role = Role.Tab,
                onClick = onClick
            )
            .testTag("nav_tab_${visual.tab.name.lowercase()}")
            .semantics {
                selected = isSelected
                contentDescription = visual.tab.label
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (isSelected) visual.selectedIcon else visual.unselectedIcon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    }
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = visual.tab.shortLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    letterSpacing = 0.sp
                ),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Adaptive vertical side rail for Expanded (tablet/desktop) window widths
 * with a GPU-translated spring-sliding active indicator and unselected initial state support.
 */
@Composable
fun NawvAdaptiveNavRail(
    activeTab: NawvHomeTab?,
    onSelectTab: (NawvHomeTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val selectedIndex = if (activeTab != null) {
        NawvNavTabs.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)
    } else {
        null
    }
    val itemHeight = 64.dp
    val itemGap = 12.dp
    val density = LocalDensity.current
    val stepPx = with(density) { (itemHeight + itemGap).toPx() }

    val indicatorSlot = remember { Animatable(selectedIndex?.toFloat() ?: 0f) }
    var hadSelection by remember { mutableStateOf(selectedIndex != null) }

    LaunchedEffect(selectedIndex) {
        if (selectedIndex == null) {
            hadSelection = false
            return@LaunchedEffect
        }
        if (!hadSelection) {
            indicatorSlot.snapTo(selectedIndex.toFloat())
            hadSelection = true
        } else {
            indicatorSlot.animateTo(
                targetValue = selectedIndex.toFloat(),
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = 440f
                )
            )
        }
    }

    val indicatorAlpha by animateFloatAsState(
        targetValue = if (selectedIndex != null) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "rail_indicator_alpha"
    )
    val indicatorScale by animateFloatAsState(
        targetValue = if (selectedIndex != null) 1f else 0.86f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 380f
        ),
        label = "rail_indicator_scale"
    )

    Surface(
        modifier = modifier
            .width(92.dp)
            .fillMaxHeight(),
        color = gh.surfaceCard,
        border = BorderStroke(0.5.dp, gh.border)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .navigationBarsPadding()
                .padding(vertical = 20.dp, horizontal = 8.dp)
        ) {
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        translationY = indicatorSlot.value * stepPx
                        alpha = indicatorAlpha
                        scaleX = indicatorScale
                        scaleY = indicatorScale
                    }
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                gh.accent.copy(alpha = 0.18f),
                                gh.accent.copy(alpha = 0.08f)
                            )
                        )
                    )
                    .border(
                        width = 0.85.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                gh.accent.copy(alpha = 0.46f),
                                gh.inkSecondary.copy(alpha = 0.16f)
                            )
                        ),
                        shape = RoundedCornerShape(16.dp)
                    )
            )

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(itemGap)
            ) {
                NawvNavTabs.forEach { item ->
                    val isSelected = activeTab == item.tab
                    val iconFg by animateColorAsState(
                        targetValue = if (isSelected) gh.accentBright else gh.inkMuted,
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                        label = "rail_icon_fg"
                    )
                    val labelFg by animateColorAsState(
                        targetValue = if (isSelected) gh.inkPrimary else gh.inkMuted,
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                        label = "rail_label_fg"
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeight)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(
                                role = Role.Tab,
                                onClick = { onSelectTab(item.tab) }
                            )
                            .testTag("nav_rail_${item.tab.name.lowercase()}")
                            .semantics {
                                selected = isSelected
                                contentDescription = item.tab.label
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isSelected) item.selectedIcon else item.unselectedIcon,
                                    contentDescription = null,
                                    tint = iconFg,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Text(
                                text = item.tab.shortLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = labelFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
