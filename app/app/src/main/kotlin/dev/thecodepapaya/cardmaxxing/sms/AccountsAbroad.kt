package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.AbroadBalance
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Label
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin

/**
 * Which cards and accounts are of a bank in another country (phone-data-model.md 8.7, "Other countries", P104). Only one whose bank
 * is no more than an unknown sender can be. What its money is kept in decides, never what it paid in:
 *
 * 1. The balances and limits its own messages state. One in rupees and it is not abroad; else it is, in the newest one's currency.
 * 2. With none stated: an account whose every amount is in one other currency (an Indian bank books an account in rupees,
 *    wherever the card was used; a message that says the rupees too speaks of rupees), and a card or account with no amount in rupees whose bank states balances, all in another currency.
 *
 * Anything else stays where it was: a card with payments in dollars and no balance may well be Indian, and when nobody can
 * tell, money is better counted than lost. Worked out again from the stored messages each time. Pure.
 */
internal class AccountsAbroad(
    instruments: List<Instrument>,
    events: List<Event>,
    originOf: (EventId) -> EventOrigin?,
) {
    private class Known(val on: Instrument, val events: List<Event>) {
        val messages: Set<RawSmsId> = events.mapNotNullTo(HashSet()) { (it.source as? EventSource.Sms)?.rawSmsId }
    }

    private val known: List<Known> = instruments.filter { !it.isWallet && IssuerKeys.senderOf(it.issuerId) != null }.let { unknown ->
        val byInstrument = if (unknown.isEmpty()) emptyMap() else events.groupBy { it.instrumentId }
        unknown.map { i ->
            val own = i.countedSenders.ifEmpty { listOfNotNull(IssuerKeys.senderOf(i.issuerId)) }
            Known(i, byInstrument[i.id].orEmpty().filter { originOf(it.id)?.senderKey in own })
        }
    }

    /** Whose messages [of] needs. */
    val senders: Set<String> = known.filter { it.messages.isNotEmpty() }.mapNotNullTo(HashSet()) { IssuerKeys.senderOf(it.on.issuerId) } +
        known.flatMap { it.on.countedSenders }

    /** A figure after the word for a balance or a limit. */
    private class Stated(val label: Lexicon.LabelHit, val currency: String, val hundredths: Long?)

    private class Read(val message: SenderText, val stated: List<Stated>, val oneEnding: Boolean)

    fun of(messages: List<SenderText>, lexicon: Lexicon): Map<InstrumentId, Abroad> {
        val read = messages.sortedWith(compareBy({ it.receivedAt }, { it.id.value })).map { read(it, lexicon) }
        val bySender = read.groupBy { it.message.senderKey }
        return known.mapNotNull { k ->
            val sender = IssuerKeys.senderOf(k.on.issuerId)!!
            val own = read.filter { it.message.id in k.messages }
            val currency = currencyOf(k, own, bySender[sender].orEmpty()) ?: return@mapNotNull null
            k.on.id to Abroad(currency, name(sender, currency, bySender[sender].orEmpty().map { it.message.body }), newest(k.on.kind, currency, own))
        }.toMap()
    }

    private fun currencyOf(k: Known, own: List<Read>, ofSender: List<Read>): String? {
        val stated = own.flatMap { it.stated }
        if (stated.isNotEmpty()) return stated.keptIn()
        // "Rs 2,100 (USD 25) debited": the bank itself counts in rupees.
        val amounts = k.events.filterIsInstance<MoneyEvent>().map { e -> e.foreign?.takeIf { it.rupees != RupeeSource.STATED }?.currency }
        if (amounts.isEmpty() || amounts.any { it == null }) return null
        if (k.on.isAccount) amounts.distinct().singleOrNull()?.let { return it }
        return ofSender.flatMap { it.stated }.keptIn()
    }

    private fun List<Stated>.keptIn(): String? = if (any { it.currency == RUPEES }) null else lastOrNull()?.currency

    private fun read(m: SenderText, lexicon: Lexicon): Read {
        val t = Lexicon.fold(Normalization.canonicalText(m.body))
        val labels = lexicon.labels(t).filter { it.label in KEPT }
        val stated = if (labels.isEmpty()) emptyList() else lexicon.unmarked.figures(t).mapNotNull { figure ->
            val label = labels.lastOrNull { it.range.last < figure.range.first && GAP.matches(t.substring(it.range.last + 1, figure.range.first)) }
            figure.currency?.let { code -> label?.let { Stated(it, code, figure.hundredths) } }
        }
        return Read(m, stated, lexicon.maskedTails(t).map { t.substring(it.digits) }.distinct().size <= 1)
    }

    /** The newest balance in [currency]; not from a message that names a second card or account, whose balance it may be. */
    private fun newest(kind: InstrumentKind, currency: String, own: List<Read>): AbroadBalance? = own.asReversed().firstNotNullOfOrNull { r ->
        if (!r.oneEnding) return@firstNotNullOfOrNull null
        val figures = r.stated.filter { it.currency == currency && it.hundredths != null }
            .mapNotNull { s -> balanceKind(kind, s.label)?.let { it to s.hundredths!! } }.distinct()
        // What is left comes before what is owed, and two different figures of one kind are none.
        figures.minOfOrNull { it.first }?.let { first -> figures.filter { it.first == first }.singleOrNull() }
            ?.let { (what, hundredths) -> AbroadBalance(what, hundredths, r.message.receivedAt) }
    }

    private fun balanceKind(kind: InstrumentKind, label: Lexicon.LabelHit): BalanceKind? = when {
        kind != InstrumentKind.CREDIT_CARD -> BalanceKind.AVAILABLE_BALANCE.takeIf { label.label == Label.BALANCE || label.label == Label.AVAILABLE }
        label.label == Label.OUTSTANDING -> BalanceKind.OUTSTANDING
        // A bare "limit" is the whole of it, not what is left.
        label.label == Label.LIMIT && !label.available -> null
        else -> BalanceKind.AVAILABLE_CREDIT_LIMIT
    }

    internal companion object {
        private const val RUPEES = "INR"
        private val KEPT = setOf(Label.BALANCE, Label.LIMIT, Label.AVAILABLE, Label.OUTSTANDING)

        /** What may stand between a label and its figure (8.8, as `UnmarkedRupees` has it). */
        private val GAP = Regex("""[ .:=\-]*(?:(?:is|now|of)[ .:=\-]+)?""")
        private val WORD = Regex("""(?<![\p{L}\p{N}])[A-Z][A-Za-z]*(?![\p{L}\p{N}])""")

        /** What a sender adds to its name to say what it sends. */
        private val NOT_A_NAME = setOf("ALERT", "ALERTS", "SMS", "INFO", "MSG", "NOTIFY")
        private const val MOST_WORDS = 4

        /** How the country of a currency is written for short, where that is not the first two letters of the code. */
        private val SHORT_COUNTRY = mapOf("AED" to "UAE", "GBP" to "UK", "SAR" to "KSA", "USD" to "USA")

        /**
         * What to call the bank behind [sender]: words its messages print that spell the sender, written as they are there. They spell all of
         * it ("HARBOURBANK" that signs as "Harbour Bank"), or all but a word for what it sends ([NOT_A_NAME]), or all but the country of
         * [currency], the first two letters of its code or [SHORT_COUNTRY] ("TDWTRAE" in AED that signs as "Tdwtr" is "Tdwtr AE"). With any other letters left
         * over, where the name ends is a guess, so it is the sender as it is.
         */
        fun name(sender: String, currency: String, bodies: List<String>): String {
            val seen = HashMap<String, Int>()
            for (body in bodies) {
                val words = WORD.findAll(body).toList()
                for (i in words.indices) {
                    var run = ""
                    for (j in i until minOf(words.size, i + MOST_WORDS)) {
                        if (j > i && body.substring(words[j - 1].range.last + 1, words[j].range.first) != " ") break
                        run = if (j == i) words[j].value else run + " " + words[j].value
                        if (run.count { it != ' ' }.let { it in 3..sender.length } && sender.startsWith(run.replace(" ", ""), ignoreCase = true)) seen.merge(run, 1, Int::plus)
                    }
                }
            }
            val country = setOfNotNull(currency.take(2), SHORT_COUNTRY[currency])
            val printed = seen.keys.filter { run -> rest(sender, run).uppercase().let { it.isEmpty() || it in country || it in NOT_A_NAME } }
                .maxWithOrNull(compareBy<String>({ it.count { c -> c != ' ' } }, { seen.getValue(it) }).thenDescending(naturalOrder()))
                ?: return sender
            val rest = rest(sender, printed)
            return if (rest.uppercase() in country) "$printed $rest" else printed
        }

        private fun rest(sender: String, printed: String): String = sender.substring(printed.count { it != ' ' })
    }
}
