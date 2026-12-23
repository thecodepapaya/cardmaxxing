package app.cccompare.android.ui.cards

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionCard
import app.cccompare.android.ui.common.SectionHeader
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.InstrumentId

@Composable
fun CardsRoute(onOpenCard: (InstrumentId) -> Unit) {
    val env = LocalUiEnv.current
    val vm: CardsViewModel = viewModel(factory = envFactory(env) { CardsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    CardsScreen(state, onOpenCard, onMap = vm::map, onArchive = { vm.setArchived(it, true) }, onRestore = { vm.setArchived(it, false) })
}

@Composable
fun CardsScreen(
    state: CardsUiState,
    onOpenCard: (InstrumentId) -> Unit = {},
    onMap: (InstrumentId, String?) -> Unit = { _, _ -> },
    onArchive: (InstrumentId) -> Unit = {},
    onRestore: (InstrumentId) -> Unit = {},
) {
    if (state.loading) return Loading()
    var mapping by remember { mutableStateOf<InstrumentRow?>(null) }

    LazyColumn(Modifier.fillMaxSize()) {
        if (state.newlyDetected.isNotEmpty()) {
            item { SectionHeader("New cards found in SMS") }
            items(state.newlyDetected, key = { "n" + it.id.value }) { row ->
                SectionCard {
                    Text(row.name, style = MaterialTheme.typography.titleMedium)
                    Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Pick which card this is so its benefits can be tracked.", style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { mapping = row }) { Text("Choose card") }
                        TextButton(onClick = { onArchive(row.id) }) { Text("Ignore") }
                    }
                }
            }
        }
        section("Credit cards", state.creditCards, onOpenCard)
        section("Debit cards", state.debitCards, onOpenCard)
        section("Bank accounts", state.bankAccounts, onOpenCard)
        if (state.newlyDetected.isEmpty() && state.creditCards.isEmpty() && state.debitCards.isEmpty() && state.bankAccounts.isEmpty()) {
            item { EmptyNote("No cards or accounts yet. They are discovered from bank SMS as messages arrive.") }
        }
        if (state.archived.isNotEmpty()) {
            item { SectionHeader("Hidden") }
            items(state.archived, key = { "a" + it.id.value }) { row ->
                ListItem(
                    headlineContent = { Text(row.name) },
                    supportingContent = { Text(row.subtitle) },
                    trailingContent = { TextButton(onClick = { onRestore(row.id) }) { Text("Restore") } },
                )
            }
        }
    }

    mapping?.let { row ->
        AlertDialog(
            onDismissRequest = { mapping = null },
            title = { Text("Which card is ${row.name}?") },
            text = {
                if (row.mappingOptions.isEmpty()) {
                    Text("The catalog has no matching products yet. It updates daily.")
                } else {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(row.mappingOptions, key = { it.productId }) { opt ->
                            ListItem(
                                headlineContent = { Text(opt.name) },
                                supportingContent = { Text(opt.detail) },
                                modifier = Modifier.clickable { onMap(row.id, opt.productId); mapping = null },
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { mapping = null }) { Text("Cancel") } },
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(title: String, rows: List<InstrumentRow>, onOpen: (InstrumentId) -> Unit) {
    if (rows.isEmpty()) return
    item { SectionHeader(title) }
    items(rows, key = { it.id.value }) { row ->
        ListItem(
            headlineContent = { Text(row.name) },
            supportingContent = { Text(row.subtitle) },
            trailingContent = row.headline?.let { h -> { Column(horizontalAlignment = Alignment.End) { Text(h, style = MaterialTheme.typography.bodyMedium) } } },
            modifier = Modifier.fillMaxWidth().clickable { onOpen(row.id) }.padding(horizontal = 4.dp),
        )
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun CardsPreview() {
    CcCompareTheme(dynamicColor = false) {
        CardsScreen(CardsPresenter.build(FakeData.catalog, FakeData.instruments, FakeData.balances, FakeData.NOW, FakeData.TODAY))
    }
}
