package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant

/**
 * Finds money the user moved to a card or account of their own (P94, phone-data-model.md 8.2) and turns the debit from a
 * [Spend] into an [OwnTransfer]. The last step of [CountedEvents].
 *
 * The debit is on a bank account, the credit is a [PaymentReceived] on another account or on a credit card, both of
 * the same amount: in rupees, or the same figure in the same other currency. They are one movement when
 *
 * - both messages print the same reference; or, for a card only,
 * - the card's message arrived from [EARLY] before to [WINDOW] after the debit's, no two references disagree, and the debit
 *   is neither a cash withdrawal nor a purchase from a shop with a known category.
 *
 * Hiding changes nothing here (P104): a hidden card, account or wallet is still a known one, as either side. So money that went there by this
 * evidence does not turn into spend when it is hidden, and a bill a hidden account paid is not taken for an equal payment of another one.
 * What a hidden wallet is sent after it was hidden is spend, because its messages are no longer read.
 *
 * And each is the other's only match, else neither is joined. Time and amount alone never join two accounts: friends send
 * each other equal amounts, and nothing in the messages tells that from a transfer of one's own. On a card only a message
 * that speaks of a payment counts ([PaymentReceived.step]), because shops' refunds and cashback are told as credits too.
 *
 * Money put in the user's own wallet (P95) needs more: the wallet's message arrived within the same times and is no gift of the
 * provider's ([PaymentReceived.promotional]); the debit names the provider, or is in the category [WALLET_LOAD], or both
 * messages print the same reference; and the wallet has told of at least one payment. A wallet that never tells what it paid would
 * make the money vanish from every total. From an account the debit becomes an [OwnTransfer]; from a card it stays the card's
 * [Spend], because the bill, the limit and the card's own conditions count it, and gets [Spend.loadedTo].
 *
 * The user has the last word (P98): a debit they said is a spend is never a side of any join, so it stays a plain [Spend] and
 * its credit is free for the debit it does belong to, but one that prints the same reference as that debit only for another debit
 * with that reference: else the answer would join, or part, payments it is not about. [Spend.saidNotTo] says what it would be without that answer.
 *
 * Pure; the result does not depend on the order of the input, which it preserves.
 */
object OwnTransfers {
    private class Side<E : Event>(val event: E, val reference: String?, val arrived: Instant)

    /** [saidSpends]: the debits the user said are spends. */
    fun mark(events: List<Event>, instruments: List<Instrument>, saidSpends: Set<EventId>, originOf: (EventId) -> EventOrigin?): List<Event> {
        val moved = destinations(events, instruments, saidSpends, originOf)
        // One by one: each as if only that answer were taken back.
        val refused = events.filter { it is Spend && it.id in saidSpends }
            .mapNotNull { e -> destinations(events, instruments, saidSpends - e.id, originOf)[e.id]?.let { e.id to it } }.toMap()
        if (moved.isEmpty() && refused.isEmpty()) return events
        val accounts = instruments.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.mapTo(HashSet()) { it.id }
        return events.map { e ->
            val to = moved[e.id]
            when {
                e !is Spend -> e
                to == null -> refused[e.id]?.let { e.copy(saidNotTo = it) } ?: e
                e.instrumentId in accounts -> OwnTransfer(e.id, e.instrumentId, e.occurredAt, e.source, e.amount, e.rail, e.balanceAfter, to = to, foreign = e.foreign, paidTo = e.merchantRaw)
                else -> e.copy(loadedTo = to)
            }
        }
    }

    /** The debits that went to a card, account or wallet of the user's own, and to which. */
    private fun destinations(
        events: List<Event>, instruments: List<Instrument>, saidSpends: Set<EventId>, originOf: (EventId) -> EventOrigin?,
    ): Map<EventId, InstrumentId> {
        val known = instruments.associateBy { it.id }
        fun kind(id: InstrumentId) = known[id]?.kind
        fun <E : Event> side(event: E, reference: String?): Side<E>? =
            originOf(event.id)?.let { Side(event, reference?.trim()?.uppercase()?.ifEmpty { null }, it.receivedAt) }

        val spends = events.filterIsInstance<Spend>()
        // With no rupee value it is in no total yet, and the account's list says so. One of another country never has one.
        val paid = spends.filter { it.id !in saidSpends && (!it.isUnconverted || known[it.instrumentId]?.isAbroad == true) }.mapNotNull { side(it, it.reference) }
        val fromAccounts = paid.filter { kind(it.event.instrumentId) == InstrumentKind.BANK_ACCOUNT }
        val received = events.filterIsInstance<PaymentReceived>().mapNotNull { side(it, it.reference) }
        val credits = received.filter {
            val on = it.event.instrumentId
            kind(on) == InstrumentKind.BANK_ACCOUNT || kind(on) == InstrumentKind.CREDIT_CARD && it.event.step != null
        }.groupBy { sum(it.event) }

        val spokenFor = spends.filter { it.id in saidSpends }.mapNotNullTo(HashSet()) { s -> side(s, s.reference)?.reference?.let { sum(s) to it } }
        fun Side<PaymentReceived>.isFree() = reference == null || (sum(event) to reference) !in spokenFor

        val marked = HashMap<EventId, InstrumentId>()
        val joined = HashSet<EventId>()
        fun join(debits: List<Side<Spend>>, credits: Map<Any, List<Side<PaymentReceived>>>, fits: (Side<Spend>, Side<PaymentReceived>) -> Boolean) {
            val pairs = debits.filter { it.event.id !in marked }.flatMap { d ->
                credits[sum(d.event)].orEmpty()
                    .filter { it.event.id !in joined && it.event.instrumentId != d.event.instrumentId && fits(d, it) }
                    .map { d.event to it.event }
            }
            val ofDebit = pairs.groupingBy { it.first.id }.eachCount()
            val ofCredit = pairs.groupingBy { it.second.id }.eachCount()
            for ((debit, credit) in pairs) if (ofDebit[debit.id] == 1 && ofCredit[credit.id] == 1) {
                marked[debit.id] = credit.instrumentId
                joined += credit.id
            }
        }
        fun inTime(debit: Side<Spend>, credit: Side<PaymentReceived>) = Duration.between(debit.arrived, credit.arrived) in EARLY.negated()..WINDOW
        join(fromAccounts, credits) { debit, credit -> debit.reference != null && debit.reference == credit.reference }
        // Before the cards: here the debit itself says where the money went.
        val spending = spends.mapNotNullTo(HashSet()) { s -> s.instrumentId.takeIf { kind(it) == InstrumentKind.WALLET } }
        if (spending.isNotEmpty()) {
            // A wallet holds rupees, and the rule is for rupees only.
            val fromOutside = paid.filter { s -> s.event.foreign == null && kind(s.event.instrumentId).let { it != null && it != InstrumentKind.WALLET } }
            val loads = received.filter { it.event.instrumentId in spending && it.event.foreign == null && !it.event.promotional }.groupBy { sum(it.event) }
            join(fromOutside, loads) { debit, credit -> inTime(debit, credit) && debit.reference != null && debit.reference == credit.reference }
            // A payee that is one of the user's wallets is that wallet, whatever its category; the category speaks for a debit that names none.
            val wallets = instruments.filter { it.isWallet }
            val named = fromOutside.associate { d -> d.event.id to wallets.filter { names(d.event, it.providerName.orEmpty()) }.mapTo(HashSet()) { it.id } }
            join(fromOutside, loads) { debit, credit ->
                val to = named.getValue(debit.event.id)
                credit.isFree() && inTime(debit, credit) && if (to.isEmpty()) debit.event.category == WALLET_LOAD else credit.event.instrumentId in to
            }
        }
        join(fromAccounts, credits) { debit, credit ->
            kind(credit.event.instrumentId) == InstrumentKind.CREDIT_CARD && credit.isFree() &&
                (debit.reference == null || credit.reference == null) &&
                debit.event.rail != Rail.ATM && debit.event.category == null && inTime(debit, credit)
        }
        return marked
    }

    /**
     * The payee is [provider]: its name in whole words, however they are run together ("HARBOURPAY", "Harbour Pay Wallet").
     * Not when "later" follows: "Harbour Pay Later" is a loan of the provider's, not its wallet.
     */
    private fun names(debit: Spend, provider: String): Boolean {
        val name = words(provider).filterNot { it == WALLET }.joinToString("")
        return name.isNotEmpty() && listOfNotNull(debit.merchantRaw, debit.merchantKey).any { payee ->
            val words = words(payee)
            words.indices.any { from ->
                var run = ""
                (from until words.size).any { run += words[it]; (run == name || run == name + WALLET) && words.getOrNull(it + 1) != LATER }
            }
        }
    }

    private fun words(text: String): List<String> = text.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private const val WALLET = "wallet"
    private const val LATER = "later"

    /** The spend category of money put in a wallet (`merchant_rules`, the catalog's spend categories). */
    const val WALLET_LOAD = "wallet_load"

    /** What was moved, in the currency it was moved in: two estimates of one foreign sum can differ. */
    private fun sum(e: MoneyEvent): Any = e.foreign?.figure ?: e.amount

    /** How long after the debit the card's bank or the wallet may say that it has the money; exactly this long still counts. */
    val WINDOW: Duration = Duration.ofDays(1)

    /** Money is not received before it is sent, but the two banks' messages can cross. */
    val EARLY: Duration = Duration.ofMinutes(10)
}
