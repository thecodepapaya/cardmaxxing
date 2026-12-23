package dev.thecodepapaya.cardmaxxing.ui.format

import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Display formatting shared by every screen. Pure functions, no Android dependency, so they run in plain unit tests.
 * Money follows catalog-schema.md 4.9 `money(p)`: rupee sign, Indian digit grouping, paise only when non-zero.
 */
object Format {

    /** `₹1,02,000`, `₹324.99`, `-₹50`. Same rules as the benefits engine's explanation strings. */
    fun money(p: Paise): String {
        val negative = p.value < 0
        val absValue = abs(p.value)
        val rupees = absValue / 100
        val paise = absValue % 100
        val grouped = indianGrouping(rupees)
        val body = if (paise == 0L) "₹$grouped" else "₹$grouped.${paise.toString().padStart(2, '0')}"
        return if (negative) "-$body" else body
    }

    /** `1,02,000`: last three digits, then groups of two. */
    fun indianGrouping(n: Long): String {
        require(n >= 0) { "negative" }
        val s = n.toString()
        if (s.length <= 3) return s
        val last3 = s.substring(s.length - 3)
        var rest = s.substring(0, s.length - 3)
        val groups = ArrayDeque<String>()
        while (rest.length > 2) {
            groups.addFirst(rest.substring(rest.length - 2))
            rest = rest.substring(0, rest.length - 2)
        }
        if (rest.isNotEmpty()) groups.addFirst(rest)
        return groups.joinToString(",") + "," + last3
    }

    fun points(n: Long): String = indianGrouping(abs(n)).let { if (n < 0) "-$it" else it } + if (n == 1L) " point" else " points"

    // Every UI date uses non-breaking spaces inside the date, so a wrapped line never splits "5 Jan" or "5 Jan 2027".
    private const val NB = "'\u00A0'"
    /** `5 Jan`. */
    val dayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("d${NB}MMM", Locale.ENGLISH)
    /** `5 Jan 2027`. */
    val dayMonthYear: DateTimeFormatter = DateTimeFormatter.ofPattern("d${NB}MMM${NB}yyyy", Locale.ENGLISH)
    /** `Mon, 5 Jan`: the weekday stays attached to the date. */
    val weekdayDayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE,${NB}d${NB}MMM", Locale.ENGLISH)
    /** `Mon, 5 Jan 2027`. */
    val weekdayDayMonthYear: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE,${NB}d${NB}MMM${NB}yyyy", Locale.ENGLISH)
    /** `3:10 PM` with a non-breaking space, so a wrapped line never splits the time from its AM/PM. */
    private val time: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm'\u00A0'a", Locale.ENGLISH)

    fun time(i: Instant): String = i.atZone(INDIA).format(time)

    /** `5 Jan` in the same year as [today], else `5 Jan 2027`. */
    fun date(d: LocalDate, today: LocalDate): String =
        if (d.year == today.year) d.format(dayMonth) else d.format(dayMonthYear)

    fun dateTime(i: Instant, today: LocalDate): String {
        val z = i.atZone(INDIA)
        return date(z.toLocalDate(), today) + ", " + z.format(time)
    }

    /**
     * Relative age of an observation: `just now`, `12 min ago`, `3 h ago`, `yesterday`, `4 days ago`,
     * then the date. Used for "balance last observed".
     */
    fun ago(then: Instant, now: Instant): String {
        val d = Duration.between(then, now)
        if (d.isNegative || d.toMinutes() < 1) return "just now"
        if (d.toMinutes() < 60) return "${d.toMinutes()} min ago"
        if (d.toHours() < 24) return "${d.toHours()} h ago"
        val thenDate = then.atZone(INDIA).toLocalDate()
        val today = now.atZone(INDIA).toLocalDate()
        if (thenDate == today.minusDays(1)) return "yesterday"
        // 24 to 47 hours that are not "yesterday" span two India midnights: "2 days ago", never "1 days ago".
        val days = maxOf(d.toDays(), 2L)
        if (days < 30) return "$days days ago"
        return "on " + date(thenDate, today)
    }

    /** `due in 3 days`, `due today`, `due tomorrow`, `overdue by 2 days`. */
    fun dueIn(due: LocalDate, today: LocalDate): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, due)
        return when {
            days == 0L -> "due today"
            days == 1L -> "due tomorrow"
            days > 1L -> "due in $days days"
            days == -1L -> "overdue by 1 day"
            else -> "overdue by ${-days} days"
        }
    }

    /**
     * Balance provenance line (D46): whether the figure is what the SMS said or an estimate, and when it was last
     * observed. An estimate reads "Last observed yesterday, 3 transactions since": the `≈` and the "Estimated" chip
     * beside it (`BalanceLine`) carry the word. Never mentions re-anchoring or disagreement (D47).
     */
    fun balanceProvenance(basis: BalanceBasis, eventsApplied: Int, observedAt: Instant, now: Instant): String = when (basis) {
        BalanceBasis.OBSERVED -> "Observed ${ago(observedAt, now)}"
        BalanceBasis.ESTIMATED -> "Last observed ${ago(observedAt, now)}, " +
            if (eventsApplied == 1) "1 transaction since" else "$eventsApplied transactions since"
    }

    fun balanceKind(kind: BalanceKind): String = when (kind) {
        BalanceKind.AVAILABLE_BALANCE -> "Available balance"
        BalanceKind.AVAILABLE_CREDIT_LIMIT -> "Available limit"
        BalanceKind.OUTSTANDING -> "Outstanding"
    }

    fun rail(r: Rail?): String = when (r) {
        Rail.CARD -> "Card"
        Rail.UPI -> "UPI"
        Rail.BANK_TRANSFER -> "Bank transfer"
        Rail.ATM -> "ATM"
        Rail.OTHER, null -> "Other"
    }

    fun instrumentKind(k: InstrumentKind): String = when (k) {
        InstrumentKind.CREDIT_CARD -> "Credit card"
        InstrumentKind.DEBIT_CARD -> "Debit card"
        InstrumentKind.BANK_ACCOUNT -> "Bank account"
    }

    /**
     * Display name of an instrument: nickname, else catalog product short name, else issuer and kind; always ends
     * with the masked digits, as the explanation strings do (`Northwind Aurora Credit x4401`).
     */
    fun instrumentName(i: Instrument, productShortName: String?, issuerShortName: String?): String {
        val base = i.nickname?.takeIf { it.isNotBlank() }
            ?: productShortName
            ?: listOfNotNull(issuerShortName, instrumentKind(i.kind).lowercase().takeIf { issuerShortName != null })
                .joinToString(" ").ifBlank { instrumentKind(i.kind) }
        return "$base ${last4(i.last4)}"
    }

    /** A card's series-colour seed (its instrument id), shared by its glyph, breakdown bar and lounge swatch. */
    fun cardSeries(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId): Int = id.value.hashCode()

    /** The one way the app writes masked digits in text: `x7720`. A `CardGlyph` shows the bare digits instead. */
    fun last4(digits: String): String = "x$digits"

    /**
     * Bank SMS give merchants in capitals ("BLUE KETTLE CAFE"); shown as "Blue Kettle Cafe". Mixed-case names are kept,
     * and so are short or vowel-less words that read as acronyms ("SBI", "KFC").
     */
    fun merchant(raw: String): String {
        if (raw.any { it.isLowerCase() }) return raw
        return raw.split(' ').joinToString(" ") { w ->
            val letters = w.filter { it.isLetter() }
            val acronym = letters.isEmpty() || letters.none { it in "AEIOU" } || w.any { it.isDigit() }
            if (acronym) w else w.lowercase().replaceFirstChar { it.titlecase(Locale.ENGLISH) }
        }
    }

    fun benefitType(t: BenefitType): String = when (t) {
        BenefitType.DOMESTIC_AIRPORT_LOUNGE -> "Domestic airport lounge"
        BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> "International airport lounge"
        BenefitType.RAILWAY_LOUNGE -> "Railway lounge"
        BenefitType.MILESTONE_REWARD -> "Milestone reward"
        BenefitType.FEE_WAIVER -> "Fee waiver"
        BenefitType.REWARD_RATE -> "Reward points"
        BenefitType.CASHBACK -> "Cashback"
        BenefitType.FUEL_SURCHARGE_WAIVER -> "Fuel surcharge waiver"
        BenefitType.WELCOME_BENEFIT -> "Welcome benefit"
        BenefitType.OTHER -> "Other"
    }

    fun isLounge(t: BenefitType): Boolean = t == BenefitType.DOMESTIC_AIRPORT_LOUNGE ||
        t == BenefitType.INTERNATIONAL_AIRPORT_LOUNGE || t == BenefitType.RAILWAY_LOUNGE

    fun status(s: EntitlementStatus): String = when (s) {
        EntitlementStatus.UNLOCKED -> "Available"
        EntitlementStatus.LOCKED -> "Locked"
        EntitlementStatus.EXHAUSTED -> "Used up"
        EntitlementStatus.ACHIEVED -> "Achieved"
        EntitlementStatus.IN_PROGRESS -> "In progress"
        EntitlementStatus.MISSED -> "Missed"
        EntitlementStatus.EARNING -> "Earning"
        EntitlementStatus.CAPPED -> "Cap reached"
        EntitlementStatus.INFO -> "Info"
        EntitlementStatus.NEEDS_SETUP -> "Needs setup"
    }

    fun eventType(t: EventType?): String = when (t) {
        EventType.SPEND -> "Spend"
        EventType.REFUND -> "Refund"
        EventType.PAYMENT_RECEIVED -> "Payment received"
        EventType.STATEMENT_GENERATED -> "Statement"
        EventType.DUE_REMINDER -> "Due reminder"
        EventType.BALANCE_UPDATE -> "Balance update"
        EventType.FEE_CHARGED -> "Fee"
        EventType.EMI_CONVERSION -> "EMI conversion"
        EventType.REWARD_POINTS_CREDITED -> "Reward points"
        EventType.LOUNGE_VOUCHER_ISSUED -> "Lounge voucher"
        EventType.TERMS_CHANGE -> "Terms change"
        null -> "Unknown"
    }

    fun reviewReason(r: ReviewReason): String = when (r) {
        ReviewReason.TEMPLATE_TEST_FAILED -> "The server's template did not fit this message"
        ReviewReason.LLM_GUARD_REJECTED -> "On-device reading could not be verified"
        ReviewReason.AWAITING_UPLOAD_CONSENT -> "Waiting for your OK to send the scrubbed text"
        ReviewReason.UPLOAD_DECLINED -> "You chose not to send it"
        ReviewReason.BACKEND_UNAVAILABLE -> "Server unreachable, will retry daily"
        ReviewReason.INSTRUMENT_UNKNOWN -> "Could not tell which card or account"
    }

    fun billingMethod(m: BillingCycleMethod): String = when (m) {
        BillingCycleMethod.USER_OVERRIDE -> "Set by you"
        BillingCycleMethod.STATEMENT_HISTORY -> "From statement SMS"
        BillingCycleMethod.DUE_DATE_MINUS_GRACE -> "From due dates minus grace period"
        BillingCycleMethod.NONE -> "Not enough data"
    }

    /** Confidence 0.0..1.0 as a whole percentage. Shown only in advanced settings (D23). */
    fun percent(c: Double): String = "${(c.coerceIn(0.0, 1.0) * 100).toInt()}%"

    fun llmAvailability(a: LlmAvailability?): String = when (a) {
        LlmAvailability.AVAILABLE -> "Available on this phone"
        LlmAvailability.DOWNLOADABLE -> "Supported, model not downloaded yet"
        LlmAvailability.UNAVAILABLE -> "Not available; unmatched SMS use server templates"
        null -> "Checking…"
    }

    fun ordinalDay(d: Int): String {
        val suffix = if (d in 11..13) "th" else when (d % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$d$suffix"
    }
}
