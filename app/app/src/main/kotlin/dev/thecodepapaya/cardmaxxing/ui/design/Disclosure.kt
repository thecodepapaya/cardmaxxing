package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.theme.ccPressIndication
import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * The toggle of a progressive-disclosure section inside a card (ui-design.md "Disclosure"): a 48dp row with a muted
 * label and a chevron that turns over on the [Motion.snappy] spring (draw phase) when [expanded] changes. Pair it with
 * an [AnimatedReveal] holding the detail. Toggle haptic on tap; TalkBack hears the label as a button with
 * "expanded"/"collapsed". The caller owns the state (use `rememberSaveable`). A press tints [shape] and never shrinks
 * it, because the row rests on its card.
 *
 * With [supporting] it reads as a list row (ink title over a muted line). [trailing] sits before the chevron.
 * [expandLabel] and [collapseLabel] are what TalkBack offers as the action. A row that fills a card edge to edge passes
 * its [contentPadding] and a rectangle as [shape].
 */
@Composable
fun DisclosureRow(
    label: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    expandLabel: String? = null,
    collapseLabel: String? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    shape: Shape = DisclosureShape,
    trailing: (@Composable () -> Unit)? = null,
) {
    val haptics = rememberHaptics()
    val reduce = LocalReduceMotion.current
    val turn by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduce) snap() else Motion.snappy(),
        label = "chevron",
    )
    val press = remember(shape) { ccPressIndication(shape, sink = false) }
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(
                interactionSource = null,
                indication = press,
                onClickLabel = if (expanded) collapseLabel else expandLabel,
                role = Role.Button,
            ) { haptics.toggle(!expanded); onToggle() }
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .heightIn(min = if (supporting == null) Sizes.touch else Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (supporting == null) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
        Spacer(Modifier.width(Spacing.sm))
        Icon(
            CcIcons.ChevronDown,
            contentDescription = null,
            Modifier.size(Sizes.chevron).graphicsLayer { rotationZ = turn },
            tint = CcTheme.colors.inkFaint,
        )
    }
}

private val DisclosureShape = RoundedCornerShape(Radii.md)
