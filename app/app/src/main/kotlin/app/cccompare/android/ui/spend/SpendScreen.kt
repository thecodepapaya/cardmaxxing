package app.cccompare.android.ui.spend

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.ui.common.BarRow
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionCard
import app.cccompare.android.ui.common.SectionHeader
import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.Rail

@Composable
fun SpendRoute() {
    val env = LocalUiEnv.current
    val vm: SpendViewModel = viewModel(factory = envFactory(env) { SpendViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    SpendScreen(state, vm::setPeriod, vm::setInstrument, vm::setRail)
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
fun SpendScreen(
    state: SpendUiState,
    onPeriod: (SpendPeriod) -> Unit = {},
    onInstrument: (InstrumentId?) -> Unit = {},
    onRail: (Rail?) -> Unit = {},
) {
    if (state.loading) return Loading()
    val f = state.filters
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(vertical = 8.dp)) {
                ChipRow { SpendPeriod.entries.forEach { p -> FilterChip(selected = f.period == p, onClick = { onPeriod(p) }, label = { Text(p.label) }) } }
                ChipRow {
                    FilterChip(selected = f.instrumentId == null, onClick = { onInstrument(null) }, label = { Text("All cards") })
                    state.instrumentChoices.forEach { (id, name) ->
                        FilterChip(selected = f.instrumentId == id, onClick = { onInstrument(id) }, label = { Text(name) })
                    }
                }
                ChipRow {
                    FilterChip(selected = f.rail == null, onClick = { onRail(null) }, label = { Text("All rails") })
                    listOf(Rail.CARD, Rail.UPI, Rail.BANK_TRANSFER, Rail.ATM, Rail.OTHER).forEach { r ->
                        FilterChip(selected = f.rail == r, onClick = { onRail(r) }, label = { Text(Format.rail(r)) })
                    }
                }
            }
        }
        item {
            SectionCard {
                Text(state.window, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(state.total, style = MaterialTheme.typography.headlineMedium)
                Text(if (state.count == 1) "1 transaction, after refunds" else "${state.count} transactions, after refunds", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.byCard.isNotEmpty() && f.instrumentId == null) {
            item { SectionHeader("By card or account") }
            item { SectionCard { state.byCard.forEach { BarRow(it.label, it.amount, it.fraction) } } }
        }
        if (state.byRail.isNotEmpty() && f.rail == null) {
            item { SectionHeader("By rail") }
            item { SectionCard { state.byRail.forEach { BarRow(it.label, it.amount, it.fraction) } } }
        }
        if (state.byCategory.isNotEmpty()) {
            item { SectionHeader("By category") }
            item { SectionCard { state.byCategory.forEach { BarRow(it.label, it.amount, it.fraction) } } }
        }
        item { SectionHeader("Transactions") }
        if (state.transactions.isEmpty()) item { EmptyNote("No spend in this period.") }
        items(state.transactions) { t ->
            ListItem(
                headlineContent = { Text(t.title) },
                supportingContent = { Text(t.subtitle) },
                trailingContent = { Text(t.amount, color = if (t.refund) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface) },
            )
        }
    }
}

@Preview(showBackground = true, heightDp = 1200)
@Composable
private fun SpendPreview() {
    CcCompareTheme(dynamicColor = false) {
        SpendScreen(SpendPresenter.build(FakeData.catalog, FakeData.instruments, FakeData.events, SpendFilters(), FakeData.TODAY))
    }
}

@Preview(showBackground = true)
@Composable
private fun SpendUpiPreview() {
    CcCompareTheme(dynamicColor = false) {
        SpendScreen(SpendPresenter.build(FakeData.catalog, FakeData.instruments, FakeData.events, SpendFilters(rail = Rail.UPI), FakeData.TODAY))
    }
}
