package app.cccompare.android.ui.benefits

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.common.GateRow
import app.cccompare.android.ui.design.AnimatedCount
import app.cccompare.android.ui.design.BenefitCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.SecondaryButton
import app.cccompare.android.ui.design.StatusChip
import app.cccompare.android.ui.design.CardShape
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.MoneyText
import app.cccompare.android.ui.design.ProgressBar
import app.cccompare.android.ui.design.RowPadding
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.WrappingThresholdProgress
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.icon
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.design.tone
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.EntitlementStatus
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.catalog.LoungeKind

/** Fully rounded ends for the lounge list's card chips. */
private val PillShape = RoundedCornerShape(percent = 50)

/** Lounge rows: divider starts under the text, past the 40dp tile and its 12dp gap. */
internal val LOUNGE_DIVIDER_INSET = Spacing.lg + Sizes.leading + Spacing.md

/** Spend still needed to unlock, as the design system's threshold bar. */
@Composable
private fun Gate(g: GateRow) = WrappingThresholdProgress(g.spent, g.threshold, g.fraction, g.met, remaining = g.remaining, window = g.window.ifBlank { null })

/**
 * One lounge benefit on one card, in the app's one benefit-card anatomy (ui-design.md "Benefit card", the same
 * [BenefitCard] Card detail draws): benefit as title, card as subtitle, [BenefitType.icon], the status chip in the
 * header, the count left, the engine's reason, and the one-tap log.
 */
@Composable
internal fun LoungeVisitCard(row: LoungeEntitlementRow, onLog: (InstrumentId, BenefitType, String) -> Unit, modifier: Modifier = Modifier) {
    val b = row.benefit
    CrossCardBenefitCard(
        title = b.title,
        status = b.statusLabel,
        explanation = b.explanation,
        modifier = modifier,
        statusTone = b.status.tone(),
        icon = row.type.icon(),
        cardName = row.cardName,
        count = row.count,
        countCaption = row.availableCaption,
        caption = row.validity,
        progress = row.pendingGate?.let { g -> { Gate(g) } },
        actionLabel = if (b.canLogUse) "Log a visit" else null,
        onAction = { onLog(row.instrumentId, row.type, row.cardName) },
        actionDescription = "Log a lounge visit on ${row.cardName}",
    )
}

/**
 * A milestone, fee waiver, cashback or reward benefit on one card, in the same anatomy as [LoungeVisitCard]. A met
 * gate is not drawn: the status chip and the explanation already say so, and the card keeps a single chip.
 */
@Composable
internal fun OtherBenefitCard(row: OtherBenefitRow, modifier: Modifier = Modifier) {
    val b = row.benefit
    val gate = row.gate?.takeIf { !it.met }
    val progress: (@Composable () -> Unit)? = when {
        gate != null -> { { Gate(gate) } }
        b.earn != null -> { { EarnProgress(b.earn, b.earnFraction, capped = b.status == EntitlementStatus.CAPPED) } }
        else -> null
    }
    CrossCardBenefitCard(
        title = b.title,
        status = b.statusLabel,
        explanation = b.explanation,
        modifier = modifier,
        statusTone = b.status.tone(),
        icon = b.type.icon(),
        cardName = row.cardName,
        count = b.headline?.toIntOrNull(),
        countCaption = b.headlineCaption,
        caption = row.caption,
        progress = progress,
    )
}

/**
 * [BenefitCard]'s anatomy, line for line (ui-design.md "Benefit card": glyph tile, title, card name, status chip in
 * the header; count; explanation; progress; caption; one action), with three differences a list across many cards
 * needs: the card name may wrap to a second line so its last four digits are never cut off, the count rolls when it
 * changes, and the action names its card for TalkBack. Fold back into [BenefitCard] once it takes these options.
 */
@Composable
private fun CrossCardBenefitCard(
    title: String,
    status: String,
    explanation: String,
    cardName: String,
    modifier: Modifier = Modifier,
    statusTone: Tone = Tone.Neutral,
    icon: ImageVector,
    count: Int? = null,
    countCaption: String? = null,
    caption: String? = null,
    progress: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionDescription: String? = null,
) {
    CcCard(modifier, spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, tone = statusTone)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                // A no-break space keeps "x4401" with the word before it when the name wraps.
                val name = remember(cardName) { cardName.replace(Regex(" (?=x\\d{4}$)"), "\u00A0") }
                Text(name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(Spacing.sm))
            StatusChip(status, tone = statusTone)
        }
        if (count != null) {
            Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$count ${countCaption.orEmpty()}".trim() }) {
                AnimatedCount(count, Modifier.alignByBaseline(), style = CcTheme.numbers.large, color = MaterialTheme.colorScheme.onSurface)
                countCaption?.let {
                    Spacer(Modifier.width(Spacing.sm))
                    Text(it, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        progress?.invoke()
        caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        if (actionLabel != null && onAction != null) {
            SecondaryButton(
                actionLabel,
                onAction,
                modifier = if (actionDescription != null) Modifier.semantics { contentDescription = actionDescription } else Modifier,
                icon = CcIcons.Plus,
            )
        }
    }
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

/** Glyph of a lounge in the directory: the same lounge glyph as the lounge benefits above it. */
private fun LoungeKind.benefitType(): BenefitType =
    if (this == LoungeKind.RAILWAY) BenefitType.RAILWAY_LOUNGE else BenefitType.DOMESTIC_AIRPORT_LOUNGE

/**
 * A lounge and the cards that open it: glyph, name, place, then one compact chip per card (its colour, last four
 * digits and visits left there now). The programme a card gets in through is plumbing at the door, so it is left
 * out. One TalkBack stop per lounge, which reads each card by its full name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoungeListRow(row: LoungeRow, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(RowPadding), verticalAlignment = Alignment.Top) {
        IconTile(row.kind.benefitType().icon())
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.detail.isNotEmpty()) {
                Text(row.detail, Modifier.padding(top = Spacing.xxs), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(
                Modifier.padding(top = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) { row.access.forEach { a -> key(a.instrumentId.value, a.programme) { AccessChip(a) } } }
        }
    }
}

/**
 * One card at a lounge, as a 28dp pill: a swatch in the card's colour (the same seed as its glyph on Cards), "x4401",
 * and "2 left" in accent while a visit is available. TalkBack reads the full card name instead.
 */
@Composable
private fun AccessChip(a: LoungeAccess) {
    val colors = CcTheme.colors
    val swatch = colors.series[Math.floorMod(a.instrumentId.value.hashCode(), colors.series.size)]
    val open = (a.available ?: 0) > 0
    val spoken = listOfNotNull(a.cardName, a.availableText).joinToString(", ")
    Row(
        Modifier
            .clearAndSetSemantics { contentDescription = spoken }
            .clip(PillShape)
            .border(Sizes.hairline, colors.hairline, PillShape)
            .heightIn(min = 28.dp)
            .padding(start = Spacing.sm, end = 10.dp, top = Spacing.xxs, bottom = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 12.dp, height = 8.dp).clip(RoundedCornerShape(2.dp)).background(swatch))
        Spacer(Modifier.width(6.dp))
        Text(
            a.last4.ifEmpty { a.cardName }.let { if (a.last4.isEmpty()) it else "x$it" },
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum, lnum"),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        a.availableText?.let {
            Spacer(Modifier.width(6.dp))
            Text(
                it,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum, lnum"),
                color = if (open) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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

/** A [BenefitCard] in outline: header with its chip, count line, explanation, caption and action. */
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
            Spacer(Modifier.width(Spacing.sm))
            Box(Modifier.width(72.dp).height(24.dp).skeleton(CircleShape))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp).height(26.dp).skeleton())
            Spacer(Modifier.width(Spacing.sm))
            SkeletonLine(0.45f, height = 12.dp)
        }
        SkeletonLine(0.94f, height = 12.dp)
        SkeletonLine(if (seed == 0) 0.62f else 0.74f, height = 12.dp)
        SkeletonLine(0.3f, height = 10.dp)
        Box(Modifier.width(128.dp).height(Sizes.touch).skeleton(CircleShape))
    }
}
