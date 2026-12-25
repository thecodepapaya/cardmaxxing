package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.EntranceState
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.LocalEntrance
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.entrance
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.popIn

/**
 * The end of adding or identifying a card: the card itself, large, then what it gives, one line after another. It never
 * says why benefits are missing and never asks for anything. Shared by
 * [AddCardSheetContent] and [MappingSheetContent], so both flows pay off the same way. It waits for "Done": the list is
 * there to be read. Runs its own entrance burst (the sheet's ended when it opened); with motion reduced everything is
 * simply there.
 */
@Composable
internal fun CardReveal(
    last4: String,
    id: InstrumentId,
    name: String,
    perks: List<CardPerk>,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** The card is not listed, or listed by name only: with no benefits to show, one more line says what still works. */
    tracked: Boolean = false,
) {
    val reduce = LocalReduceMotion.current
    val burst = remember(reduce) { EntranceState(enabled = !reduce) }
    val arrive = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { arrive.animateTo(1f, Motion.bouncy()) }
    CompositionLocalProvider(LocalEntrance provides burst) {
        Column(modifier.fillMaxWidth()) {
            Column(
                Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.xl).padding(top = Spacing.xl, bottom = Spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The card leads (springs up from 70% at once), the check follows it in (popIn waits 120ms). The check
                // sits off the bottom-left corner, the one corner of a card face with nothing on it.
                Box(
                    Modifier.graphicsLayer {
                        val p = arrive.value
                        scaleX = 0.7f + 0.3f * p
                        scaleY = 0.7f + 0.3f * p
                        alpha = (p * 2f).coerceIn(0f, 1f)
                    },
                ) {
                    CardFace(last4, id, width = REVEAL_FACE, sheen = true)
                    Box(
                        Modifier.align(Alignment.BottomStart).offset(x = -Spacing.md, y = Spacing.md).popIn().size(32.dp).background(Tone.Positive.colors().container, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(CcIcons.Check, contentDescription = null, Modifier.size(16.dp), tint = Tone.Positive.colors().content) }
                }
                Spacer(Modifier.height(Spacing.xl + Spacing.xs))
                Text(
                    name,
                    Modifier.entrance().semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (perks.isEmpty()) {
                    Spacer(Modifier.height(Spacing.sm))
                    Text(
                        if (tracked) Format.NO_CARD_BENEFITS + "\nIts spending and bills are tracked." else Format.NO_CARD_BENEFITS,
                        Modifier.entrance(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Spacer(Modifier.height(Spacing.xl))
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                        perks.take(MAX_PERKS).forEachIndexed { i, perk -> PerkLine(perk, Modifier.dealt(i)) }
                        val more = perks.size - MAX_PERKS
                        if (more > 0) {
                            Text(
                                "And $more more in Benefits",
                                Modifier.dealt(MAX_PERKS).padding(start = PERK_TEXT_INSET),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            PrimaryButton("Done", onClick = onDone, modifier = Modifier.entrance().fillMaxWidth().padding(horizontal = Spacing.xl).padding(top = Spacing.sm, bottom = Spacing.lg))
        }
    }
}

/**
 * One line after another, each rising in once the card has landed: slower than [entrance], which has every line there
 * before the sheet has finished changing. In place at once with motion reduced.
 */
@Composable
private fun Modifier.dealt(index: Int): Modifier {
    val reduce = LocalReduceMotion.current
    val p = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, Motion.enter(Motion.ENTER, delay = Motion.LONG + index * Motion.STAGGER * 3)) }
    return graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * Motion.ENTER_RISE_DP.dp.toPx()
    }
}

/** One benefit as the bank states it: its glyph, what it is, and what it takes. */
@Composable
private fun PerkLine(perk: CardPerk, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        IconTile(perk.type.icon())
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(perk.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            perk.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
    }
}

private val REVEAL_FACE = 200.dp

/** Past the 40dp tile and its gap. */
private val PERK_TEXT_INSET = 40.dp + Spacing.md

/** Benefits listed before "And 3 more"; more than this is a list to scroll, not a moment. */
private const val MAX_PERKS = 5
