package app.cccompare.android.ui.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionCard
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.RawSmsId

@Composable
fun ReviewRoute() {
    val env = LocalUiEnv.current
    val vm: ReviewViewModel = viewModel(factory = envFactory(env) { ReviewViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    ReviewScreen(state, vm::openPreview, vm::dismiss, vm::approve, vm::decline, vm::closePreview, vm::messageShown)
}

@Composable
fun ReviewScreen(
    state: ReviewUiState,
    onPreview: (RawSmsId) -> Unit = {},
    onDismiss: (RawSmsId) -> Unit = {},
    onApprove: () -> Unit = {},
    onDecline: () -> Unit = {},
    onClosePreview: () -> Unit = {},
    onMessageShown: () -> Unit = {},
) {
    if (state.loading) return Loading()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); onMessageShown() } }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Text(
                    "Bank messages the app could not read on its own. They stay on this phone unless you choose to send a scrubbed copy.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
            if (state.items.isEmpty()) item { EmptyNote("Nothing to review.") }
            items(state.items, key = { it.id.value }) { r ->
                SectionCard {
                    Text("${r.sender} · ${r.received}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Looks like: ${r.detected}", style = MaterialTheme.typography.labelMedium)
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                        Text(r.body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().padding(10.dp))
                    }
                    Text(r.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (r.canSend) FilledTonalButton(onClick = { onPreview(r.id) }) { Text("Preview and send") }
                        TextButton(onClick = { onDismiss(r.id) }) { Text("Dismiss") }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    state.preview?.let { p ->
        AlertDialog(
            onDismissRequest = onClosePreview,
            title = { Text("Send this scrubbed text?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Only the text below leaves the phone. It is used to write a reading template for this message format.",
                        style = MaterialTheme.typography.bodySmall)
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(vertical = 8.dp)) {
                        SelectionContainer {
                            Text(p.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                        }
                    }
                    Text("${p.placeholders} values replaced. Check that no name or number of yours is left.", style = MaterialTheme.typography.bodySmall)
                    if (p.unsafe) {
                        Text("A long number is still visible, so this cannot be sent.", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = onApprove, enabled = !p.unsafe) { Text("Send") } },
            dismissButton = { TextButton(onClick = onDecline) { Text("Don't send") } },
        )
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun ReviewPreview() {
    CcCompareTheme(dynamicColor = false) {
        ReviewScreen(ReviewUiState(loading = false, items = ReviewPresenter.build(FakeData.review, FakeData.TODAY)))
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun ReviewScrubPreview() {
    CcCompareTheme(dynamicColor = false) {
        val items = ReviewPresenter.build(FakeData.review, FakeData.TODAY)
        ReviewScreen(
            ReviewUiState(
                loading = false, items = items,
                preview = ScrubPreview(items.first().id, items.first().body,
                    "Txn of INR {AMT} on NWB card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl lmt INR {BAL}", 5, unsafe = false),
            ),
        )
    }
}
