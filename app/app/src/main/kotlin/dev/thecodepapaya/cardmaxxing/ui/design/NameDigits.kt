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
