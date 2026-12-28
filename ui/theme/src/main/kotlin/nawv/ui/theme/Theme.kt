package nawv.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import nawv.data.local.MetroAccent
import nawv.data.local.ThemeMode

private val NawvShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp)
)

@Composable
fun NawvTheme(
    accent: MetroAccent = MetroAccent.COBALT,
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val palette = nawvNavyColors()

    val colorScheme = darkColorScheme(
        primary = palette.accent,
        onPrimary = Color.Black,
        primaryContainer = palette.accentTint,
        onPrimaryContainer = palette.inkPrimary,
        secondary = palette.accentBright,
        onSecondary = Color.Black,
        secondaryContainer = palette.surfaceSubtle,
        onSecondaryContainer = palette.inkPrimary,
        tertiary = palette.success,
        onTertiary = Color.Black,
        background = palette.canvas,
        onBackground = palette.inkPrimary,
        surface = palette.surfaceCard,
        onSurface = palette.inkPrimary,
        surfaceVariant = palette.surfaceSubtle,
        onSurfaceVariant = palette.inkSecondary,
        surfaceContainerLowest = palette.canvas,
        surfaceContainerLow = palette.canvasDeep,
        surfaceContainer = palette.surfaceCard,
        surfaceContainerHigh = palette.surfaceOverlay,
        surfaceContainerHighest = palette.surfaceSubtle,
        outline = palette.border,
        outlineVariant = palette.borderMuted,
        error = palette.danger,
        onError = Color.White
    )

    CompositionLocalProvider(LocalGitHubColors provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = NawvShapes,
            content = content
        )
    }
}
