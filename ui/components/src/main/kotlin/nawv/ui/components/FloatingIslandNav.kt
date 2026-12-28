package nawv.ui.components

import android.view.ViewTreeObserver
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nawv.data.model.NawvHomeTab
import nawv.ui.theme.LocalGitHubColors
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlin.math.roundToInt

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
 * Frosted-glass floating-island bottom navigation bar with a cross-version
 * real-time backdrop blur (works on all Android versions) and a spring-snapping
 * directional sliding pill indicator.
 */
@Composable
fun FloatingIslandBottomBar(
    activeTab: NawvHomeTab,
    onSelectTab: (NawvHomeTab) -> Unit,
    modifier: Modifier = Modifier,
    backdropLayer: GraphicsLayer? = null,
    backdropCoordinatesProvider: (() -> LayoutCoordinates?)? = null
) {
    val gh = LocalGitHubColors.current
    val islandShape = RoundedCornerShape(32.dp)
    val selectedIndex = NawvNavTabs.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)

    val view = LocalView.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val blurRadius = 24.dp
    val blurRadiusPx = remember(density) { with(density) { blurRadius.toPx() } }

    var barCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var blurredFrame by remember { mutableStateOf<BlurredBackdropFrame?>(null) }

    val sampleLayer = rememberGraphicsLayer()
    val blurEngine = remember { CrossVersionBackdropBlurEngine(downsampleFactor = 6) }
    val frameSignal = remember {
        MutableSharedFlow<Unit>(
            replay = 1,
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
    }

    val hasLiveBackdrop = backdropLayer != null && backdropCoordinatesProvider != null

    DisposableEffect(view, hasLiveBackdrop) {
        if (!hasLiveBackdrop) {
            onDispose {}
        } else {
            val drawListener = ViewTreeObserver.OnDrawListener {
                frameSignal.tryEmit(Unit)
            }
            val observer = view.viewTreeObserver
            if (observer.isAlive) {
                observer.addOnDrawListener(drawListener)
                frameSignal.tryEmit(Unit)
            }
            onDispose {
                val currentObserver = view.viewTreeObserver
                if (currentObserver.isAlive) {
                    currentObserver.removeOnDrawListener(drawListener)
                }
            }
        }
    }

    LaunchedEffect(hasLiveBackdrop, backdropLayer, blurRadiusPx, density, layoutDirection) {
        if (!hasLiveBackdrop || backdropLayer == null || backdropCoordinatesProvider == null) {
            blurredFrame = null
            return@LaunchedEffect
        }
        frameSignal.conflate().collect {
            withFrameNanos {}
            val barCoords = barCoordinates
            val srcCoords = backdropCoordinatesProvider()
            if (barCoords != null && srcCoords != null && barCoords.isAttached && srcCoords.isAttached) {
                val offsetInBackdrop = srcCoords.localPositionOf(barCoords, Offset.Zero)
                val updated = blurEngine.captureAndBlur(
                    sampleLayer = sampleLayer,
                    backdropLayer = backdropLayer,
                    barOffset = offsetInBackdrop,
                    pillWidthPx = barCoords.size.width.toFloat(),
                    pillHeightPx = barCoords.size.height.toFloat(),
                    blurRadiusPx = blurRadiusPx,
                    density = density,
                    layoutDirection = layoutDirection
                )
                if (updated != null) {
                    blurredFrame = updated
                }
            }
        }
    }

    val topHighlight = Color.White.copy(alpha = 0.24f)
    val outerBorder = gh.border.copy(alpha = 0.56f)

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
                .onGloballyPositioned { coords ->
                    barCoordinates = coords
                    if (hasLiveBackdrop) {
                        frameSignal.tryEmit(Unit)
                    }
                }
                .shadow(
                    elevation = 16.dp,
                    shape = islandShape,
                    ambientColor = Color.Black.copy(alpha = 0.45f),
                    spotColor = Color.Black.copy(alpha = 0.38f)
                )
                .clip(islandShape)
        ) {
            // Cross-version blurred backdrop sampled from the live content behind the bar.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        val frame = blurredFrame ?: return@drawBehind
                        val pad = frame.padPx
                        drawImage(
                            image = frame.bitmap,
                            dstOffset = IntOffset((-pad).roundToInt(), (-pad).roundToInt()),
                            dstSize = IntSize(
                                width = (size.width + pad * 2f).roundToInt(),
                                height = (size.height + pad * 2f).roundToInt()
                            ),
                            filterQuality = FilterQuality.Medium
                        )
                    }
            )

            // Translucent glass tint so the blurred live backdrop shines clearly through.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                gh.surfaceOverlay.copy(alpha = 0.28f),
                                gh.canvasDeep.copy(alpha = 0.40f)
                            )
                        )
                    )
            )

            // Subtle upper specular sheen for crisp optical glass depth.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = 0.11f),
                            0.44f to Color.Transparent,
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
                    val tabCount = NawvNavTabs.size.coerceAtLeast(1)
                    val slotWidth = maxWidth / tabCount
                    val indicatorOffset by animateDpAsState(
                        targetValue = slotWidth * selectedIndex,
                        animationSpec = spring(
                            dampingRatio = 0.74f,
                            stiffness = Spring.StiffnessMedium
                        ),
                        label = "island_indicator_slide"
                    )

                    // Shared directional sliding pill indicator
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(x = indicatorOffset.toPx().roundToInt(), y = 0)
                            }
                            .width(slotWidth)
                            .fillMaxHeight()
                            .padding(horizontal = 2.dp)
                            .clip(RoundedCornerShape(26.dp))
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        gh.accent.copy(alpha = 0.16f),
                                        gh.accent.copy(alpha = 0.08f)
                                    )
                                )
                            )
                            .border(
                                width = 0.85.dp,
                                brush = Brush.verticalGradient(
                                    listOf(
                                        gh.accent.copy(alpha = 0.42f),
                                        gh.inkSecondary.copy(alpha = 0.18f)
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
                            val isSelected = item.tab == activeTab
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
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "island_item_fg"
    )
    val iconColor by animateColorAsState(
        targetValue = if (isSelected) gh.accentBright else gh.inkMuted,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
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
        targetValue = if (isSelected) 1.10f else 1f,
        animationSpec = spring(
            dampingRatio = 0.68f,
            stiffness = Spring.StiffnessMedium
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
 * with a spring-sliding active indicator.
 */
@Composable
fun NawvAdaptiveNavRail(
    activeTab: NawvHomeTab,
    onSelectTab: (NawvHomeTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val selectedIndex = NawvNavTabs.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)
    val itemHeight = 64.dp
    val itemGap = 12.dp
    val indicatorY by animateDpAsState(
        targetValue = (itemHeight + itemGap) * selectedIndex,
        animationSpec = spring(
            dampingRatio = 0.74f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "rail_indicator_slide"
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
                    .offset { IntOffset(x = 0, y = indicatorY.toPx().roundToInt()) }
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                gh.accent.copy(alpha = 0.16f),
                                gh.accent.copy(alpha = 0.08f)
                            )
                        )
                    )
                    .border(
                        width = 0.85.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                gh.accent.copy(alpha = 0.42f),
                                gh.inkSecondary.copy(alpha = 0.18f)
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
                    val isSelected = item.tab == activeTab
                    val iconFg by animateColorAsState(
                        targetValue = if (isSelected) gh.accentBright else gh.inkMuted,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
                        label = "rail_icon_fg"
                    )
                    val labelFg by animateColorAsState(
                        targetValue = if (isSelected) gh.inkPrimary else gh.inkMuted,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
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
