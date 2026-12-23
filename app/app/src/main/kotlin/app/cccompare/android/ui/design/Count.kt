package app.cccompare.android.ui.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.TextStyle
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.LocalReduceMotion
import app.cccompare.android.theme.Motion

/**
 * A whole-number count that rolls when it changes (ui-design.md motion: "number change"), the counterpart of
 * [AnimatedMoneyText] for figures that are not money: lounge visits left, items to review. Tabular, never wraps.
 * Counting up rolls upwards, counting down rolls downwards. Snaps when motion is reduced.
 */
@Composable
fun AnimatedCount(
    value: Int,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.large,
    color: Color = Color.Unspecified,
) {
    val c = if (color.isSpecified) color else LocalContentColor.current
    if (LocalReduceMotion.current) {
        Text(value.toString(), modifier, style = style, color = c, maxLines = 1, softWrap = false)
        return
    }
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        transitionSpec = {
            val up = targetState >= initialState
            (slideInVertically(Motion.enter(Motion.EMPHASIS)) { if (up) it else -it } + fadeIn(Motion.enter(Motion.MEDIUM)))
                .togetherWith(slideOutVertically(Motion.exit(Motion.MEDIUM)) { if (up) -it else it } + fadeOut(Motion.exit()))
                .using(SizeTransform(clip = true))
        },
        label = "count",
    ) { n ->
        Text(n.toString(), style = style, color = c, maxLines = 1, softWrap = false)
    }
}
