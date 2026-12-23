package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** Received-message shape: rounded, with a tight corner where the tail would be. */
private val BubbleShape = RoundedCornerShape(topStart = Radii.xs, topEnd = Radii.lg, bottomEnd = Radii.lg, bottomStart = Radii.lg)

/**
 * A bank SMS drawn as a received message (ui-design.md "SMS bubble"): sender caption over the text on the container
 * colour. Only for synthetic examples and the user's own messages on the phone; the scrub preview uses [ScrubbedText].
 */
@Composable
fun SmsBubble(sender: String, text: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(BubbleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Spacing.md + 2.dp, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Text(sender, style = MaterialTheme.typography.labelMedium, color = CcTheme.colors.inkFaint)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}
