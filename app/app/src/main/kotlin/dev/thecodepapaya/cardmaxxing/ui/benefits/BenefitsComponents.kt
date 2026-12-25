package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import dev.thecodepapaya.cardmaxxing.ui.carddetail.markUsedLabel
import dev.thecodepapaya.cardmaxxing.ui.carddetail.markUsedSpoken
import dev.thecodepapaya.cardmaxxing.ui.carddetail.openTerms
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitMore
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.rowClick
import dev.thecodepapaya.cardmaxxing.ui.design.RollingCount
import dev.thecodepapaya.cardmaxxing.ui.design.HeroLabel
import dev.thecodepapaya.cardmaxxing.ui.design.LevelMeter
import dev.thecodepapaya.cardmaxxing.ui.design.EndOrBelow
import dev.thecodepapaya.cardmaxxing.ui.design.levelMeterWidth
import dev.thecodepapaya.cardmaxxing.ui.design.meterSkeletonShape
import dev.thecodepapaya.cardmaxxing.ui.design.ActionBesideOrBelow
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.cardColor
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.swallowTaps
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.RowPadding
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.ui.format.Format

/** Shape of the lounge list's card chips. */
private val PillShape = ControlShape

/**
 * One card with something to use now, under the name of the benefit: its face, how much is left and until when,
 * and its button ([markUsedLabel]). The row opens to say why it is there, how to claim it and where the terms come from.
 */
@Composable
internal fun ReadyRow(
    row: CardBenefitRow,
    expanded: Boolean,
    onToggle: (String) -> Unit,
    onMark: (CardBenefitRow) -> Unit,
    onRemoveUse: (EventId) -> Unit,
    modifier: Modifier = Modifier,
    /** A marked use on this row is being saved. */
    logging: Boolean = false,
) {
    val b = row.benefit
    val count = b.count
    val total = b.countTotal ?: 0
    Column(
        modifier
            .fillMaxWidth()
            .rowClick({ onToggle(row.key) }, if (expanded) "Hide details" else "Show details")
            .semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
            .padding(start = Spacing.lg, end = Spacing.xs, top = Spacing.sm, bottom = Spacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardGlyph(row.last4, row.instrumentId)
            Spacer(Modifier.width(Spacing.md))
            val text: @Composable () -> Unit = {
                Column(Modifier.padding(end = Spacing.md, top = Spacing.xs, bottom = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(row.cardTitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (b.unlimited) Text(Format.UNLIMITED, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (count != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (Format.showsMeter(total)) {
                                // The words beside it say the count.
                                LevelMeter(count, total, Modifier.clearAndSetSemantics {}, height = Sizes.iconSmall)
                                Spacer(Modifier.width(Spacing.sm))
                            }
                            Text("$count ${b.countCaption.orEmpty()}".trim(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    // The reason to act, so it is never behind the tap.
                    b.caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
                }
            }
            if (b.canLogUse) {
                ActionBesideOrBelow(
                    text = text,
                    action = {
                        Box(Modifier.swallowTaps(logging)) {
                            TextAction(
                                markUsedLabel(row.type),
                                { onMark(row) },
                                Modifier.semantics {
                                    contentDescription = markUsedSpoken(b, row.cardName)
                                    if (logging) stateDescription = "Saving"
                                },
                                loading = logging,
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                    gap = Spacing.xs,
                    belowStartOffset = Spacing.md,
                )
            } else {
                Box(Modifier.weight(1f)) { text() }
            }
        }
        AnimatedReveal(expanded) {
            BenefitMore(
                b.explanation,
                Modifier.padding(top = Spacing.sm, end = Spacing.md, bottom = Spacing.sm),
                howTo = b.howTo,
                terms = b.terms,
                onOpenTerms = openTerms(b.termsUrl),
                note = b.note,
                marks = b.marks,
                onRemoveMark = { onRemoveUse(EventId(it)) },
            )
        }
    }
}

/**
 * The screen's hero: lounge visits available now, one figure per kind of lounge (counts up on entrance, rolls down when a
 * visit is marked). One or two kinds are columns side by side, or stacked where they do not fit; more are rows of one
 * card, so all of them are seen at once. One TalkBack stop per kind.
 */
@Composable
internal fun LoungeHero(summary: List<LoungeSummary>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        HeroLabel("Lounge visits left")
        if (summary.size > 2) {
            CardGroup(summary, dividerInset = Spacing.lg + Sizes.icon + Spacing.md) { HeroRow(it) }
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val column = (maxWidth - Spacing.lg) / 2
            val fontScale = LocalDensity.current.fontScale
            // The figure and its meter must fit in half the width; on a narrow screen or at a large font they stack.
            val stacked = summary.size > 1 && summary.any { s ->
                val meter = if (Format.showsMeter(s.quota)) levelMeterWidth(s.quota, Sizes.meterHero) + Spacing.md else 0.dp
                (if (s.unlimited) UnlimitedWidth else HeroDigit * s.value.length) * fontScale + meter > column
            }
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                    summary.forEach { s -> key(s.type) { HeroColumn(s, Modifier.fillMaxWidth()) } }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                    summary.forEach { s -> key(s.type) { HeroColumn(s, Modifier.weight(1f)) } }
                }
            }
        }
    }
}

/** Room "Unlimited" takes in a hero column at the default font size. */
private val UnlimitedWidth = 128.dp

/** One kind of lounge as a row of the hero: glyph, kind and status at the start, meter and count at the end. */
@Composable
private fun HeroRow(s: LoungeSummary) {
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = s.spoken }.padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(s.type.icon(), contentDescription = null, Modifier.size(Sizes.icon), tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(Spacing.md))
        // The figure drops under the words when they do not fit beside it, so no word is ever broken.
        EndOrBelow(Alignment.Start, Modifier.weight(1f)) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(s.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(s.short, style = MaterialTheme.typography.bodySmall, color = if (s.available) MaterialTheme.colorScheme.onSurfaceVariant else CcTheme.colors.inkFaint)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (Format.showsMeter(s.quota)) {
                    LevelMeter(s.count, s.quota)
                    Spacer(Modifier.width(Spacing.md))
                }
                val color = if (s.available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                if (s.unlimited) Text(s.value, style = MaterialTheme.typography.titleMedium, color = color)
                else RollingCount(s.value, style = CcTheme.numbers.large, color = color)
            }
        }
    }
}

/** Room one digit of the hero's count takes at the default font size. */
private val HeroDigit = 32.dp

/**
 * One kind's column of the hero: the rolling count with one bar per visit standing on the same baseline (lit while it
 * is left), then the kind and its few-word status.
 */
@Composable
private fun HeroColumn(s: LoungeSummary, modifier: Modifier) {
    Column(
        modifier.clearAndSetSemantics { contentDescription = s.spoken },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        if (s.unlimited) Row {
            Text(s.value, Modifier.alignByBaseline(), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            // An unseen count beside it, so its line is as tall as the other column's and stands on the same baseline.
            RollingCount("0", Modifier.alignByBaseline().noWidth().alpha(0f), style = CcTheme.numbers.hero, color = MaterialTheme.colorScheme.onSurface)
        } else Row {
            RollingCount(
                s.value,
                Modifier.alignByBaseline(),
                style = CcTheme.numbers.hero,
                color = if (s.available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (Format.showsMeter(s.quota)) {
                Spacer(Modifier.width(Spacing.md))
                LevelMeter(s.count, s.quota, Modifier.alignBy { it.measuredHeight }, height = Sizes.meterHero)
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(s.type.icon(), contentDescription = null, Modifier.size(Sizes.iconSmall), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(Spacing.xs))
            Text(s.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
        }
        Text(
            s.short,
            style = MaterialTheme.typography.bodySmall,
            color = if (s.available) MaterialTheme.colorScheme.onSurfaceVariant else CcTheme.colors.inkFaint,
            maxLines = 3,
        )
    }
}

/** Measured at its full size, but takes no width in its row: only its height and baseline count. */
private fun Modifier.noWidth(): Modifier = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints())
    layout(0, placeable.height) { placeable.place(0, 0) }
}

/**
 * One quiet tappable card with an icon, two lines and a chevron: cards the user has not named yet (not a tinted banner:
 * nothing is wrong), and the way into the lounge finder. The whole of it is the target, at every font size.
 */
@Composable
private fun LinkCard(icon: ImageVector, title: String, supporting: String, onClick: () -> Unit, onClickLabel: String, modifier: Modifier = Modifier) {
    CcCard(modifier.semantics { role = Role.Button }, onClick = onClick, onClickLabel = onClickLabel, contentPadding = PaddingValues(0.dp)) {
        ListRow(
            title,
            supporting = supporting,
            leading = { Icon(icon, contentDescription = null, Modifier.size(Sizes.icon), tint = MaterialTheme.colorScheme.primary) },
            showChevron = true,
        )
    }
}

/** Cards that still need an answer to "Which card is this?"; opens Cards. Never counts a card the user said is not listed. */
@Composable
internal fun UnmatchedNotice(count: Int, onOpenCards: () -> Unit, modifier: Modifier = Modifier) {
    LinkCard(
        CcIcons.Cards,
        if (count == 1) "1 new card found" else "$count new cards found",
        if (count == 1) "Choose your card to see its benefits" else "Choose your cards to see their benefits",
        onOpenCards,
        "Choose which card it is",
        modifier,
    )
}

/** The way into [LoungeFinderContent]. */
@Composable
internal fun FindLoungeRow(total: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    LinkCard(CcIcons.Lounge, "Find a lounge", if (total == 1) "1 takes your cards" else "$total take your cards", onClick, "Open", modifier)
}

/** On a card's own screen: the lounges it opens, "23 in 14 cities". */
@Composable
internal fun LoungesOfCardRow(summary: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    LinkCard(CcIcons.Lounge, "Lounges this card opens", summary, onClick, "Open", modifier)
}

/** Glyph of a lounge in the directory: the same lounge glyph as the lounge benefits above it. */
private fun LoungeKind.benefitType(): BenefitType =
    if (this == LoungeKind.RAILWAY) BenefitType.RAILWAY_LOUNGE else BenefitType.DOMESTIC_AIRPORT_LOUNGE

/**
 * A lounge and the cards that open it: glyph, name, a line that starts with the kind of departure it is for, then one
 * compact chip per card with what is left on it. One TalkBack stop per lounge, which reads each card by its full name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoungeListRow(row: LoungeRow, modifier: Modifier = Modifier, contentPadding: PaddingValues = RowPadding) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(contentPadding), verticalAlignment = Alignment.Top) {
        IconTile(row.kind.benefitType().icon())
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val kind = MaterialTheme.typography.bodySmall.toSpanStyle().copy(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(
                buildAnnotatedString {
                    withStyle(kind) { append(row.label) }
                    if (row.place.isNotEmpty()) append(" · " + row.place)
                },
                Modifier.padding(top = Spacing.xxs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                Modifier.padding(top = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) { row.access.forEach { a -> key(a.instrumentId.value) { AccessChip(a) } } }
        }
    }
}

/**
 * One card at a lounge, as a 28dp chip: a swatch in the card's colour (the same seed as its glyph on Cards) and its
 * last four digits, then what is left on it. TalkBack reads the full card name and the count.
 */
@Composable
private fun AccessChip(a: LoungeAccess) {
    val colors = CcTheme.colors
    val swatch = cardColor(a.instrumentId)
    val spoken = listOfNotNull(a.cardName, a.left).joinToString(", ")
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
            a.last4.ifEmpty { a.cardName },
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum, lnum"),
            color = if (a.left == null || a.open) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        a.left?.let {
            Spacer(Modifier.width(6.dp))
            Text(
                it,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum, lnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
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

/** Where the benefits go while they are still being worked out. */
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
