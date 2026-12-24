package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion

/**
 * The app's one animated count (ui-design.md 7, "Count"): a figure that is not money ("2" visits left, "1,240"
 * messages read), the counterpart of [AnimatedMoneyText]. The presenter formats [text]; pass an Int as
 * `n.toString()`. When the number changes it counts from the old value to the new one, and it counts up from zero
 * when it first appears during the screen's entrance. Drawn in the draw phase over one layout of the final text;
 * tabular, never wraps; snaps when motion is reduced. Text that is not a plain number is shown as is.
 * [spoken] overrides what TalkBack reads (defaults to the text).
 */
@Composable
fun AnimatedCount(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.large,
    color: Color = Color.Unspecified,
    spoken: String = text,
) {
    val c = if (color.isSpecified) color else LocalContentColor.current
    val value = remember(text) { if (Plain.matches(text)) text.replace(",", "").toLongOrNull() else null }
    if (LocalReduceMotion.current || value == null) {
        Text(text, modifier.clearAndSetSemantics { contentDescription = spoken }.shrinkToFitWidth(), style = style, color = c, maxLines = 1, softWrap = false)
        return
    }
    val grouped = text.contains(',')
    CountingText(
        target = value,
        finalText = AnnotatedString(text),
        format = { v -> AnnotatedString(if (grouped) Format.indianGrouping(v) else v.toString()) },
        style = style,
        color = c,
        countUp = true,
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
    )
}

private val Plain = Regex("""^\d[\d,]*$""")
