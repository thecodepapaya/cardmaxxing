package dev.thecodepapaya.cardmaxxing.core.parsing.structural

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Direction
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.InstrumentWordKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Label
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.NegativeRules
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.OwnWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PaymentSide
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StatedMoney
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.UnmarkedRupees
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Conversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DateTimeFormats
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldType
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldTypes
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.StructuralExtractor
import java.time.Instant
import java.time.LocalDate

/**
 * The structural extractor of phone-data-model.md 8.6 (P35): rules that read the parts every bank's alert has (a
 * money figure, a verb, a masked ending, labelled balances, a due date), with no bank, card or merchant name in
 * them. It answers for six event types (spend, refund, payment received, statement generated, due reminder,
 * balance update) and returns null for everything else and for every message that can be read two ways.
 *
 * Every value is read from a span of the canonical text and returned with that span as its raw substring. Before
 * returning, the result is put through the same [ExtractionGuard] the pipeline applies afterwards
 * (template-format.md 8.4, sections 3 and 4): a result the guard would reject is null, and a field it would drop
 * is left out. So what this class returns always passes the guard unchanged.
 *
 * Narrower than the spec text in three places, each towards saying nothing:
 * - a card or account word, "credit card", "debit card" and "savings" count as funding signs only in a sentence
 *   that holds a money figure, the masked ending or a bill phrase, so a footer ("call us to block your account")
 *   decides nothing;
 * - "current" is a bank-account sign only when it is not a label word ("current balance", "current outstanding");
 * - a merchant is returned only when exactly one phrase can be it.
 *
 * An amount in another currency is claimed with its mark (8.8); when the message states the same sum in rupees too, the
 * rupee figure is the amount. Balances and dues are read in rupees only. An amount or a balance with no mark is rupees where
 * its place is certain ([UnmarkedRupees], D118).
 *
 * Pure and stateless; the only clock is `receivedAt`. English only.
 */
class RuleStructuralExtractor(private val guard: ExtractionGuard = LiteralExtractionGuard()) : StructuralExtractor {

    override fun extract(canonicalText: String, receivedAt: Instant, hint: EventType?): LlmExtraction? {
        if (canonicalText.length > MAX_LENGTH) return null
        val reading = Reading(canonicalText, receivedAt).read(hint) ?: return null
        return when (val verdict = guard.check(canonicalText, receivedAt, reading)) {
            is GuardVerdict.Rejected -> null
            is GuardVerdict.Accepted ->
                if (verdict.droppedFields.isEmpty()) {
                    reading
                } else {
                    reading.copy(fields = reading.fields.filter { it.name !in verdict.droppedFields })
                }
        }
    }

    private class Instrument(val card: Boolean, val digits: IntRange)

    private class DateHit(val range: IntRange, val format: String, val date: LocalDate)

    /** One message being read. Ranges index both the folded and the canonical text ([Lexicon.fold] keeps length). */
    private class Reading(private val text: String, private val receivedAt: Instant) {
        /** Folded, with the deciding words inside a party's name blanked ([OwnWording]). Values are cut from [text]. */
        private val t = withoutLineBelow(OwnWording.of(text))
        private val sentences = Lexicon.sentences(t)
        private val money = UnmarkedRupees.figures(t)
        private val tails = Lexicon.endings(t)
        private val words = Lexicon.instrumentWords(t)

        /** Money figure index to the label that names it: a balance, limit, outstanding or due figure. */
        private val labelled: Map<Int, Lexicon.LabelHit> = labelFigures()
        private val dates: List<DateHit> by lazy { findDates() }
        private val dueDates: List<DateHit> by lazy { datesAfter(DUE_PHRASE) }
        private val statementDates: List<DateHit> by lazy { datesAfter(STATEMENT_DATE_PHRASE) }

        /** Sentences that are about the money or the instrument; signs are read only from these. */
        private val scope: List<IntRange> by lazy {
            val marks = money.map { it.range.first } + tails.map { it.range.first } +
                BILL_PHRASE.findAll(t).map { it.range.first }
            sentences.filter { s -> marks.any { it in s } }.ifEmpty { sentences }
        }

        /**
         * [hint] is the detector's type for the whole message, so a footer decides it as easily as the payment does
         * ("Convert to EMI now", "You earned 50 points"). It rules out a bill of a type not handled here; a payment is
         * judged by its own sentence.
         */
        fun read(hint: EventType?): LlmExtraction? {
            if (t.isBlank()) return null
            if (NegativeRules.check(t) != NegativeRules.Verdict.NONE) return null
            if (Lexicon.deliversOtp(t)) return null
            // A masked number that is a wallet's or a policy's: what the message says of the money is about that.
            if (tails.any { PaymentSide.isOfHolding(t, it) }) return null
            val abroad = money.any { !it.isRupees }
            val free = money.indices.filter { it !in labelled }.filterNot { isFooterFigure(money[it]) }
                .filterNot { abroad && StatedMoney.isRate(t, money[it]) }
            // A figure that can be read two ways is not guessed at (8.8).
            if (free.any { money[it].let { m -> !m.isRupees && m.hundredths == null } }) return null
            if (free.size == 2 && StatedMoney.isSameSum(t, money[free[0]], money[free[1]])) {
                val (rupees, foreign) = money[free[0]].let { if (it.isRupees) it to money[free[1]] else money[free[1]] to it }
                // "Txn of GBP 9.99 … . Equivalent INR 1,065.20": the payment is told where its verb is.
                fun told(m: Lexicon.Money) = Lexicon.sentenceAt(sentences, m.number.first)?.let { Lexicon.hasCompletedVerb(t.substring(it)) } == true
                return transaction(rupees, at = if (!told(rupees) && told(foreign)) foreign else rupees)
            }
            return when (free.size) {
                0 -> if (hint != null && hint !in HANDLED || Lexicon.hasPromotionalWording(t)) null else bill()
                1 -> money[free[0]].let { figure ->
                    if (!isAmountDue(figure)) transaction(figure)
                    else if (hint != null && hint !in HANDLED || Lexicon.hasPromotionalWording(t)) null else bill(figure)
                }
                else -> null
            }
        }

        /**
         * A figure of an offer or a promise beside the payment ("Rs 20 cashback will be credited", "Convert into EMIs of
         * Rs 750"): its sentence says it is one or has not happened yet. The
         * message must have another free figure, or this one is what it is about.
         */
        private fun isFooterFigure(figure: Lexicon.Money): Boolean {
            val range = Lexicon.sentenceAt(sentences, figure.number.first) ?: return false
            if (money.indices.none { it !in labelled && money[it].number.first !in range }) return false
            val s = t.substring(range)
            if (NegativeRules.check(s) == NegativeRules.Verdict.NOT_YET) return true
            return Lexicon.isOffer(s) || (OFFER_WORDS.containsMatchIn(s) && !Lexicon.hasCompletedVerb(s))
        }

        // ------------------------------------------------------------------------------------- transactions

        /** [at]: the figure that stands in the sentence that tells the payment, when that is not [amount] itself. */
        private fun transaction(amount: Lexicon.Money, at: Lexicon.Money = amount): LlmExtraction? {
            val main = Lexicon.sentenceAt(sentences, at.number.first) ?: return null
            val sentence = t.substring(main)
            if (isOfDeclinedType(sentence) || Lexicon.hasPromotionalWording(Lexicon.paymentPart(sentence)) || Lexicon.isOffer(sentence)) return null
            // A shop's or a payment app's side of the payment: the direction would be read the wrong way round.
            if (!PaymentSide.isOwnTransfer(t, main) && PaymentSide.isOtherParty(t, main)) return null
            val own = userSide(main) ?: return null
            val verbs = clauseVerbs(main, at.number.first)
            if (verbs.none { it.completed }) return null
            val directions = own.direction?.let(::setOf) ?: verbs.map { it.direction }.toSet()
            val type = when {
                directions == setOf(Direction.OUT) -> EventType.SPEND
                // "INR 500 credited to … Card XX4321 from ACME STORE. Refund adjusted against total outstanding."
                directions == setOf(Direction.IN) ->
                    if (REFUND_LINE.containsMatchIn(t.substring(main.last + 1)) || isFromShop(main)) EventType.REFUND else EventType.PAYMENT_RECEIVED
                // "Refund of Rs 500 credited to your card": a refund, said twice.
                Direction.OUT !in directions -> EventType.REFUND
                // "Txn of Rs 500 reversed": the payment is named as a noun, and what happened is the reversal.
                verbs.any { it.direction == Direction.REFUND && it.completed } &&
                    verbs.filter { it.direction == Direction.OUT }.all { PAYMENT_NOUN.matchesAt(sentence, it.range.first) } ->
                    EventType.REFUND
                // "Refund for your transaction of Rs 500 at ACME STORE has been credited to your Card XX4321": the noun says what came back.
                REFUND_FOR.containsMatchIn(sentence) && !PROMISED.containsMatchIn(sentence) &&
                    // "… is not credited", "… credited to your wallet".
                    !NOT_COMPLETE.containsMatchIn(NegativeRules.beforeFooter(sentence)) && !PaymentSide.mentionsHolding(sentence) &&
                    verbs.last().let { it.direction == Direction.IN && it.completed } &&
                    verbs.filter { it.direction == Direction.OUT }.all { PAYMENT_NOUN.matchesAt(sentence, it.range.first) } ->
                    EventType.REFUND
                // "Rs 500 spent on Card XX4321 is credited back to your card": the payment, then what became of it.
                verbs.last().let { v -> v.direction == Direction.REFUND && v.completed && BECAME.containsMatchIn(sentence.substring(0, v.range.first)) } &&
                    !PROMISED.containsMatchIn(sentence) &&
                    verbs.dropLast(1).all { it.direction == Direction.OUT } -> EventType.REFUND
                else -> return null
            }

            if (hasBill() && !(type != EventType.SPEND && billComesAfter(main))) return null
            val instrument = instrument(own.tail) ?: return null
            // A bill beside money that came in is a card's.
            if (hasBill() && !instrument.card) return null
            val others = words.filter { it.range.first in main && isOthersWord(main, it, own.tail) }
            val bareCard = if (ATM.containsMatchIn(sentence)) FundingSource.BANK_ACCOUNT else FundingSource.CREDIT_CARD
            val funding = funding(bareCard, instrument, others, paidOut = type == EventType.SPEND) ?: return null

            val vpas = VPA.findAll(text.substring(main)).map { it.value }.toList()
            val refs = REFERENCE.findAll(t).toList()
            val upi = UPI.containsMatchIn(sentence) || vpas.isNotEmpty() ||
                refs.any { it.groupValues[1].startsWith("upi") }
            val transfer = TRANSFER.containsMatchIn(sentence)
            if (upi && transfer) return null
            val rail = when {
                upi -> Rail.UPI
                transfer -> Rail.BANK_TRANSFER
                ATM.containsMatchIn(sentence) && type == EventType.SPEND && funding == FundingSource.BANK_ACCOUNT -> Rail.ATM
                instrument.card -> Rail.CARD
                else -> Rail.OTHER
            }

            val fields = ArrayList<LlmField>()
            fields += amountFields(amount) ?: return null
            fields += instrumentField(instrument) ?: return null
            merchant(main, if (type == EventType.REFUND && isFromShop(main)) EventType.PAYMENT_RECEIVED else type)?.let { fields += it }
            if (vpas.distinctBy { it.lowercase() }.size == 1) {
                val from = text.indexOf(vpas[0], main.first)
                claim("vpa", from until from + vpas[0].length)?.let { fields += it }
            }
            val refRanges = refs.map { it.groups[2]!!.range }
            if (refRanges.map { t.substring(it) }.distinct().size == 1) {
                claim(if (rail == Rail.UPI) "upi_ref" else "txn_ref", refRanges[0])?.let { fields += it }
            }
            val mainDates = dates.filter { it.range.first in main }
            if (mainDates.size == 1) dateField("txn_date", mainDates[0])?.let { fields += it }
            if (mainDates.size <= 1) {
                val times = TIME.findAll(sentence).toList()
                if (times.size == 1) {
                    val range = times[0].range.first + main.first..times[0].range.last + main.first
                    timeField(range)?.let { fields += it }
                }
            }
            // "Rs 500 debited on 05-11-26. Avl Bal as on 04-11-26": what was there before this payment.
            val paidOn = mainDates.singleOrNull()?.date ?: receivedAt.atZone(INDIA).toLocalDate()
            if (datesAfter(AS_ON_CUE).none { it.date < paidOn }) fields += balances(funding)
            return LlmExtraction(type, rail, funding, fields)
        }

        /**
         * The verbs of the part of the sentence [main] that has the amount at [at]. A semicolon parts the two sides of one
         * payment ("Acct XX123 debited for Rs 500 on 24-Dec-26; ACME STORE credited"): the side with the amount and the
         * masked ending is the card's or account's.
         */
        private fun clauseVerbs(main: IntRange, at: Int): List<Lexicon.Verb> {
            val from = maxOf(main.first, t.lastIndexOf(';', at) + 1)
            val to = t.indexOf(';', at).let { if (it < 0) main.last + 1 else minOf(it, main.last + 1) }
            val here = Lexicon.verbs(t.substring(from, to))
            val whole = tails.any { it.range.first in from until to } && here.any { it.completed }
            return if (whole) here else Lexicon.verbs(t.substring(main))
        }

        /** A bill figure or a due date beside a payment: two messages in one, not ours to split. */
        private fun hasBill() =
            labelled.values.any { it.label == Label.TOTAL_DUE || it.label == Label.MINIMUM_DUE } || dueDates.isNotEmpty()

        /**
         * "An amount of Rs 500 received on your … Credit Card ending 4321 from ACME STORE": a shop gave it back. When the holder
         * pays the bill the message calls it a payment, or names a way of paying (a payment app too) or an account it came from.
         */
        private fun isFromShop(main: IntRange): Boolean {
            val sentence = t.substring(main)
            return SHOP_CREDIT.containsMatchIn(sentence) && !PAYS_A_BILL.containsMatchIn(sentence) &&
                merchant(main, EventType.PAYMENT_RECEIVED) != null
        }

        /**
         * "… refund of Rs 500 credited to … Card XX4321 on …. Revised total due Rs 900", "Payment of Rs 500 received on …. Total due
         * Rs 900": sentences after a refund or a payment that is complete.
         */
        private fun billComesAfter(main: IntRange) =
            labelled.filterValues { it.label == Label.TOTAL_DUE || it.label == Label.MINIMUM_DUE }.keys.all { money[it].range.first > main.last } &&
                dueDates.all { it.range.first > main.last } && tails.all { it.range.first in main }

        /** Fee, EMI and points messages; "interest" that came in is money received, not a charge. */
        private fun isOfDeclinedType(sentence: String): Boolean {
            val words = DECLINED_WORDS.findAll(sentence).map { it.value }.toSet()
            if (words.isEmpty()) return false
            val moved = Lexicon.verbs(sentence).filter { it.completed }
            val interestPaid = words == setOf("interest") && moved.isNotEmpty() && moved.all { it.direction == Direction.IN } &&
                !INTEREST_TERMS.containsMatchIn(sentence)
            return !interestPaid
        }

        /** The user's ending, and which way the money went for it; null where the verbs of the sentence say it. */
        private class Side(val tail: Lexicon.MaskedTail, val direction: Direction?)

        /**
         * The ending that is the user's. One that is the other party's ([PaymentSide.isCounterparty]) never is, also when it is
         * the only one. Of two endings it is the one left when the other is the other party's ("A/c XX5566 is debited … to …
         * A/c XX778"), else the one the message calls "your" ("Your a/c XX5566 is debited for Rs 500 and credited to a/c
         * XX778"), read with the verb that is about it. Null when that does not settle it, or when the message calls the
         * one set aside "your" and not the one left ("credited to a/c XX778 from your a/c XX5566"): it is never guessed.
         */
        private fun userSide(main: IntRange): Side? {
            val count = distinctTails()
            if (count !in 1..2) return null
            fun different(list: List<Lexicon.MaskedTail>) = list.distinctBy { t.substring(it.digits) }
            val left = different(tails.filterNot { PaymentSide.isCounterparty(t, main, it, isYours(main, it)) })
            val sent = PaymentSide.isOwnTransfer(t, main)
            if (count == 1) {
                val tail = left.singleOrNull()?.takeIf { !sent || it.range.first in main } ?: return null
                return Side(tail, Direction.OUT.takeIf { sent && PaymentSide.flowOf(t, main, tail) == PaymentSide.Flow.FROM })
            }
            if (tails.any { tail -> tail.range.first !in main || words.none { it.range.last < tail.digits.first && it.range.first in main } }) return null
            val tail = left.singleOrNull() ?: different(left.filter { isYours(main, it) }).singleOrNull() ?: return null
            val offset = main.first
            val verbs = Lexicon.verbs(t.substring(main)).filter { it.completed }
            if (left.size == 1) {
                if (!isYours(main, tail) && tails.any { t.substring(it.digits) != t.substring(tail.digits) && isYours(main, it) }) return null
                if (sent) return Side(tail, Direction.OUT)
                // "Rs 500 sent from A/c XX5566 to A/c XX778 is credited back": all the verbs together say what it is.
                if (Lexicon.verbs(t.substring(main)).any { it.direction == Direction.REFUND }) return Side(tail, null)
                verbs.map { it.direction }.distinct().singleOrNull()?.let { return Side(tail, it) }
            }
            fun direction(want: Direction, verb: Lexicon.Verb?) = verb?.takeIf { it.direction == want }?.let { Side(tail, want) }
            val before = verbs.lastOrNull { it.range.last + offset < tail.range.first }
            return when (PaymentSide.flowOf(t, main, tail)) {
                PaymentSide.Flow.FROM -> direction(Direction.OUT, before)
                PaymentSide.Flow.TO -> direction(Direction.IN, before)
                PaymentSide.Flow.ABOUT -> {
                    val after = verbs.firstOrNull { it.range.first + offset > tail.range.last } ?: return null
                    val between = tail.range.last + 1..after.range.first + offset
                    if (tails.any { it.range.first in between }) null else Side(tail, after.direction).takeIf { after.direction != Direction.REFUND }
                }
                PaymentSide.Flow.OTHER -> null
            }
        }

        /** True when [word] names the account of an ending that is the other party's, not that of [own]. */
        private fun isOthersWord(main: IntRange, word: Lexicon.InstrumentWord, own: Lexicon.MaskedTail): Boolean {
            val tail = tails.firstOrNull { it.digits.first > word.range.last } ?: return false
            return t.substring(tail.digits) != t.substring(own.digits) && words.last { it.range.last < tail.digits.first } == word &&
                PaymentSide.isCounterparty(t, main, tail, isYours(main, tail))
        }

        /** True when the message calls the card or account of [tail] "your". */
        private fun isYours(main: IntRange, tail: Lexicon.MaskedTail): Boolean {
            val word = words.lastOrNull { it.range.last < tail.digits.first && it.range.first in main } ?: return false
            val from = maxOf(main.first, tails.filter { it.range.last < word.range.first }.maxOfOrNull { it.range.last + 1 } ?: 0)
            return YOURS.containsMatchIn(t.substring(from, word.range.first))
        }

        /** The other party: the one phrase after a cue word that is nothing else (8.6, `merchant`). */
        private fun merchant(main: IntRange, type: EventType): LlmField? {
            val cue = if (type == EventType.PAYMENT_RECEIVED) PAYER_CUE else PAYEE_CUE
            val stops = if (type == EventType.PAYMENT_RECEIVED) PAYER_STOPS else PAYEE_STOPS
            val end = main.first + Lexicon.beforeOffer(NegativeRules.beforeFooter(t.substring(main))).length
            // "From Northwind Bank: …" says who writes.
            val start = main.first + (WRITTEN_BY.find(t.substring(main))?.range?.last ?: 0)
            val cues = cue.findAll(t, start).takeWhile { it.range.first < end }.toList()
            val found = ArrayList<IntRange>()
            for ((i, c) in cues.withIndex()) {
                var stop = if (i + 1 < cues.size) cues[i + 1].range.first else end
                // The cue's own trailing space may open a stop word (" upi", " ref").
                for (word in stops) {
                    val at = t.indexOf(word, c.range.last)
                    if (at in 0 until stop) stop = at
                }
                var from = c.range.last + 1
                while (from < stop && t[from] == ' ') from++
                while (stop > from && (t[stop - 1] == ' ' || t[stop - 1] == '.' || t[stop - 1] == '!' || t[stop - 1] == '?')) stop--
                if (from >= stop) continue
                val range = from until stop
                if (isPartyName(range)) found += range
            }
            return if (found.size == 1) claim("merchant", found[0]) else null
        }

        private fun isPartyName(range: IntRange): Boolean {
            val s = t.substring(range)
            if (s.none { it in 'a'..'z' } || s.contains('@')) return false
            if (text.codePointCount(range.first, range.last + 1) > MAX_TEXT) return false
            if (NOT_A_NAME.containsMatchIn(s) || Lexicon.verbs(s).isNotEmpty()) return false
            fun touches(other: IntRange) = other.first <= range.last && range.first <= other.last
            return money.none { touches(it.range) } && tails.none { touches(it.range) } &&
                words.none { touches(it.range) } && dates.none { touches(it.range) } &&
                Lexicon.labels(s).isEmpty()
        }

        // ------------------------------------------------------------------------------------- bills, balances

        /**
         * "Rs 500 is due on 14-Jan-27 for your Credit Card XX4321", "bill of Rs 500 is due by …": a figure with no label that the
         * sentence itself says is what is due on the card. Not when it is due for something else ("subscription of Rs 500",
         * "Rs 500 for your policy"), or when the card is what to pay it with.
         */
        private fun isAmountDue(figure: Lexicon.Money): Boolean {
            if (!figure.isRupees) return false
            val range = Lexicon.sentenceAt(sentences, figure.number.first) ?: return false
            val sentence = t.substring(range)
            if (Lexicon.hasCompletedVerb(sentence) || dueDates.none { it.range.first in range }) return false
            if (PaymentSide.mentionsHolding(t) || tails.any { PaymentSide.isPaidFrom(t, it) }) return false
            return WHAT_IS_DUE.containsMatchIn(t.substring(range.first, figure.range.first)) &&
                !DUE_FOR_ELSE.containsMatchIn(beforeAdvice(t.substring(figure.range.last + 1, range.last + 1)))
        }

        /** [due]: the figure with no label that [isAmountDue] found. */
        private fun bill(due: Lexicon.Money? = null): LlmExtraction? {
            for (s in scope) {
                val sentence = beforeAdvice(t.substring(s))
                if (DECLINED_WORDS.containsMatchIn(sentence)) return null
                // A statement or a reminder has no out or in verb beside its figures.
                if (money.any { it.range.first in s } && Lexicon.verbs(sentence).isNotEmpty()) return null
            }
            val isStatement = STATEMENT.containsMatchIn(t)
            val labelledDue = when {
                // The bank owes the card: nothing is due, and the message prints that as the minimum. Never the total without its sign.
                CREDIT_BALANCE.containsMatchIn(t) ->
                    figure { it.label == Label.MINIMUM_DUE }?.takeIf { isStatement && FieldConversion.claimedAmount(t.substring(it)) == 0L } ?: return null
                // A bill in another currency is still a statement; what is due is then in no rupee total (8.8).
                isStatement -> figure { it.label == Label.TOTAL_DUE } ?: figure(rupees = false) { it.label == Label.TOTAL_DUE }
                else -> figure { it.label == Label.TOTAL_DUE }
            }
            // Two totals: not ours to choose between.
            if (due != null && labelled.values.any { it.label == Label.TOTAL_DUE }) return null
            val totalDue = due?.number ?: labelledDue
            val dueDate = dueDates.distinctBy { it.date }.singleOrNull()
            val type = when {
                isStatement && totalDue != null -> EventType.STATEMENT_GENERATED
                dueDate != null && DUE.containsMatchIn(t) -> EventType.DUE_REMINDER
                labelled.values.any { it.label in BALANCE_LABELS } -> EventType.BALANCE_UPDATE
                else -> return null
            }
            val tailCount = distinctTails()
            if (tailCount > 1) return null
            val instrument = if (tailCount == 1) instrument() ?: return null else null
            val isBill = type != EventType.BALANCE_UPDATE
            if (!isBill && instrument == null) return null
            val funding = funding(FundingSource.CREDIT_CARD.takeIf { isBill }, instrument) ?: return null
            if (due != null && (instrument == null || funding != FundingSource.CREDIT_CARD)) return null

            val fields = ArrayList<LlmField>()
            if (instrument != null) fields += instrumentField(instrument) ?: return null
            if (!isBill) {
                fields += balances(funding).ifEmpty { return null }
                datesAfter(AS_ON_CUE).distinctBy { it.date }.singleOrNull()?.let { d -> dateField("txn_date", d)?.let { fields += it } }
                return LlmExtraction(type, null, funding, fields)
            }
            totalDue?.let { r -> claim("total_due", r)?.let { fields += it } }
            figure { it.label == Label.MINIMUM_DUE }?.let { r -> claim("minimum_due", r)?.let { fields += it } }
            dueDate?.let { d -> dateField("due_date", d)?.let { fields += it } }
            if (type == EventType.STATEMENT_GENERATED) {
                statementDates.distinctBy { it.date }.singleOrNull()?.let { d -> dateField("statement_date", d)?.let { fields += it } }
                figure { it.label == Label.LIMIT && it.available }?.let { r -> claim("available_limit", r)?.let { fields += it } }
            }
            return LlmExtraction(type, null, funding, fields)
        }

        // ------------------------------------------------------------------------------------- shared parts

        /**
         * A label names the money figure that follows it in the same sentence with nothing but a joining word
         * between ("Avl bal Rs.500", "Total due: INR 2,400", "Available limit is Rs 9,000"), or with the card or account
         * it is of ([namesItsInstrument]).
         */
        private fun labelFigures(): Map<Int, Lexicon.LabelHit> {
            val out = HashMap<Int, Lexicon.LabelHit>()
            for (hit in Lexicon.labels(t)) {
                val index = money.indices.firstOrNull { money[it].range.first > hit.range.last } ?: continue
                if (index in out) continue
                val start = money[index].range.first
                val sentence = Lexicon.sentenceAt(sentences, hit.range.first) ?: continue
                if (start !in sentence) continue
                // The lexicon's shortest reading of "available" stops at "avail"; the rest of the word is the label's.
                var end = hit.range.last + 1
                if (hit.label == Label.AVAILABLE) while (end < start && t[end] in 'a'..'z') end++
                if (LABEL_GAP.matches(t.substring(end, start)) || namesItsInstrument(end, start)) out[index] = hit
            }
            return out
        }

        /** "Available credit limit ⟨on Credit Card XX4321 is⟩ Rs 50,000": the masked ending stands between label and figure. */
        private fun namesItsInstrument(end: Int, start: Int): Boolean {
            val tail = tails.singleOrNull { it.range.first > end && it.range.last < start } ?: return false
            return LABEL_OF.matches(t.substring(end, tail.range.first)) && LABEL_IS.matches(t.substring(tail.range.last + 1, start)) &&
                Lexicon.verbs(t.substring(end, start)).isEmpty()
        }

        /** The number of the one figure whose label passes [wanted]; null when there is none or two that differ. */
        private fun figure(rupees: Boolean = true, wanted: (Lexicon.LabelHit) -> Boolean): IntRange? {
            val numbers = labelled.filter { money[it.key].isRupees == rupees && wanted(it.value) }.keys.sorted().map { money[it].number }
            return if (numbers.map { t.substring(it) }.distinct().size == 1) numbers[0] else null
        }

        private fun balances(funding: FundingSource): List<LlmField> {
            val credit = funding == FundingSource.CREDIT_CARD
            val out = ArrayList<LlmField>()
            // "Wallet bal Rs 200" beside a card's digits is not the card's.
            if (PaymentSide.mentionsHolding(t)) return out
            if (credit) {
                // "Available Rs 9,000" on a credit card is what is left of the limit.
                figure { (it.label == Label.LIMIT && it.available) || it.label == Label.AVAILABLE }
                    ?.let { r -> claim("available_limit", r)?.let { out += it } }
                figure { it.label == Label.OUTSTANDING }?.let { r -> claim("total_outstanding", r)?.let { out += it } }
            } else {
                // "Avl Bal INR Dr. 500": an account that is overdrawn has no such balance.
                if (labelled.any { (i, hit) -> hit.label in BALANCE_LABELS && OWED.containsMatchIn(t.substring(money[i].mark)) }) return out
                figure { it.label == Label.BALANCE || it.label == Label.AVAILABLE }
                    ?.let { r -> claim("available_balance", r)?.let { out += it } }
            }
            return out
        }

        private fun distinctTails(): Int = tails.map { t.substring(it.digits) }.distinct().size

        /** The one masked ending and its kind, by the card or account word before it. Null when the kind is unclear. */
        private fun instrument(of: Lexicon.MaskedTail? = null): Instrument? {
            val tail = of ?: tails.firstOrNull() ?: return null
            val before = words.lastOrNull { it.range.last < tail.digits.first }
            val kind = before?.kind ?: words.map { it.kind }.distinct().singleOrNull() ?: return null
            return Instrument(kind == InstrumentWordKind.CARD, tail.digits)
        }

        private fun instrumentField(instrument: Instrument): LlmField? =
            claim(if (instrument.card) "card_last4" else "account_suffix", instrument.digits)

        /**
         * 8.6, `funding_source`. [instrument] is null when the message has no masked ending. [bareCard] is what a card
         * of no stated kind ("card XX4321") is taken for: a credit card on a bill or a payment, a debit card at an ATM.
         * The resolver files a parse made by rule under the same bank's card of the other kind when there is one (8.7).
         * [others] are the words for the other party's account, which say nothing about the user's. [paidOut]: the message is of a
         * payment out, so a credit card after "to", "towards" or "for" is what was paid.
         */
        private fun funding(
            bareCard: FundingSource?,
            instrument: Instrument?,
            others: List<Lexicon.InstrumentWord> = emptyList(),
            paidOut: Boolean = false,
        ): FundingSource? {
            fun said(re: Regex) = re.findAll(t).any { m -> scope.any { m.range.first in it } }
            val credit = said(CREDIT_CARD) || labelled.values.any { it.label in CREDIT_LABELS }
            // "Credit Card Purchase … Avl Bal AED 900": some banks call what is left of the limit a balance. Only where "credit
            // card" stands before the ending and is the card that paid: "for credit card bill. Avl Bal Rs 900" is an account's.
            val named = instrument != null && CREDIT_CARD.findAll(t.substring(0, instrument.digits.first))
                .any { !paidOut || !IS_PAID.containsMatchIn(t.substring(0, it.range.first)) }
            val bank = said(DEBIT_CARD) || said(SAVINGS) ||
                words.any { w -> w.kind == InstrumentWordKind.ACCOUNT && w !in others && scope.any { w.range.first in it } } ||
                (!named && labelled.values.any { it.label == Label.BALANCE })
            return when {
                credit && bank -> null
                credit -> FundingSource.CREDIT_CARD
                bank -> FundingSource.BANK_ACCOUNT
                instrument != null && instrument.card -> bareCard
                else -> null
            }
        }

        /** The amount; in another currency its value is read by 8.8 and its mark is claimed as `currency`. */
        private fun amountFields(amount: Lexicon.Money): List<LlmField>? {
            if (amount.isRupees) return claim("amount", amount.number)?.let(::listOf)
            val value = amount.hundredths ?: return null
            val code = amount.currency ?: return null
            return listOf(
                LlmField("amount", text.substring(amount.number), value.toString()),
                LlmField("currency", text.substring(amount.mark).trim(' ', '.', ':', '-'), code),
            )
        }

        private fun claim(name: String, range: IntRange, format: String? = null): LlmField? {
            if (range.isEmpty()) return null
            val type = FieldTypes.typeOf(name) ?: return null
            val raw = text.substring(range)
            if (type == FieldType.AMOUNT) return FieldConversion.claimedAmount(raw)?.let { LlmField(name, raw, it.toString()) }
            val value = FieldConversion.convert(type, raw, format, receivedAt) as? Conversion.Value ?: return null
            return LlmField(name, raw, value.value.asClaimString())
        }

        private fun dateField(name: String, hit: DateHit): LlmField? = claim(name, hit.range, hit.format)

        private fun timeField(range: IntRange): LlmField? =
            TIME_FORMATS.firstNotNullOfOrNull { claim("txn_time", range, it) }

        // ------------------------------------------------------------------------------------- dates

        /**
         * Every date in the message by the fixed format list, longest reading first, none overlapping another, and
         * none that sits inside a money figure or a masked ending.
         */
        private fun findDates(): List<DateHit> {
            val all = ArrayList<DateHit>()
            for ((format, shape) in DATE_SHAPES) {
                for (m in shape.findAll(t)) {
                    // "on 24-12-26 at 14.30.05": a time written with dots.
                    if (DOTTED_TIME.matchesAt(t, m.range.first)) continue
                    val date = DateTimeFormats.parseDate(text.substring(m.range), format, receivedAt) ?: continue
                    all += DateHit(m.range, format, date)
                }
            }
            fun overlap(a: IntRange, b: IntRange) = a.first <= b.last && b.first <= a.last
            val kept = ArrayList<DateHit>()
            for (hit in all.sortedWith(compareBy({ -(it.range.last - it.range.first) }, { it.range.first }))) {
                if (kept.any { overlap(it.range, hit.range) }) continue
                if (money.any { overlap(it.range, hit.range) } || tails.any { overlap(it.range, hit.range) }) continue
                kept += hit
            }
            return kept.sortedBy { it.range.first }
        }

        /** Dates that directly follow one of the phrases of [phrase] ("due on 05-Nov", "statement dated 16-10-26"). */
        private fun datesAfter(phrase: Regex): List<DateHit> =
            phrase.findAll(t).mapNotNull { m -> dates.firstOrNull { it.range.first == m.range.last + 1 } }.toList()
    }

    companion object {
        /** Longer than any SMS, concatenated parts included; a longer text is not one. */
        private const val MAX_LENGTH = 2000
        private const val MAX_TEXT = 120

        private val HANDLED = setOf(
            EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED,
            EventType.STATEMENT_GENERATED, EventType.DUE_REMINDER, EventType.BALANCE_UPDATE,
        )
        private val CREDIT_LABELS = setOf(Label.LIMIT, Label.OUTSTANDING, Label.TOTAL_DUE, Label.MINIMUM_DUE)
        private val BALANCE_LABELS = setOf(Label.BALANCE, Label.LIMIT, Label.AVAILABLE, Label.OUTSTANDING)

        /** The date formats of 8.6, in its order. */
        val DATE_FORMATS: List<String> = listOf(
            "dd-MM-yy", "dd-MM-yyyy", "dd/MM/yy", "dd/MM/yyyy", "dd-MMM-yy", "dd-MMM-yyyy", "dd MMM yyyy", "dd MMM yy",
            "ddMMMyy", "ddMMMyyyy", "yyyy-MM-dd", "dd.MM.yy", "dd.MM.yyyy", "dd MMM", "dd-MMM",
        )

        /** The time formats of 8.6, in its order. */
        val TIME_FORMATS: List<String> = listOf("HH:mm:ss", "HH:mm", "hh:mm a", "hh:mm:ss a", "HH.mm.ss")

        // Everything below matches text after Lexicon.fold: lower-case ASCII letters.

        /** Fee, EMI, reward-point, voucher and terms messages are left to the model (8.6). */
        private val DECLINED_WORDS = Regex(
            """\b(?:fees?|charges|penalty|surcharge|markup|emis?|instal?lments?|points|[0-9] (?:reward )?point|reward point|miles|vouchers?|terms|interest|gst|charge)\b""",
        )

        /** What a line about something other than the payment is about (8.6, "Amount"). */
        private val OFFER_WORDS = Regex("""\b(?:emis?|convert|points?|cash ?back|rewards?|offers?|vouchers?|save|earn|win|off)\b""")
        private val CREDIT_CARD = Regex("""\bcredit ?cards?\b""")

        /** Right before "credit card": the card is the one the money went to. */
        private val IS_PAID = Regex("""\b(?:to|towards|for|at) (?:(?!(?:on|using|via|by|from|with|through)\b)[a-z&.'’\-]+ ){0,8}?$""")
        private val OWED = Regex("""\bdr\b""")
        private val DEBIT_CARD = Regex("""\bdebit ?cards?\b""")
        private val SAVINGS = Regex(
            """\bsavings?\b|\bcurrent\b(?! (?:bal|balance|outstanding|o/s|dues?|limit|lmt|statement|bill|month|cycle|total (?:(?:amt|amount) )?due|min(?:imum)?|(?:amt|amount) due)\b)""",
        )
        private val PAYMENT_NOUN = Regex("""(?:txn|transaction|purchase|withdrawal|debit) of\b|(?:txn|transaction):? """)
        private val UPI = Regex("""\bupi\b""")
        private val TRANSFER = Regex("""\b(?:neft|imps|rtgs)\b""")
        private val ATM = Regex("""\batm\b|\bcash withdrawal\b""")
        private val STATEMENT = Regex("""\b${Lexicon.STATEMENT_WORD}\b""")
        private val DUE = Regex("""\bdue\b""")
        private val DUE_PHRASE = Regex("""\b${Lexicon.DUE_CUE}(?: is| of)?(?::? |:)""")
        private val STATEMENT_DATE_PHRASE = Regex("""\b${Lexicon.STATEMENT_WORD} dated?(?: is| of)?:? """)
        private val BILL_PHRASE = Regex("""\b(?:${Lexicon.DUE_CUE}|${Lexicon.STATEMENT_WORD})\b""")

        /** "Interest-free", "at 12% interest": the terms of a loan, not interest that was paid. */
        private val INTEREST_TERMS = Regex("""\binterest[- ](?:free|rate)|(?:%|\blow|\bno|\bzero) interest\b""")

        /** "your", with only a bank's name between it and the account word. */
        private val YOURS = Regex("""\byour (?:(?!(?:and|or|to|from|for|by|on|is|was|has)\b)[a-z&.'’\-]+ ){0,8}$""")

        /** What may stand right before a figure that is due: nothing, or a word for the bill itself. */
        private val WHAT_IS_DUE = Regex(
            """(?:^|[:,!] ?|\b(?:payment|bill|dues|due|amount|amt|total|outstanding)(?: (?:amount|amt))?(?: (?:of|is|for))?[ :\-]*|""" +
                // "Statement for your … Credit Card XX4321 of Rs 500 … with due date …"
                """\b${Lexicon.STATEMENT_WORD} (?:for|of|on) (?:your )?(?:[a-z&.'’\-]+ ){0,8}?(?:credit)?cards? (?:(?:no\.?|number|ending(?: with| in)?) )?[x*•.]*[0-9]{4,6} (?:of|for|is) )$""",
        )

        /** "for", "to" or "at" something that is no card or account. */
        private val DUE_FOR_ELSE = Regex(
            """\b(?:for|to|towards|at) (?!(?:(?!(?:on|using|via|by|from|with|through|in|is)\b)[a-z&.'’\-]+ ){0,8}?(?:cards?|cc|a/c|ac|acct|account)\b)""",
        )

        /** "Pay now to avoid late fee", "To view fees and charges visit …": what the reader may do, not what the message is about. */
        private val ADVICE = Regex(""" to (?:avoid|view) """)
        private fun beforeAdvice(s: String): String = ADVICE.find(s)?.let { s.substring(0, it.range.first) } ?: s

        /** "0% instalments" that the sentence before runs into ("is eligible for 0% instalments") is no line of its own. */
        private const val JOINED = """(?<!\b(?:for|into|to|in|at|with|as|of|on|a|the|your|and|or|months?|easy|get|avail|convert) )"""

        /**
         * "Your January statement payment due date is 14/01/2027", "March statement due on …", "0% instalments up to 12 months":
         * a line that some banks print under a payment with no full stop before it, and what runs on from it.
         */
        private val LINE_BELOW = Regex(
            """\b(?:your )?(?:[a-z]{3,9} )?${Lexicon.STATEMENT_WORD} (?:payment )?${Lexicon.DUE_CUE}\b|$JOINED(?<![0-9.])0% (?:emis?|instal?lments?)\b|""" +
                """\bpay (?:[a-z]+ ){1,3}in [0-9]{1,2} (?:emis?|instal?lments?)\b""",
        )

        /**
         * [t] with such a line after a complete payment blanked, same length. A line that also has a figure stays: then the
         * message is two in one.
         */
        private fun withoutLineBelow(t: String): String {
            val from = LINE_BELOW.find(t)?.range?.first ?: return t
            val payment = t.substring(0, from)
            if (!Lexicon.hasCompletedVerb(payment) || Lexicon.endings(payment).isEmpty() || Lexicon.figures(payment).isEmpty()) return t
            if (NOT_COMPLETE.containsMatchIn(payment) || Lexicon.figures(t.substring(from)).isNotEmpty()) return t
            return payment.padEnd(t.length)
        }

        /** "Rs 500 to be paid on …", "not yet paid", "if already paid", "purchase of Rs 500 can be converted": no payment that was made. */
        private val NOT_COMPLETE = Regex("""\b(?:to be|can be|not|if|yet|must|should|please|convert(?:ed)?|eligible)\b|\?""")

        /**
         * "Total due: Rs.-500.00", "Total due -Rs 500", "Total due INR Cr. 500", "Total due Rs 500.00 Cr": the bank owes the card. In
         * "Total due - Rs 500" and "Total due:-Rs 500" the dash only parts the two, and "Rs 500.00 Cr Limit" begins the next figure.
         */
        private val CREDIT_BALANCE = Regex(
            """\b(?:total (?:(?:amt\.?|amount) )?due(?: (?:amt|amount))?|(?:amt\.?|amount) due)[ .:=]*(?:is |of )?[ :=]*""" +
                """(?:(?:(?:rs|inr)[.:]?|₹) ?(?:-|cr\b\.?) ?[0-9]|(?<= )-(?:(?:rs|inr)[.:]?|₹) ?[0-9]|(?:(?:rs|inr)[.:]?|₹) ?[0-9][0-9,]*(?:\.[0-9]{1,2})? ?cr\b(?!\.? ?(?:limit|lmt)\b))""",
        )

        private val WRITTEN_BY = Regex("""^from [a-z&.'’\- ]{2,40}: """)

        /** "Rs 500 received on your … Credit Card ending 4321 from …". */
        private val SHOP_CREDIT = Regex("""\breceived (?:on|in|to) your (?:[a-z&.'’\-]+ ){0,8}?credit ?card\b[^!?;]{0,40}? from [a-z0-9]""")

        /** What says that the holder paid the bill, or which way the money came. */
        private val PAYS_A_BILL = Regex(
            """\b(?:payment|paid|bill|dues|towards|transfer|transferred|deposit|cash|cheque|upi|neft|imps|rtgs|bbps|nach|ecs|auto-?pay|auto-?debit|net ?banking|""" +
                """mobile banking|atm|branch|a/c|acct?|acc|account|savings?|bank a/c|self)\b|\bfrom (?:[a-z&.'’\-]+ ){0,4}bank\b|\b(?:pay|bill)[a-z]*|pay\b|\bwallet\b|@""",
        )

        /** "Refund for your transaction of …", "Refund against txn of …". */
        private val REFUND_FOR = Regex("""\brefund (?:for|of|against|towards) (?:the |your |a )?(?:[a-z\-]+ ){0,2}?(?:txn|transaction|purchase)\b""")

        private val REFUND_LINE = Regex("""^ ?refund adjusted\b""")

        /** "If failed, the amount is credited back in 3 days": a rule, not what happened. */
        private val PROMISED = Regex("""\b(?:if|in case|once|when|unless)\b|\b(?:in|within) [0-9]""")
        private val BECAME = Regex("""\b(?:is|was|has been|have been|stands) $""")
        private const val YESTERDAY = """yesterday ?[:,\-]? ?"""
        private val AS_ON_CUE = Regex("""\bas (?:on|of|at) (?:$YESTERDAY)?""")
        private const val AS_ON = """as (?:on|of|at) (?:$YESTERDAY)?[0-9][0-9a-z:/.\-]*(?: [0-9a-z:]{2,8}){0,3}?"""
        private val LABEL_GAP = Regex("""[ .:=\-]*(?:$AS_ON[ .:=\-]+)?(?:(?:is|of|as|now)[ .:=\-]+)?""")

        private val LABEL_OF = Regex(""" (?:on|in|of|for)(?: [a-z/&.\-]+){1,8} ?""")
        private val LABEL_IS = Regex("""(?: $AS_ON)?(?: (?:is|now)[ .:=\-]+| ?[:=\-] ?)""")

        private val PAYEE_CUE = Regex("""(?:(?<![a-z0-9])(?:at|to|towards|for)|(?<= )@) """)
        private val PAYER_CUE = Regex("""(?<![a-z0-9])(?:from|by) """)
        private val COMMON_STOPS = listOf(
            " on ", " ref", " upi", " avl", " bal", " not you", " via ", " using ", " through ", " thru ", " vide ",
            " rrn", " utr", " txn", "(", ",", ";", ":", " - ",
            " reversed", " refunded", " has ", " is ", " was ", " converted ", " equivalent ", " approx", " billed ",
        )
        private val PAYEE_STOPS = COMMON_STOPS + listOf(" from ", " by ")
        private val PAYER_STOPS = COMMON_STOPS + listOf(" to ", " in ", " at ", " for ")

        /** Words that show a phrase after a cue is not a name ("for your payment", "by NEFT"). */
        private val NOT_A_NAME = Regex(
            """^(?:mobile|na|n/a)$|\b(?:you|your|txn|transaction|payment|bill|upi|neft|imps|rtgs|atm|cash|cheque|transfer|""" +
                """at|to|towards|for|from|by|in|on|with)\b""",
        )

        /** The vpa shape of template-format.md 7.1, without a dot in the handle so that an email address is not one. */
        private val VPA = Regex(
            """(?<![A-Za-z0-9._@-])[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9]{1,63}(?![A-Za-z0-9@])(?!\.[A-Za-z0-9])""",
        )

        /** A labelled reference with at least one digit; "UPI/919800000001@bank" is an address, and "BLOCK UPI 919800000001" a mobile number. Group 1 is the label, group 2 the reference. */
        private val REFERENCE = Regex(
            """(?<![a-z0-9])(upi ref(?:erence)?|upi(?=[:/] ?[0-9]{6}| [0-9]{12}(?![0-9]))(?![:/]? ?91[6-9][0-9]{9}(?![0-9]))|ref(?:erence)?|rrn|utr|txn id|transaction id)""" +
                """(?: ?(?:no|number|id))?\.?[ :/#\-]{0,3}(?=[a-z0-9]*[0-9])([a-z0-9]{4,40})(?![a-z0-9@])""",
        )
        private const val DOTTED = """(?<=(?<![0-9])(?:[0-9]{2}[\-/.][0-9]{2}(?:[\-/.][0-9]{2,4})?|[0-9]{2}[\- ]?[a-z]{3}(?:[\- ]?[0-9]{2,4})?) at )[0-9]{2}\.[0-9]{2}\.[0-9]{2}(?![0-9a-z])(?!\.[0-9])"""
        private val DOTTED_TIME = Regex(DOTTED)
        private val TIME = Regex("""(?<![0-9:.])[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?: [ap]m)?(?![0-9a-z:])|$DOTTED""")

        private val DATE_SHAPES: List<Pair<String, Regex>> = DATE_FORMATS.map { it to dateShape(it) }

        /** The shape of one date format: a regex over folded text, not part of a longer number or word. */
        private fun dateShape(format: String): Regex {
            val sb = StringBuilder("""(?<![0-9a-z])(?<![0-9][.,/\-])""")
            var i = 0
            while (i < format.length) {
                when {
                    format.startsWith("yyyy", i) -> { sb.append("[0-9]{4}"); i += 4 }
                    format.startsWith("MMM", i) -> { sb.append("[a-z]{3}"); i += 3 }
                    format.startsWith("dd", i) || format.startsWith("MM", i) || format.startsWith("yy", i) -> {
                        sb.append("[0-9]{2}"); i += 2
                    }
                    else -> { sb.append(Regex.escape(format[i].toString())); i++ }
                }
            }
            sb.append("""(?![0-9a-z])(?![.,/\-:][0-9])""")
            return Regex(sb.toString())
        }
    }
}
