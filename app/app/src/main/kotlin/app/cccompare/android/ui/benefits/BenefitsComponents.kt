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
import androidx.compose.ui.platform.LocalDensity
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
import app.cccompare.android.ui.design.EntitlementCard
import app.cccompare.android.ui.design.CardShape
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.MoneyText
import app.cccompare.android.ui.design.ProgressBar
import app.cccompare.android.ui.design.RowPadding
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.WrappingThresholdProgress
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
private fun Gate(g: GateRow) = WrappingThresholdProgress(g.spent, g.threshold, g.fraction, g.met, remaining = g.remaining, window = g.window.ifBlank { null })

/** One lounge benefit on one card: the count left, the engine's reason, and the one-tap log. */
@Composable
internal fun LoungeVisitCard(row: LoungeEntitlementRow, onLog: (InstrumentId, BenefitType, String) -> Unit, modifier: Modifier = Modifier) {
    val b = row.benefit
    EntitlementCard(
        title = row.cardName,
        subtitle = b.title,
        status = b.statusLabel,
        statusTone = b.status.tone(),
        icon = loungeIcon(row.type),
        count = row.count,
        countCaption = row.availableCaption,
        countAvailable = (row.count ?: 0) > 0,
        explanation = b.explanation,
        caption = row.validity,
        progress = row.pendingGate?.let { g -> { Gate(g) } },
        actionLabel = if (b.canLogUse) "Log a visit" else null,
        onAction = { onLog(row.instrumentId, row.type, row.cardName) },
        actionDescription = "Log a lounge visit on ${row.cardName}",
        modifier = modifier,
    )
}

/** A milestone, fee waiver, cashback or reward benefit on one card. */
@Composable
internal fun OtherBenefitCard(row: OtherBenefitRow, modifier: Modifier = Modifier) {
    val b = row.benefit
    val progress: (@Composable () -> Unit)? = when {
        row.gate != null -> { { Gate(row.gate) } }
        b.earn != null -> { { EarnProgress(b.earn, b.earnFraction, capped = b.status == EntitlementStatus.CAPPED) } }
        else -> null
    }
    EntitlementCard(
        title = b.title,
        subtitle = row.cardName,
        status = b.statusLabel,
        statusTone = b.status.tone(),
        icon = b.type.icon(),
        explanation = b.explanation,
        caption = row.caption,
        progress = progress,
        showStatus = !(b.status == EntitlementStatus.ACHIEVED && row.gate?.met == true),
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

/**
 * A lounge and the cards that open it. Each card line: a dot in the card's colour, the card, and visits left on it
 * now. The programme a card gets in through is plumbing at the door, so it is left out. One TalkBack stop per lounge.
 */
@Composable
internal fun LoungeListRow(row: LoungeRow, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(RowPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(if (row.kind == LoungeKind.RAILWAY) TravelIcons.Train else TravelIcons.Plane)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f)) {
                Text(row.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.detail.isNotEmpty()) {
                    Text(row.detail, Modifier.padding(top = Spacing.xxs), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Card lines span the row under the tile, so full card names fit on one line at 360dp.
        Column(Modifier.padding(top = Spacing.md, start = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            row.access.forEach { a -> AccessLine(a) }
        }
    }
}

@Composable
private fun AccessLine(a: LoungeAccess) {
    val series = CcTheme.colors.series
    val dot = series[Math.floorMod(a.instrumentId.value.hashCode(), series.size)]
    Row(verticalAlignment = Alignment.Top) {
        // Centre the dot on the first text line at any font scale.
        val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
        Box(Modifier.height(lineHeight).width(6.dp), contentAlignment = Alignment.Center) { Canvas(Modifier.size(6.dp)) { drawCircle(dot) } }
        Spacer(Modifier.width(Spacing.sm + 2.dp))
        Text(a.cardName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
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
                SkeletonLine(if (seed == 0) 0.72f else 0.64f, height = 14.dp)
                SkeletonLine(0.5f, height = 10.dp)
            }
        }
        Row(Modifier.padding(top = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp).height(26.dp).skeleton())
            Spacer(Modifier.width(Spacing.sm))
            SkeletonLine(0.45f, height = 12.dp)
            Spacer(Modifier.weight(1f))
            Box(Modifier.width(76.dp).height(24.dp).skeleton(CircleShape))
        }
        SkeletonLine(0.94f, height = 12.dp)
        SkeletonLine(if (seed == 0) 0.62f else 0.74f, height = 12.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            SkeletonLine(0.3f, height = 10.dp)
            Spacer(Modifier.weight(1f))
            Box(Modifier.width(128.dp).height(Sizes.touch).skeleton(CircleShape))
        }
    }
}
