package nawv.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Single source of truth for the entire app's color palette.
 * Edit values here to re-theme every screen, bar, button, badge, and input at once.
 */
object NawvPalette {
    // Rich obsidian graphite background & layered carbon surfaces
    val Canvas = Color(0xFF0A0B0D)
    val CanvasDeep = Color(0xFF070809)
    val SurfaceCard = Color(0xFF121417)
    val SurfaceSubtle = Color(0xFF1A1D22)
    val SurfaceOverlay = Color(0xFF13161A)

    // Borders & hairlines (titanium charcoal)
    val Border = Color(0xFF272B32)
    val BorderMuted = Color(0xFF1D2026)

    // Typography (chalk white & zinc silver)
    val InkPrimary = Color(0xFFF4F5F7)
    val InkSecondary = Color(0xFFB8BEC8)
    val InkMuted = Color(0xFF7E8591)

    // Crisp emerald active / primary (high-contrast dark ink on bright emerald)
    val Accent = Color(0xFF2BD999)
    val AccentBright = Color(0xFF4DE5AE)
    val AccentTint = Color(0xFF0F261E)

    // Semantic status
    val Success = Color(0xFF2BD999)
    val SuccessFg = Color(0xFF4DE5AE)
    val SuccessTint = Color(0xFF0F261E)
    val Warning = Color(0xFFE5A93C)
    val WarningTint = Color(0xFF241C0E)
    val Danger = Color(0xFFF05B66)
    val DangerTint = Color(0xFF281316)
    val SecondaryAccent = Color(0xFFC5CAD3)
    val SecondaryAccentTint = Color(0xFF1D2127)
}

@Immutable
data class GitHubColors(
    val isDark: Boolean,
    val canvas: Color,
    val canvasDeep: Color,
    val surfaceCard: Color,
    val surfaceSubtle: Color,
    val surfaceOverlay: Color,
    val border: Color,
    val borderMuted: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val link: Color,
    val accent: Color,
    val accentBright: Color,
    val accentTint: Color,
    val success: Color,
    val successFg: Color,
    val successTint: Color,
    val warning: Color,
    val warningTint: Color,
    val danger: Color,
    val dangerTint: Color,
    val purple: Color,
    val purpleTint: Color,
    val diffAddBg: Color,
    val diffAddInk: Color,
    val diffDelBg: Color,
    val diffDelInk: Color
)

fun nawvNavyColors(): GitHubColors = GitHubColors(
    isDark = true,
    canvas = NawvPalette.Canvas,
    canvasDeep = NawvPalette.CanvasDeep,
    surfaceCard = NawvPalette.SurfaceCard,
    surfaceSubtle = NawvPalette.SurfaceSubtle,
    surfaceOverlay = NawvPalette.SurfaceOverlay,
    border = NawvPalette.Border,
    borderMuted = NawvPalette.BorderMuted,
    inkPrimary = NawvPalette.InkPrimary,
    inkSecondary = NawvPalette.InkSecondary,
    inkMuted = NawvPalette.InkMuted,
    link = NawvPalette.AccentBright,
    accent = NawvPalette.Accent,
    accentBright = NawvPalette.AccentBright,
    accentTint = NawvPalette.AccentTint,
    success = NawvPalette.Success,
    successFg = NawvPalette.SuccessFg,
    successTint = NawvPalette.SuccessTint,
    warning = NawvPalette.Warning,
    warningTint = NawvPalette.WarningTint,
    danger = NawvPalette.Danger,
    dangerTint = NawvPalette.DangerTint,
    purple = NawvPalette.SecondaryAccent,
    purpleTint = NawvPalette.SecondaryAccentTint,
    diffAddBg = NawvPalette.SuccessTint,
    diffAddInk = NawvPalette.SuccessFg,
    diffDelBg = NawvPalette.DangerTint,
    diffDelInk = NawvPalette.Danger
)

val LocalGitHubColors = staticCompositionLocalOf { nawvNavyColors() }
