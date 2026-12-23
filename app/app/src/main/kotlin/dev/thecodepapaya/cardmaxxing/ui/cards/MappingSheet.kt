package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.graphicsLayer
import dev.thecodepapaya.cardmaxxing.theme.Motion
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ChoiceRow
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.EntranceState
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.LocalEntrance
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.entrance
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.popIn
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import kotlinx.coroutines.delay

/** Show a search field once the list is longer than this; short lists read faster without one. */
private const val SEARCH_THRESHOLD = 6

/**
 * Search results as the user types: rows that stop matching leave in 90ms while the survivors wait 80ms, then slide up past where they were
 * (no text ghosting over text); new matches fade in once the list has mostly settled.
 */
private val ResultOut = tween<Float>(90, easing = Motion.EmphasizedAccelerate)
private val ResultIn = tween<Float>(220, delayMillis = 140, easing = Motion.EmphasizedDecelerate)
private val ResultMove = tween<IntOffset>(320, delayMillis = 80, easing = Motion.Standard)

/** How long the "set up" confirmation stays before the sheet closes on its own. */
private const val SUCCESS_HOLD_MS = 1600L

/**
 * Choose the catalog product of a card found in SMS. A choice is confirmed with the button, never on first tap, so a
 * mis-tap in a long list costs nothing; the sheet then turns into a short confirmation and slides away by itself.
 * "Not my card" hides it instead. [onConfirm] and [onHide] record the outcome; the caller applies it in [onDismiss]
 * (which every way of closing ends in), so the card moves into its section after the sheet has gone, in view.
 */
@Composable
fun MappingSheet(
    row: InstrumentRow,
    catalogReady: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (productId: String) -> Unit,
    onHide: () -> Unit,
) {
    CcBottomSheet(onDismiss) {
        MappingSheetContent(row, catalogReady, onConfirm, onHide, onDone = onDismiss)
    }
}

/**
 * The inside of [MappingSheet]: a [PickerSheetContent] that cross-fades into a confirmation once a product is chosen.
 * Also rendered on its own by previews and screenshots ([initialSelection], [initialQuery], [initialDone]). While the
 * search field has focus or text the sheet holds its full height, so it does not shrink and grow under the user's
 * fingers as results narrow.
 */
@Composable
fun MappingSheetContent(
    row: InstrumentRow,
    catalogReady: Boolean,
    onConfirm: (productId: String) -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    initialSelection: String? = null,
    initialQuery: String = "",
    initialDone: String? = null,
) {
    var done by rememberSaveable(row.id.value) { mutableStateOf(initialDone) }
    val haptics = rememberHaptics()
    val sheetClose = LocalSheetClose.current
    val finish by rememberUpdatedState { sheetClose?.invoke() ?: onDone() }

    ContentSwap(targetState = done, modifier, label = "mapping") { chosen ->
        if (chosen == null) {
            MappingPicker(
                row,
                catalogReady,
                initialSelection,
                initialQuery,
                onUse = { productId ->
                    haptics.confirm()
                    onConfirm(productId)
                    done = productId
                },
                onHide = {
                    haptics.confirm()
                    onHide()
                    finish()
                },
            )
        } else {
            MappingDone(row, row.mappingOptions.firstOrNull { it.productId == chosen }?.name ?: row.title, onDone = { finish() })
        }
    }
}

@Composable
private fun MappingPicker(
    row: InstrumentRow,
    catalogReady: Boolean,
    initialSelection: String?,
    initialQuery: String,
    onUse: (String) -> Unit,
    onHide: () -> Unit,
) {
    var selected by rememberSaveable(row.id.value) { mutableStateOf(initialSelection) }
    var query by rememberSaveable(row.id.value) { mutableStateOf(initialQuery) }
    var searchFocused by remember { mutableStateOf(false) }
    val options = row.mappingOptions
    val filtered by remember(options) {
        derivedStateOf {
            val q = query.trim()
            if (q.isEmpty()) options else options.filter { it.name.contains(q, ignoreCase = true) || it.detail.contains(q, ignoreCase = true) }
        }
    }
    val sameIssuer = remember(filtered) { filtered.filter { it.sameIssuer } }
    val others = remember(filtered) { filtered.filterNot { it.sameIssuer } }
    val kindWord = if (row.kind == InstrumentKind.DEBIT_CARD) "debit" else "credit"
    val searchable = catalogReady && options.size > SEARCH_THRESHOLD
    val selectedName = remember(selected, options) { options.firstOrNull { it.productId == selected }?.name }

    PickerSheetContent(
        title = "Which card is this?",
        supporting = "Its product decides which benefits and lounge visits are counted.",
        holdHeight = searchable && (searchFocused || query.isNotEmpty()),
        header = {
            Spacer(Modifier.height(Spacing.xs))
            DetectedCard(row, selectedName)
            if (searchable) {
                Spacer(Modifier.height(Spacing.sm))
                SearchField(
                    query,
                    { query = it },
                    placeholder = "Search $kindWord cards",
                    modifier = Modifier.onFocusChanged { searchFocused = it.hasFocus },
                )
            }
        },
        actions = {
            if (catalogReady && options.isNotEmpty()) {
                PrimaryButton(
                    "Use this card",
                    onClick = { selected?.let(onUse) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = selected != null,
                )
            }
            TextAction("Not my card, hide it", onHide, tone = Tone.Neutral)
        },
    ) {
        when {
            !catalogReady -> item(key = "no-catalog", contentType = "notice") {
                Notice(
                    "The card catalog hasn't downloaded yet. It arrives with the next sync, usually within a day; this card will wait here until then.",
                    Modifier.animateItem(fadeInSpec = ResultIn, placementSpec = ResultMove, fadeOutSpec = ResultOut),
                )
            }
            options.isEmpty() -> item(key = "no-options", contentType = "notice") {
                Notice("The catalog has no $kindWord cards to choose from yet. It is updated daily.", Modifier.animateItem(fadeInSpec = ResultIn, placementSpec = ResultMove, fadeOutSpec = ResultOut))
            }
            filtered.isEmpty() -> item(key = "no-match", contentType = "notice") {
                Notice("No $kindWord card matches “${query.trim()}”. Try the bank or card name.", Modifier.animateItem(fadeInSpec = ResultIn, placementSpec = ResultMove, fadeOutSpec = ResultOut))
            }
        }
        if (sameIssuer.isNotEmpty()) {
            pickerGroupLabel("same", row.issuer?.let { "From $it" } ?: "Suggested")
            items(sameIssuer, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, Modifier.animateItem(fadeInSpec = ResultIn, placementSpec = ResultMove, fadeOutSpec = ResultOut), supporting = o.shortDetail)
            }
        }
        if (others.isNotEmpty()) {
            pickerGroupLabel("others", if (sameIssuer.isEmpty()) "${kindWord.replaceFirstChar { it.uppercase() }} cards" else "Other $kindWord cards")
            items(others, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, Modifier.animateItem(fadeInSpec = ResultIn, placementSpec = ResultMove, fadeOutSpec = ResultOut), supporting = o.detail)
            }
        }
    }
}

/**
 * The card being identified, as an object: its face and its name. Once a product is picked the name cross-fades to
 * that product, so the choice reads as "this card is a Pulse UPI" before it is confirmed.
 */
@Composable
private fun DetectedCard(row: InstrumentRow, selectedName: String?) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        CardFace(row.last4, row.id, width = 64.dp)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            ContentSwap(targetState = selectedName ?: row.title, label = "detectedName") { name ->
                Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            row.foundCaption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
    }
}

/**
 * The confirmation after "Use this card": the card face pops in with a check, the product name, where to find it.
 * Runs its own entrance burst (the sheet's ended when it opened), then closes the sheet after [SUCCESS_HOLD_MS].
 */
@Composable
private fun MappingDone(row: InstrumentRow, productName: String, onDone: () -> Unit) {
    val reduce = LocalReduceMotion.current
    val burst = remember(reduce) { EntranceState(enabled = !reduce) }
    val done by rememberUpdatedState(onDone)
    if (!reduce) LaunchedEffect(Unit) {
        delay(SUCCESS_HOLD_MS)
        done()
    }
    val arrive = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { arrive.animateTo(1f, Motion.bouncy()) }
    val where = if (row.kind == InstrumentKind.DEBIT_CARD) "Debit cards" else "Credit cards"
    CompositionLocalProvider(LocalEntrance provides burst) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = Spacing.xl)
                .padding(top = Spacing.xl, bottom = Spacing.lg)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // The card leads (springs up from 70% at once), the check follows it in (popIn waits 120ms).
            Box(Modifier.graphicsLayer {
                val p = arrive.value
                scaleX = 0.7f + 0.3f * p
                scaleY = 0.7f + 0.3f * p
                alpha = (p * 2f).coerceIn(0f, 1f)
            }) {
                CardFace(row.last4, row.id, width = 136.dp, sheen = true)
                IconTile(CcIcons.Check, Modifier.align(Alignment.TopEnd).offset(x = Spacing.md, y = -Spacing.md).popIn(), tone = Tone.Positive, size = 36.dp)
            }
            Spacer(Modifier.height(Spacing.xl + Spacing.xs))
            Text(
                productName,
                Modifier.entrance().semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.sm))
            Text(
                "All set. Its benefits and lounge visits now count, and you'll find it under $where.",
                Modifier.entrance(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.xl))
            PrimaryButton("Done", onClick = onDone, modifier = Modifier.entrance().fillMaxWidth())
        }
    }
}

@Composable
private fun Notice(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.md).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        IconTile(CcIcons.Info)
        Column(Modifier.weight(1f).padding(top = Spacing.xxs)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
