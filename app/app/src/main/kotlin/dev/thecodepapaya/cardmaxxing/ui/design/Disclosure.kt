package dev.thecodepapaya.cardmaxxing.ui.design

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
 * "expanded"/"collapsed". The caller owns the state (use `rememberSaveable`).
 */
@Composable
fun DisclosureRow(label: String, expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    val reduce = LocalReduceMotion.current
    val turn by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduce) Motion.standard(0) else Motion.snappy(),
        label = "chevron",
    )
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .clickable(role = Role.Button) { haptics.toggle(!expanded); onToggle() }
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .heightIn(min = Sizes.touch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Spacing.sm))
        Icon(
            CcIcons.ChevronDown,
            contentDescription = null,
            Modifier.size(18.dp).graphicsLayer { rotationZ = turn },
            tint = CcTheme.colors.inkFaint,
        )
    }
}
