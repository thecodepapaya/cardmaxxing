package app.cccompare.android.ui.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.LocalReduceMotion
import app.cccompare.android.theme.Motion

/**
 * A plain count ("1,240") whose digits roll when it changes, like [AnimatedMoneyText] but without the rupee
 * anatomy. For live counters such as messages read during inbox import. Tabular figures, never wraps; snaps when
 * motion is reduced. [spoken] overrides what TalkBack reads (defaults to the text).
 */
@Composable
fun AnimatedCount(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.hero,
    color: Color = Color.Unspecified,
    spoken: String = text,
) {
    val c = if (color != Color.Unspecified) color else LocalContentColor.current
    if (LocalReduceMotion.current) {
        Text(text, modifier.clearAndSetSemantics { contentDescription = spoken }, style = style, color = c, maxLines = 1, softWrap = false)
        return
    }
    Row(modifier.clearAndSetSemantics { contentDescription = spoken }) {
        // Keyed from the right so units stay units when the number grows a digit.
        val n = text.length
        for (i in 0 until n) {
            key(n - i) {
                AnimatedContent(
                    targetState = text[i],
                    transitionSpec = {
                        val up = countDigit(targetState) >= countDigit(initialState)
                        (slideInVertically(Motion.enter(Motion.EMPHASIS)) { if (up) it else -it } + fadeIn(Motion.enter(Motion.MEDIUM)))
                            .togetherWith(slideOutVertically(Motion.exit(Motion.MEDIUM)) { if (up) -it else it } + fadeOut(Motion.exit()))
                            .using(SizeTransform(clip = true))
                    },
                    label = "countDigit",
                ) { ch -> Text(ch.toString(), style = style, color = c, maxLines = 1, softWrap = false) }
            }
        }
    }
}

private fun countDigit(c: Char): Int = if (c.isDigit()) c.digitToInt() else -1
