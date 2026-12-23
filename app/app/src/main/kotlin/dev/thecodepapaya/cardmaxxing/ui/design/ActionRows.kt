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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * A full-width action at the bottom of a [CcCard] or [CardGroup] ("Check for updates", "Check again"): accent glyph in
 * the leading-tile column so it lines up with the rows above, accent label, the whole row one 48dp+ target. While
 * [busy], the glyph becomes a [Spinner] and the row is disabled: this is the "busy button" case of the spinner rule.
 */
@Composable
fun ActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    busyLabel: String = label,
    tone: Tone = Tone.Accent,
    contentPadding: PaddingValues = RowPadding,
) {
    val color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else tone.colors().content
    Row(
        modifier
            .fillMaxWidth()
            .rowClick(if (busy) null else onClick, null)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (busy) disabled()
            }
            .heightIn(min = Sizes.rowMin)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Sizes.leading), contentAlignment = Alignment.Center) {
            if (busy) Spinner(Modifier.size(18.dp), color = color)
            else Icon(icon, contentDescription = null, Modifier.size(20.dp), tint = color)
        }
        Spacer(Modifier.width(Spacing.md))
        Text(
            if (busy) busyLabel else label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize),
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A row that explains rather than navigates: leading slot, title and a body that wraps freely (no line cap, so long
 * explanations survive font scale 1.3). Use for promises and statuses ("Stored only on this phone").
 */
@Composable
fun NoteRow(
    title: String,
    body: String?,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    caption: String? = null,
    contentPadding: PaddingValues = RowPadding,
) {
    Row(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = Sizes.rowMin).padding(contentPadding),
        verticalAlignment = Alignment.Top,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Spacing.md))
        }
        Column(Modifier.weight(1f).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            body?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            caption?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
        if (trailing != null) {
            Spacer(Modifier.width(Spacing.md))
            Box(Modifier.padding(top = 2.dp)) { trailing() }
        }
    }
}

/** A small label over a figure ("Statement day" / "5th"), for two or three facts side by side inside a card. */
@Composable
fun StackedValue(label: String, value: String, modifier: Modifier = Modifier, valueColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = CcTheme.numbers.row.copy(fontSize = MaterialTheme.typography.titleMedium.fontSize), color = valueColor, maxLines = 1)
    }
}
