package app.cccompare.android.ui.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Travel glyphs in the [CcIcons] style (24dp grid, 1.8dp round strokes, no fills): an aeroplane for airport lounges
 * and a train for railway lounges, so the two kinds read apart at a glance. Added for the Benefits screen.
 */
object TravelIcons {
    private const val REGULAR = 1.8f

    /** Aeroplane seen from above, nose up. */
    val Plane: ImageVector by lazy {
        icon("Plane") {
            moveTo(12f, 2.8f); curveTo(13f, 2.8f, 13.6f, 3.8f, 13.6f, 5f); lineTo(13.6f, 9.6f); lineTo(20.5f, 13.6f)
            lineTo(20.5f, 15.4f); lineTo(13.6f, 13.4f); lineTo(13.6f, 17.6f); lineTo(16f, 19.4f); lineTo(16f, 21f)
            lineTo(12f, 20f); lineTo(8f, 21f); lineTo(8f, 19.4f); lineTo(10.4f, 17.6f); lineTo(10.4f, 13.4f)
            lineTo(3.5f, 15.4f); lineTo(3.5f, 13.6f); lineTo(10.4f, 9.6f); lineTo(10.4f, 5f)
            curveTo(10.4f, 3.8f, 11f, 2.8f, 12f, 2.8f); close()
        }
    }

    /** Train seen from the front: body, window line, two lamps, and the rails. */
    val Train: ImageVector by lazy {
        icon("Train") {
            moveTo(9f, 3f); lineTo(15f, 3f); arcTo(3f, 3f, 0f, false, true, 18f, 6f); lineTo(18f, 13.5f)
            arcTo(3f, 3f, 0f, false, true, 15f, 16.5f); lineTo(9f, 16.5f); arcTo(3f, 3f, 0f, false, true, 6f, 13.5f)
            lineTo(6f, 6f); arcTo(3f, 3f, 0f, false, true, 9f, 3f); close()
            moveTo(6f, 10f); lineTo(18f, 10f)
            moveTo(9f, 13.2f); lineTo(9f, 13.21f)
            moveTo(15f, 13.2f); lineTo(15f, 13.21f)
            moveTo(8.5f, 16.5f); lineTo(6.5f, 20.5f)
            moveTo(15.5f, 16.5f); lineTo(17.5f, 20.5f)
        }
    }

    private fun icon(name: String, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name = "TravelIcons.$name", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = REGULAR,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
            .build()
}
