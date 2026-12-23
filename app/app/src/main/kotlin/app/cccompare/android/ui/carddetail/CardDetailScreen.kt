package app.cccompare.android.ui.carddetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.ui.common.BalanceItem
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.GateProgress
import app.cccompare.android.ui.common.LabelValue
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionCard
import app.cccompare.android.ui.common.SectionHeader
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.InstrumentId

@Composable
fun CardDetailRoute(instrumentId: InstrumentId, onMapCard: () -> Unit) {
    val env = LocalUiEnv.current
    val vm: CardDetailViewModel = viewModel(key = "card-" + instrumentId.value, factory = envFactory(env) { CardDetailViewModel(it, instrumentId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.messageShown() }
    }
    Box(Modifier.fillMaxSize()) {
        CardDetailScreen(state, onLogUse = vm::logUse, onMapCard = onMapCard)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
fun BenefitCard(row: BenefitRow, onLogUse: ((BenefitType) -> Unit)?) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            AssistChip(onClick = {}, enabled = false, label = { Text(row.statusLabel) })
        }
        Text(row.explanation, style = MaterialTheme.typography.bodyMedium)
        row.usage?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
        row.gate?.let { GateProgress(it) }
        row.earn?.let { e ->
            Text(e, style = MaterialTheme.typography.labelMedium)
            row.earnFraction?.let { f -> LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth()) }
        }
        row.period?.let { Text("Period $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (row.canLogUse && onLogUse != null) {
            FilledTonalButton(onClick = { onLogUse(row.type) }) { Text("Log a visit") }
        }
    }
}

@Composable
fun CardDetailScreen(state: CardDetailUiState, onLogUse: (BenefitType) -> Unit = {}, onMapCard: () -> Unit = {}) {
    if (state.loading) return Loading()
    if (state.notFound) return EmptyNote("This card or account no longer exists.")
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(state.name, style = MaterialTheme.typography.headlineSmall)
                Text(listOfNotNull(state.productName, state.subtitle).joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.needsMapping) FilledTonalButton(onClick = onMapCard, modifier = Modifier.padding(top = 8.dp)) { Text("Choose which card this is") }
            }
        }
        state.cycle?.let { c ->
            item { SectionHeader("This statement cycle · ${c.window}") }
            item {
                SectionCard {
                    LabelValue("Spent this cycle", c.spendThisCycle)
                    LabelValue("Unbilled", c.unbilled)
                    LabelValue("Predicted statement on ${c.predictedStatementDate}", "≈ " + c.predictedStatement, emphasise = true)
                    c.caveat?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    c.dueDate?.let { d -> LabelValue("Due date", "$d · ${c.dueWhen}") }
                    c.dueAmount?.let { LabelValue("Amount due", it) }
                    c.minimumDue?.let { LabelValue("Minimum due", it) }
                }
            }
        }
        state.cycleMissingHint?.let { item { SectionHeader("Statement cycle") }; item { EmptyNote(it) } }
        state.monthSpend?.let { m -> item { SectionHeader("This month") }; item { SectionCard { LabelValue("Spent", m, emphasise = true) } } }

        if (state.balances.isNotEmpty()) {
            item { SectionHeader("Balance") }
            item { SectionCard { state.balances.forEach { BalanceItem(it, showInstrument = false) } } }
        }

        item { SectionHeader("Benefits") }
        if (state.benefits.isEmpty()) {
            item { EmptyNote(if (state.needsMapping) "Choose the card product to see its benefits." else "No benefits in the catalog for this card.") }
        }
        items(state.benefits, key = { it.ruleId }) { BenefitCard(it, onLogUse) }

        item { SectionHeader("Recent") }
        if (state.recent.isEmpty()) item { EmptyNote("No transactions yet.") }
        items(state.recent) { t ->
            ListItem(
                headlineContent = { Text(t.title) },
                supportingContent = { Text(t.subtitle) },
                trailingContent = {
                    Text((if (t.credit) "+" else "") + t.amount,
                        color = if (t.credit) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface)
                },
            )
        }
    }
}

@Preview(showBackground = true, heightDp = 1400)
@Composable
private fun CardDetailPreview() {
    CcCompareTheme(dynamicColor = false) {
        CardDetailScreen(
            CardDetailPresenter.build(FakeData.AURORA, FakeData.catalog, FakeData.instruments, FakeData.events, FakeData.balances,
                FakeData.cycles, FakeData.entitlements, FakeData.NOW, FakeData.TODAY),
        )
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun CardDetailGatePreview() {
    CcCompareTheme(dynamicColor = false) {
        CardDetailScreen(
            CardDetailPresenter.build(FakeData.HARBOR, FakeData.catalog, FakeData.instruments, FakeData.events, FakeData.balances,
                FakeData.cycles, FakeData.entitlements, FakeData.NOW, FakeData.TODAY),
        )
    }
}
