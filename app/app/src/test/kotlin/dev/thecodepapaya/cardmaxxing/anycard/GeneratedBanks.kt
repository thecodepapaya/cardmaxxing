package dev.thecodepapaya.cardmaxxing.anycard

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

// Invented banks, cards and bank messages for the any-bank, any-card property tests (P34 to P36). Everything is drawn
// from a seeded generator: no bank, card, sender header or message here is real or copied from one, and no bank name
// appears in a list the app's code could have been fitted to. The wording of the messages is the grammar of
// docs/specs/fixtures/generic (phone-data-model.md 8.5 and 8.6), with generated values.

/** The seed of the generated fixture matrix (work-packages.md section 1); every world here is derived from it. */
const val ANY_CARD_SEED = 20261225

/** The day every generated world is looked at: messages run from late November to the day before. */
val WORLD_TODAY: LocalDate = LocalDate.of(2026, 12, 25)
val WORLD_NOW: Instant = WORLD_TODAY.atTime(LocalTime.of(18, 0)).atZone(INDIA).toInstant()

/** One card or account of a generated bank. [digits] are unique in a world, so "one card per ending" can be counted. */
data class GenCard(val bank: GenBank, val kind: InstrumentKind, val digits: String) {
    override fun toString(): String = "${bank.shortName} $kind $digits"
}

/**
 * A bank nobody listed. [keys] are its DLT sender ids as 5.1 normalises them (most banks have one, some two);
 * [headers] are the raw addresses its messages arrive from, each of which normalises to one of [keys].
 */
class GenBank(
    val index: Int,
    /** "Vormith Co-operative Bank". */
    val name: String,
    /** "Vormith". */
    val shortName: String,
    val keys: List<String>,
    val headers: Map<String, List<String>>,
    /** The catalog issuer id this bank has, or would get if somebody listed it. */
    val issuerId: String = "g" + shortName.lowercase(),
) {
    lateinit var cards: List<GenCard>

    override fun toString(): String = "$name $keys"
}

/** What a message must leave on the phone. */
sealed interface Effect {
    data class Spend(val amount: Paise) : Effect
    data class Refund(val amount: Paise) : Effect
    data class Payment(val amount: Paise) : Effect
    data class Statement(val totalDue: Paise, val minimumDue: Paise?, val dueDate: LocalDate?, val statementDate: LocalDate?) : Effect
    data class Due(val dueDate: LocalDate, val totalDue: Paise?) : Effect
    data object Balance : Effect

    /** Kept for the review queue, but no rule may make an event of it (a fee, an EMI: 8.6 declines them). */
    data object KeptUnread : Effect
}

/**
 * One generated message. [effect] null: nothing of it may be stored (a code, an offer, a payment that failed or has
 * not happened, a personal number, a business that is not a bank). [admitsAlone]: it passes the admission gate by
 * itself (8.5), so it can teach the phone its sender; a bill or a balance cannot.
 */
data class GenMessage(
    val header: String,
    val body: String,
    val at: Instant,
    val card: GenCard?,
    val effect: Effect?,
    val admitsAlone: Boolean,
    val what: String,
    /** Promotional wording: kept, for review, only from a sender a list of cards names. */
    val promotional: Boolean = false,
) {
    val key: String? get() = card?.bank?.keys?.firstOrNull { k -> card.bank.headers.getValue(k).contains(header) }
}

/**
 * What a phone must have kept of a world's messages: [read] (the list itself) went through the parse order; [held] are
 * stored but wait, with no card and no event, because their sender has sent only one message like a bank's (8.5).
 * [waited] were held when they arrived and were read when the next one confirmed their sender.
 */
class Kept(private val read: List<GenMessage>, val held: List<GenMessage>, val waited: Set<GenMessage> = emptySet()) : List<GenMessage> by read {
    override fun equals(other: Any?): Boolean = read == other
    override fun hashCode(): Int = read.hashCode()
    override fun toString(): String = read.toString()
}

/**
 * The messages of [read] that count (8.7, "Own reports"): per card, those of senders in [listed] when one of them wrote; else of
 * the senders the card among [cards] names, or was found from; else of the one that wrote first.
 */
fun counted(read: List<GenMessage>, cards: List<Instrument>, listed: Set<String>): List<GenMessage> {
    fun hasEvent(m: GenMessage) = m.effect != null && m.effect != Effect.KeptUnread
    val counts = read.filter(::hasEvent).groupBy { it.card!! }.mapValues { (card, all) ->
        val keys = all.mapTo(HashSet()) { it.key!! }
        val stored = cards.firstOrNull { it.last4 == card.digits }
        val named = stored?.countedSenders.orEmpty().ifEmpty { listOfNotNull(IssuerKeys.senderOf(stored?.issuerId)) }
        keys.intersect(listed).ifEmpty { keys.intersect(named.toSet()) }.ifEmpty { setOf(all.minWith(compareBy({ it.at }, { it.key })).key!!) }
    }
    return read.filter { !hasEvent(it) || it.key in counts.getValue(it.card!!) }
}

class GenWorld(val seed: Int, val banks: List<GenBank>, val messages: List<GenMessage>) {
    val cards: List<GenCard> get() = banks.flatMap { it.cards }
    val keys: Set<String> get() = banks.flatMapTo(LinkedHashSet()) { it.keys }

    /** Messages nothing of which may be stored, whoever knows their sender. */
    val dropped: List<GenMessage> get() = messages.filter { it.effect == null }

    /** Kept from [key], once the phone knows it: promotional wording beside a payment only from a sender in [listed]. */
    private fun GenMessage.keptOnceKnown(listed: Set<String>) = effect != null && (key in listed || !promotional)

    /**
     * What an inbox import leaves, which reads the inbox once more for the senders it learned (8.1): all that have an
     * effect, from a key a list of cards names ([listed]) or one that two transactions in the inbox confirm (8.5).
     */
    fun keptOnImport(listed: Set<String> = emptySet()): Kept {
        val alone = messages.filter { it.effect != null && it.admitsAlone && it.key != null && it.key !in listed }.groupBy { it.key!! }
        val confirmed = alone.filterValues { ms -> ms.distinctBy { it.body }.size > 1 }.keys
        return Kept(
            read = messages.filter { it.key != null && (it.key in listed || it.key in confirmed) && it.keptOnceKnown(listed) },
            held = alone.filterKeys { it !in confirmed }.values.flatten(),
        )
    }

    /**
     * What is left when each arrives alone, with no inbox import to go back over: a bill is kept only once two
     * transactions have confirmed the sender (8.5), unless [listed] holds the key; the first of the two is read then.
     */
    fun keptOnArrival(listed: Set<String> = emptySet()): Kept {
        val confirmed = listed.toMutableSet()
        val held = LinkedHashMap<String, GenMessage>()
        val waited = HashSet<GenMessage>()
        val read = HashSet<GenMessage>()
        for (m in messages) {
            val key = m.key ?: continue
            if (m.effect == null) continue
            if (key !in confirmed) {
                if (!m.admitsAlone) continue
                val first = held.remove(key)
                if (first == null) {
                    held[key] = m
                    continue
                }
                read += first
                waited += first
                confirmed += key
            }
            if (m.keptOnceKnown(listed)) read += m
        }
        return Kept(messages.filter { it in read }, held.values.toList(), waited)
    }
}

/** Builds [GenWorld]s. The same seed always gives the same world. */
class WorldGenerator(private val seed: Int, private val reservedKeys: Set<String> = emptySet(), private val reservedDigits: Set<String> = emptySet()) {
    private val rnd = Random(seed)
    private val usedNames = HashSet<String>()
    private val usedKeys = HashSet<String>(reservedKeys)
    private val usedDigits = HashSet<String>(reservedDigits)
    private val usedAmounts = HashSet<Long>()
    private var refs = 0

    private fun <T> pick(items: List<T>): T = items[rnd.nextInt(items.size)]
    private fun chance(percent: Int): Boolean = rnd.nextInt(100) < percent

    // ------------------------------------------------------------------------------------------ banks

    private fun bankName(): Pair<String, String> {
        while (true) {
            val short = pick(NAME_STARTS) + pick(NAME_ENDS)
            if (usedNames.add(short)) return "$short ${pick(BANK_KINDS)}" to short
        }
    }

    /** A valid DLT sender id (5.1: 2 to 20 of A-Z and 0-9) with a letter: six letters, 3 to 9 letters, or letters and digits. */
    private fun senderKey(): String {
        while (true) {
            val key = when (rnd.nextInt(100)) {
                in 0..54 -> letters(6)
                in 55..84 -> letters(3 + rnd.nextInt(7))
                else -> (letters(2 + rnd.nextInt(4)) + rnd.nextInt(10, 100) + if (chance(40)) letters(1 + rnd.nextInt(2)) else "")
            }
            if (key in STOP_WORDS || key.any { it.isDigit() }.not() && key.length < 3) continue
            // No key contains another: the tests look for a key inside screen text.
            if (usedKeys.any { it in key || key in it }) continue
            usedKeys += key
            return key
        }
    }

    private fun letters(n: Int): String = buildString { repeat(n) { append('A' + rnd.nextInt(26)) } }

    /** Raw addresses that normalise to [key]: operator prefix or none, a category suffix that is not P or G or none, either case, an inner hyphen. */
    private fun headersFor(key: String): List<String> {
        val out = LinkedHashSet<String>()
        while (out.size < 3) {
            val prefix = if (chance(85)) "" + pick(PREFIX_CHARS) + pick(PREFIX_CHARS) + "-" else ""
            val suffix = pick(listOf("", "-S", "-S", "-T", "-T", "-X", "-A", "-K"))
            val body = if (prefix.isNotEmpty() && key.length >= 6 && chance(15)) key.substring(0, 3) + "-" + key.substring(3) else key
            val header = (prefix + body + suffix).let { if (chance(20)) it.lowercase() else it }
            out += header
        }
        return out.toList()
    }

    private fun digits(n: Int = 4): String {
        while (true) {
            val d = buildString { repeat(n) { append('0' + rnd.nextInt(10)) } }
            if (usedDigits.add(d)) return d
        }
    }

    /** A bank with the name, issuer id and sender keys a list of cards gives it, and one generated card of each of [kinds]. */
    fun listedBank(index: Int, name: String, shortName: String, issuerId: String, keys: List<String>, kinds: List<InstrumentKind>): GenBank {
        usedKeys += keys
        val bank = GenBank(index, name, shortName, keys, keys.associateWith(::headersFor), issuerId)
        bank.cards = kinds.map { GenCard(bank, it, digits()) }
        return bank
    }

    fun bank(index: Int, cardCount: Int? = null): GenBank {
        val (name, short) = bankName()
        val keys = if (chance(30)) listOf(senderKey(), senderKey()) else listOf(senderKey())
        val bank = GenBank(index, name, short, keys, keys.associateWith(::headersFor))
        val n = cardCount ?: rnd.nextInt(0, 4)
        bank.cards = (0 until n).map {
            val kind = when (rnd.nextInt(10)) {
                in 0..5 -> InstrumentKind.CREDIT_CARD
                in 6..7 -> InstrumentKind.DEBIT_CARD
                else -> InstrumentKind.BANK_ACCOUNT
            }
            GenCard(bank, kind, digits())
        }
        return bank
    }

    // ------------------------------------------------------------------------------------------ values

    private fun amount(maxRupees: Int = 40_000, minRupees: Int = 60): Paise {
        while (true) {
            val paise = rnd.nextInt(minRupees, maxRupees) * 100L + if (chance(40)) rnd.nextInt(1, 100) else 0
            if (usedAmounts.add(paise)) return Paise(paise)
        }
    }

    private fun grouped(rupees: Long): String {
        val s = rupees.toString()
        if (s.length <= 3) return s
        val head = s.dropLast(3)
        return head.reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
    }

    /** The figure as banks print it: a currency mark before or after, grouped or not, with or without decimals. */
    private fun money(p: Paise): String {
        val rupees = p.value / 100
        val paise = p.value % 100
        val whole = if (chance(70)) grouped(rupees) else rupees.toString()
        val number = if (paise != 0L || chance(40)) "$whole.${paise.toString().padStart(2, '0')}" else whole
        return when (rnd.nextInt(8)) {
            0 -> "Rs.$number"
            1 -> "Rs $number"
            2 -> "Rs. $number"
            3 -> "INR $number"
            4 -> "INR$number"
            5 -> "₹$number"
            6 -> "₹ $number"
            else -> "$number INR"
        }
    }

    private fun date(d: LocalDate): String = d.format(pick(DATE_FORMATS))
    private fun ref(): String = "60011" + (1_000_000 + (refs++)).toString()
    private fun cardMask(c: GenCard): String = pick(listOf("XX", "x", "*", "**", "ending ", "ending with ")) + c.digits
    private fun accountMask(c: GenCard): String = pick(listOf("A/c XX", "A/c *", "A/c ending ")) + c.digits
    private fun footer(): String = pick(listOf("", "", " Not you? Call 18000000002.", " Never share your OTP or PIN with anyone.",
        " If not done by you, call 18000000002.", " Not you? SMS BLOCK to 5600000.", " To dispute, visit https://bank.example/d"))
    private fun greeting(): String = pick(listOf("", "", "", "Dear Customer, ", "Dear Cardmember, ", "Hello Member, ", "Dear Sir/Madam, "))
    private fun signOff(c: GenCard): String = if (chance(25)) " - ${c.bank.name}" else ""

    // ------------------------------------------------------------------------------------------ messages

    private class Draft(val body: String, val effect: Effect?, val admitsAlone: Boolean, val what: String, val promotional: Boolean = false)

    private fun spend(c: GenCard, on: LocalDate): Draft {
        val a = amount()
        val m = money(a)
        val shop = pick(SHOPS)
        val d = date(on)
        val body = when (c.kind) {
            InstrumentKind.CREDIT_CARD -> when (rnd.nextInt(6)) {
                0 -> "$m spent on ${c.bank.name} Credit Card ${cardMask(c)} at $shop on $d."
                1 -> "Credit card ${cardMask(c)}: $m spent at $shop on $d. Avl limit ${money(amount(900_000))}."
                2 -> "$m paid using credit card ${cardMask(c)} to $shop. Available limit ${money(amount(900_000))}."
                3 -> "Purchase of $m on credit card ${cardMask(c)} at $shop on $d."
                4 -> "$m spent on credit card ${cardMask(c)}. Total outstanding ${money(amount(900_000))}."
                else -> "Credit card ${cardMask(c)}: $m debited on $d. Total outstanding ${money(amount(900_000))}."
            }
            InstrumentKind.DEBIT_CARD -> when (rnd.nextInt(4)) {
                0 -> "Debit card ${cardMask(c)}: purchase of $m on $d. Bal ${money(amount(900_000))}."
                1 -> "Purchase of $m on debit card ${cardMask(c)} at $shop on $d."
                2 -> "Debit card ${cardMask(c)}: $m withdrawn via ATM on $d. Bal ${money(amount(900_000))}."
                else -> "$m withdrawn using debit card ${cardMask(c)} via ATM on $d."
            }
            InstrumentKind.BANK_ACCOUNT -> when (rnd.nextInt(4)) {
                0 -> "${accountMask(c)}: $m debited via IMPS to ${pick(PEOPLE)} on $d. Ref ${ref()}."
                1 -> "$m debited from ${accountMask(c)} via UPI at $shop. RRN ${ref()}."
                2 -> "$m debited from ${accountMask(c)} via NEFT on $d. Avl bal ${money(amount(900_000))}."
                else -> "${accountMask(c)}: $m spent at $shop on $d. Bal ${money(amount(900_000))}."
            }
        }
        return Draft(greeting() + body + footer() + signOff(c), Effect.Spend(a), true, "spend")
    }

    private fun refund(c: GenCard, on: LocalDate): Draft {
        val a = amount(5_000)
        val m = money(a)
        val shop = pick(SHOPS)
        val body = when (c.kind) {
            InstrumentKind.CREDIT_CARD -> if (chance(50)) "$m refunded on credit card ${cardMask(c)} at $shop on ${date(on)}." else "Credit card ${cardMask(c)}: $m refunded at $shop."
            InstrumentKind.DEBIT_CARD -> "$m refunded on debit card ${cardMask(c)} at $shop on ${date(on)}. Avl bal ${money(amount(900_000))}."
            InstrumentKind.BANK_ACCOUNT -> "Refunded at $shop on ${date(on)} in ${accountMask(c)}: $m."
        }
        return Draft(greeting() + body + footer(), Effect.Refund(a), true, "refund")
    }

    private fun received(c: GenCard, on: LocalDate): Draft {
        val a = amount(20_000)
        val m = money(a)
        val body = when (c.kind) {
            InstrumentKind.CREDIT_CARD -> "Credit card ${cardMask(c)}: $m received from ${pick(PEOPLE)} on ${date(on)}."
            InstrumentKind.DEBIT_CARD -> return spend(c, on)
            InstrumentKind.BANK_ACCOUNT -> if (chance(50)) {
                "${accountMask(c)}: $m received via NEFT from ${pick(PEOPLE)} on ${date(on)}. UTR ${ref()}. Available balance ${money(amount(900_000))}."
            } else {
                "${accountMask(c)}: $m credited on ${date(on)}. Bal ${money(amount(900_000))}."
            }
        }
        return Draft(greeting() + body + footer(), Effect.Payment(a), true, "payment received")
    }

    private fun statement(c: GenCard, on: LocalDate, due: LocalDate): Draft {
        // More than any refund here, so no refund can settle the bill.
        val total = amount(90_000, 10_000)
        val min = Paise((total.value / 2000) * 100 + 100)
        return when (rnd.nextInt(3)) {
            0 -> Draft(
                "Your credit card ${cardMask(c)} statement dated ${date(on)} is generated. Total due ${money(total)}, minimum due ${money(min)}, pay by ${date(due)}.",
                Effect.Statement(total, min, due, on), false, "statement",
            )
            1 -> Draft(
                "Statement generated for credit card ${cardMask(c)}. Total due ${money(total)}. Minimum due ${money(min)}." + footer(),
                Effect.Statement(total, min, null, null), false, "statement",
            )
            else -> Draft(
                "Credit card ${cardMask(c)} statement is ready. Amount due ${money(total)}. Min due ${money(min)}." + footer(),
                Effect.Statement(total, min, null, null), false, "statement",
            )
        }
    }

    private fun reminder(c: GenCard, due: LocalDate): Draft {
        val total = amount(90_000)
        return when (rnd.nextInt(3)) {
            0 -> Draft("Payment for credit card ${cardMask(c)} is due on ${date(due)}. Amount due ${money(total)}.", Effect.Due(due, total), false, "due reminder")
            1 -> Draft("Pay by ${date(due)}. Total due ${money(total)} on credit card ${cardMask(c)}.", Effect.Due(due, total), false, "due reminder")
            else -> Draft("Payment for credit card ${cardMask(c)} is due on ${date(due)}." + footer(), Effect.Due(due, null), false, "due reminder")
        }
    }

    private fun balance(c: GenCard): Draft = Draft(
        when (c.kind) {
            InstrumentKind.CREDIT_CARD -> "Credit card ${cardMask(c)}: Available limit ${money(amount(900_000))}."
            InstrumentKind.DEBIT_CARD -> "Debit card ${cardMask(c)}: Avl bal ${money(amount(900_000))}."
            InstrumentKind.BANK_ACCOUNT -> "${accountMask(c)}: Available balance ${money(amount(900_000))}."
        },
        Effect.Balance, false, "balance",
    )

    private fun unread(c: GenCard): Draft? = when (c.kind) {
        InstrumentKind.CREDIT_CARD -> Draft(
            if (chance(50)) "Late payment fee of ${money(amount(900))} charged on credit card XX${c.digits}." else "Txn of ${money(amount())} on credit card XX${c.digits} converted to EMI.",
            Effect.KeptUnread, true, "fee or EMI",
        )
        else -> null
    }

    /** Wordings that must leave nothing: every kind of 8.5's negative rules, the codes and the offers. */
    private fun negative(c: GenCard, on: LocalDate): Draft {
        val m = money(amount())
        val shop = pick(SHOPS)
        val card = if (c.kind == InstrumentKind.DEBIT_CARD) "debit card XX${c.digits}" else "credit card XX${c.digits}"
        val account = "A/c XX${c.digits}"
        val it = if (c.kind == InstrumentKind.BANK_ACCOUNT) account else card
        val from = if (c.kind == InstrumentKind.BANK_ACCOUNT) "from $account" else "on $card"
        val roll = rnd.nextInt(16)
        // 8.5: offer wording always fails for a sender nobody listed, learned or not, but beside a completed money event
        // from a listed one it is kept for review (never an event): the rules lean towards keeping.
        if (roll == 15) return Draft("Pre-approved offer on $it: $m cashback credited on your next purchase. Apply now.", Effect.KeptUnread, false, "offer beside a money event", promotional = true)
        val body = when (roll) {
            0 -> "OTP for txn of $m $from is 482913. Never share it with anyone."
            1 -> "482913 is your OTP for transaction of $m $from at $shop."
            2 -> "Txn of $m $from at $shop declined."
            3 -> "Payment of $m $from to $shop failed."
            4 -> "$m will be debited from $it on ${date(on.plusDays(3))}."
            5 -> "Mandate created for $m on $it towards $shop."
            6 -> "You have a pre-approved loan of up to $m on $it. Apply now."
            7 -> "Your transaction of $m $from was not successful."
            8 -> "Purchase of $m $from was not processed."
            9 -> "We were unable to process your txn of $m $from."
            10 -> "Transaction of $m $from cancelled."
            11 -> "Txn of $m $from not done, insufficient funds."
            12 -> "$m will be auto-debited from $it on ${date(on.plusDays(5))}."
            13 -> "Payment of $m $from to $shop is scheduled."
            14 -> "Your request to pay $m $from is received."
            else -> "Your request to pay $m $from is received."
        }
        return Draft(body, null, false, "negative")
    }

    private fun at(day: LocalDate, minute: Int): Instant = day.atTime(LocalTime.of(9, 0)).plusMinutes(minute.toLong()).atZone(INDIA).toInstant()

    /**
     * The messages of [banks], oldest first, with noise between them: for each card a first transaction, then spends,
     * a refund, money received, a bill with its reminder, a balance, and messages that must leave nothing; from
     * personal numbers and from businesses that are not banks, text that reads like a bank's.
     */
    fun messages(banks: List<GenBank>, noise: Boolean = true, billsFirst: Boolean = true): List<GenMessage> {
        val out = mutableListOf<GenMessage>()
        var minute = 0
        fun add(c: GenCard, day: LocalDate, draft: Draft, header: String? = null) {
            val key = pick(c.bank.keys)
            out += GenMessage(header ?: pick(c.bank.headers.getValue(key)), draft.body, at(day, minute++ % 480), c, draft.effect, draft.admitsAlone, draft.what, draft.promotional)
        }
        for (bank in banks) {
            for (c in bank.cards) {
                val start = LocalDate.of(2026, 11, 26).plusDays(rnd.nextInt(0, 4).toLong())
                val statementDay = LocalDate.of(2026, 12, 9).plusDays(rnd.nextInt(0, 9).toLong())
                val due = statementDay.plusDays(18)
                // Some banks' bill is the oldest message in the inbox: kept only because the inbox is read once more (8.1).
                // The first credit card has one for certain, so no seed leaves the case out.
                val certain = banks.flatMap { it.cards }.firstOrNull { it.kind == InstrumentKind.CREDIT_CARD } === c
                if (billsFirst && c.kind == InstrumentKind.CREDIT_CARD && (certain || chance(30))) add(c, LocalDate.of(2026, 11, 20), balance(c))
                add(c, start, spend(c, start))
                repeat(rnd.nextInt(2, 6)) {
                    val day = LocalDate.of(2026, 12, 1).plusDays(rnd.nextInt(0, 24).toLong())
                    add(c, day, spend(c, day))
                }
                if (chance(60)) LocalDate.of(2026, 12, 2).plusDays(rnd.nextInt(0, 22).toLong()).let { add(c, it, refund(c, it)) }
                // Money received on a credit card comes before its bill, so the bill below is still owed in full.
                if (chance(50)) start.plusDays(rnd.nextInt(1, 8).toLong()).let { add(c, it, received(c, it)) }
                if (c.kind == InstrumentKind.CREDIT_CARD) {
                    add(c, statementDay, statement(c, statementDay, due))
                    if (chance(60)) add(c, statementDay.plusDays(3), reminder(c, due))
                    if (chance(40)) unread(c)?.let { add(c, statementDay.plusDays(1), it) }
                }
                if (chance(50)) add(c, LocalDate.of(2026, 12, 20), balance(c))
                repeat(rnd.nextInt(1, 4)) {
                    val day = LocalDate.of(2026, 12, 3).plusDays(rnd.nextInt(0, 20).toLong())
                    add(c, day, negative(c, day))
                }
                // The bank's promotional header, with text that would otherwise count.
                if (chance(50)) {
                    val day = LocalDate.of(2026, 12, 12)
                    val promo = spend(c, day)
                    add(c, day, Draft(promo.body, null, false, "promotional header"), header = "AD-${bank.keys.first()}-P")
                }
            }
        }
        if (noise) out += noise(banks)
        return out.sortedBy { it.at }
    }

    /** Messages no phone may keep anything of, whatever they say. Digits and amounts are drawn so they collide with no card. */
    private fun noise(banks: List<GenBank>): List<GenMessage> {
        val out = mutableListOf<GenMessage>()
        var minute = 500
        fun add(header: String, body: String, what: String) {
            out += GenMessage(header, body, at(LocalDate.of(2026, 12, 1).plusDays(rnd.nextInt(0, 24).toLong()), minute++), null, null, false, what)
        }
        val someCard = banks.flatMap { it.cards }.firstOrNull()
        repeat(6) {
            val m = money(amount())
            val tail = digits()
            // A person, in words a bank would use, and with a real card's digits when there is one.
            add(pick(PERSONAL), "Hi, I sent you $m from my A/c XX$tail for lunch.", "personal number")
            add(pick(PERSONAL), "$m spent on credit card XX${someCard?.digits ?: tail} at ${pick(SHOPS)} on ${date(LocalDate.of(2026, 12, 10))}.", "personal number")
            // Businesses that are not banks and say nothing a bank says.
            val stranger = "AD-" + senderKey() + "-S"
            add(stranger, "Your parcel is out for delivery today.", "not admitted")
            add(stranger, "Your OTP is 482913. Do not share it.", "not admitted")
            add(stranger, "Order confirmed. $m paid at ${pick(SHOPS)}. Thank you.", "not admitted")
            add("VM-" + senderKey() + "-P", "$m spent on credit card XX$tail at ${pick(SHOPS)}.", "promotional header")
            add("JD-" + senderKey() + "-G", "$m credited to A/c XX$tail towards subsidy.", "government header")
            add("5566", "$m debited from A/c XX$tail.", "short code")
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ businesses that are not banks

    /** One business that is not a bank, with what it sends about a card of the user's. */
    class OtherSender(val what: String, val key: String, val card: GenCard, val messages: List<GenMessage>)

    /**
     * Businesses of every kind this can think of, each writing three times about the user's card or account: a mobile
     * operator, an insurer, a fund house, a bill-payment app, a wallet, a lender, a shop, a cab. The first kinds tell a
     * payment from their own side, so nothing of theirs may be kept. Shops and the like word it as a bank does: those
     * may be read, but [bankSpends], what the bank says was spent, is all that may count. They repeat amounts of
     * [bankSpends] and use others too. What they send is in no list: none of these names or wordings is known to the app.
     */
    fun otherSenders(cards: List<GenCard>, bankSpends: Map<GenCard, List<GenMessage>> = emptyMap(), from: LocalDate = LocalDate.of(2026, 12, 2)): List<OtherSender> {
        var minute = 30
        fun on(c: GenCard): String {
            val mask = pick(listOf("XX", "ending ", "xx")) + c.digits
            val bank = if (chance(40)) c.bank.name + " " else ""
            return when (c.kind) {
                InstrumentKind.CREDIT_CARD -> "${bank}Credit Card $mask"
                InstrumentKind.DEBIT_CARD -> "${bank}Debit Card $mask"
                InstrumentKind.BANK_ACCOUNT -> "${bank}A/c $mask"
            }
        }
        fun amountFor(c: GenCard): Paise =
            bankSpends[c].orEmpty().takeIf { it.isNotEmpty() && chance(60) }?.let { (pick(it).effect as Effect.Spend).amount } ?: amount()
        fun thing() = pick(listOf("XX", "ending ", "no. ")) + "9" + digits(4)
        return cards.flatMap { c ->
            OTHER_SIDE.map { it to false }.shuffled(rnd).take(5).plus(OWN_SIDE.map { it to true }.shuffled(rnd).take(2)).map { (kind, ownSide) ->
                val key = senderKey()
                val headers = headersFor(key)
                val sent = (0 until 3).map { n ->
                    val a = amountFor(c)
                    // A business the phone may come to read also sends one from the other side.
                    val wording = if (ownSide && n == 2) pick(pick(OTHER_SIDE).second) else pick(kind.second)
                    val body = wording.replace("{m}", money(a)).replace("{card}", on(c)).replace("{thing}", thing())
                        .replace("{left}", money(amount(9_000))).replace("{shop}", pick(SHOPS)).replace("{ref}", ref())
                    val refund = "efund" in body
                    val effect = if (ownSide && n < 2) (if (refund) Effect.Refund(a) else Effect.Spend(a)) else null
                    GenMessage(pick(headers), body, at(from.plusDays(rnd.nextInt(0, 20).toLong()), minute++ % 480), null, effect, effect != null, kind.first)
                }
                OtherSender(kind.first, key, c, sent)
            }
        }
    }

    /** A message about [c] that states what is available on it, from each of its bank's senders. */
    fun availableFromEach(c: GenCard, on: LocalDate): List<GenMessage> = c.bank.keys.mapIndexed { n, key ->
        val d = balance(c)
        GenMessage(pick(c.bank.headers.getValue(key)), d.body, at(on, 480 + n), c, d.effect, d.admitsAlone, d.what)
    }

    /** A later message about [c]: a spend dated [on], from one of the bank's headers. */
    fun laterSpend(c: GenCard, on: LocalDate, minute: Int = 0, from: String? = null): GenMessage {
        val key = from ?: pick(c.bank.keys)
        val d = spend(c, on)
        return GenMessage(pick(c.bank.headers.getValue(key)), d.body, at(on, 600 + minute), c, d.effect, true, d.what)
    }

    fun world(bankCount: Int, noise: Boolean = true, cardsEach: Int? = null, startIndex: Int = 0): GenWorld {
        val banks = (0 until bankCount).map { bank(startIndex + it, cardsEach) }
        return GenWorld(seed, banks, messages(banks, noise))
    }

    companion object {
        private val NAME_STARTS = listOf("Qua", "Zel", "Vor", "Mip", "Tov", "Yex", "Dru", "Fen", "Hob", "Jix", "Kal", "Bry", "Osk", "Ulm", "Wex", "Gry")
        private val NAME_ENDS = listOf("dara", "lune", "mith", "rond", "sage", "tine", "vale", "wick", "holt", "mere")
        private val BANK_KINDS = listOf("Bank", "Bank Ltd", "Small Finance Bank", "Co-operative Bank", "Payments Bank", "Gramin Bank")
        private val SHOPS = listOf("ACME STORE", "Blue Kettle Cafe", "Blue Kettle Cafe Pvt Ltd", "Pine Lane Grocers", "Harbour Books", "Lantern Pharmacy", "ORBIT FUELS")

        /** A payment told from the side of whoever was paid, or about something that is no card or account of a bank's. */
        private val OTHER_SIDE = listOf(
            "mobile operator" to listOf("{m} received via {card} for your mobile bill. Thank you.", "Recharge of {m} successful. Payment received using {card}.", "Payment of {m} received through {card} for your postpaid number."),
            "insurer" to listOf("Premium of {m} received via {card} for policy {thing}.", "We have received {m} from your {card} towards policy {thing}. Thank you."),
            "fund house" to listOf("{m} received from your {card} towards SIP in folio {thing}.", "Purchase of units: {m} received from {card}. Folio {thing}."),
            "bill-payment app" to listOf("{m} paid towards your {card}. Txn id {ref}.", "Payment of {m} sent to your {card} successfully. Ref {ref}."),
            "wallet" to listOf("{m} added to your wallet from {card}. Wallet balance {left}.", "Wallet a/c {thing} credited with {m} via {card}. Avl bal {left}."),
            "lender" to listOf("EMI of {m} received for loan a/c {thing} from your {card}.", "{m} received towards loan account {thing} via {card}. Outstanding {left}."),
            "toll tag" to listOf("FASTag recharged: {m} received from {card}. Avl bal {left}.", "{m} credited to FASTag {thing} using {card}. Available balance {left}."),
            "utility" to listOf("Payment of {m} received from {card} for consumer {thing}.", "{m} received against bill {ref} by {card}. Thank you."),
            "broker" to listOf("{m} received from your {card} in trading a/c {thing}. Avl bal {left}.", "Funds added: {m} credited to demat account {thing} from {card}."),
            "provident fund" to listOf("{m} credited to your EPF a/c {thing}. Available balance {left}.", "Contribution of {m} received in PF account {thing}."),
            "gift card" to listOf("Gift card {thing} credited with {m} from {card}. Available balance {left}."),
        )

        /** Businesses that say what a bank says: the money left the user's card, or came back to it. */
        private val OWN_SIDE = listOf(
            "shop" to listOf("{m} paid using {card} at {shop}. Thank you for shopping with us.", "{m} paid with {card} at {shop}. Order {ref}."),
            "cab" to listOf("{m} charged on {card} for your ride.", "Trip ended. {m} debited from {card}."),
            "food app" to listOf("{m} paid from {card} to {shop}. Ref {ref}."),
            "travel site" to listOf("{m} refunded to your {card} by {shop}.", "Refund of {m} credited to {card} for {shop}."),
            "subscription" to listOf("{m} charged to {card} at {shop}."),
        )
        private val PEOPLE = listOf("TEST USER", "Sample Person")
        private val PERSONAL = listOf("9000000001", "+919000000001", "+919000000002")
        private val PREFIX_CHARS = ("ABCDEFGHJKLMNPQRSTUVWXYZ" + "0123456789").toList()

        /** Dates with no space in them, so a date can stand anywhere in a sentence (fixtures README, "How the messages are kept unambiguous"). */
        private val DATE_FORMATS = listOf(
            "dd-MM-yy", "dd-MM-yyyy", "dd/MM/yy", "dd/MM/yyyy", "dd-MMM-yy", "dd-MMM-yyyy", "ddMMMyy", "ddMMMyyyy", "yyyy-MM-dd", "dd.MM.yy", "dd.MM.yyyy",
        ).map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

        /** Upper-case words of the messages and screens: a sender key equal to one could be mistaken for it in a test. */
        private val STOP_WORDS = setOf(
            "UPI", "ATM", "EMI", "INR", "OTP", "PIN", "RRN", "UTR", "REF", "TXN", "BAL", "AVL", "NEFT", "IMPS", "RTGS", "CARD", "BANK", "ACME", "STORE", "ORBIT",
            "FUELS", "TEST", "USER", "CALL", "FROM", "MIN", "DUE", "PAY", "NOT", "YOU", "THE", "AND", "FOR", "VISA", "RUPAY",
        )
    }
}
