package dev.thecodepapaya.cardmaxxing.ui.benefits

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
 * "Find a lounge": every lounge the user's cards open, with a search, in a full-height sheet of its own so the Benefits
 * screen stays short. Compose it always; [visible] opens it.
 */
@Composable
internal fun LoungeFinderSheet(visible: Boolean, state: BenefitsUiState, onQuery: (String) -> Unit, onDismiss: () -> Unit) {
    CcBottomSheet(visible = visible, onDismiss = onDismiss) { LoungeFinderContent(state, onQuery) }
}

/** The inside of [LoungeFinderSheet]; also rendered on its own by screenshots. */
@Composable
internal fun LoungeFinderContent(state: BenefitsUiState, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    // A new search starts at the top; the position is otherwise kept, also across rotation.
    var listQuery by rememberSaveable { mutableStateOf(state.query) }
    LaunchedEffect(state.query) {
        if (state.query != listQuery) {
            listQuery = state.query
            list.scrollToItem(0)
        }
    }
    PickerSheetContent(
        title = "Find a lounge",
        modifier = modifier,
        holdHeight = true,
        listState = list,
        header = { SearchField(state.query, onQuery, "City, airport or station") },
    ) {
        if (state.loungeGroups.isEmpty()) {
            item(key = "none", contentType = "note") {
                Note("None of your cards open a lounge for \u201c${state.query.trim()}\u201d. Try another city or airport.", reflowItem())
            }
        }
        state.loungeGroups.forEach { group ->
            pickerGroupLabel(group.key, "${group.title} lounges")
            items(group.rows, key = { it.id }, contentType = { "lounge" }) { row ->
                LoungeListRow(row, reflowItem(), contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md))
            }
        }
        if (state.loungeGroups.isNotEmpty()) {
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
