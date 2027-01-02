package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.MaskedEndings
import dev.thecodepapaya.cardmaxxing.core.domain.OwnReports
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.AccountKindWords
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant

/** A stored message of a sender whose word about an account counts. */
data class SenderText(val id: RawSmsId, val senderKey: String, val receivedAt: Instant, val body: String)

/**
 * What kind each bank account is (phone-data-model.md 8.7, "Kind of account", P101): what its own bank calls it, either right at
 * its ending, or in a message with no ending that tells a deposit the bank reported on that one account within [WINDOW]. Two
 * kinds for one account, from either, are none. A label and nothing else. Pure; the order of events and messages does not matter.
 *
 * [bankOf] is the bank of each listed sender: many banks tell the deposit and the account from two headers, and one that
 * never prints an ending has no event to count by.
 */
internal class AccountKinds(
    instruments: List<Instrument>,
    private val events: List<Event>,
    private val originOf: (EventId) -> EventOrigin?,
    private val bankOf: Map<String, String>,
) {
    private val accounts = instruments.filter { it.isAccount }
    private val issuerOf = instruments.associate { it.id to it.issuerId }

    /** The senders that count on each account ("Own reports"). */
    private val reporters: Map<InstrumentId, Set<String>> = OwnReports.reporters(events, accounts, originOf).let { all ->
        accounts.associate { a -> a.id to all[a.id].orEmpty().filter { it.counts }.mapTo(HashSet()) { it.senderKey } }
    }

    /** Whose messages [of] needs. */
    val senders: Set<String> = reporters.values.flatten().toSet() +
        accounts.mapNotNullTo(HashSet()) { it.issuerId }.let { banks -> bankOf.filterValues { it in banks }.keys }

    fun of(messages: List<SenderText>, words: AccountKindWords): Map<InstrumentId, AccountKind> {
        val said = HashMap<InstrumentId, MutableSet<AccountKind>>()
        for (m in messages) {
            for ((ending, kind) in words.of(m.body)) for (account in endingIn(ending)) {
                if (m.senderKey in reporters.getValue(account.id)) said.getOrPut(account.id) { HashSet() } += kind
            }
            words.depositOf(m.body)?.let { told -> creditedWith(told.amount, m)?.let { said.getOrPut(it) { HashSet() } += told.kind } }
        }
        return said.mapNotNull { (id, kinds) -> kinds.singleOrNull()?.let { id to it } }.toMap()
    }

    private fun endingIn(ending: String): List<Instrument> = accounts.groupBy { it.issuerId }.values.mapNotNull { bank ->
        when (val match = MaskedEndings.match(bank, ending)) {
            is MaskedEndings.Match.Same -> match.instrument
            is MaskedEndings.Match.Longer -> match.instrument
            MaskedEndings.Match.None -> null
        }
    }

    private class Moved(val event: MoneyEvent, val origin: EventOrigin)

    private val movedByAmount: Map<Paise, List<Moved>> by lazy {
        events.filterIsInstance<MoneyEvent>().filter { it.foreign == null }
            .mapNotNull { e -> originOf(e.id)?.let { Moved(e, it) } }.groupBy { it.event.amount }
    }

    /**
     * The one account [m]'s bank credited with [amount] about when it wrote [m]. Null when the bank reported that amount on anything
     * else of the user's then, a debit included: which of them the message is about, nobody can tell.
     */
    private fun creditedWith(amount: Paise, m: SenderText): InstrumentId? {
        val about = movedByAmount[amount].orEmpty().filter { Duration.between(it.origin.receivedAt, m.receivedAt).abs() <= WINDOW }
        return accounts.singleOrNull { account ->
            val own = reporters.getValue(account.id)
            val sameBank = m.senderKey in own || bankOf[m.senderKey]?.let { it == account.issuerId } == true
            sameBank &&
                about.any { it.event.instrumentId == account.id && it.event is PaymentReceived && it.origin.senderKey in own } &&
                about.none { it.event.instrumentId != account.id && (issuerOf[it.event.instrumentId] == account.issuerId || it.origin.senderKey in own) } &&
                about.none { it.event.instrumentId == account.id && it.event !is PaymentReceived }
        }?.id
    }

    companion object {
        /** Between the two messages' arrivals, either first. */
        val WINDOW: Duration = Duration.ofMinutes(5)
    }
}
