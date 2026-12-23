package app.cccompare.android.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.BalanceLine
import app.cccompare.android.ui.design.BreakdownRow
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.DueLine
import app.cccompare.android.ui.design.InlineEmpty
import app.cccompare.android.ui.design.KeyValueRow
import app.cccompare.android.ui.design.ScreenSkeleton
import app.cccompare.android.ui.design.SectionTitle
import app.cccompare.android.ui.design.ThresholdProgress
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gutter
import java.time.format.TextStyle
import java.util.Locale

/*
 * Row-model adapters over the design system (ui/design, docs/specs/ui-design.md). They take the presenters' row types
 * (BalanceRow, DueRow, GateRow) so screens can keep their state contracts; new screen code should prefer the design
 * components directly.
 */

/** Section header at the gutter. See [SectionTitle]. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    SectionTitle(text, modifier)
}

/** A card at the gutter, with 6dp between consecutive cards. See [CcCard]. */
@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    CcCard(modifier.gutter().padding(vertical = 6.dp), spacing = Spacing.sm) { content() }
}

/** Full-screen loading state: a skeleton shaped like a typical screen, never a lone spinner. */
@Composable
fun Loading() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Column(Modifier.padding(top = Spacing.xxl)) { ScreenSkeleton() }
    }
}

/** One muted sentence where a section has nothing yet. See [InlineEmpty]. */
@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    InlineEmpty(text, modifier.gutter().padding(vertical = 6.dp))
}

/** Label and value on one line; money values use tabular figures. See [KeyValueRow]. */
@Composable
fun LabelValue(label: String, value: String, modifier: Modifier = Modifier, emphasise: Boolean = false) {
    val estimated = value.startsWith("≈")
    KeyValueRow(label, value.removePrefix("≈").trim(), modifier, emphasise = emphasise, estimated = estimated)
}

/** A balance with its provenance line (D46). Deliberately has no alert styling: re-anchoring is silent (D47). */
@Composable
fun BalanceItem(row: BalanceRow, showInstrument: Boolean = true) {
    BalanceLine(
        label = row.label,
        amount = row.amount,
        provenance = row.provenance,
        estimated = row.estimated,
        name = if (showInstrument) row.instrumentName else null,
        contentPadding = InCardPadding,
    )
}

/** Spend-gate progress. See [ThresholdProgress]. */
@Composable
fun GateProgress(gate: GateRow) {
    ThresholdProgress(
        spent = gate.spent,
        threshold = gate.threshold,
        fraction = gate.fraction,
        met = gate.met,
        remaining = gate.remaining,
        window = gate.window,
    )
}

/** An upcoming payment with a date badge. Overdue is red, within three days amber. See [DueLine]. */
@Composable
fun DueItem(row: DueRow) {
    DueLine(
        name = row.instrumentName,
        day = row.dueDate.dayOfMonth.toString(),
        month = row.dueDate.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
        whenText = row.whenText,
        amount = row.amount,
        minimumDue = row.minimumDue,
        predicted = row.predicted,
        urgency = dueUrgency(row.whenText),
        contentPadding = InCardPadding,
    )
}

/** Urgency of a due from its "due in N days" text (Format.dueIn). */
internal fun dueUrgency(whenText: String): Tone = when {
    whenText.startsWith("overdue") -> Tone.Negative
    whenText == "due today" || whenText == "due tomorrow" -> Tone.Warning
    whenText.startsWith("due in ") -> whenText.removePrefix("due in ").substringBefore(' ').toIntOrNull()
        ?.let { if (it <= 3) Tone.Warning else Tone.Neutral } ?: Tone.Neutral
    else -> Tone.Neutral
}

/** One line of a breakdown, coloured by its label so a category keeps its colour across filters. See [BreakdownRow]. */
@Composable
fun BarRow(label: String, amount: String, fraction: Float) {
    BreakdownRow(label, amount, fraction, seriesIndex = label.hashCode(), contentPadding = InCardPadding)
}

/** Rows nested in a [SectionCard] already sit inside its 16dp padding. */
private val InCardPadding = PaddingValues(vertical = Spacing.sm)
