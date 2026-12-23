package app.cccompare.android.ui.settings

import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.source.SyncStatus
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.BillingCycleMethod
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.ports.LlmAvailability
import java.time.Instant
import java.time.LocalDate

/** Billing cycle detail for one credit card. Confidence lives here and nowhere else (D23). */
data class CycleRow(
    val instrumentId: InstrumentId,
    val cardName: String,
    val statementDay: String,
    val method: String,
    val confidence: String,
    val evidence: String,
    val nextStatement: String?,
    val nextDue: String?,
    val graceDays: String?,
    val overrideDay: Int?,
)

data class SyncRow(
    val templates: String,
    val catalog: String,
    val lastSync: String,
    val error: String?,
    val running: Boolean,
)

data class SettingsUiState(
    val loading: Boolean = true,
    val showAdvanced: Boolean = false,
    val cycles: List<CycleRow> = emptyList(),
    val sync: SyncRow? = null,
    val llm: String = Format.llmAvailability(null),
    val llmAvailability: LlmAvailability? = null,
)

object SettingsPresenter {

    fun cycleRows(catalog: CatalogSnapshot?, instruments: List<Instrument>, cycles: List<BillingCycleEstimate>, today: LocalDate): List<CycleRow> {
        val names = Names(catalog, instruments)
        val by = cycles.associateBy { it.instrumentId }
        return instruments.filter { it.kind == InstrumentKind.CREDIT_CARD && !it.archived }.sortedBy { names.of(it) }.map { i ->
            val c = by[i.id]
            val method = when {
                i.statementDayOverride != null -> BillingCycleMethod.USER_OVERRIDE
                else -> c?.method ?: BillingCycleMethod.NONE
            }
            val day = i.statementDayOverride ?: c?.statementDay
            CycleRow(
                instrumentId = i.id,
                cardName = names.of(i),
                statementDay = day?.let { Format.ordinalDay(it) + " of the month" } ?: "Unknown",
                method = Format.billingMethod(method),
                confidence = if (i.statementDayOverride != null) Format.percent(1.0) else Format.percent(c?.confidence ?: 0.0),
                evidence = when {
                    i.statementDayOverride != null -> "Manual override"
                    c == null || c.totalObservations == 0 -> "No statement or due-date SMS seen yet"
                    else -> "${c.supportingObservations} of ${c.totalObservations} observations agree"
                },
                nextStatement = c?.nextStatementDate?.let { Format.date(it, today) },
                nextDue = c?.nextDueDate?.let { Format.date(it, today) },
                graceDays = c?.graceDays?.let { "$it days" },
                overrideDay = i.statementDayOverride,
            )
        }
    }

    fun syncRow(s: SyncStatus, now: Instant, today: LocalDate): SyncRow = SyncRow(
        templates = "Template set v${s.templateSetVersion} · ${s.templateCount} templates",
        catalog = s.catalogVersion?.let { "Catalog snapshot v$it" } ?: "No catalog installed yet",
        lastSync = s.lastSyncAt?.let { "Last checked ${Format.ago(it, now)}" } ?: "Never synced",
        error = s.lastError,
        running = s.running,
    )
}
