package app.cccompare.android.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.ui.common.BalanceItem
import app.cccompare.android.ui.common.DueItem
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.GateProgress
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionCard
import app.cccompare.android.ui.common.SectionHeader
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.InstrumentId

@Composable
fun HomeRoute(
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenBenefits: () -> Unit,
) {
    val env = LocalUiEnv.current
    val vm: HomeViewModel = viewModel(factory = envFactory(env) { HomeViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    HomeScreen(state, onOpenCard, onOpenCards, onOpenReview, onOpenBenefits)
}

@Composable
fun HomeScreen(
    state: HomeUiState,
    onOpenCard: (InstrumentId) -> Unit = {},
    onOpenCards: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    onOpenBenefits: () -> Unit = {},
) {
    if (state.loading) return Loading()
    LazyColumn(Modifier.fillMaxSize()) {
        if (state.unmappedCards > 0 || state.reviewCount > 0 || state.needsSetupCount > 0) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.unmappedCards > 0) {
                        AssistChip(onClick = onOpenCards, label = { Text(if (state.unmappedCards == 1) "1 new card to set up" else "${state.unmappedCards} new cards to set up") })
                    }
                    if (state.reviewCount > 0) AssistChip(onClick = onOpenReview, label = { Text("${state.reviewCount} to review") })
                    if (state.needsSetupCount > 0) AssistChip(onClick = onOpenCards, label = { Text("${state.needsSetupCount} benefits need setup") })
                }
            }
        }

        item { SectionHeader("Benefits available") }
        if (state.benefitTotals.isEmpty()) {
            item { EmptyNote("No quota benefits yet. Map your cards to catalog products to see lounge visits and other quotas.") }
        }
        items(state.benefitTotals, key = { it.type.name }) { t ->
            SectionCard(Modifier.clickable(onClick = onOpenBenefits)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${t.available}", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold,
                        color = if (t.available > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(t.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (t.available == 1) "visit available" else "visits available", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (t.byCard.isEmpty()) {
                    Text(t.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                t.byCard.forEach { c ->
                    HorizontalDivider()
                    Column(Modifier.fillMaxWidth().clickable { onOpenCard(c.instrumentId) }.padding(vertical = 4.dp)) {
                        Row {
                            Text(c.cardName, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Text("${c.available} · ${c.until}", style = MaterialTheme.typography.bodyMedium)
                        }
                        if (c.why.isNotEmpty()) Text(c.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (state.gatesInProgress.isNotEmpty()) {
            item { SectionHeader("Spend to unlock") }
            items(state.gatesInProgress, key = { it.instrumentId.value + it.title }) { g ->
                SectionCard(Modifier.clickable { onOpenCard(g.instrumentId) }) {
                    Text("${g.title} · ${g.cardName}", style = MaterialTheme.typography.titleSmall)
                    GateProgress(g.gate)
                    Text(g.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        item { SectionHeader("Upcoming dues") }
        if (state.dues.isEmpty()) item { EmptyNote("Nothing due in the next few weeks.") }
        else item {
            SectionCard { state.dues.forEach { d -> Surface(onClick = { onOpenCard(d.instrumentId) }) { DueItem(d) } } }
        }

        item { SectionHeader("Balances") }
        if (state.balances.isEmpty()) item { EmptyNote("Balances appear once a bank SMS states one.") }
        else item {
            SectionCard { state.balances.forEach { b -> Surface(onClick = { onOpenCard(b.instrumentId) }) { BalanceItem(b) } } }
        }
        item { Column(Modifier.padding(bottom = 24.dp)) {} }
    }
}

@Preview(showBackground = true, heightDp = 1200)
@Composable
private fun HomePreview() {
    CcCompareTheme(dynamicColor = false) {
        HomeScreen(
            HomePresenter.build(FakeData.catalog, FakeData.instruments, FakeData.events, FakeData.balances, FakeData.cycles,
                FakeData.entitlements, FakeData.review.size, FakeData.NOW, FakeData.TODAY),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun HomeEmptyPreview() {
    CcCompareTheme(dynamicColor = false) {
        HomeScreen(HomePresenter.build(null, emptyList(), emptyList(), emptyList(), emptyList(), null, 0, FakeData.NOW, FakeData.TODAY))
    }
}
