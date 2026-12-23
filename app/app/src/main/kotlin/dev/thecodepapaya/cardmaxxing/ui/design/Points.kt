package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * An explanatory row (ui-design.md "Point row"): glyph tile, a short title and a body that wraps freely, with an
 * optional trailing status. For promises and setup items where the text matters more than a [ListRow]'s two lines
 * allow (onboarding privacy points, "On this phone" setup items). The row reads as one item for TalkBack.
 */
@Composable
fun PointRow(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Accent,
    trailing: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = RowPadding,
) {
    Row(
        modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = Alignment.Top,
    ) {
        IconTile(icon, tone = tone)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f).padding(top = 1.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(Spacing.md))
            Box(Modifier.heightIn(min = Sizes.leading), contentAlignment = Alignment.Center) { trailing() }
        }
    }
}

/**
 * Compact status mark for a setup item (ui-design.md "Steps"): green check when done, spinner while running, red
 * alert when failed, a faint dot when waiting, nothing when skipped. Colour is paired with the glyph shape and a
 * spoken label, never alone.
 */
@Composable
fun StatusGlyph(status: StepStatus, modifier: Modifier = Modifier) {
    val label = when (status) {
        StepStatus.Done -> "Done"
        StepStatus.Running -> "In progress"
        StepStatus.Failed -> "Failed"
        StepStatus.Todo -> "Waiting"
        StepStatus.Skipped -> null
    }
    Box(
        modifier.size(24.dp).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when (status) {
            StepStatus.Done -> Icon(CcIcons.CheckCircle, null, Modifier.size(22.dp), tint = CcTheme.colors.positive)
            StepStatus.Failed -> Icon(CcIcons.Alert, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error)
            StepStatus.Running -> Spinner(Modifier.size(18.dp))
            StepStatus.Todo -> Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)))
            StepStatus.Skipped -> Unit
        }
    }
}
