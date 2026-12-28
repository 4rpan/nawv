package nawv.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import nawv.ui.theme.LocalGitHubColors

@Immutable
internal data class AppStorePalette(
    val isDark: Boolean,
    val background: Color,
    val surfaceElevated: Color,
    val pillBackground: Color,
    val blue: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val separator: Color,
    val star: Color,
    val destructive: Color
)

@Composable
internal fun rememberAppStorePalette(): AppStorePalette {
    val gh = LocalGitHubColors.current
    return remember(gh) {
        AppStorePalette(
            isDark = true,
            background = gh.canvas,
            surfaceElevated = gh.surfaceCard,
            pillBackground = gh.surfaceSubtle,
            blue = gh.accentBright,
            inkPrimary = gh.inkPrimary,
            inkSecondary = gh.inkSecondary,
            inkTertiary = gh.inkMuted,
            separator = gh.border,
            star = gh.warning,
            destructive = gh.danger
        )
    }
}
