package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.foundation.background
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.ui.design.RollingCount
import dev.thecodepapaya.cardmaxxing.ui.design.HeroLabel
import dev.thecodepapaya.cardmaxxing.ui.design.LevelMeter
import dev.thecodepapaya.cardmaxxing.ui.design.levelMeterWidth
import dev.thecodepapaya.cardmaxxing.ui.design.meterSkeletonShape
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitItem
import dev.thecodepapaya.cardmaxxing.ui.design.ActionBesideOrBelow
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.EarnCapProgress
import dev.thecodepapaya.cardmaxxing.ui.design.ThresholdProgress
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.raisedSurface
import dev.thecodepapaya.cardmaxxing.ui.design.tone
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.ui.design.cardColor
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.RowPadding
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind

/** Fully rounded ends for the lounge list's card chips. */
private val PillShape = ControlShape

/** Lounge rows: divider starts under the text, past the 40dp tile and its 12dp gap. */
internal val LOUNGE_DIVIDER_INSET = TileRowInset

/**
 * One benefit on one of the user's cards as the design system's compact [BenefitItem]: the same [BenefitRow] that
 * Card detail and Home draw (glyph, tone, count, gate or earn progress, caption), the card's name as the headline and
 * the benefit's kind under it,
 * the engine's reason shortened by the presenter ([CardBenefitRow.reason]) behind a tap, and for an available lounge
 * visit the one-tap log.
 */
@Composable
internal fun CardBenefitItem(
    row: CardBenefitRow,
    expanded: Boolean,
    onToggle: (String) -> Unit,
    onLog: (InstrumentId, BenefitType, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val b = row.benefit
    val gate = b.gate
    val earnValue = b.earnValue
    BenefitItem(
        // Within a section every row is the same kind of benefit, so the card leads and the kind is secondary.
        headline = row.headline,
        status = b.statusLabel,
        explanation = row.reason,
        expanded = expanded,
        onToggle = { onToggle(row.key) },
        modifier = modifier,
        statusTone = b.status.tone(),
        icon = b.type.icon(),
        supporting = row.kindLabel,
        count = b.count,
        countCaption = b.countCaption,
        countTotal = b.countTotal,
        caption = b.caption,
        progress = when {
            gate != null -> {
                { ThresholdProgress(gate.spent, gate.threshold, gate.fraction, gate.met, remaining = gate.remaining, window = gate.window.ifBlank { null }) }
            }
            earnValue != null -> {
                { EarnCapProgress(earnValue, b.earnRest, b.earnFraction, capped = b.status == EntitlementStatus.CAPPED) }
            }
            else -> null
        },
        actionLabel = if (b.canLogUse) "Log a visit" else null,
        onAction = if (b.canLogUse) ({ onLog(row.instrumentId, row.type, row.cardName) }) else null,
        actionDescription = if (b.canLogUse) "Log a lounge visit on ${row.cardName}" else null,
    )
}

/**
 * The screen's hero: lounge visits available now, airport and railway side by side, each a large rolling count
 * (counts up on entrance, rolls down when a visit is logged) over its few-word status. The status is accent while a
 * visit is available ("On 3 cards"), faint otherwise ("₹14,000 to unlock"). One TalkBack stop per column.
 */
@Composable
internal fun LoungeHero(summary: List<LoungeSummary>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        HeroLabel("Lounge visits left")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            summary.forEach { s -> key(s.key) { HeroColumn(s, Modifier.weight(1f)) } }
        }
    }
}

/**
 * One kind's column of the hero: the rolling count with its level meter standing on the same baseline (visits left of
 * the period's visits, lit bar by bar), then the kind and its few-word status.
 */
@Composable
private fun HeroColumn(s: LoungeSummary, modifier: Modifier) {
    val glyph = if (s.key == "railway") BenefitType.RAILWAY_LOUNGE.icon() else BenefitType.DOMESTIC_AIRPORT_LOUNGE.icon()
    val name = if (s.key == "railway") "Railway" else "Airport"
    Column(
        modifier.clearAndSetSemantics { contentDescription = s.spoken },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Row {
            RollingCount(
                s.value,
                Modifier.alignByBaseline(),
                style = CcTheme.numbers.hero,
                color = if (s.available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(Spacing.md))
            LevelMeter(s.count, s.quota, Modifier.alignBy { it.measuredHeight }, height = Sizes.meterHero)
        }
        Spacer(Modifier.height(Spacing.xs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(glyph, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(Spacing.xs))
            Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        }
        Text(
            s.short,
            style = MaterialTheme.typography.bodySmall,
            color = if (s.available) MaterialTheme.colorScheme.primary else CcTheme.colors.inkFaint,
            maxLines = 2,
        )
    }
}

/**
 * Cards not matched to a catalog product, as one quiet tappable row (not a tinted banner: nothing is wrong, the
 * benefits are just not counted yet). Amber glyph, one line of what and one of why, "Match" with a chevron; the
 * whole row opens Cards.
 */
@Composable
internal fun UnmatchedNotice(count: Int, onOpenCards: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .raisedSurface(RoundedCornerShape(Radii.md), onClick = onOpenCards, onClickLabel = "Match cards", role = Role.Button)
            .heightIn(min = Sizes.rowTwoLine)
            .padding(start = Spacing.lg, end = Spacing.md, top = Spacing.md, bottom = Spacing.md)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(CcIcons.Alert, contentDescription = null, Modifier.size(Sizes.icon), tint = Tone.Warning.colors().content)
        Spacer(Modifier.width(Spacing.md))
        // "Match" sits at the end while that costs the text no extra line; at font scale 1.3 it drops under it.
        ActionBesideOrBelow(
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                    Text(if (count == 1) "1 card isn't matched" else "$count cards aren't matched", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(if (count == 1) "Its benefits aren't counted yet" else "Their benefits aren't counted yet", style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                }
            },
            action = {
                Row(Modifier.heightIn(min = Sizes.touch - Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                    Text("Match", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    Icon(CcIcons.ChevronRight, contentDescription = null, Modifier.size(Sizes.iconSmall + Spacing.xxs), tint = MaterialTheme.colorScheme.primary)
                }
            },
            modifier = Modifier.weight(1f),
            gap = Spacing.sm,
        )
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
    val swatch = cardColor(a.instrumentId)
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

/** Loading state shaped like the populated screen: the hero's two counts, a section title, two compact benefit cards. */
@Composable
internal fun BenefitsSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading benefits" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column(Modifier.gutter().padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SkeletonLine(0.36f, height = 12.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                repeat(2) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Box(Modifier.width(40.dp).height(44.dp).skeleton())
                            Spacer(Modifier.width(Spacing.md))
                            Box(Modifier.width(levelMeterWidth(0, Sizes.meterHero)).height(Sizes.meterHero).skeleton(meterSkeletonShape()))
                        }
                        SkeletonLine(0.5f, height = 12.dp)
                        SkeletonLine(0.7f, height = 10.dp)
                    }
                }
            }
        }
        SkeletonLine(0.32f, Modifier.gutter().padding(top = Spacing.xl, bottom = Spacing.xs), height = 12.dp)
        repeat(2) { BenefitItemSkeleton(it) }
    }
}

/** The lounge section while the benefits engine has not produced a result yet. */
@Composable
internal fun PendingBenefits(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Working out your benefits" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) { repeat(2) { BenefitItemSkeleton(it) } }
}

/** A collapsed [BenefitItem] in outline: header with its chevron, the count line and the action row. */
@Composable
private fun BenefitItemSkeleton(seed: Int) {
    CcCard(Modifier.gutter(), spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.size(Sizes.leading).skeleton(TileShape))
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                SkeletonLine(if (seed == 0) 0.72f else 0.6f, height = 14.dp)
                SkeletonLine(0.46f, height = 10.dp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp).height(26.dp).skeleton())
            Spacer(Modifier.width(Spacing.sm + Spacing.xxs))
            Box(Modifier.width(levelMeterWidth(0, Sizes.meter)).height(Sizes.meter).skeleton(meterSkeletonShape()))
            Spacer(Modifier.width(Spacing.md))
            SkeletonLine(0.5f, height = 12.dp)
        }
        Box(Modifier.width(132.dp).height(Sizes.touch).skeleton(ControlShape))
    }
}
