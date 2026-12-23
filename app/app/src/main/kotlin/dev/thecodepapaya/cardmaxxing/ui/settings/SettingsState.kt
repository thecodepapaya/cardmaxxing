package dev.thecodepapaya.cardmaxxing.ui.settings

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.SyncStatus
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How sure the estimator is of a card's statement day, in words the screen can colour. */
enum class ConfidenceLevel { UserSet, High, Medium, Low, NoData }

/** Billing cycle detail for one credit card. Confidence lives here and nowhere else (D23). */
@Immutable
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
    val last4: String = "",
    /** 0..1, drives the confidence bar. */
    val confidenceFraction: Float = 0f,
    val confidenceLevel: ConfidenceLevel = ConfidenceLevel.NoData,
    /** "High confidence", "Set by you", ... */
    val confidenceLabel: String = "",
    /** "5th", or "Unknown". */
    val statementDayShort: String = "Unknown",
    /** False until the card has a catalog product: drawn as an uncoloured glyph, the same rule as the Cards screen. */
    val mapped: Boolean = true,
    /** The name beside its `CardGlyph`, without the digits the glyph already shows ("Northwind Aurora Credit"). */
    val glyphName: String = cardName,
    /** One line for the Cards group: "Statement on the 5th", or "Statement day not known yet". */
    val summary: String = "",
    /** Where the day comes from and the next statement: "Estimated · Next 5 Jan", "Set by you · Next 12 Jan"; null with no day. */
    val datesLine: String? = null,
    /** "5 of 6 observations agree · From statement SMS": the evidence line under the confidence bar (advanced only). */
    val evidenceLine: String = evidence,
)

/** Overall state of the template and catalog sync, which decides the glyph and colour of the Updates card. */
enum class SyncHealth { UpToDate, Checking, Failed, NoCatalog, NeverChecked }

@Immutable
data class SyncRow(
    val templates: String,
    val catalog: String,
    val lastSync: String,
    val error: String?,
    val running: Boolean,
    val health: SyncHealth = SyncHealth.UpToDate,
    /** One-line status: "Up to date", "Couldn't check for updates". */
    val headline: String = "",
    /** Optional sentence under the headline: what failed, or what a missing catalog means. */
    val detail: String? = null,
    val catalogInstalled: Boolean = true,
)

/** On-device LLM availability, as the screen shows it. */
@Immutable
data class LlmRow(val headline: String, val detail: String, val chip: String, val availability: LlmAvailability?)

@Immutable
data class SettingsUiState(
    val loading: Boolean = true,
    val showAdvanced: Boolean = false,
    val cycles: List<CycleRow> = emptyList(),
    val sync: SyncRow? = null,
    val llm: String = Format.llmAvailability(null),
    val llmAvailability: LlmAvailability? = null,
    val llmRow: LlmRow = SettingsPresenter.llmRow(null),
    /** Unresolved messages in the review queue. */
    val reviewCount: Int = 0,
    val about: AboutRow = SettingsPresenter.aboutRow("0.1.0"),
)

/** Settings → About: the app's name and the installed version. */
@Immutable
data class AboutRow(val appName: String, val version: String)

/** A bundled third-party component and where its licence text sits in the app's assets. */
@Immutable
data class LicenceRow(val id: String, val name: String, val summary: String, val assetPath: String)

object SettingsPresenter {

    fun cycleRows(catalog: CatalogSnapshot?, instruments: List<Instrument>, cycles: List<BillingCycleEstimate>, today: LocalDate): List<CycleRow> {
        val names = Names(catalog, instruments)
        val by = cycles.associateBy { it.instrumentId }
        return instruments.filter { it.kind == InstrumentKind.CREDIT_CARD && !it.archived }.sortedBy { names.of(it) }.map { i ->
            val c = by[i.id]
            val overridden = i.statementDayOverride != null
            val method = when {
                overridden -> BillingCycleMethod.USER_OVERRIDE
                else -> c?.method ?: BillingCycleMethod.NONE
            }
            val day = i.statementDayOverride ?: c?.statementDay
            val fraction = if (overridden) 1.0 else (c?.confidence ?: 0.0).coerceIn(0.0, 1.0)
            val level = when {
                overridden -> ConfidenceLevel.UserSet
                c == null || day == null || c.totalObservations == 0 -> ConfidenceLevel.NoData
                fraction >= 0.75 -> ConfidenceLevel.High
                fraction >= 0.5 -> ConfidenceLevel.Medium
                else -> ConfidenceLevel.Low
            }
            CycleRow(
                instrumentId = i.id,
                cardName = names.of(i),
                statementDay = day?.let { Format.ordinalDay(it) + " of the month" } ?: "Unknown",
                method = Format.billingMethod(method),
                confidence = Format.percent(fraction),
                evidence = when {
                    overridden -> "Manual override"
                    c == null || c.totalObservations == 0 -> "No statement or due-date SMS seen yet"
                    else -> "${c.supportingObservations} of ${c.totalObservations} observations agree"
                },
                nextStatement = c?.nextStatementDate?.let { upcomingDate(it, today) },
                nextDue = c?.nextDueDate?.let { upcomingDate(it, today) },
                graceDays = c?.graceDays?.let { "$it days" },
                overrideDay = i.statementDayOverride,
                last4 = i.last4,
                confidenceFraction = fraction.toFloat(),
                confidenceLevel = level,
                confidenceLabel = when (level) {
                    ConfidenceLevel.UserSet -> "Set by you"
                    ConfidenceLevel.High -> "High confidence"
                    ConfidenceLevel.Medium -> "Fair confidence"
                    ConfidenceLevel.Low -> "Low confidence"
                    ConfidenceLevel.NoData -> "No data yet"
                },
                statementDayShort = day?.let { Format.ordinalDay(it) } ?: "Unknown",
                mapped = i.productId != null,
                glyphName = names.full(i),
                summary = when {
                    day == null || (!overridden && level == ConfidenceLevel.NoData) -> "Statement day not known yet"
                    else -> "Statement on the ${Format.ordinalDay(day)}"
                },
                datesLine = when {
                    day == null || (!overridden && level == ConfidenceLevel.NoData) -> null
                    else -> listOfNotNull(
                        if (overridden) "Set by you" else "Estimated",
                        c?.nextStatementDate?.let { "Next ${upcomingDate(it, today)}" },
                    ).joinToString(" · ")
                },
                evidenceLine = when {
                    overridden -> "Your day is used instead of the estimate"
                    c == null || c.totalObservations == 0 -> "No statement or due-date SMS seen yet"
                    else -> "${c.supportingObservations} of ${c.totalObservations} observations agree · ${Format.billingMethod(method)}"
                },
            )
        }
    }

    /**
     * One date rule for the billing-cycle rows: a date within six months either side of [today] has no year (`23 Dec`,
     * `12 Jan`), since an upcoming statement or due date cannot be read as any other year; a date further out has one
     * (`5 Jan 2028`). Unlike [Format.date], it does not switch to the long form at a year boundary, so a card whose
     * statement falls in January and whose payment falls in December reads the same way.
     */
    fun upcomingDate(d: LocalDate, today: LocalDate): String {
        val near = !d.isBefore(today.minusMonths(6)) && !d.isAfter(today.plusMonths(6))
        return d.format(if (near) DAY_MONTH else DAY_MONTH_YEAR)
    }

    private val DAY_MONTH: DateTimeFormatter get() = Format.dayMonth
    private val DAY_MONTH_YEAR: DateTimeFormatter get() = Format.dayMonthYear

    fun syncRow(s: SyncStatus, now: Instant, @Suppress("UNUSED_PARAMETER") today: LocalDate): SyncRow {
        val health = when {
            s.running -> SyncHealth.Checking
            s.lastError != null -> SyncHealth.Failed
            s.catalogVersion == null -> SyncHealth.NoCatalog
            s.lastSyncAt == null -> SyncHealth.NeverChecked
            else -> SyncHealth.UpToDate
        }
        return SyncRow(
            templates = "${s.templateCount} formats · v${s.templateSetVersion}",
            catalog = s.catalogVersion?.let { "v$it" } ?: "Not downloaded",
            lastSync = s.lastSyncAt?.let { "Last checked ${Format.ago(it, now)}" } ?: "Never checked",
            error = s.lastError,
            running = s.running,
            health = health,
            headline = when (health) {
                SyncHealth.Checking -> "Looking for new cards and formats"
                SyncHealth.Failed -> "Couldn't check for updates"
                SyncHealth.NoCatalog -> "Card catalog not downloaded yet"
                SyncHealth.NeverChecked -> "Not checked yet"
                SyncHealth.UpToDate -> "Up to date"
            },
            detail = when (health) {
                SyncHealth.Failed -> "${s.lastError?.trimEnd('.')}. Nothing on this phone was lost."
                SyncHealth.NoCatalog -> "Card names and benefits appear once it downloads. Needs an internet connection."
                SyncHealth.Checking -> null
                SyncHealth.NeverChecked -> "Card catalog and SMS formats are checked once a day."
                SyncHealth.UpToDate -> null
            },
            catalogInstalled = s.catalogVersion != null,
        )
    }

    fun llmRow(a: LlmAvailability?): LlmRow = when (a) {
        LlmAvailability.AVAILABLE -> LlmRow(
            "Ready on this phone",
            "Messages no format matches are read here first, without leaving the phone.",
            "Ready", a,
        )
        LlmAvailability.DOWNLOADABLE -> LlmRow(
            "Supported, not downloaded",
            "This phone supports it, but the model isn't on it yet. Until it is, unmatched messages go to review.",
            "Not downloaded", a,
        )
        LlmAvailability.UNAVAILABLE -> LlmRow(
            "Not available on this phone",
            "Messages no format matches go to review, where you see the scrubbed text before anything is sent.",
            "Unavailable", a,
        )
        null -> LlmRow("Checking this phone", "Looking for an on-device model.", "Checking", null)
    }

    const val APP_NAME = "CardMaxxing"

    fun aboutRow(versionName: String): AboutRow = AboutRow(APP_NAME, "Version $versionName")

    /** The bundled fonts' licences (assets/licenses/fonts/), shown under About → Open-source licences. */
    val licences: List<LicenceRow> = listOf(
        LicenceRow("inter", "Inter", "© 2016 The Inter Project Authors", "licenses/fonts/Inter-OFL.txt"),
        LicenceRow("manrope", "Manrope", "© 2018 The Manrope Project Authors", "licenses/fonts/Manrope-OFL.txt"),
    )

    /** The caption under the theme control. */
    fun themeCaption(mode: dev.thecodepapaya.cardmaxxing.theme.ThemeMode): String = when (mode) {
        dev.thecodepapaya.cardmaxxing.theme.ThemeMode.Dark -> "The default. Easy on the eyes at night."
        dev.thecodepapaya.cardmaxxing.theme.ThemeMode.Light -> "Bright surfaces for daylight."
        dev.thecodepapaya.cardmaxxing.theme.ThemeMode.System -> "Follows your phone's dark theme setting."
    }

    fun reviewCount(queue: List<ReviewEntry>): Int = queue.count { it.item.resolvedAt == null }
}
