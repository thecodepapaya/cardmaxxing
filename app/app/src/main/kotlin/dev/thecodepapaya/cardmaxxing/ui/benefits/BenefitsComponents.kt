package dev.thecodepapaya.cardmaxxing.ui.benefits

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
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRowCard
import dev.thecodepapaya.cardmaxxing.ui.design.cardColor
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitCard
import dev.thecodepapaya.cardmaxxing.ui.design.CardShape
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
private val PillShape = RoundedCornerShape(percent = 50)

/** Lounge rows: divider starts under the text, past the 40dp tile and its 12dp gap. */
internal val LOUNGE_DIVIDER_INSET = TileRowInset

/**
 * One benefit on one of the user's cards: the shared [BenefitRowCard] (the same card Card detail and Home draw) with
 * the card's name under the title and, for an available lounge visit, the one-tap log.
 */
@Composable
internal fun CardBenefitCard(row: CardBenefitRow, onLog: (InstrumentId, BenefitType, String) -> Unit, modifier: Modifier = Modifier) {
    BenefitRowCard(
        row.benefit,
        modifier,
        cardLabel = row.cardLabel,
        cardName = row.cardName,
        onLogUse = { onLog(row.instrumentId, row.type, row.cardName) },
    )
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
