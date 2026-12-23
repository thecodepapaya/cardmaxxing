package dev.thecodepapaya.cardmaxxing.ui.design

import android.annotation.SuppressLint
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Size of a [CardPlate]: a card's proportions (about 1.58:1), three times a [CardGlyph]. */
val CardPlateWidth: Dp = 132.dp
val CardPlateHeight: Dp = 84.dp

/**
 * The large card face (ui-design.md "Card plate"): the same face as [CardGlyph] (colour from the instrument id via
 * [cardFace], lit from the top-left, light-catching edge) at card proportions, for the identity of a detail screen.
 * A quiet contact pad sits top-left (or [icon], such as the bank glyph for an account) and the last four digits
 * bottom-right. Like the glyph it is a picture: it keeps its size at large font scales and TalkBack hears
 * "ending 4 4 0 1". Pair it with [Modifier.dealIn] for its entrance.
 */
@Composable
fun CardPlate(last4: String, id: InstrumentId, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val shape = RoundedCornerShape(Radii.md)
    val face = cardFace(id)
    val brush = remember(face) { Brush.linearGradient(listOf(face.light, face.deep), start = Offset.Zero, end = Offset.Infinite) }
    val density = LocalDensity.current
    Box(
        modifier
            .clearAndSetSemantics { if (last4.isNotEmpty()) contentDescription = "ending " + last4.toCharArray().joinToString(" ") }
            .size(width = CardPlateWidth, height = CardPlateHeight)
            .clip(shape)
            .background(brush)
            .faceBands()
            .border(1.dp, PlateEdge, shape),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.align(Alignment.TopStart).padding(12.dp).size(22.dp), tint = Color.White.copy(alpha = 0.9f))
        } else {
            Box(
                Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 16.dp).size(width = 24.dp, height = 18.dp)
                    .clip(RoundedCornerShape(5.dp)).background(Color.White.copy(alpha = 0.18f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(5.dp)),
            )
        }
        FaceMark(Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp))
        if (last4.isNotEmpty()) {
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
                Text(
                    last4,
                    Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 10.dp),
                    style = CcTheme.numbers.row.copy(fontSize = 15.sp, lineHeight = 18.sp, letterSpacing = 0.06.em, shadow = EmbossShadow),
                    color = Color.White.copy(alpha = 0.94f),
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

/** The light catch along a plate's edge, as on [CardGlyph]. */
private val PlateEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.04f)))

/**
 * A card being laid down (ui-design.md section 7.2, "Deal-in"): when it first attaches during an open entrance burst
 * it rises from a little below and to the left, turned a few degrees and slightly small, and settles flat on the
 * [Motion.gentle] spring, a beat after the page. Against the shell's slide in from the right it reads as the card
 * being placed on the page rather than a second slide, and it never travels over the text beside it. Draw-phase only;
 * snaps when motion is reduced. For a [CardPlate] in a header.
 */
fun Modifier.dealIn(): Modifier = this then DealInElement

private object DealInElement : ModifierNodeElement<DealInNode>() {
    override fun create() = DealInNode()
    override fun update(node: DealInNode) = Unit
    override fun hashCode(): Int = 11
    override fun equals(other: Any?): Boolean = other === this
}

private class DealInNode : Modifier.Node(), LayoutModifierNode, CompositionLocalConsumerModifierNode {
    private val progress = Animatable(1f)

    // Read once on purpose: the decision to animate is made when the node attaches and must not change mid-flight.
    @SuppressLint("SuspiciousCompositionLocalModifierRead")
    override fun onAttach() {
        if (currentValueOf(LocalReduceMotion)) return
        val entrance = currentValueOf(LocalEntrance) ?: return
        if (!entrance.isOpen()) return
        coroutineScope.launch {
            progress.snapTo(0f)
            delay(DELAY_MS)
            progress.animateTo(1f, Motion.gentle())
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val rise = 28.dp.toPx()
        val drift = 16.dp.toPx()
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val p = progress.value
                val rest = 1f - p
                translationX = -rest * drift
                translationY = rest * rise
                rotationZ = -rest * 7f
                val s = 0.9f + 0.1f * p
                scaleX = s
                scaleY = s
                alpha = (p * 2.2f).coerceIn(0f, 1f)
            }
        }
    }

    private companion object {
        const val DELAY_MS = 60L
    }
}
