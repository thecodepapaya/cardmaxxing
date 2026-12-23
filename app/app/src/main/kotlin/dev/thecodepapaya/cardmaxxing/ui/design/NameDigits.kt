package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints

/**
 * One line that names a card in text (ui-design.md "Card names"): the [name] part ellipsizes when the line is short
 * of room, the [digits] ("x7720") after it never do, so a long account name at font scale 1.3 reads "Meridian bank
 * ac… x7720", not "Meridian bank account x7…". The presenter supplies the two parts separately, so nothing is split
 * while drawing. [name] may be annotated (a category before the card, in its own colour). Empty [digits] draws
 * [name] alone.
 */
@Composable
fun NameWithDigits(
    name: AnnotatedString,
    digits: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    digitsColor: Color = color,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f, fill = false), style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (digits.isNotEmpty()) Text(digits, Modifier.padding(start = Spacing.xs), style = style, color = digitsColor, maxLines = 1, softWrap = false)
    }
}

/** [NameWithDigits] for a plain name. */
@Composable
fun NameWithDigits(
    name: String,
    digits: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) = NameWithDigits(AnnotatedString(name), digits, modifier, style, color, color)

/**
 * "[lead] · [name] [digits]" on one line while it fits (Spend's "Travel · Harbor Credit x7720"). When it does not
 * (font scale 1.3, long names) the [lead] keeps the first line and the card moves whole to a second line, so the name
 * gets the full width instead of shrinking to "Harb…"; only if even that line is too short does the name ellipsize,
 * and [digits] never do. [lead] in [leadColor], the card in [color].
 */
@Composable
fun LeadNameDigits(
    lead: String,
    name: String,
    digits: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    leadColor: Color = Color.Unspecified,
    color: Color = Color.Unspecified,
) {
    Layout(
        content = {
            Text(lead, style = style, color = leadColor)
            Text(LEAD_SEPARATOR, style = style, color = color, maxLines = 1, softWrap = false)
            Text(name, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(digits, style = style, color = color, maxLines = 1, softWrap = false)
        },
        modifier = modifier,
    ) { m, c ->
        val (leadM, sepM, nameM, digitsM) = m
        val max = if (c.hasBoundedWidth) c.maxWidth else Int.MAX_VALUE
        val hasCard = name.isNotEmpty() || digits.isNotEmpty()
        val gap = if (digits.isNotEmpty() && name.isNotEmpty()) Spacing.xs.roundToPx() else 0
        val loose = Constraints(maxWidth = max)
        val digitsP = if (digits.isNotEmpty()) digitsM.measure(loose) else null
        val digitsW = (digitsP?.width ?: 0) + gap
        val leadW = leadM.maxIntrinsicWidth(Int.MAX_VALUE)
        val sepW = if (hasCard) sepM.maxIntrinsicWidth(Int.MAX_VALUE) else 0
        val nameW = if (name.isNotEmpty()) nameM.maxIntrinsicWidth(Int.MAX_VALUE) else 0
        val oneLine = !hasCard || leadW + sepW + nameW + digitsW <= max
        if (oneLine) {
            val leadP = leadM.measure(Constraints(maxWidth = max))
            val sepP = if (hasCard) sepM.measure(loose) else null
            val nameP = if (name.isNotEmpty()) nameM.measure(Constraints(maxWidth = (max - leadP.width - (sepP?.width ?: 0) - digitsW).coerceAtLeast(0))) else null
            val h = maxOf(leadP.height, sepP?.height ?: 0, nameP?.height ?: 0, digitsP?.height ?: 0)
            val w = leadP.width + (sepP?.width ?: 0) + (nameP?.width ?: 0) + digitsW
            layout(minOf(w, max).coerceAtLeast(c.minWidth), h.coerceAtLeast(c.minHeight)) {
                var x = 0
                leadP.placeRelative(x, 0); x += leadP.width
                sepP?.let { it.placeRelative(x, 0); x += it.width }
                nameP?.let { it.placeRelative(x, 0); x += it.width + gap }
                digitsP?.placeRelative(x, 0)
            }
        } else {
            val leadP = leadM.measure(Constraints(maxWidth = max))
            val nameP = if (name.isNotEmpty()) nameM.measure(Constraints(maxWidth = (max - digitsW).coerceAtLeast(0))) else null
            val line2 = maxOf(nameP?.height ?: 0, digitsP?.height ?: 0)
            val w = maxOf(leadP.width, (nameP?.width ?: 0) + digitsW)
            layout(minOf(w, max).coerceAtLeast(c.minWidth), (leadP.height + line2).coerceAtLeast(c.minHeight)) {
                leadP.placeRelative(0, 0)
                var x = 0
                nameP?.let { it.placeRelative(x, leadP.height); x += it.width + gap }
                digitsP?.placeRelative(x, leadP.height)
            }
        }
    }
}

private const val LEAD_SEPARATOR = " · "
