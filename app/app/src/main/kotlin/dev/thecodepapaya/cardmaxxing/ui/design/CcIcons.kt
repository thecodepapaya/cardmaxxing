package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The app's icon set (ui-design.md section 6): 24dp grid, 1.8dp round-capped strokes, no fills, so every glyph has
 * the same visual weight. Tint with `Icon(tint = ...)`. The `*Selected` variants are the same drawings at a heavier
 * stroke, for the selected navigation item.
 */
object CcIcons {
    private const val REGULAR = 1.8f
    private const val BOLD = 2.3f

    val Home: ImageVector by lazy { icon("Home", REGULAR) { home() } }
    val HomeSelected: ImageVector by lazy { icon("HomeSelected", BOLD) { home() } }
    val Benefits: ImageVector by lazy { icon("Benefits", REGULAR) { sparkle() } }
    val BenefitsSelected: ImageVector by lazy { icon("BenefitsSelected", BOLD) { sparkle() } }
    val Spend: ImageVector by lazy { icon("Spend", REGULAR) { bars() } }
    val SpendSelected: ImageVector by lazy { icon("SpendSelected", BOLD) { bars() } }
    val Cards: ImageVector by lazy { icon("Cards", REGULAR) { card() } }
    val CardsSelected: ImageVector by lazy { icon("CardsSelected", BOLD) { card() } }
    val Settings: ImageVector by lazy { icon("Settings", REGULAR) { sliders() } }
    val SettingsSelected: ImageVector by lazy { icon("SettingsSelected", BOLD) { sliders() } }
    val Review: ImageVector by lazy { icon("Review", REGULAR) { inbox() } }

    val Back: ImageVector by lazy { icon("Back", REGULAR) { line(19f, 12f, 5f, 12f); moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f) } }
    val ChevronRight: ImageVector by lazy { icon("ChevronRight", REGULAR) { moveTo(9.5f, 6f); lineTo(15.5f, 12f); lineTo(9.5f, 18f) } }
    val ChevronDown: ImageVector by lazy { icon("ChevronDown", REGULAR) { moveTo(6f, 9.5f); lineTo(12f, 15.5f); lineTo(18f, 9.5f) } }
    val Close: ImageVector by lazy { icon("Close", REGULAR) { line(6.5f, 6.5f, 17.5f, 17.5f); line(17.5f, 6.5f, 6.5f, 17.5f) } }
    val Plus: ImageVector by lazy { icon("Plus", REGULAR) { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) } }
    val Check: ImageVector by lazy { icon("Check", BOLD) { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) } }
    val Search: ImageVector by lazy { icon("Search", REGULAR) { circle(11f, 11f, 6.5f); line(16f, 16f, 20f, 20f) } }
    val Refresh: ImageVector by lazy {
        icon("Refresh", REGULAR) {
            moveTo(19.5f, 12f)
            arcTo(7.5f, 7.5f, 0f, true, true, 17.3f, 6.7f)
            moveTo(19.5f, 3.8f); lineTo(19.5f, 8.2f); lineTo(15.1f, 8.2f)
        }
    }
    val Info: ImageVector by lazy { icon("Info", REGULAR) { circle(12f, 12f, 9f); line(12f, 11f, 12f, 16.5f); dot(12f, 7.9f) } }
    val Alert: ImageVector by lazy {
        icon("Alert", REGULAR) {
            moveTo(10.3f, 4.6f); lineTo(3.3f, 17f)
            arcTo(2f, 2f, 0f, false, false, 5f, 20f); lineTo(19f, 20f)
            arcTo(2f, 2f, 0f, false, false, 20.7f, 17f); lineTo(13.7f, 4.6f)
            arcTo(2f, 2f, 0f, false, false, 10.3f, 4.6f); close()
            line(12f, 9.5f, 12f, 13.5f); dot(12f, 16.6f)
        }
    }
    val CheckCircle: ImageVector by lazy { icon("CheckCircle", REGULAR) { circle(12f, 12f, 9f); moveTo(8.2f, 12.3f); lineTo(11f, 15.1f); lineTo(16f, 9.6f) } }
    // Benefit glyphs: an aeroplane for airport lounges and a train for railway lounges, so the two read apart at a
    // glance. Reach them through `BenefitType.icon()`, so a benefit has the same glyph on every screen.
    /** Aeroplane seen from above, nose up. */
    val Plane: ImageVector by lazy {
        icon("Plane", REGULAR) {
            moveTo(12f, 2.8f); curveTo(13f, 2.8f, 13.6f, 3.8f, 13.6f, 5f); lineTo(13.6f, 9.6f); lineTo(20.5f, 13.6f)
            lineTo(20.5f, 15.4f); lineTo(13.6f, 13.4f); lineTo(13.6f, 17.6f); lineTo(16f, 19.4f); lineTo(16f, 21f)
            lineTo(12f, 20f); lineTo(8f, 21f); lineTo(8f, 19.4f); lineTo(10.4f, 17.6f); lineTo(10.4f, 13.4f)
            lineTo(3.5f, 15.4f); lineTo(3.5f, 13.6f); lineTo(10.4f, 9.6f); lineTo(10.4f, 5f)
            curveTo(10.4f, 3.8f, 11f, 2.8f, 12f, 2.8f); close()
        }
    }

    /** Train seen from the front: body, window line, two lamps, and the rails. */
    val Train: ImageVector by lazy {
        icon("Train", REGULAR) {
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

    /** Armchair: a lounge in general (no airport or railway context). */
    val Lounge: ImageVector by lazy {
        icon("Lounge", REGULAR) {
            // Armchair: back, two arms, seat, legs.
            moveTo(6f, 10.5f); lineTo(6f, 8f); arcTo(2.5f, 2.5f, 0f, false, true, 8.5f, 5.5f); lineTo(15.5f, 5.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 18f, 8f); lineTo(18f, 10.5f)
            moveTo(4f, 18f); lineTo(4f, 12.5f); arcTo(2f, 2f, 0f, false, true, 8f, 12.5f); lineTo(8f, 14.5f); lineTo(16f, 14.5f)
            lineTo(16f, 12.5f); arcTo(2f, 2f, 0f, false, true, 20f, 12.5f); lineTo(20f, 18f); close()
            line(6.5f, 18f, 6.5f, 20f); line(17.5f, 18f, 17.5f, 20f)
        }
    }
    val Gift: ImageVector by lazy {
        icon("Gift", REGULAR) {
            roundRect(4f, 9f, 20f, 13f, 1.5f)
            moveTo(5.5f, 13f); lineTo(5.5f, 18.5f); arcTo(1.5f, 1.5f, 0f, false, false, 7f, 20f); lineTo(17f, 20f)
            arcTo(1.5f, 1.5f, 0f, false, false, 18.5f, 18.5f); lineTo(18.5f, 13f)
            line(12f, 9f, 12f, 20f)
            moveTo(12f, 9f); curveTo(10f, 9f, 7.5f, 8.6f, 7.5f, 6.6f); curveTo(7.5f, 4.6f, 10.6f, 4.8f, 12f, 9f)
            curveTo(13.4f, 4.8f, 16.5f, 4.6f, 16.5f, 6.6f); curveTo(16.5f, 8.6f, 14f, 9f, 12f, 9f)
        }
    }
    /** A flag on a green, with the ball beside it. */
    val Golf: ImageVector by lazy {
        icon("Golf", REGULAR) {
            line(8f, 3.5f, 8f, 20f); moveTo(8f, 4f); lineTo(17f, 7.5f); lineTo(8f, 11f)
            line(4.5f, 20f, 19.5f, 20f); circle(15.5f, 16.2f, 1.3f)
        }
    }

    /** A desk bell. */
    val Bell: ImageVector by lazy {
        icon("Bell", REGULAR) {
            moveTo(4.5f, 16f); arcTo(7.5f, 7.5f, 0f, false, true, 19.5f, 16f); close()
            line(12f, 8.5f, 12f, 6f); line(10f, 6f, 14f, 6f); line(4f, 19.5f, 20f, 19.5f)
        }
    }

    val Ticket: ImageVector by lazy {
        icon("Ticket", REGULAR) {
            moveTo(5f, 6.5f); lineTo(19f, 6.5f); arcTo(1.5f, 1.5f, 0f, false, true, 20.5f, 8f); lineTo(20.5f, 10f)
            arcTo(2f, 2f, 0f, false, false, 20.5f, 14f); lineTo(20.5f, 16f); arcTo(1.5f, 1.5f, 0f, false, true, 19f, 17.5f); lineTo(5f, 17.5f)
            arcTo(1.5f, 1.5f, 0f, false, true, 3.5f, 16f); lineTo(3.5f, 14f); arcTo(2f, 2f, 0f, false, false, 3.5f, 10f); lineTo(3.5f, 8f)
            arcTo(1.5f, 1.5f, 0f, false, true, 5f, 6.5f); close()
            line(14f, 9.5f, 14f, 10.5f); line(14f, 13.5f, 14f, 14.5f)
        }
    }

    /** Fork and knife. */
    val Dining: ImageVector by lazy {
        icon("Dining", REGULAR) {
            line(8f, 3.5f, 8f, 20.5f); moveTo(5.5f, 3.5f); lineTo(5.5f, 7.5f); arcTo(2.5f, 2.5f, 0f, false, false, 10.5f, 7.5f); lineTo(10.5f, 3.5f)
            moveTo(16f, 20.5f); lineTo(16f, 3.5f); curveTo(18.2f, 5f, 18.8f, 9f, 18.8f, 13f); lineTo(16f, 13f)
        }
    }

    /** A flower of three petals. */
    val Spa: ImageVector by lazy {
        icon("Spa", REGULAR) {
            moveTo(12f, 4.5f); curveTo(15.4f, 8.2f, 15.4f, 14f, 12f, 18.5f); curveTo(8.6f, 14f, 8.6f, 8.2f, 12f, 4.5f); close()
            moveTo(9.3f, 11.8f); curveTo(7.6f, 10.7f, 5.6f, 10.2f, 3.5f, 10.3f); curveTo(4.3f, 15.2f, 7.6f, 18.4f, 12f, 18.5f)
            curveTo(16.4f, 18.4f, 19.7f, 15.2f, 20.5f, 10.3f); curveTo(18.4f, 10.2f, 16.4f, 10.7f, 14.7f, 11.8f)
        }
    }

    /** A car from the front. */
    val Car: ImageVector by lazy {
        icon("Car", REGULAR) {
            moveTo(4f, 17f); lineTo(4f, 12.5f); lineTo(6.2f, 7.2f); arcTo(1.5f, 1.5f, 0f, false, true, 7.6f, 6.2f); lineTo(16.4f, 6.2f)
            arcTo(1.5f, 1.5f, 0f, false, true, 17.8f, 7.2f); lineTo(20f, 12.5f); lineTo(20f, 17f); close()
            line(4.2f, 12f, 19.8f, 12f); line(6.5f, 17f, 6.5f, 19.5f); line(17.5f, 17f, 17.5f, 19.5f); dot(7.7f, 14.5f); dot(16.3f, 14.5f)
        }
    }

    val Person: ImageVector by lazy {
        icon("Person", REGULAR) { circle(12f, 8f, 3.8f); moveTo(4.8f, 20f); curveTo(5.4f, 16.2f, 8.3f, 14.4f, 12f, 14.4f); curveTo(15.7f, 14.4f, 18.6f, 16.2f, 19.2f, 20f) }
    }
    val Percent: ImageVector by lazy { icon("Percent", REGULAR) { line(6f, 18f, 18f, 6f); circle(7.5f, 7.5f, 2f); circle(16.5f, 16.5f, 2f) } }
    val Calendar: ImageVector by lazy {
        icon("Calendar", REGULAR) { roundRect(4f, 5.5f, 20f, 20f, 2.5f); line(4f, 10f, 20f, 10f); line(8.5f, 3.5f, 8.5f, 7f); line(15.5f, 3.5f, 15.5f, 7f) }
    }
    val Bank: ImageVector by lazy {
        icon("Bank", REGULAR) {
            moveTo(3.5f, 9.5f); lineTo(12f, 4.5f); lineTo(20.5f, 9.5f); close()
            line(6f, 12f, 6f, 17f); line(10f, 12f, 10f, 17f); line(14f, 12f, 14f, 17f); line(18f, 12f, 18f, 17f)
            line(3.5f, 20f, 20.5f, 20f)
        }
    }
    /** What stands for an account or a wallet where a card shows its face; null for a card. */
    fun ofKind(kind: InstrumentKind?): ImageVector? = when (kind) {
        InstrumentKind.BANK_ACCOUNT -> Bank
        InstrumentKind.WALLET -> Wallet
        InstrumentKind.CREDIT_CARD, InstrumentKind.DEBIT_CARD, null -> null
    }
    val Wallet: ImageVector by lazy {
        icon("Wallet", REGULAR) {
            moveTo(17f, 7.5f); lineTo(17f, 4.5f); lineTo(6f, 4.5f); arcTo(2f, 2f, 0f, false, false, 6f, 8.5f)
            roundRect(4f, 7.5f, 20f, 20f, 2.5f)
            line(15.5f, 13.75f, 20f, 13.75f)
        }
    }
    val Shield: ImageVector by lazy {
        icon("Shield", REGULAR) {
            moveTo(12f, 3f); lineTo(19f, 6f); lineTo(19f, 11.5f); curveTo(19f, 15.8f, 16f, 19.2f, 12f, 21f)
            curveTo(8f, 19.2f, 5f, 15.8f, 5f, 11.5f); lineTo(5f, 6f); close()
            moveTo(9f, 12f); lineTo(11.2f, 14.2f); lineTo(15f, 10.3f)
        }
    }
    val Lock: ImageVector by lazy {
        icon("Lock", REGULAR) { roundRect(5f, 10.5f, 19f, 20f, 2.5f); moveTo(8f, 10.5f); lineTo(8f, 8f); arcTo(4f, 4f, 0f, false, true, 16f, 8f); lineTo(16f, 10.5f) }
    }
    val Message: ImageVector by lazy {
        icon("Message", REGULAR) {
            moveTo(6f, 5f); lineTo(18f, 5f); arcTo(1.5f, 1.5f, 0f, false, true, 19.5f, 6.5f); lineTo(19.5f, 15f)
            arcTo(1.5f, 1.5f, 0f, false, true, 18f, 16.5f); lineTo(10f, 16.5f); lineTo(6.5f, 19.5f); lineTo(6.5f, 16.5f); lineTo(6f, 16.5f)
            arcTo(1.5f, 1.5f, 0f, false, true, 4.5f, 15f); lineTo(4.5f, 6.5f); arcTo(1.5f, 1.5f, 0f, false, true, 6f, 5f); close()
            line(8f, 9.5f, 16f, 9.5f); line(8f, 12.5f, 13f, 12.5f)
        }
    }
    val Send: ImageVector by lazy {
        icon("Send", REGULAR) { moveTo(4f, 11.5f); lineTo(20f, 4f); lineTo(13.5f, 20f); lineTo(11f, 13f); close(); line(11f, 13f, 20f, 4f) }
    }
    val Sparkle: ImageVector get() = Benefits

    // ----- drawings -------------------------------------------------------------------------------------------------

    private fun PathBuilder.home() {
        moveTo(3.5f, 10.8f); lineTo(12f, 4f); lineTo(20.5f, 10.8f)
        moveTo(6f, 9f); lineTo(6f, 18.5f); arcTo(1.5f, 1.5f, 0f, false, false, 7.5f, 20f); lineTo(16.5f, 20f)
        arcTo(1.5f, 1.5f, 0f, false, false, 18f, 18.5f); lineTo(18f, 9f)
        moveTo(10f, 20f); lineTo(10f, 15f); lineTo(14f, 15f); lineTo(14f, 20f)
    }

    private fun PathBuilder.sparkle() {
        moveTo(12f, 3.5f); curveTo(12.6f, 8.2f, 15.8f, 11.4f, 20.5f, 12f); curveTo(15.8f, 12.6f, 12.6f, 15.8f, 12f, 20.5f)
        curveTo(11.4f, 15.8f, 8.2f, 12.6f, 3.5f, 12f); curveTo(8.2f, 11.4f, 11.4f, 8.2f, 12f, 3.5f); close()
    }

    private fun PathBuilder.bars() {
        line(5f, 19.5f, 5f, 13.5f); line(10f, 19.5f, 10f, 8.5f); line(15f, 19.5f, 15f, 11.5f); line(20f, 19.5f, 20f, 4.5f)
    }

    private fun PathBuilder.card() {
        roundRect(3f, 6f, 21f, 18.5f, 2.5f); line(3f, 10f, 21f, 10f); line(6.5f, 14.5f, 10f, 14.5f)
    }

    private fun PathBuilder.sliders() {
        line(4f, 7.5f, 12.5f, 7.5f); line(17.5f, 7.5f, 20f, 7.5f); circle(15f, 7.5f, 2.5f)
        line(4f, 16.5f, 6.5f, 16.5f); line(11.5f, 16.5f, 20f, 16.5f); circle(9f, 16.5f, 2.5f)
    }

    private fun PathBuilder.inbox() {
        moveTo(4f, 13f); lineTo(4f, 18f); arcTo(2f, 2f, 0f, false, false, 6f, 20f); lineTo(18f, 20f)
        arcTo(2f, 2f, 0f, false, false, 20f, 18f); lineTo(20f, 13f)
        moveTo(4f, 13f); lineTo(6.4f, 6.3f); arcTo(2f, 2f, 0f, false, true, 8.3f, 5f); lineTo(15.7f, 5f)
        arcTo(2f, 2f, 0f, false, true, 17.6f, 6.3f); lineTo(20f, 13f)
        moveTo(4f, 13f); lineTo(8.5f, 13f); lineTo(10f, 15.5f); lineTo(14f, 15.5f); lineTo(15.5f, 13f); lineTo(20f, 13f)
    }

    private fun PathBuilder.line(x1: Float, y1: Float, x2: Float, y2: Float) { moveTo(x1, y1); lineTo(x2, y2) }

    private fun PathBuilder.dot(x: Float, y: Float) { moveTo(x, y); lineTo(x, y + 0.01f) }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcTo(r, r, 0f, true, false, cx + r, cy)
        arcTo(r, r, 0f, true, false, cx - r, cy)
        close()
    }

    private fun PathBuilder.roundRect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
        moveTo(l + rad, t); lineTo(r - rad, t); arcTo(rad, rad, 0f, false, true, r, t + rad)
        lineTo(r, b - rad); arcTo(rad, rad, 0f, false, true, r - rad, b)
        lineTo(l + rad, b); arcTo(rad, rad, 0f, false, true, l, b - rad)
        lineTo(l, t + rad); arcTo(rad, rad, 0f, false, true, l + rad, t); close()
    }

    private fun icon(name: String, stroke: Float, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name = "CcIcons.$name", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = stroke,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
            .build()
}
