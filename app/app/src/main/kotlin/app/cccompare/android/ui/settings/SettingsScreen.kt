package app.cccompare.android.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.ui.common.EmptyNote
import app.cccompare.android.ui.common.LabelValue
import app.cccompare.android.ui.common.Loading
import app.cccompare.android.ui.common.SectionCard
import app.cccompare.android.ui.common.SectionHeader
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.SyncStatus
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme
import app.cccompare.core.model.InstrumentId

@Composable
fun SettingsRoute(onOpenReview: () -> Unit = {}) {
    val env = LocalUiEnv.current
    val vm: SettingsViewModel = viewModel(factory = envFactory(env) { SettingsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    SettingsScreen(state, vm::setAdvanced, vm::setOverride, vm::syncNow, vm::refreshLlm, onOpenReview)
}

/** Parses the override field: a day 1..31, or blank for "use the estimate". Anything else is invalid (Result.failure). */
fun parseOverride(text: String): Result<Int?> {
    val t = text.trim()
    if (t.isEmpty()) return Result.success(null)
    val n = t.toIntOrNull() ?: return Result.failure(IllegalArgumentException("Enter a day from 1 to 31"))
    return if (n in 1..31) Result.success(n) else Result.failure(IllegalArgumentException("Enter a day from 1 to 31"))
}

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onAdvanced: (Boolean) -> Unit = {},
    onOverride: (InstrumentId, Int?) -> Unit = { _, _ -> },
    onSyncNow: () -> Unit = {},
    onRefreshLlm: () -> Unit = {},
    onOpenReview: () -> Unit = {},
) {
    if (state.loading) return Loading()
    var editing by remember { mutableStateOf<CycleRow?>(null) }

    LazyColumn(Modifier.fillMaxSize()) {
        item { SectionHeader("Data and sync") }
        state.sync?.let { s ->
            item {
                SectionCard {
                    LabelValue("SMS formats", s.templates)
                    LabelValue("Card catalog", s.catalog)
                    Text(s.lastSync, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    s.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    OutlinedButton(onClick = onSyncNow, enabled = !s.running) { Text(if (s.running) "Checking…" else "Check for updates") }
                }
            }
        }
        item { SectionHeader("Privacy") }
        item {
            ListItem(
                headlineContent = { Text("Messages to review") },
                supportingContent = { Text("Messages the app could not read on its own, and what would be sent for each") },
                modifier = Modifier.clickable(onClick = onOpenReview),
            )
        }
        item {
            SectionCard {
                Text("SMS are read and stored on this phone only, in an encrypted database. Only the scrubbed text of a message the app cannot read is ever sent, and only after you see it.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            ListItem(
                headlineContent = { Text("Advanced settings") },
                supportingContent = { Text("Billing cycles, sync details, on-device model") },
                trailingContent = { Switch(checked = state.showAdvanced, onCheckedChange = onAdvanced) },
            )
        }
        if (state.showAdvanced) {
            item { SectionHeader("On-device model") }
            item {
                SectionCard {
                    Text(state.llm, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onRefreshLlm) { Text("Check again") }
                }
            }
            item { SectionHeader("Billing cycles") }
            if (state.cycles.isEmpty()) item { EmptyNote("No credit cards yet.") }
            items(state.cycles, key = { it.instrumentId.value }) { c ->
                SectionCard {
                    Text(c.cardName, style = MaterialTheme.typography.titleSmall)
                    LabelValue("Statement day", c.statementDay)
                    LabelValue("Source", c.method)
                    LabelValue("Confidence", c.confidence)
                    Text(c.evidence, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    c.nextStatement?.let { LabelValue("Next statement", it) }
                    c.nextDue?.let { LabelValue("Next due", it) }
                    c.graceDays?.let { LabelValue("Grace period", it) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { editing = c }) { Text(if (c.overrideDay == null) "Set statement day" else "Change override") }
                        if (c.overrideDay != null) TextButton(onClick = { onOverride(c.instrumentId, null) }) { Text("Use estimate") }
                    }
                }
            }
        }
    }

    editing?.let { c ->
        var text by remember(c.instrumentId) { mutableStateOf(c.overrideDay?.toString().orEmpty()) }
        val parsed = parseOverride(text)
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Statement day for ${c.cardName}") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.filter(Char::isDigit).take(2) }, singleLine = true,
                    label = { Text("Day of month (1–31)") },
                    isError = parsed.isFailure,
                    supportingText = { Text(parsed.exceptionOrNull()?.message ?: "Months shorter than this use their last day. Leave blank to use the estimate.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            },
            confirmButton = {
                TextButton(enabled = parsed.isSuccess, onClick = { onOverride(c.instrumentId, parsed.getOrNull()); editing = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

@Preview(showBackground = true, heightDp = 1400)
@Composable
private fun SettingsPreview() {
    CcCompareTheme(dynamicColor = false) {
        SettingsScreen(
            SettingsUiState(
                loading = false, showAdvanced = true,
                cycles = SettingsPresenter.cycleRows(FakeData.catalog, FakeData.instruments, FakeData.cycles, FakeData.TODAY),
                sync = SettingsPresenter.syncRow(SyncStatus(120, 36, 42, FakeData.NOW.minusSeconds(4 * 3600), null, false), FakeData.NOW, FakeData.TODAY),
                llm = "Not available; unmatched SMS use server templates",
            ),
        )
    }
}
