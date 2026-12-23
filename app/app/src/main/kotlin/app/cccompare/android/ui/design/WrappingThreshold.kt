package app.cccompare.android.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing

/**
 * [ThresholdProgress] for narrow places and large fonts: the same anatomy ("₹2,12,400 of ₹3,00,000" left, "₹87,600 to
 * go" or "Met" right, bar, counting window), but the right-hand part drops to its own line instead of overlapping when
 * both do not fit (360dp at font scale 1.3 with lakh amounts). Added for the Benefits screen's benefit cards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WrappingThresholdProgress(
    spent: String,
    threshold: String,
    fraction: Float,
    met: Boolean,
    modifier: Modifier = Modifier,
    remaining: String? = null,
    window: String? = null,
) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = buildString {
                append("$spent of $threshold spent")
                if (met) append(", met") else if (remaining != null) append(", $remaining to go")
                if (window != null) append(", counted $window")
            }
            progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
        },
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.padding(end = Spacing.md)) {
                MoneyText(spent, Modifier.alignByBaseline(), style = CcTheme.numbers.row)
                Text(" of ", Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyText(threshold, Modifier.alignByBaseline(), style = CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), tone = AmountTone.Muted)
            }
            if (met) StatusChip("Met", tone = Tone.Positive, icon = CcIcons.Check)
            else if (remaining != null) {
                Row {
                    MoneyText(remaining, Modifier.alignByBaseline(), style = CcTheme.numbers.small, color = MaterialTheme.colorScheme.primary)
                    Text(" to go", Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        ProgressBar(fraction, tone = if (met) Tone.Positive else Tone.Accent)
        window?.let { Text("Counted $it", style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
    }
}
