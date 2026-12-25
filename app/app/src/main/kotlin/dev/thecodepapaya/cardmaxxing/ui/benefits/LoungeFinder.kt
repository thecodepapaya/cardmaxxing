package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.design.cardColor
import dev.thecodepapaya.cardmaxxing.ui.design.SelectChip
import dev.thecodepapaya.cardmaxxing.ui.design.RemovableChip
import dev.thecodepapaya.cardmaxxing.ui.design.isTight
import androidx.compose.foundation.layout.FlowRow
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem

/**
 * "Find a lounge": every lounge the user's cards open, with a search and a chip per kind, in a full-height sheet of its
 * own so the screens stay short. Compose it always; [visible] opens it. Opened from a card it starts with [card]'s lounges.
 */
@Composable
internal fun LoungeFinderSheet(visible: Boolean, lounges: List<LoungeRow>, onDismiss: () -> Unit, card: InstrumentId? = null) {
    CcBottomSheet(visible = visible, onDismiss = onDismiss) { LoungeFinderContent(lounges, card = card) }
}

/** The inside of [LoungeFinderSheet]; also rendered on its own by screenshots. */
@Composable
internal fun LoungeFinderContent(
    lounges: List<LoungeRow>,
    modifier: Modifier = Modifier,
    card: InstrumentId? = null,
    /** What it starts with (screenshots). */
    initialQuery: String = "",
    initialChip: LoungeChip? = null,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var chip by rememberSaveable { mutableStateOf(initialChip) }
    var onlyCard by rememberSaveable { mutableStateOf(card?.value) }
    val list = rememberLazyListState()
    // A new search or chip starts at the top; the position is otherwise kept, also across rotation.
    val asked = "$query|$chip|$onlyCard"
    var shown by rememberSaveable { mutableStateOf(asked) }
    LaunchedEffect(asked) {
        if (asked != shown) {
            shown = asked
            list.scrollToItem(0)
        }
    }
    val view = remember(lounges, query, chip, onlyCard) { LoungeFinder.view(lounges, query, chip, onlyCard?.let(::InstrumentId)) }
    val named = remember(lounges, onlyCard) { lounges.firstNotNullOfOrNull { l -> l.access.firstOrNull { it.instrumentId.value == onlyCard } } }
    // They wrap: a kind of lounge the user cannot see is one they do not know can be chosen.
    val chips: (@Composable () -> Unit)? = if (named == null && view.chips.isEmpty()) null else {
        {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                named?.let { a ->
                    RemovableChip("\u00B7\u00B7${a.last4}", "Only ${a.cardName}", onRemove = { onlyCard = null }) {
                        Box(Modifier.size(width = 14.dp, height = 10.dp).clip(RoundedCornerShape(2.dp)).background(cardColor(a.instrumentId)))
                    }
                }
                if (view.chips.isNotEmpty()) {
                    SelectChip("All", view.chip == null, { chip = null })
                    view.chips.forEach { c -> SelectChip(c.label, view.chip == c, { chip = c }) }
                }
            }
        }
    }
    val tight = isTight()
    PickerSheetContent(
        title = "Find a lounge",
        modifier = modifier,
        holdHeight = true,
        listState = list,
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                SearchField(query, { query = it }, "City or airport")
                if (!tight) chips?.invoke()
            }
        },
    ) {
        // With large text or a short window the chips scroll with the list, which would otherwise have no room.
        if (tight && chips != null) item(key = "chips", contentType = "chips") { Box(reflowItem().padding(horizontal = Spacing.sm)) { chips() } }
        if (view.cities.isEmpty()) item(key = "none", contentType = "note") { Note(view.nothing, reflowItem()) }
        view.cities.forEach { city ->
            pickerGroupLabel("city-${city.name}", city.name)
            items(city.rows, key = { it.id }, contentType = { "lounge" }) { row ->
                LoungeListRow(row, reflowItem(), contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md))
            }
        }
        if (view.cities.isNotEmpty()) {
            item(key = "note", contentType = "note") {
                Note("Lounges change which cards they take. Check with your bank before you travel.", reflowItem())
            }
        }
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = Spacing.sm, vertical = Spacing.md), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
}
