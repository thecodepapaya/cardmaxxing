package dev.thecodepapaya.cardmaxxing.ui.settings

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.SyncStatus
import dev.thecodepapaya.cardmaxxing.core.domain.DomainDates
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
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
    /** One line for the Bill dates group: "Bill on the 5th", or an invitation to add the date. */
    val summary: String = "",
    /** Where the day comes from and the next statement: "Estimated · Next 5 Jan", "Set by you · Next 12 Jan"; null with no day. */
    val datesLine: String? = null,
    /** "5 of 6 observations agree · From your bill messages": the evidence line under the confidence bar (diagnostics only). */
    val evidenceLine: String = evidence,
    /**
     * The bill date sheet also asks "Pay by": the card's bank is not on the list, so nothing says how long after the
     * bill it is to be paid, or the user has set a day before.
     */
    val asksPayBy: Boolean = false,
    /** The pay-by day the user set, 1 to 31. */
    val payByDay: Int? = null,
)

/** How the last check for new card details went, which decides the colour and words of its row in About. */
enum class SyncHealth { UpToDate, Checking, Failed, NoCatalog, NeverChecked }

@Immutable
data class SyncRow(
    val templates: String,
    val catalog: String,
    val lastSync: String,
    val error: String?,
    val running: Boolean,
    val health: SyncHealth = SyncHealth.UpToDate,
    /** What a tap does, in the user's words. */
    val headline: String = SettingsPresenter.UPDATES_TITLE,
    /** The line under it: when it was last checked, or what the user can do. */
    val detail: String? = null,
    val catalogInstalled: Boolean = true,
)

/** On-device LLM availability, as the screen shows it. */
@Immutable
data class LlmRow(val headline: String, val detail: String, val chip: String, val availability: LlmAvailability?)

@Immutable
data class SettingsUiState(
    val loading: Boolean = true,
    /** The app's data could not be read. */
    val error: Boolean = false,
    /** Whether the diagnostics group exists at all: debug builds only, after seven taps on the version. */
    val showDiagnostics: Boolean = false,
    /** Whether the diagnostics group is open. */
    val showAdvanced: Boolean = false,
    val cycles: List<CycleRow> = emptyList(),
    val sync: SyncRow? = null,
    val llm: String = Format.llmAvailability(null),
    val llmAvailability: LlmAvailability? = null,
    val llmRow: LlmRow = SettingsPresenter.llmRow(null),
    /** Messages the app could not read that the user has neither skipped nor chosen not to send. */
    val reviewCount: Int = 0,
    /** Past messages given up after repeated errors: not stored, so nothing about them can be shown but the number. */
    val missedCount: Int = 0,
    /** What the phone allows this app to do; null while it is not known (those rows are then left out). */
    val access: PhoneAccess? = null,
    val about: AboutRow = SettingsPresenter.aboutRow("0.1.1"),
)

/** Android permissions the user can change, as they stand now. */
@Immutable
data class PhoneAccess(val sms: SmsAccess, val notifications: Boolean) {
    enum class SmsAccess { On, NewOnly, Off }
}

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
            // The user's own day decides the next date, by the estimator's rule: an estimate made before the day was
            // set must not show beside it.
            val nextStatement = i.statementDayOverride?.let { DomainDates.nextStatementDate(today, it) } ?: c?.nextStatementDate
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
                cardName = names.withEnding(i),
                statementDay = day?.let { Format.ordinalDay(it) + " of the month" } ?: "Unknown",
                method = Format.billingMethod(method),
                confidence = Format.percent(fraction),
                evidence = when {
                    overridden -> "Manual override"
                    c == null || c.totalObservations == 0 -> "No bill messages seen yet"
                    else -> "${c.supportingObservations} of ${c.totalObservations} observations agree"
                },
                nextStatement = nextStatement?.let { upcomingDate(it, today) },
                nextDue = c?.nextDueDate?.let { upcomingDate(it, today) },
                graceDays = c?.graceDays?.let { "$it days" },
                overrideDay = i.statementDayOverride,
                last4 = names.ending(i),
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
                mapped = names.product(i) != null,
                glyphName = names.full(i),
                summary = when {
                    day == null || (!overridden && level == ConfidenceLevel.NoData) -> "Tap to add your bill date"
                    else -> "Bill on the ${Format.ordinalDay(day)}"
                },
                datesLine = when {
                    day == null || (!overridden && level == ConfidenceLevel.NoData) -> null
                    else -> listOfNotNull(
                        if (overridden) "Set by you" else "Estimated",
                        nextStatement?.let { "Next ${upcomingDate(it, today)}" },
                    ).joinToString(" · ")
                },
                evidenceLine = when {
                    overridden -> "Your day is used instead of the estimate"
                    c == null || c.totalObservations == 0 -> "No bill messages seen yet"
                    else -> "${c.supportingObservations} of ${c.totalObservations} observations agree · ${Format.billingMethod(method)}"
                },
                asksPayBy = i.dueDayOverride != null || names.bankNotListed(i),
                payByDay = i.dueDayOverride,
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
            // Says when the last check was, not "up to date": later checks may have failed without a trace.
            detail = when (health) {
                SyncHealth.Checking -> "Checking…"
                SyncHealth.Failed -> "Couldn't check. Tap to try again."
                SyncHealth.NoCatalog -> "Not downloaded yet. Connect to the internet, then tap here."
                SyncHealth.NeverChecked -> "Not checked yet"
                SyncHealth.UpToDate -> s.lastSyncAt?.let { "Checked ${Format.ago(it, now)}" }
            },
            catalogInstalled = s.catalogVersion != null,
        )
    }

    fun llmRow(a: LlmAvailability?): LlmRow = when (a) {
        LlmAvailability.AVAILABLE -> LlmRow(
            "Ready on this phone",
            "Reads unknown formats on the phone.",
            "Ready", a,
        )
        LlmAvailability.DOWNLOADABLE -> LlmRow(
            "Supported, not downloaded",
            "Not downloaded yet. Until then, unknown formats go to review.",
            "Not downloaded", a,
        )
        LlmAvailability.UNAVAILABLE -> LlmRow(
            "Not available on this phone",
            "Unknown formats go to review.",
            "Unavailable", a,
        )
        null -> LlmRow("Checking this phone", "Looking for an on-device model.", "Checking", null)
    }

    const val APP_NAME = "CardMaxxing"
    const val UPDATES_TITLE = "Update card info"

    fun smsAccessLine(a: PhoneAccess.SmsAccess): String = when (a) {
        PhoneAccess.SmsAccess.On -> "On. This is how we find your spends and bills."
        PhoneAccess.SmsAccess.NewOnly -> "On for new messages. We can't read past ones."
        PhoneAccess.SmsAccess.Off -> "Off. Tap to turn it on and see your spends and bills."
    }

    fun missedBody(count: Int): String = "We couldn't read ${if (count == 1) "it" else "them"}, so some spending may be missing."

    fun missedTitle(count: Int): String =
        if (count == 1) "1 past message is missing" else Format.indianGrouping(count.toLong()) + " past messages are missing"

    fun notificationsLine(on: Boolean): String =
        if (on) "On. We tell you when we find a new card." else "Off. New cards still show up under Cards."

    fun aboutRow(versionName: String): AboutRow = AboutRow(APP_NAME, "Version $versionName")

    /** The bundled fonts' licences (assets/licenses/fonts/), shown under About → Open-source licences. */
    val licences: List<LicenceRow> = listOf(
        LicenceRow("inter", "Inter", "© 2016 The Inter Project Authors", "licenses/fonts/Inter-OFL.txt"),
        LicenceRow("manrope", "Manrope", "© 2018 The Manrope Project Authors", "licenses/fonts/Manrope-OFL.txt"),
    )

    /** Messages waiting for the user. Ones they chose not to send have their answer and are not counted, as on Home. */
    fun reviewCount(queue: List<ReviewEntry>): Int =
        queue.count { it.item.resolvedAt == null && it.item.reason != ReviewReason.UPLOAD_DECLINED }
}
