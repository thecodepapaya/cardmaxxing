package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.TileShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import dev.thecodepapaya.cardmaxxing.theme.CardFace
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** Default padding of every row: 16dp sides, 12dp top and bottom. */
val RowPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)

/**
 * The list row (ui-design.md "List row"). Optional leading tile, a headline, up to two supporting lines, and a
 * trailing slot (amount, chip, switch) or a chevron when it navigates. 56dp minimum (64dp with supporting text),
 * 16dp side padding. Inside a [CardGroup] or [CcCard] it adds no outer margin. While [loading] (the row started work) a
 * spinner replaces the trailing slot or chevron and taps are ignored; [enabled] false dims the row and turns it off.
 * A headline that is a whole sentence the user must read to the end raises [headlineMaxLines] (and
 * [supportingMaxLines]), so large text on a narrow phone wraps instead of being cut.
 */
@Composable
fun ListRow(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    caption: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    showChevron: Boolean = onClick != null && trailing == null,
    supportingColor: Color = Color.Unspecified,
    contentPadding: PaddingValues = RowPadding,
    enabled: Boolean = true,
    loading: Boolean = false,
    headlineMaxLines: Int = 2,
    supportingMaxLines: Int = 3,
    /** [trailing] under the text instead of beside it ([amountBelow]). */
    trailingBelow: Boolean = false,
) {
    Row(
        modifier
            .fillMaxWidth()
            .rowClick(onClick, onClickLabel, enabled = enabled && !loading)
            .then(if (enabled) Modifier else Modifier.alpha(DISABLED_ALPHA))
            .semantics(mergeDescendants = true) {}
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Spacing.md))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RowTitle(headline, maxLines = headlineMaxLines)
            supporting?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (supportingColor != Color.Unspecified) supportingColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = supportingMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (trailingBelow && !loading) trailing?.invoke()
        }
        if (loading) {
            Spacer(Modifier.width(Spacing.md))
            Spinner(Modifier.size(18.dp))
        } else if (trailing != null && !trailingBelow) {
            Spacer(Modifier.width(Spacing.md))
            trailing()
        }
        if (showChevron && !loading) {
            Spacer(Modifier.width(Spacing.sm))
            Icon(CcIcons.ChevronRight, contentDescription = null, Modifier.size(Sizes.chevron), tint = CcTheme.colors.inkFaint)
        }
    }
}

/** From five digits ("₹10,000", "AED 118.50") an amount at the largest text sizes leaves no room for a word beside it, so it goes under the text. */
@Composable
@ReadOnlyComposable
internal fun amountBelow(amount: String): Boolean = LocalDensity.current.fontScale > 1.5f && amount.length > 6

/** A row's first line. A web name too long for it ("Streambox.com") goes on at its dot, not in the middle of a word; it is read out as written. */
@Composable
internal fun RowTitle(text: String, maxLines: Int = 2) {
    val drawn = remember(text) { text.replace(DOT_IN_NAME, "\u200B.") }
    Text(
        drawn,
        if (drawn == text) Modifier else Modifier.clearAndSetSemantics { this.text = AnnotatedString(text) },
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    )
}

private val DOT_IN_NAME = Regex("""(?<=\p{L})\.(?=\p{L}{2})""")

/** Label on the left, value on the right, inside a card (ui-design.md "Key-value row"). Money values align right. */
@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    emphasise: Boolean = false,
    estimated: Boolean = false,
) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            Modifier.weight(1f).padding(end = Spacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val style = if (emphasise) CcTheme.numbers.row else CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize)
        MoneyText(value, style = style, estimated = estimated, color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * A transaction (ui-design.md "Transaction row"): merchant, a supporting line (card · date), amount on the right.
 * Credits (refunds, payments) are green with `+`; spends stay ink.
 */
@Composable
fun TransactionRow(
    title: String,
    subtitle: String,
    amount: String,
    modifier: Modifier = Modifier,
    credit: Boolean = false,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    ListRow(
        headline = title,
        supporting = subtitle,
        // The day ends this line, and must not be cut at 320dp and font scale 2.
        supportingMaxLines = 6,
        modifier = modifier,
        leading = { Monogram(title) },
        trailing = { MoneyText(amount, tone = if (credit) AmountTone.Credit else AmountTone.Default) },
        trailingBelow = amountBelow(amount),
        onClick = onClick,
        onClickLabel = onClickLabel,
        showChevron = false,
    )
}

/**
 * A balance with its provenance (ui-design.md "Balance", D46, D47), the one balance row of the app (Home, Cards, Card
 * detail). Kind and provenance on the left, the amount in the trailing column; an estimate carries `≈` and the
 * "Estimated" chip under the amount, and its provenance line ("Last observed yesterday, 3 transactions since") never
 * repeats the word. Never alert-coloured: a re-anchored balance looks exactly like any other.
 *
 * With a [name] (lists), the name spans the full width above that pair and [leading] (a `CardGlyph` or bank tile)
 * top-aligns beside the name: a glyph leaves too little room to share a line with the amount, and at font scale 1.3
 * the name would break mid-word. Without a name (card detail), the kind is the headline.
 */
@Composable
fun BalanceLine(
    label: String,
    amount: String,
    provenance: String,
    estimated: Boolean,
    modifier: Modifier = Modifier,
    name: String? = null,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    contentPadding: PaddingValues = RowPadding,
) {
    Row(
        modifier
            .fillMaxWidth()
            .rowClick(onClick, onClickLabel)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = if (name != null) Alignment.Top else Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Spacing.md))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (name != null) Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val words: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        label,
                        style = if (name == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                        color = if (name == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(provenance, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                }
            }
            val figure: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    MoneyText(amount, estimated = estimated)
                    if (estimated) StatusChip("Estimated")
                }
            }
            if (amountBelow(amount)) {
                EndOrBelow(endAlign = Alignment.End) { words(); figure() }
            } else {
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.weight(1f).padding(end = Spacing.md)) { words() }
                    figure()
                }
            }
        }
    }
}

/**
 * An upcoming payment (ui-design.md "Due row"): a date badge, the card, how soon, and the amount. Due within three
 * days is amber, overdue is red; a predicted amount carries `≈` and "Expected". Under the amount is what is asked for
 * at least ("Min ₹923"), or "Minimum paid" once that is in. [spokenName] is what TalkBack reads for a shortened [name].
 */
@Composable
fun DueLine(
    name: String,
    day: String,
    month: String,
    whenText: String,
    amount: String?,
    modifier: Modifier = Modifier,
    minimumDue: String? = null,
    predicted: Boolean = false,
    urgency: Tone = Tone.Neutral,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = RowPadding,
    minimumPaid: Boolean = false,
    spokenName: String = name,
) {
    val whenColor = when (urgency) {
        Tone.Warning, Tone.Negative -> urgency.colors().content
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier
            .fillMaxWidth()
            .rowClick(onClick, null)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DateBadge(day, month, urgency)
        Spacer(Modifier.width(Spacing.md))
        NameBesideOrAbove(
            name = {
                val spoken = if (spokenName == name) Modifier else Modifier.clearAndSetSemantics { contentDescription = spokenName }
                Text(name, spoken, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            },
            supporting = { Text(whenText.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium, color = whenColor, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            trailing = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (amount != null) MoneyText(amount, estimated = predicted)
                    else Text("Amount not known", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when {
                        predicted -> Text("Expected", style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                        minimumPaid -> Text("Minimum paid", style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, softWrap = false)
                        minimumDue != null -> Text("Min $minimumDue", style = CcTheme.numbers.small.copy(fontWeight = null), color = CcTheme.colors.inkFaint, softWrap = false)
                    }
                }
            },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * A row's text and trailing amount that never break a name mid-phrase: the [name] sits on the first line beside the
 * [trailing] column while it fits there on one line, with [supporting] under it; when it would wrap (font scale
 * 1.3, a long nickname) the name takes the full width and [supporting] and [trailing] share the line below. A
 * [trailing] wider than half the row (a long amount) gets a line of its own at the end, so it is never cut. Used by
 * [DueLine]; one layout pass, intrinsics only.
 */
@Composable
fun NameBesideOrAbove(
    name: @Composable () -> Unit,
    supporting: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(contents = listOf(name, supporting, trailing), modifier = modifier) { (nM, sM, tM), constraints ->
        val n = nM.first()
        val sup = sM.first()
        val tr = tM.first()
        val width = constraints.maxWidth
        val gap = Spacing.md.roundToPx()
        val line = 2.dp.roundToPx()
        val trailingW = tr.maxIntrinsicWidth(Constraints.Infinity)
        if (trailingW > width / 2) {
            val np = n.measure(Constraints(maxWidth = width))
            val sp = sup.measure(Constraints(maxWidth = width))
            val tp = tr.measure(Constraints(maxWidth = width))
            return@Layout layout(width, np.height + sp.height + tp.height + line * 2) {
                np.placeRelative(0, 0)
                sp.placeRelative(0, np.height + line)
                tp.placeRelative(width - tp.width, np.height + sp.height + line * 2)
            }
        }
        val textW = (width - trailingW - gap).coerceAtLeast(0)
        val tp = tr.measure(Constraints(maxWidth = trailingW))
        if (n.maxIntrinsicWidth(Constraints.Infinity) <= textW) {
            val np = n.measure(Constraints(maxWidth = textW))
            val sp = sup.measure(Constraints(maxWidth = textW))
            val left = np.height + line + sp.height
            val h = maxOf(left, tp.height)
            layout(width, h) {
                np.placeRelative(0, (h - left) / 2)
                sp.placeRelative(0, (h - left) / 2 + np.height + line)
                tp.placeRelative(width - tp.width, (h - tp.height) / 2)
            }
        } else {
            val np = n.measure(Constraints(maxWidth = width))
            val sp = sup.measure(Constraints(maxWidth = textW))
            val below = maxOf(sp.height, tp.height)
            layout(width, np.height + line + below) {
                np.placeRelative(0, 0)
                sp.placeRelative(0, np.height + line)
                tp.placeRelative(width - tp.width, np.height + line)
            }
        }
    }
}

/**
 * Day-of-month badge: big day number over a short month, tinted by urgency. The tile has a fixed size, so its text
 * keeps its size at large font scales instead of being cut; TalkBack hears "23 Dec".
 */
@Composable
fun DateBadge(day: String, month: String, tone: Tone = Tone.Neutral, modifier: Modifier = Modifier) {
    val c = tone.colors()
    val fg = if (tone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else c.onContainer
    val label = MaterialTheme.typography.labelSmall
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
        Column(
            modifier
                .clearAndSetSemantics { contentDescription = "$day $month" }
                .size(Sizes.leading + Spacing.xs)
                .clip(TileShape)
                .background(c.container),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(day, style = CcTheme.numbers.row.copy(lineHeight = CcTheme.numbers.row.fontSize), color = fg, maxLines = 1)
            Spacer(Modifier.height(1.dp))
            Text(month.uppercase(), style = label.copy(lineHeight = label.fontSize), color = fg.copy(alpha = 0.7f), maxLines = 1)
        }
    }
}

/**
 * Initials in a tile, coloured from the series palette by name, so a merchant or card is recognisable at a glance
 * without logos (the app ships none). With a [seriesIndex] (see [seriesColor]) the tile takes that colour instead: a
 * payment's tile matches its category in the breakdown.
 */
@Composable
fun Monogram(name: String, modifier: Modifier = Modifier, seriesIndex: Int? = null) {
    val series = CcTheme.colors.series
    val color = if (seriesIndex != null) seriesColor(seriesIndex) else series[monogramIndex(name, series.size)]
    // Monograms lead every transaction row; split and join once per name, not on every recomposition.
    val initials = remember(name) {
        name.split(' ', '-', '.').filter { it.isNotBlank() && it.first().isLetterOrDigit() }.take(2)
            .joinToString("") { it.first().uppercase() }.ifEmpty { "•" }
    }
    Box(
        modifier.size(Sizes.leading).clip(TileShape).background(color.copy(alpha = if (CcTheme.colors.isDark) 0.16f else 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials, style = MaterialTheme.typography.titleSmall.copy(fontFamily = dev.thecodepapaya.cardmaxxing.theme.DisplayFace, fontWeight = FontWeight.Bold), color = if (CcTheme.colors.isDark) color else color.darken())
    }
}

/**
 * The series slot of a monogram's name. `String.hashCode` is a poor spreader for short codes that differ in one or
 * two letters (bank senders like NWBANK, MRBANK and LSBANK all landed on one hue), so this mixes the name with FNV-1a
 * and a murmur finaliser before taking the slot. Case-insensitive, stable across runs and devices.
 */
internal fun monogramIndex(name: String, size: Int): Int {
    var h = 0x811C9DC5.toInt()
    for (ch in name.uppercase()) {
        h = (h xor ch.code) * 0x01000193
    }
    h = h xor (h ushr 16)
    h *= 0x85EBCA6B.toInt()
    h = h xor (h ushr 13)
    h *= 0xC2B2AE35.toInt()
    h = h xor (h ushr 16)
    return Integer.remainderUnsigned(h, size)
}

private fun Color.darken(): Color = Color(red * 0.8f, green * 0.8f, blue * 0.8f, alpha)

/** The series colour of a card: one seed (the instrument id) for its glyph, breakdown bar and lounge swatch. */
@Composable
@ReadOnlyComposable
fun cardColor(id: InstrumentId): Color = CcTheme.colors.series[Math.floorMod(Format.cardSeries(id), CcTheme.colors.series.size)]

/** The face of a card: [cardFace] by the same seed as [cardColor], so glyph, bar and swatch share one hue. */
@Composable
@ReadOnlyComposable
fun cardFace(id: InstrumentId): CardFace = CcTheme.colors.cardFaces[Math.floorMod(Format.cardSeries(id), CcTheme.colors.cardFaces.size)]

/**
 * A small card face (44x30dp) with the last four digits, coloured by the instrument id ([cardFace]) so a card has the
 * same colour on every screen. The face is a jewel tone lit from the top-left (the one gradient a card surface may
 * have, ui-design.md section 6) with a faint light-catching top edge, so it reads as a physical card on black.
 * [blank] draws the uncoloured outline used for a hidden card. The digits are part of the picture: they keep their
 * size at large font scales (the name beside them carries the number for people who need larger text). TalkBack
 * hears "ending 4 4 0 1".
 */
@Composable
fun CardGlyph(last4: String, id: InstrumentId, modifier: Modifier = Modifier, blank: Boolean = false) {
    val shape = RoundedCornerShape(Radii.sm)
    val digits = last4.ifEmpty { "••••" }
    val face = cardFace(id)
    val brush = remember(face) { Brush.linearGradient(listOf(face.light, face.deep), start = Offset.Zero, end = Offset.Infinite) }
    val surface = if (blank) {
        Modifier.background(MaterialTheme.colorScheme.surfaceContainer).border(Sizes.hairline, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), shape)
    } else {
        Modifier.background(brush).faceBands().border(Sizes.hairline, GlyphEdge, shape)
    }
    val density = LocalDensity.current
    Box(
        modifier
            .clearAndSetSemantics { if (last4.isNotEmpty()) contentDescription = "ending " + last4.toCharArray().joinToString(" ") }
            .size(width = Sizes.cardGlyph, height = 30.dp)
            .clip(shape)
            .then(surface),
        contentAlignment = Alignment.BottomEnd,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
            Text(
                digits,
                Modifier.padding(end = 5.dp, bottom = 4.dp),
                style = CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize, lineHeight = MaterialTheme.typography.labelSmall.fontSize, letterSpacing = 0.02.em),
                color = if (blank) MaterialTheme.colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

/** The light catch along a card face's edge. */
private val GlyphEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.04f)))
