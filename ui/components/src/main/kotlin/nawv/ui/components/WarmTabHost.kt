package nawv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import nawv.data.model.NawvHomeTab

/**
 * Keeps visited tab destinations warm in memory while transitioning smoothly using
 * GPU-only layer transforms (`translationX` + `alpha`).
 *
 * Inactive tabs stay measured (preserving `LazyColumn` scroll positions and cached state)
 * but are skipped during placement when idle, eliminating draw cost, touch bleed,
 * and accessibility focus.
 */
@Composable
fun WarmTabHost(
    activeTab: NawvHomeTab,
    modifier: Modifier = Modifier,
    content: @Composable (tab: NawvHomeTab, isActive: Boolean) -> Unit
) {
    var visitedTabs by remember { mutableStateOf(setOf(activeTab)) }
    var currentTab by remember { mutableStateOf(activeTab) }
    var outgoingTab by remember { mutableStateOf<NawvHomeTab?>(null) }
    var isForward by remember { mutableStateOf(true) }
    var isAnimating by remember { mutableStateOf(false) }
    val progress = remember { Animatable(1f) }

    // Ensure the active tab is always included synchronously on first frame it appears.
    val renderedTabs = if (activeTab in visitedTabs) visitedTabs else visitedTabs + activeTab

    LaunchedEffect(activeTab) {
        if (activeTab !in visitedTabs) {
            visitedTabs = visitedTabs + activeTab
        }
        if (activeTab == currentTab) return@LaunchedEffect

        val previous = currentTab
        outgoingTab = previous
        currentTab = activeTab
        isForward = activeTab.ordinal >= previous.ordinal
        isAnimating = true
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = 230,
                easing = FastOutSlowInEasing
            )
        )
        isAnimating = false
        outgoingTab = null
    }

    Box(
        modifier = modifier.clipToBounds()
    ) {
        renderedTabs.forEach { tab ->
            key(tab) {
                val isIncoming = tab == currentTab
                val isOutgoing = isAnimating && tab == outgoingTab && tab != currentTab
                val isDrawn = isIncoming || isOutgoing

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (isIncoming) 1f else 0f)
                        .focusProperties { canFocus = isIncoming }
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                if (!isDrawn) return@layout
                                if (isAnimating) {
                                    placeable.placeRelativeWithLayer(0, 0) {
                                        val p = progress.value
                                        val travel = size.width * 0.09f
                                        if (isIncoming) {
                                            val inv = 1f - p
                                            translationX = if (isForward) travel * inv else -travel * inv
                                            alpha = ((p - 0.04f) / 0.96f).coerceIn(0f, 1f)
                                        } else {
                                            translationX = if (isForward) -travel * 0.65f * p else travel * 0.65f * p
                                            alpha = (1f - p * 1.2f).coerceIn(0f, 1f)
                                        }
                                    }
                                } else {
                                    placeable.placeRelative(0, 0)
                                }
                            }
                        }
                ) {
                    content(tab, isIncoming)
                }
            }
        }
    }
}
