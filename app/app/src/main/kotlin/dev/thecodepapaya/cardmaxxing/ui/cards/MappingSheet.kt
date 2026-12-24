package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ChoiceRow
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem

/** Show a search field once the list is longer than this; short lists read faster without one. */
private const val SEARCH_THRESHOLD = 6

/**
 * "Which card is this?" for a card found in SMS, or one whose earlier choice was wrong. A choice is confirmed with the button, never on first tap, so a
 * mis-tap in a long list costs nothing; the sheet then shows the card and what it gives ([CardReveal]).
 * "Not my card" hides it instead. [onConfirm] and [onHide] record the outcome; the caller applies it in [onDismiss]
 * (which every way of closing ends in), so the card moves into its section after the sheet has gone, in view.
 * Compose it always: it is open while [row] is not null.
 */
@Composable
fun MappingSheet(
    row: InstrumentRow?,
    catalogReady: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (productId: String) -> Unit,
    onHide: () -> Unit,
    /** What each card in the catalog gives, for the end of the sheet. */
    perks: CardPerks? = null,
) {
    CcBottomSheet(item = row, onDismiss = onDismiss) { shown ->
        MappingSheetContent(shown, catalogReady, onConfirm, onHide, onDone = onDismiss, initialSelection = shown.productId, perks = perks)
    }
}

/**
 * The inside of [MappingSheet]: a [PickerSheetContent] that cross-fades into [CardReveal] once a product is chosen.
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
    perks: CardPerks? = null,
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
            CardReveal(
                row.last4,
                row.id,
                row.mappingOptions.firstOrNull { it.productId == chosen }?.name ?: row.title,
                remember(perks, chosen) { perks?.of(chosen).orEmpty() },
                onDone = { finish() },
            )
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
    val list = rememberLazyListState()
    // A new search starts at the top; the position is otherwise kept, also across rotation.
    var listQuery by rememberSaveable(row.id.value) { mutableStateOf(initialQuery) }
    LaunchedEffect(query) {
        if (query != listQuery) {
            listQuery = query
            list.scrollToItem(0)
        }
    }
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
        supporting = "Pick the name printed on your card.",
        holdHeight = searchable && (searchFocused || query.isNotEmpty()),
        listState = list,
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
                    "This is my card",
                    onClick = { selected?.let(onUse) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = selected != null && selected != row.productId,
                )
            }
            TextAction("Not my card, hide it", onHide, tone = Tone.Neutral)
        },
    ) {
        when {
            !catalogReady -> item(key = "no-catalog", contentType = "notice") {
                Notice(
                    "Connect to the internet to see your cards' benefits.",
                    reflowItem(),
                )
            }
            options.isEmpty() -> item(key = "no-options", contentType = "notice") {
                Notice("We don't have any $kindWord cards to pick from yet.", reflowItem())
            }
            filtered.isEmpty() -> item(key = "no-match", contentType = "notice") {
                Notice("We couldn't find “${query.trim()}”. Try the bank's name, or fewer letters.", reflowItem())
            }
        }
        if (sameIssuer.isNotEmpty()) {
            pickerGroupLabel("same", row.issuer?.let { "From $it" } ?: "Suggested")
            items(sameIssuer, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, reflowItem(), supporting = o.shortDetail)
            }
        }
        if (others.isNotEmpty()) {
            pickerGroupLabel("others", if (sameIssuer.isEmpty()) "${kindWord.replaceFirstChar { it.uppercase() }} cards" else "Cards from other banks")
            items(others, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, reflowItem(), supporting = o.detail)
            }
        }
        if (catalogReady && options.isNotEmpty()) {
            item(key = "not-listed", contentType = "note") {
                Text(
                    "Can't find your card? Close this for now. Its spending and bills are tracked either way.",
                    reflowItem().padding(horizontal = Spacing.sm, vertical = Spacing.md),
                    style = MaterialTheme.typography.bodySmall,
                    color = CcTheme.colors.inkFaint,
                )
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
