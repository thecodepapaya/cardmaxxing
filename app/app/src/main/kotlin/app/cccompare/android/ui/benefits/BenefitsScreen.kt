package app.cccompare.android.ui.benefits

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import app.cccompare.android.ui.carddetail.BenefitCard
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionHeader
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.InstrumentId

@Composable
fun BenefitsRoute() {
    val env = LocalUiEnv.current
    val vm: BenefitsViewModel = viewModel(factory = envFactory(env) { BenefitsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    BenefitsScreen(state, onQuery = vm::setQuery, onLog = vm::logVisit, onMessageShown = vm::messageShown)
}

@Composable
fun BenefitsScreen(
    state: BenefitsUiState,
    onQuery: (String) -> Unit = {},
    onLog: (InstrumentId, BenefitType, String) -> Unit = { _, _, _ -> },
    onMessageShown: () -> Unit = {},
) {
    if (state.loading) return Loading()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); onMessageShown() }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { SectionHeader("Lounge visits") }
            if (state.loungeEntitlements.isEmpty()) item { EmptyNote("None of your mapped cards includes lounge access.") }
            items(state.loungeEntitlements, key = { it.benefit.ruleId + it.instrumentId.value }) { row ->
                Column {
                    Text(row.cardName, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
                    BenefitCard(row.benefit) { type -> onLog(row.instrumentId, type, row.cardName) }
                }
            }

            item { SectionHeader("Lounges your cards get you into") }
            item {
                OutlinedTextField(
                    value = state.query, onValueChange = onQuery, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = { Text("City, airport or station code") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            if (state.lounges.isEmpty()) item { EmptyNote(if (state.query.isBlank()) "No lounges linked to your cards in the catalog." else "No lounge matches \"${state.query}\".") }
            items(state.lounges, key = { it.id }) { l ->
                ListItem(
                    headlineContent = { Text(l.name) },
                    overlineContent = { Text(l.place) },
                    supportingContent = {
                        Column {
                            l.access.forEach { a ->
                                val left = a.available?.let { if (it == 1) " · 1 visit left" else " · $it visits left" }.orEmpty()
                                Text("${a.cardName} via ${a.programme}$left", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                )
            }

            if (state.otherBenefits.isNotEmpty()) {
                item { SectionHeader("Other benefits") }
                items(state.otherBenefits, key = { "o" + it.ruleId + it.explanation.hashCode() }) { BenefitCard(it, null) }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Preview(showBackground = true, heightDp = 1400)
@Composable
private fun BenefitsPreview() {
    CcCompareTheme(dynamicColor = false) {
        BenefitsScreen(BenefitsPresenter.build(FakeData.catalog, FakeData.instruments, FakeData.entitlements, "", FakeData.TODAY))
    }
}
