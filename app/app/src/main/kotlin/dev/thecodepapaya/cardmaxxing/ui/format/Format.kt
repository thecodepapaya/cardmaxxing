package dev.thecodepapaya.cardmaxxing.ui.format

import dev.thecodepapaya.cardmaxxing.core.domain.ForeignSum
import dev.thecodepapaya.cardmaxxing.core.domain.estimatedNet
import dev.thecodepapaya.cardmaxxing.core.domain.notInRupees as sumsNotInRupees
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.ui.design.MAX_BARS
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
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

    /**
     * An amount in another currency (ui-design.md "Other currencies"): `USD 1,250.00`, `JPY 5,000`, `-USD 3.00`. The code,
     * never a `$`, which says no country; no-break space, western grouping, and always the decimals the currency has.
     */
    fun money(a: ForeignSum): String {
        val absValue = abs(a.hundredths)
        val whole = "%,d".format(Locale.ENGLISH, absValue / 100)
        val part = absValue % 100
        val figure = if (part == 0L && a.currency in NO_SMALLER_UNIT) whole else "$whole.${part.toString().padStart(2, '0')}"
        return (if (a.hundredths < 0) "-" else "") + "${a.currency}\u00A0$figure"
    }

    fun money(a: ForeignAmount): String = money(ForeignSum(a.currency, a.hundredths))

    private val NO_SMALLER_UNIT = setOf("JPY", "KRW", "VND", "CLP", "ISK")

    /** Whole rupees, half up. */
    fun wholeRupees(p: Paise): String = money(Paise((p.value + 50).floorDiv(100) * 100))

    /** [p] as the phone's own estimate: to the rupee, because it is no exact figure. Below one rupee it keeps its paise. */
    private fun rough(p: Paise): String = if (abs(p.value) < 100) money(p) else wholeRupees(p)

    /** `about ₹2,105`, inside a sentence. */
    fun about(p: Paise): String = "about " + rough(p)

    /** `≈ ₹2,105`, for a figure (`MoneyText` mutes the mark and reads it as "about"). [sign] is a refund's `+`. */
    fun estimated(p: Paise, sign: String = ""): String = "≈ " + sign + rough(p)

    /**
     * What an estimate was worked out from: `USD 25.00 at the European Central Bank's rate for 24 Dec (USD 1 was ₹92.89),
     * plus your card's 3.5% foreign currency fee and GST.` The rate is per 1, 100 or 10,000 units, whichever is worth a rupee.
     */
    fun estimateBasis(foreign: ForeignAmount, estimate: RupeeEstimate, today: LocalDate): String {
        val units = listOf(1L, 100L, 10_000L).firstOrNull { it * estimate.rateMicros >= 1_000_000 } ?: 10_000L
        val one = foreign.currency + "\u00A0" + indianGrouping(units) + " was " + money(estimate.copy(markupBp = 0).rupeesFor(units * 100))
        val markup = estimate.markupBp
        val fee = when {
            estimate.feeApart -> ". Your bank charged its foreign currency fee\u00A0separately."
            estimate.markupAssumed -> ", plus ${percent(markup)} and GST because we don't know your card's foreign currency\u00A0fee."
            markup == 0 -> ". Your card adds no foreign currency\u00A0fee."
            else -> ", plus your card's ${percent(markup)} foreign currency fee and\u00A0GST."
        }
        return "${money(foreign)} at the European Central Bank's rate for ${date(estimate.rateOn, today)} ($one)$fee"
    }

    /** 350 basis points: `3.5%`. */
    /** 350 basis points is "3.5%". */
    fun percent(bp: Int): String = java.math.BigDecimal(bp).movePointLeft(2).stripTrailingZeros().toPlainString() + "%"

    /**
     * What to know about a rupee total over [events] with payments in other currencies (ui-design.md "Other currencies"):
     * `Includes about ₹2,105 we estimated`, and on a line of its own what is left out ([notInRupees]). Null when nothing.
     */
    fun foreignNote(events: List<Event>): String? {
        val estimated = estimatedNet(events)?.let {
            if (it.value > 0) "Includes about ${rough(it)} we\u00A0estimated" else "Includes refunds we\u00A0estimated"
        }
        return listOfNotNull(estimated, notInRupees(sumsNotInRupees(events))).joinToString("\n").ifEmpty { null }
    }

    /** Said of a payment in another currency that has no rupee value, not even an estimate. */
    const val NOT_IN_RUPEES = "Not\u00A0in\u00A0rupees yet"

    /**
     * What a rupee total leaves out: `+ USD 25.00 not in rupees yet`. Null when nothing. Two currencies at most, then
     * how many more there are. Each keeps its sign: `−` when more came back than was spent.
     */
    fun notInRupees(sums: List<ForeignSum>): String? {
        if (sums.isEmpty()) return null
        val shown = sums.take(2).joinToString(" ") { (if (it.hundredths < 0) "−" else "+") + "\u00A0" + money(it.copy(hundredths = abs(it.hundredths))) }
        val more = when (val n = sums.size - 2) {
            in Int.MIN_VALUE..0 -> ""
            1 -> " and 1 more currency"
            else -> " and $n more currencies"
        }
        return "$shown$more not in\u00A0rupees\u00A0yet"
    }

    /** `Read 1,240 of 3,800 messages`: how far reading past messages is, in the app and in the notification. */
    fun messagesRead(done: Int, total: Int): String =
        "Read ${indianGrouping(done.toLong())} of ${indianGrouping(total.toLong())} " + if (total == 1) "message" else "messages"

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
    private val monthName: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)
    private val monthNameYear: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM${NB}yyyy", Locale.ENGLISH)
    /** `3:10 PM` with a non-breaking space, so a wrapped line never splits the time from its AM/PM. */
    private val time: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm'\u00A0'a", Locale.ENGLISH)

    fun time(i: Instant): String = i.atZone(INDIA).format(time)

    /** `5 Jan` in the same year as [today], else `5 Jan 2027`. */
    fun date(d: LocalDate, today: LocalDate): String =
        if (d.year == today.year) d.format(dayMonth) else d.format(dayMonthYear)

    /** `January` in the same year as [today], else `January 2025`. */
    fun month(m: YearMonth, today: LocalDate): String = m.format(if (m.year == today.year) monthName else monthNameYear)

    /** "March 2021", the year always said: for something long ago. */
    fun monthAndYear(m: YearMonth): String = m.format(monthNameYear)

    fun dateTime(i: Instant, today: LocalDate): String {
        val z = i.atZone(INDIA)
        return date(z.toLocalDate(), today) + ", " + z.format(time)
    }

    /**
     * Relative age of an observation: `just now`, `12 min ago`, `3 hours ago`, `yesterday`, `4 days ago`,
     * then the date. Used for "Updated …" lines.
     */
    fun ago(then: Instant, now: Instant): String {
        val d = Duration.between(then, now)
        if (d.isNegative || d.toMinutes() < 1) return "just now"
        if (d.toMinutes() < 60) return "${d.toMinutes()} min ago"
        if (d.toHours() < 24) return if (d.toHours() == 1L) "1 hour ago" else "${d.toHours()} hours ago"
        val thenDate = then.atZone(INDIA).toLocalDate()
        val today = now.atZone(INDIA).toLocalDate()
        if (thenDate == today.minusDays(1)) return "yesterday"
        // 24 to 47 hours that are not "yesterday" span two India midnights: "2 days ago", never "1 days ago".
        val days = maxOf(d.toDays(), 2L)
        if (days < 30) return "$days days ago"
        return "on " + date(thenDate, today)
    }

    /**
     * `due in 3 days`, `due today`, `due tomorrow`, `was due yesterday`, `was due 2 days ago`. A past date says only that
     * the date has gone by: the app may not have seen the payment, so it never accuses the user of missing one.
     */
    fun dueIn(due: LocalDate, today: LocalDate): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, due)
        return when {
            days == 0L -> "due today"
            days == 1L -> "due tomorrow"
            days > 1L -> "due in $days days"
            days == -1L -> "was due yesterday"
            else -> "was due ${-days} days ago"
        }
    }

    /**
     * How fresh a balance is (D46), in the user's words: "Updated 2 hours ago" when it is the figure the bank texted,
     * "Last bank update yesterday" when later spends were taken off it. The `≈` and the "Estimated" chip beside an
     * estimate carry that word, and [eventsApplied] stays out of the line. Never mentions a correction (D47).
     */
    @Suppress("UNUSED_PARAMETER")
    fun balanceProvenance(basis: BalanceBasis, eventsApplied: Int, observedAt: Instant, now: Instant): String = when (basis) {
        BalanceBasis.OBSERVED -> "Updated ${ago(observedAt, now)}"
        BalanceBasis.ESTIMATED -> "Last bank update ${ago(observedAt, now)}"
    }

    /** A wallet's balance always says its day: many providers print it only now and then (P95). */
    fun walletBalance(observedAt: Instant, today: LocalDate): String = "Balance as of " + date(observedAt.atZone(INDIA).toLocalDate(), today).replace(' ', '\u00A0')

    fun balanceKind(kind: BalanceKind): String = when (kind) {
        BalanceKind.AVAILABLE_BALANCE -> "Available balance"
        BalanceKind.AVAILABLE_CREDIT_LIMIT -> "Available limit"
        BalanceKind.OUTSTANDING -> "You owe"
    }

    fun rail(r: Rail?): String = when (r) {
        Rail.CARD -> "Card"
        Rail.UPI -> "UPI"
        Rail.BANK_TRANSFER -> "Bank transfer"
        Rail.ATM -> "ATM cash"
        Rail.OTHER, null -> "Other"
    }

    fun instrumentKind(k: InstrumentKind): String = when (k) {
        InstrumentKind.CREDIT_CARD -> "Credit card"
        InstrumentKind.DEBIT_CARD -> "Debit card"
        InstrumentKind.BANK_ACCOUNT -> "Bank account"
        InstrumentKind.WALLET -> "Wallet"
    }

    /**
     * The name of a card or account without its digits (ui-design.md section 8, "Card names"), the first that exists:
     * the nickname; a wallet's provider; the product's name on the list ([productShortName]); the bank with the card name the user typed
     * ("Tidewater Summit"; the bank is not said twice when the typed name already starts with it); the bank and the
     * kind ("Northwind credit card"); the kind alone ("Credit card"). [bankName] is the bank as `Names.bankName`
     * gives it: never guessed from a sender. Never blank and never "Unknown".
     */
    fun cardBaseName(i: Instrument, productShortName: String?, bankName: String?): String {
        i.nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        i.providerName?.let { return it }
        productShortName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return describedCardName(bankName, i.cardName, i.kind)
    }

    /**
     * The name of a card the list does not have, from what the user said about it, also while they are still saying
     * it in a sheet: the bank and the name on the card ("Tidewater Summit"; the bank is not said twice), else the
     * bank and the kind ("Tidewater debit card"), else the kind alone ("Credit card"). The last three steps of
     * [cardBaseName].
     */
    fun describedCardName(bankName: String?, cardName: String?, kind: InstrumentKind): String {
        val bank = bankName?.trim()?.takeIf { it.isNotEmpty() }
        cardName?.trim()?.takeIf { it.isNotEmpty() }?.let { typed ->
            return if (bank == null || startsWithName(typed, bank)) typed else "$bank $typed"
        }
        return if (bank != null) "$bank ${instrumentKind(kind).lowercase()}" else instrumentKind(kind)
    }

    /** True when [text] begins with the whole word or words [name], whatever the capitals ("Tidewater Summit", "tidewater"). */
    fun startsWithName(text: String, name: String): Boolean =
        text.startsWith(name, ignoreCase = true) && (text.length == name.length || !text[name.length].isLetterOrDigit())

    /**
     * [cardBaseName] followed by the masked digits when they are known: `Northwind Aurora Credit ending 4401`.
     * [issuerShortName] is the bank's name as `Names.bankName` gives it.
     */
    fun instrumentName(i: Instrument, productShortName: String?, issuerShortName: String?): String {
        val base = cardBaseName(i, productShortName, issuerShortName)
        return if (i.last4.isEmpty()) base else "$base ${last4(i.last4)}"
    }

    /** The one caption of a card whose bank is not known yet, where its bank's name would be. The sender is a code, never shown. */
    const val FOUND_IN_MESSAGES = "Found in your messages"

    /** "Which card is this?" (ui-design.md, "The suggested bank"): whose messages the card was found in. */
    fun fromBankMessages(bank: String): String = "From $bank's messages"

    /**
     * The last choice under a bank's cards (ui-design.md "All banks", D114): a card the list does not have. [others]:
     * the bank has cards above it; alone it is just what the card will be called. [kind] is "credit", "debit", or null
     * where the user is asked for it next.
     */
    fun otherCard(bank: String, kind: String?, others: Boolean): String {
        val card = listOfNotNull(bank, kind, "card").joinToString(" ")
        return if (others) "It's a different $card" else card
    }

    /** "Now listed" (ui-design.md): what the list has gained, for a card of [bankShortName]. */
    fun nowListed(bankShortName: String): String = "We now list $bankShortName cards."

    /** The question that follows [nowListed]. */
    const val NOW_LISTED_ASK = "Is yours one of them?"

    /** One card with no benefits to show, wherever its benefits would be. */
    const val NO_CARD_BENEFITS = "We don't have benefits for this card yet."

    /** A name the user is typing (the name on a card): one line, at most [max] characters. */
    fun typedName(raw: String, max: Int): String {
        val line = raw.replace('\n', ' ')
        return if (line.codePointCount(0, line.length) <= max) line else line.substring(0, line.offsetByCodePoints(0, max))
    }

    /** A card network as its own name is written. */
    fun network(n: Network): String = when (n) {
        Network.VISA -> "Visa"
        Network.MASTERCARD -> "Mastercard"
        Network.RUPAY -> "RuPay"
        Network.AMEX -> "Amex"
        Network.DINERS -> "Diners"
    }

    /** A credit limit the user typed, in one line: `Credit limit ₹2,00,000, set by you`. */
    fun creditLimitSetByYou(limit: Paise): String = "Credit limit ${money(limit)}, set by you"

    /** A card's series-colour seed (its instrument id), shared by its glyph, breakdown bar and lounge swatch. */
    fun cardSeries(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId): Int = id.value.hashCode()

    /**
     * The one way the app writes masked digits in text: `ending 7720` (empty when there are none). A `CardGlyph` shows
     * the bare digits instead.
     */
    fun last4(digits: String): String = if (digits.isEmpty()) "" else "ending $digits"

    /** [last4] where space is tight (bill rows, the payments list, Spend's card chip): `··7720`. Give TalkBack [last4]. */
    fun tightLast4(digits: String): String = if (digits.isEmpty()) "" else "··$digits"

    /**
     * Whether an "x of y" count gets a level meter: a single step needs no picture, and more than [MAX_BARS] are left
     * to the number.
     */
    fun showsMeter(total: Int): Boolean = total in 2..MAX_BARS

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
        BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> "International lounge"
        BenefitType.AIRPORT_LOUNGE -> "Airport lounge"
        BenefitType.RAILWAY_LOUNGE -> "Railway lounge"
        BenefitType.LOUNGE_GUEST_VISIT -> "Lounge visit for a guest"
        BenefitType.GOLF_ROUND -> "Golf round"
        BenefitType.GOLF_LESSON -> "Golf lesson"
        BenefitType.MEET_AND_GREET -> "Airport assistance"
        BenefitType.AIRPORT_TRANSFER -> "Airport pick-up or drop"
        BenefitType.SPA_VISIT -> "Spa visit"
        BenefitType.MOVIE_OFFER -> "Movie offer"
        BenefitType.DINING_OFFER -> "Dining offer"
        BenefitType.CONCIERGE -> "Concierge"
        BenefitType.MEMBERSHIP -> "Membership"
        BenefitType.INSURANCE_COVER -> "Insurance"
        BenefitType.MILESTONE_REWARD -> "Milestone reward"
        BenefitType.FEE_WAIVER -> "Fee waiver"
        BenefitType.REWARD_RATE -> "Reward points"
        BenefitType.CASHBACK -> "Cashback"
        BenefitType.FUEL_SURCHARGE_WAIVER -> "Fuel surcharge waiver"
        BenefitType.WELCOME_BENEFIT -> "Welcome benefit"
        BenefitType.OTHER -> "Other"
    }

    /** The kinds of benefit in the order every screen lists them: lounges, a guest's visits, golf, airport help, then the rest. */
    private val BENEFIT_ORDER = listOf(
        BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE, BenefitType.RAILWAY_LOUNGE,
        BenefitType.LOUNGE_GUEST_VISIT, BenefitType.GOLF_ROUND, BenefitType.GOLF_LESSON, BenefitType.MEET_AND_GREET, BenefitType.AIRPORT_TRANSFER,
        BenefitType.SPA_VISIT, BenefitType.CASHBACK, BenefitType.REWARD_RATE, BenefitType.MILESTONE_REWARD, BenefitType.FEE_WAIVER,
        BenefitType.WELCOME_BENEFIT, BenefitType.FUEL_SURCHARGE_WAIVER, BenefitType.MOVIE_OFFER, BenefitType.DINING_OFFER, BenefitType.CONCIERGE,
        BenefitType.MEMBERSHIP, BenefitType.INSURANCE_COVER, BenefitType.OTHER,
    )

    fun benefitOrder(t: BenefitType): Int = BENEFIT_ORDER.indexOf(t)

    /** What several uses of a kind are called, "Golf rounds"; null for a kind that goes by its rule's own title. */
    fun benefitKind(t: BenefitType): String? = when (t) {
        BenefitType.DOMESTIC_AIRPORT_LOUNGE -> "Domestic airport lounge visits"
        BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> "International lounge visits"
        BenefitType.AIRPORT_LOUNGE -> "Airport lounge visits"
        BenefitType.RAILWAY_LOUNGE -> "Railway lounge visits"
        BenefitType.LOUNGE_GUEST_VISIT -> "Lounge visits for a guest"
        BenefitType.GOLF_ROUND -> "Golf rounds"
        BenefitType.GOLF_LESSON -> "Golf lessons"
        BenefitType.MEET_AND_GREET -> "Airport assistance"
        BenefitType.AIRPORT_TRANSFER -> "Airport pick-up or drop"
        BenefitType.SPA_VISIT -> "Spa visits"
        BenefitType.MOVIE_OFFER -> "Movie offers"
        BenefitType.DINING_OFFER -> "Dining offers"
        BenefitType.CONCIERGE -> "Concierge"
        BenefitType.MEMBERSHIP -> "Memberships"
        BenefitType.INSURANCE_COVER -> "Insurance"
        BenefitType.MILESTONE_REWARD, BenefitType.FEE_WAIVER, BenefitType.REWARD_RATE, BenefitType.CASHBACK,
        BenefitType.FUEL_SURCHARGE_WAIVER, BenefitType.WELCOME_BENEFIT, BenefitType.OTHER -> null
    }

    /** What one use of a benefit is called next to a count: "visit", "round", "lesson", else "use". */
    fun useNoun(t: BenefitType): String = when (t) {
        BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE, BenefitType.RAILWAY_LOUNGE,
        BenefitType.LOUNGE_GUEST_VISIT, BenefitType.SPA_VISIT -> "visit"
        BenefitType.GOLF_ROUND -> "round"
        BenefitType.GOLF_LESSON -> "lesson"
        else -> "use"
    }

    /** "2 visits", "1 round". */
    fun uses(n: Int, t: BenefitType): String = "$n ${useNoun(t)}" + if (n == 1) "" else "s"

    /** What a count counts inside a sentence: "2 golf rounds", "1 railway lounge visit"; without the number. */
    fun benefitNoun(t: BenefitType, n: Int): String = when (t) {
        BenefitType.LOUNGE_GUEST_VISIT -> if (n == 1) "lounge visit for a guest" else "lounge visits for a guest"
        BenefitType.MEET_AND_GREET -> if (n == 1) "use of airport assistance" else "uses of airport assistance"
        BenefitType.AIRPORT_TRANSFER -> if (n == 1) "airport pick-up or drop" else "airport pick-ups or drops"
        BenefitType.CONCIERGE, BenefitType.MEMBERSHIP, BenefitType.INSURANCE_COVER -> if (n == 1) "use" else "uses"
        else -> benefitKind(t)?.replaceFirstChar(Char::lowercase)?.let { if (n == 1) it.removeSuffix("s") else it } ?: if (n == 1) "use" else "uses"
    }

    /** What is left of a benefit with no limit. */
    const val UNLIMITED = "Unlimited"

    /** "T1" on a lounge list is "Terminal 1", "PF16" is "Platform 16"; anything else is shown as it is. */
    fun terminal(raw: String): String = when {
        TERMINAL.matches(raw) -> "Terminal " + raw.drop(1)
        PLATFORM.matches(raw) -> "Platform " + raw.drop(2)
        else -> raw
    }

    private val TERMINAL = Regex("T[0-9]+[A-Z]?")
    private val PLATFORM = Regex("PF[0-9]+")

    /**
     * The name shown for a spend category. The catalog's names are kept except where they read like a bank statement;
     * the ids, the catalog and the rules are untouched. Null or empty is a spend no category fits yet.
     */
    fun spendCategory(id: String?, catalogName: String?): String = when {
        id.isNullOrEmpty() -> NO_CATEGORY
        catalogName == null -> id.replace('_', ' ').replaceFirstChar { it.uppercase() }
        else -> when (id) {
            "telecom" -> "Phone and internet"
            "transport" -> "Cabs, metro and bus"
            "utilities" -> "Electricity, gas and water"
            "pharmacy" -> "Medicines"
            "healthcare" -> "Doctors and hospitals"
            "government" -> "Government fees"
            "tax" -> "Taxes"
            "wallet_load" -> "Money added to wallets"
            else -> catalogName
        }
    }

    /** What a spend with no category is filed under. */
    const val NO_CATEGORY = "Other"

    fun isLounge(t: BenefitType): Boolean = t == BenefitType.DOMESTIC_AIRPORT_LOUNGE ||
        t == BenefitType.INTERNATIONAL_AIRPORT_LOUNGE || t == BenefitType.AIRPORT_LOUNGE || t == BenefitType.RAILWAY_LOUNGE

    /**
     * Where a benefit stands, in two or three words. Empty for [EntitlementStatus.INFO], which has no standing to report:
     * leave the label out. Pass the rule's [period] so a missing detail can be named; only the bill date can be added.
     */
    fun status(s: EntitlementStatus, period: PeriodType? = null): String = when (s) {
        EntitlementStatus.UNLOCKED -> "Ready to use"
        EntitlementStatus.LOCKED -> "Not unlocked yet"
        EntitlementStatus.EXHAUSTED -> "Used up"
        EntitlementStatus.ACHIEVED -> "Achieved"
        EntitlementStatus.IN_PROGRESS -> "In progress"
        EntitlementStatus.MISSED -> "Missed"
        EntitlementStatus.EARNING -> "Earning"
        EntitlementStatus.CAPPED -> "Limit reached"
        EntitlementStatus.INFO -> ""
        EntitlementStatus.NEEDS_SETUP -> if (period == PeriodType.STATEMENT_CYCLE) "Add bill date" else "Needs a detail"
    }

    fun eventType(t: EventType?): String = when (t) {
        EventType.SPEND -> "Spend"
        EventType.REFUND -> "Refund"
        EventType.PAYMENT_RECEIVED -> "Payment received"
        EventType.STATEMENT_GENERATED -> "Bill"
        EventType.DUE_REMINDER -> "Bill reminder"
        EventType.BALANCE_UPDATE -> "Balance"
        EventType.FEE_CHARGED -> "Fee"
        EventType.EMI_CONVERSION -> "Changed to EMI"
        EventType.REWARD_POINTS_CREDITED -> "Reward points"
        EventType.LOUNGE_VOUCHER_ISSUED -> "Lounge voucher"
        EventType.TERMS_CHANGE -> "Card terms changed"
        null -> "Unknown"
    }

    fun billingMethod(m: BillingCycleMethod): String = when (m) {
        BillingCycleMethod.USER_OVERRIDE -> "Set by you"
        BillingCycleMethod.STATEMENT_HISTORY -> "From your bill messages"
        BillingCycleMethod.DUE_DATE_MINUS_GRACE -> "Worked out from your due dates"
        BillingCycleMethod.NONE -> "Not known yet"
    }

    /** Confidence 0.0..1.0 as a whole percentage. Shown only in advanced settings (D23). */
    fun percent(c: Double): String = "${(c.coerceIn(0.0, 1.0) * 100).toInt()}%"

    fun llmAvailability(a: LlmAvailability?): String = when (a) {
        LlmAvailability.AVAILABLE -> "Works on this phone"
        LlmAvailability.DOWNLOADABLE -> "Works on this phone after a download"
        LlmAvailability.UNAVAILABLE -> "Not available on this phone"
        null -> "Checking…"
    }

    fun ordinalDay(d: Int): String {
        val suffix = if (d in 11..13) "th" else when (d % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$d$suffix"
    }
}
