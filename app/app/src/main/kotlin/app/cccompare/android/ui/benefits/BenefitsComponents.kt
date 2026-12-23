package app.cccompare.android.ui.benefits

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.common.GateRow
import app.cccompare.android.ui.design.BenefitCard
import app.cccompare.android.ui.design.CardShape
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.MoneyText
import app.cccompare.android.ui.design.ProgressBar
import app.cccompare.android.ui.design.RowPadding
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.ThresholdProgress
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.TravelIcons
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.icon
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.design.tone
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.EntitlementStatus
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.catalog.LoungeKind

/** Lounge rows: divider starts under the text, past the 40dp tile and its 12dp gap. */
internal val LOUNGE_DIVIDER_INSET = Spacing.lg + Sizes.leading + Spacing.md

private fun loungeIcon(type: BenefitType): ImageVector =
    if (type == BenefitType.RAILWAY_LOUNGE) TravelIcons.Train else TravelIcons.Plane

/** Spend still needed to unlock, as the design system's threshold bar. */
@Composable
private fun Gate(g: GateRow) = ThresholdProgress(g.spent, g.threshold, g.fraction, g.met, remaining = g.remaining, window = g.window)

/** One lounge benefit on one card: the count left, the engine's reason, and the one-tap log. */
@Composable
internal fun LoungeVisitCard(row: LoungeEntitlementRow, onLog: (InstrumentId, BenefitType, String) -> Unit, modifier: Modifier = Modifier) {
    val b = row.benefit
    BenefitCard(
        title = row.cardName,
        subtitle = b.title,
        status = b.statusLabel,
        statusTone = b.status.tone(),
        icon = loungeIcon(row.type),
        headline = row.available,
        usage = row.availableCaption,
        explanation = b.explanation,
        period = row.validity,
        progress = row.pendingGate?.let { g -> { Gate(g) } },
        actionLabel = if (b.canLogUse) "Log a visit" else null,
        onAction = { onLog(row.instrumentId, row.type, row.cardName) },
        modifier = modifier,
    )
}

/** A milestone, fee waiver, cashback or reward benefit on one card. */
@Composable
internal fun OtherBenefitCard(row: OtherBenefitRow, modifier: Modifier = Modifier) {
    val b = row.benefit
    val progress: (@Composable () -> Unit)? = when {
        b.gate != null -> { { Gate(b.gate) } }
        b.earn != null -> { { EarnProgress(b.earn, b.earnFraction, capped = b.status == EntitlementStatus.CAPPED) } }
        else -> null
    }
    BenefitCard(
        title = b.title,
        subtitle = row.cardName,
        status = b.statusLabel,
        statusTone = b.status.tone(),
        icon = b.type.icon(),
        usage = b.usage,
        explanation = b.explanation,
        period = b.period?.let { "Period $it" },
        progress = progress,
        modifier = modifier,
    )
}

/** "₹320 of ₹500 cap" over a bar; the amount reads first. */
@Composable
private fun EarnProgress(text: String, fraction: Float?, capped: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        val parts = remember(text) { text.split(" of ", limit = 2) }
        Row {
            MoneyText(parts[0], Modifier.alignByBaseline(), style = CcTheme.numbers.row)
            if (parts.size == 2) {
                Text(" of ${parts[1]}", Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        fraction?.let { ProgressBar(it, tone = if (capped) Tone.Warning else Tone.Accent) }
    }
}

/** "Airport  2" above a run of lounges. A heading for TalkBack. */
@Composable
internal fun LoungeGroupLabel(title: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().gutter().padding(start = Spacing.xs, top = Spacing.md, bottom = Spacing.sm)
            .clearAndSetSemantics { heading(); contentDescription = "$title lounges, $count" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Spacing.sm))
        Text(count.toString(), style = CcTheme.numbers.small, color = CcTheme.colors.inkFaint)
    }
}

/**
 * A lounge and the cards that open it. Each card line: a dot in the card's colour, the card, the programme it gets in
 * through, and visits left on it now. One TalkBack stop per lounge.
 */
@Composable
internal fun LoungeListRow(row: LoungeRow, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(RowPadding)) {
        IconTile(if (row.kind == LoungeKind.RAILWAY) TravelIcons.Train else TravelIcons.Plane)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.detail.isNotEmpty()) {
                Text(row.detail, Modifier.padding(top = Spacing.xxs), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.padding(top = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                row.access.forEach { a -> AccessLine(a) }
            }
        }
    }
}

@Composable
private fun AccessLine(a: LoungeAccess) {
    val series = CcTheme.colors.series
    val dot = series[Math.floorMod(a.instrumentId.value.hashCode(), series.size)]
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 7.dp).size(6.dp)) { Canvas(Modifier.size(6.dp)) { drawCircle(dot) } }
        Spacer(Modifier.width(Spacing.sm + 2.dp))
        Column(Modifier.weight(1f)) {
            Text(a.cardName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("via ${a.programme}", style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        a.availableText?.let {
            Spacer(Modifier.width(Spacing.md))
            Text(
                it,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum, lnum"),
                color = if ((a.available ?: 0) > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

// ----- Loading -------------------------------------------------------------------------------------------------------

/** Loading state shaped like the populated screen: two tiles, a section title, two benefit cards. */
@Composable
internal fun BenefitsSkeleton() {
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading benefits" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            repeat(2) { Box(Modifier.weight(1f).height(108.dp).skeleton(CardShape)) }
        }
        SkeletonLine(0.32f, Modifier.gutter().padding(top = Spacing.lg, bottom = Spacing.xs), height = 14.dp)
        repeat(2) { BenefitCardSkeleton(it) }
    }
}

/** The lounge section while the benefits engine has not produced a result yet. */
@Composable
internal fun PendingBenefits() {
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Working out your benefits" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) { repeat(2) { BenefitCardSkeleton(it) } }
}

@Composable
private fun BenefitCardSkeleton(seed: Int) {
    CcCard(Modifier.gutter(), spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(Sizes.leading).skeleton(RoundedCornerShape(12.dp)))
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                SkeletonLine(if (seed == 0) 0.7f else 0.6f, height = 14.dp)
                SkeletonLine(0.45f, height = 10.dp)
            }
            Spacer(Modifier.width(Spacing.sm))
            Box(Modifier.width(68.dp).height(24.dp).skeleton(CircleShape))
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Box(Modifier.width(22.dp).height(26.dp).skeleton())
            Spacer(Modifier.width(Spacing.sm))
            SkeletonLine(0.42f, Modifier.padding(bottom = 3.dp), height = 12.dp)
        }
        SkeletonLine(0.94f, height = 12.dp)
        SkeletonLine(if (seed == 0) 0.62f else 0.74f, height = 12.dp)
        Box(Modifier.width(132.dp).height(Sizes.touch).skeleton(CircleShape))
    }
}
