package nawv.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Custom crisp geometric vector icons for the nawv top bar.
 * Both share a 24×24 viewport, balanced optical weight, and 1.75px rounded strokes.
 */
object NawvIcons {

    /**
     * Rounded-vertex geometric hexagon with a centered circular bore for Settings.
     */
    val HexagonSettings: ImageVector by lazy {
        ImageVector.Builder(
            name = "HexagonSettings",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            // Pointy-topped rounded hexagon outer contour
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(10.35f, 3.75f)
                quadTo(12f, 2.8f, 13.65f, 3.75f)
                lineTo(18.32f, 6.45f)
                quadTo(19.97f, 7.4f, 19.97f, 9.3f)
                lineTo(19.97f, 14.7f)
                quadTo(19.97f, 16.6f, 18.32f, 17.55f)
                lineTo(13.65f, 20.25f)
                quadTo(12f, 21.2f, 10.35f, 20.25f)
                lineTo(5.68f, 17.55f)
                quadTo(4.03f, 16.6f, 4.03f, 14.7f)
                lineTo(4.03f, 9.3f)
                quadTo(4.03f, 7.4f, 5.68f, 6.45f)
                close()
            }
            // Centered inner geometric circle
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 8.75f)
                arcTo(3.25f, 3.25f, 0f, isMoreThanHalf = true, isPositiveArc = true, 12f, 15.25f)
                arcTo(3.25f, 3.25f, 0f, isMoreThanHalf = true, isPositiveArc = true, 12f, 8.75f)
                close()
            }
        }.build()
    }

    /**
     * Human silhouette with a crisp checkmark inside a circular border for Makers.
     */
    val MakersVerified: ImageVector by lazy {
        ImageVector.Builder(
            name = "MakersVerified",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            // Outer circular border
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 2.6f)
                arcTo(9.4f, 9.4f, 0f, isMoreThanHalf = true, isPositiveArc = true, 12f, 21.4f)
                arcTo(9.4f, 9.4f, 0f, isMoreThanHalf = true, isPositiveArc = true, 12f, 2.6f)
                close()
            }
            // Human head
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(10.15f, 6.7f)
                arcTo(2.45f, 2.45f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.15f, 11.6f)
                arcTo(2.45f, 2.45f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.15f, 6.7f)
                close()
            }
            // Human shoulders curve (leaving room for checkmark badge)
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5.7f, 18.25f)
                curveTo(6.15f, 15.2f, 7.95f, 13.75f, 10.15f, 13.75f)
                curveTo(11.35f, 13.75f, 12.45f, 14.18f, 13.25f, 15.05f)
            }
            // Checkmark beside/on the human silhouette
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(13.95f, 13.55f)
                lineTo(15.55f, 15.15f)
                lineTo(18.55f, 11.75f)
            }
        }.build()
    }
}
