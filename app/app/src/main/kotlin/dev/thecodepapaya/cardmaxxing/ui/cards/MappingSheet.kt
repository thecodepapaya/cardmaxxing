package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ChoiceRow
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind

/** Show a search field once the list is longer than this; short lists read faster without one. */
private const val SEARCH_THRESHOLD = 6

/**
 * Choose the catalog product of a card found in SMS. A choice is confirmed with the button, never on first tap, so a
 * mis-tap in a long list costs nothing. "Not my card" hides it instead.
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
        MappingSheetContent(row, catalogReady, onConfirm, onHide)
    }
}

/**
 * The inside of [MappingSheet], a [PickerSheetContent]; also rendered on its own by previews and screenshots. While
 * the search field has focus or text the sheet holds its full height, so it does not shrink and grow under the
 * user's fingers as results narrow.
 */
@Composable
fun MappingSheetContent(
    row: InstrumentRow,
    catalogReady: Boolean,
    onConfirm: (productId: String) -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
    initialSelection: String? = null,
    initialQuery: String = "",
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

    PickerSheetContent(
        title = "Which card is this?",
        modifier = modifier,
        supporting = buildString {
            append("${row.title} ending ${row.last4}")
            row.foundOn?.let { append(", first seen in SMS on $it") }
            append(". Its product decides which benefits are counted.")
        },
        holdHeight = searchable && (searchFocused || query.isNotEmpty()),
        header = if (!searchable) null else {
            {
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
                    onClick = { selected?.let(onConfirm) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = selected != null,
                )
            }
            TextAction("Not my card, hide it", onHide, tone = Tone.Neutral)
        },
    ) {
        when {
            !catalogReady -> item(key = "no-catalog", contentType = "notice") {
                Notice("The card catalog hasn't downloaded yet. It arrives with the next sync, usually within a day; this card will wait here until then.")
            }
            options.isEmpty() -> item(key = "no-options", contentType = "notice") {
                Notice("The catalog has no $kindWord cards to choose from yet. It is updated daily.")
            }
            filtered.isEmpty() -> item(key = "no-match", contentType = "notice") {
                Notice("No $kindWord card matches “${query.trim()}”. Try the bank or card name.")
            }
        }
        if (sameIssuer.isNotEmpty()) {
            pickerGroupLabel("same", row.issuer?.let { "From $it" } ?: "Suggested")
            items(sameIssuer, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, Modifier.animateItem(), supporting = o.shortDetail)
            }
        }
        if (others.isNotEmpty()) {
            pickerGroupLabel("others", if (sameIssuer.isEmpty()) "${kindWord.replaceFirstChar { it.uppercase() }} cards" else "Other $kindWord cards")
            items(others, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, Modifier.animateItem(), supporting = o.detail)
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.md).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        IconTile(CcIcons.Info)
        Column(Modifier.weight(1f).padding(top = Spacing.xxs)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
