package dev.thecodepapaya.cardmaxxing.core.parsing.wallet

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.NegativeRules
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.OwnWording
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Conversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DateTimeFormats
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldValue
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import java.time.Instant

/**
 * Admission test and extraction for a message that names a wallet (phone-data-model.md 8.5, "Wallets"). It is read only when
 * one sentence, and no other, has exactly one amount in rupees apart from a labelled balance, a completed verb, and the
 * wallet's name tied to that verb ("paid using …", "added to …"); or when the message states the wallet's balance and no
 * other money. Everything else gives null, and the caller drops the message.
 *
 * Every field is converted from a span of the canonical text, so it is in the message literally. No wallet, shop or bank is
 * named here: the names come in as the provider's `phrases`. Pure.
 */
class WalletMessageReader(wording: Wording) {
    private val rules = wording.rules
    private val lexicon = wording.lexicon
    private val negativeRules = wording.negativeRules
    private val ownWording = wording.ownWording

    fun read(canonicalText: String, receivedAt: Instant, phrases: List<String>): FieldExtraction? {
        if (canonicalText.isBlank() || canonicalText.length > MAX_LENGTH) return null
        val text = Reading(canonicalText, receivedAt, phrases)
        if (!text.namesWallet || lexicon.deliversOtp(text.t)) return null
        return text.extract()
    }

    // The patterns with words of the pack; those that have none are in the companion. All match text after Lexicon.fold.

    /** "<name> Later", "<name> credit card", "<name> UPI", "<name> gift card": another product with the wallet's name in front. */
    private val NOT_THE_WALLET = Regex("""[ \-]+(?:${rules.any(WordList.WALLET_OTHER_PRODUCTS)}|credit(?! ?balance))\b""")
    private val OUT_VERB = Regex("""\b${rules.any(WordList.WALLET_OUT)}\b""")
    private val IN_VERB = Regex("""\b${rules.any(WordList.WALLET_IN)}\b""")
    private val BACK_VERB = Regex("""\b${rules.any(WordList.WALLET_BACK)}\b""")
    private val REFUND_NOUN = Regex("""\b${rules.any(WordList.BACK_NOUNS)}\b""")
    private val PAYMENT_NOUN = Regex("""\b${rules.any(WordList.WALLET_PAYMENT_NOUNS)}\b""")
    private val SUCCEEDED = Regex("""(?<!\bnot )\b${rules.any(WordList.WALLET_SUCCEEDED)}\b""")
    private val ADDED = Regex("""\b${rules.any(WordList.WALLET_ADDED)}\b""")
    private val FROM = Regex("""\b${ParseRules.oneOf(FixedWords.SOURCE_CUES)} $WORDS$M""")
    private val INTO = Regex("""(?<!\blinked )(?<!\bregistered )(?<!\bconnected )\b${ParseRules.oneOf(FixedWords.WALLET_INTO_CUES)} $WORDS$M""")
    private val TO = Regex("""\b${ParseRules.oneOf(FixedWords.DESTINATION_CUES)}\b""")
    private val CONDITION = Regex(
        """\b(?:${rules.any(WordList.WALLET_CONDITIONS)}|after (?:you|delivery|(?:your |the )?(?:order|purchase|payment|first|next))|on (?:your |the |a )?(?:next|first)|""" +
            """friends? (?:has |have |just )?(?:received|paid|added))\b|^(?:please )?(?:confirm|verify|approve)\b""",
    )
    private val NOT_MONEY = Regex(""" ${rules.any(WordList.WALLET_NOT_MONEY)}\b""")
    private val SAVING = Regex(""" ${rules.any(WordList.WALLET_SAVINGS)}\b""")
    private val PENDING = Regex(
        """\b(?:${rules.any(WordList.WALLET_PENDING)}|""" +
            """(?:in|within) (?:the )?(?:next )?[0-9]+(?: ?(?:-|to) ?[0-9]+)? ?(?:min|hour|hr|day|week|business|working)[a-z]*)\b""",
    )
    private val FAILURE = Regex("""\b${rules.any(WordList.WALLET_FAILED)}\b""")

    /** An order on its way tells again of a payment that has had its own message, often a day before. */
    private val ORDER_NEWS = Regex(
        """\b${rules.any(WordList.WALLET_ORDER_NEWS)}\b|\border\b[^.!?]{0,40}\bpicked up\b""",
    )
    private val PAID_WITH = Regex("""\b${rules.any(WordList.WALLET_OTHER_MEANS)}\b""")
    private val A_BILL = Regex(""" ${FixedWords.BILL_NOUNS}\b""")
    private val GIVEN = Regex("""\b${rules.any(WordList.WALLET_GIFT_WORDS)}\b""")
    private val OF_AN_OFFER = Regex("""\b${rules.any(WordList.WALLET_OFFER_THINGS)}\b|%""")
    private val NOT_THE_BALANCE = Regex(
        """\b${rules.any(WordList.WALLET_OTHER_BALANCES)} (?:avl\.? |available )?$""",
    )
    private val BOUND = Regex("""\b${rules.any(WordList.WALLET_BALANCE_BOUNDS)}\b""")
    private val NAME_END = Regex(
        """ ${rules.any(WordList.WALLET_NAME_ENDS)}\b| - |[(,;:|!?]|\.(?: |$)""",
    )
    private val NO_NAME = Regex("""\b${rules.any(WordList.WALLET_NOT_A_PARTY)}\b|^[0-9:.+\- ]+$|https?:|www\.""")
    private val GENERIC = Regex("""a|${rules.any(WordList.WALLET_GENERIC_NAMES)}""")
    private val REFERENCE = Regex(
        """(?<![a-z0-9])(upi ref(?:erence)?|${rules.any(WordList.REFERENCE_LABELS)})(?: ?(?:no|number|id))?\.?[ :/#\-]{0,3}(?=[a-z0-9]*[0-9])([a-z0-9]{4,40})(?![a-z0-9@])""",
    )

    private enum class Kind { OUT, IN, BACK }

    /** The one sentence that states a movement: its [clause] ends where another statement or an advert begins. */
    private class Movement(val kind: Kind, val figure: Lexicon.Money, val verb: IntRange, val sentence: IntRange, val clause: IntRange)

    private class DateHit(val range: IntRange, val format: String, val value: FieldValue.Date)

    private inner class Reading(private val canonical: String, private val receivedAt: Instant, phrases: List<String>) {
        private val plain = Lexicon.fold(canonical)
        private val names: List<IntRange> = phrases
            .flatMap { p -> Regex("""(?<![\p{L}\p{N}])${p.split(' ').joinToString("[^\\p{L}\\p{N}]+") { Regex.escape(it) }}(?![\p{L}\p{N}])""").findAll(plain) }
            .map { it.range }.filterNot { NOT_THE_WALLET.matchesAt(plain, it.last + 1) }
        val namesWallet get() = names.isNotEmpty()

        /** The text with each name of the wallet as a run of [MARK]s, so that no rule reads a word inside it. Same length. */
        val t: String = marked(plain)

        /** [t] without the deciding words of a shop's name. */
        private val own: String = marked(ownWording.of(canonical))
        private val figures = lexicon.unmarked.figures(plain)
        private val sentences = lexicon.sentences(plain)
        private val labels: Map<Lexicon.Money, Boolean> = balanceFigures()
        private val dates = findDates()

        private fun marked(s: String): String = String(s.toCharArray().also { c -> for (r in names) for (i in r) c[i] = MARK })

        fun extract(): FieldExtraction? {
            val told = sentences.mapNotNull(::movement)
            if (told.size > 1) return null
            val m = told.singleOrNull() ?: return balanceAlone()
            val amount = amount("amount", m.figure)?.takeIf { it.minor > 0 } ?: return null
            if (m.kind != Kind.OUT && sellsElsewhere(m) && !isEvidenced(m)) return null
            val values = LinkedHashMap<String, FieldValue>()
            values["amount"] = amount
            balance()?.let { values["available_balance"] = it }
            merchant(m)?.let { values["merchant"] = it }
            transactionDate(m)?.let { hit ->
                values["txn_date"] = hit.value
                time(hit)?.let { values["txn_time"] = it }
            }
            references().forEach { (field, value) -> values[field] = value }
            if (m.kind == Kind.IN) expiry(m)?.let { values["valid_until"] = it }
            val type = when (m.kind) {
                Kind.OUT -> EventType.SPEND
                Kind.IN -> EventType.PAYMENT_RECEIVED
                Kind.BACK -> EventType.REFUND
            }
            return extraction(type, values, promotional = m.kind == Kind.IN && isGift(m))
        }

        private fun extraction(type: EventType, values: Map<String, FieldValue>, promotional: Boolean = false) = FieldExtraction(
            templateId = null,
            templateVersion = null,
            eventType = type,
            rail = if (type == EventType.BALANCE_UPDATE) null else Rail.OTHER,
            fundingSource = FundingSource.BANK_ACCOUNT,
            fields = DefaultTemplateEngine.toParsedFields(values),
            promotional = promotional,
        )

        // -------------------------------------------------------------------------------------- the movement

        private fun movement(sentence: IntRange): Movement? {
            val s = own.substring(sentence)
            if (s.endsWith("?")) return null
            val figure = figures.singleOrNull { it.range.first in sentence && it !in labels } ?: return null
            val at = sentence.first
            val before = s.substring(0, figure.range.first - at)
            val after = figure.range.last + 1 - at
            if (BOUND_BEFORE.containsMatchIn(before) || NOT_MONEY.matchesAt(s, after) || CARD_ADDED.containsMatchIn(before)) return null
            val verbs = verbs(s)
            for (kind in listOf(Kind.BACK, Kind.IN, Kind.OUT)) {
                if (kind == Kind.OUT && (SAVED_BEFORE.containsMatchIn(before) || SAVING.matchesAt(s, after))) continue
                for (verb in verbs.filter { it.first == kind }.map { it.second }) {
                    val tie = tie(kind, s, verb) ?: continue
                    val complete = maxOf(figure.range.last - at, verb.last, tie.last)
                    val clause = 0..(CLAUSE_END.find(s, complete + 1)?.range?.first?.minus(1) ?: (s.length - 1))
                    if (!isStated(kind, s, clause, verb, tie, verbs)) continue
                    return Movement(kind, figure, verb.shift(at), sentence, clause.shift(at))
                }
            }
            return null
        }

        /** Every completed verb with what it does to the wallet. "Refund … credited" is money back. */
        private fun verbs(s: String): List<Pair<Kind, IntRange>> {
            val refund = REFUND_NOUN.containsMatchIn(s)
            val back = BACK_VERB.findAll(s).map { it.range }.toList()
            val added = IN_VERB.findAll(s).map { it.range }.filter { r -> back.none { it.first <= r.last && r.first <= it.last } }
            val out = OUT_VERB.findAll(s).map { it.range }
            val succeeded = if (refund) emptySequence() else PAYMENT_NOUN.find(s)?.let { p -> SUCCEEDED.findAll(s, p.range.last).map { it.range } }.orEmpty()
            val refunded = if (refund) SUCCEEDED.findAll(s).map { it.range } else emptySequence()
            return (back.map { Kind.BACK to it } + added.map { (if (refund) Kind.BACK else Kind.IN) to it } +
                refunded.map { Kind.BACK to it } + (out + succeeded).map { Kind.OUT to it })
                .filterNot { (_, r) -> NOT_DONE_BEFORE.containsMatchIn(s.substring(0, r.first)) }
        }

        /** The words that tie the wallet to [verb], or null when the money did not go into it (or out of it). */
        private fun tie(kind: Kind, s: String, verb: IntRange): IntRange? {
            val into = INTO.findAll(s).map { it.range }.toList()
            // "Payment of Rs 500 to <name> is successful": into it, whatever the verb says.
            if (kind == Kind.OUT && into.isNotEmpty()) return null
            SUBJECT.findAll(s).firstOrNull { it.range.last + 1 == verb.first }?.let { return it.range }
            if (kind == Kind.OUT) return FROM.find(s)?.range
            val next = TO.find(s, verb.last + 1)?.range
            return if (next == null) into.firstOrNull() else into.firstOrNull { it.first == next.first }
        }

        private fun isStated(kind: Kind, s: String, clause: IntRange, verb: IntRange, tie: IntRange, verbs: List<Pair<Kind, IntRange>>): Boolean {
            val c = s.substring(clause)
            val footer = FOOTER.findAll(s).map { it.range.first }.firstOrNull { it > maxOf(verb.last, tie.last) } ?: s.length
            val told = s.substring(0, footer)
            val asCredit = ADDED.replace(c, "credited")
            if (CONDITION.containsMatchIn(told) || PENDING.containsMatchIn(EXPIRES_SOON.replace(told, " "))) return false
            if (negativeRules.check(ADDED.replace(told, "credited")) != NegativeRules.Verdict.NONE) return false
            // Read whole: what is a footer beside a payment ("in case of …", "if not …") may be a credit's condition.
            if (kind != Kind.OUT && negativeRules.isConditional(ADDED.replace(s, "credited"))) return false
            // "Rs 150 added to <name> expires tomorrow" reminds of a credit told before; "… as it expired" is no payment.
            if (if (kind == Kind.OUT) EXPIRY_WORD.containsMatchIn(told) else tie.first > verb.first && RUNS_OUT_NOW.matchesAt(s, tie.last + 1)) return false
            if (lexicon.isOffer(asCredit) || lexicon.hasPromotionalWording(c)) return false
            val failure = FAILURE.findAll(told).map { it.range }.toList()
            return when (kind) {
                Kind.OUT -> failure.isEmpty() && !ORDER_NEWS.containsMatchIn(own) && !otherInstrument(c) && !TO_YOU.containsMatchIn(c)
                // "Refund for your failed payment has been credited", "refunded as the order was cancelled".
                else -> failure.all { f -> f.first < verb.first || REASON.containsMatchIn(s.substring(verb.last + 1, f.first)) } &&
                    (kind == Kind.BACK || verbs.none { it.first == Kind.OUT && it.second.first in clause })
            }
        }

        /** A card, an account or cash in the clause besides the wallet: a payment split between two, or not the wallet's at all. */
        private fun otherInstrument(clause: String): Boolean =
            PAID_WITH.containsMatchIn(clause) || lexicon.instrumentWords(clause).any { w ->
                clause.substring(0, w.range.first).trimEnd().lastOrNull() != MARK && !A_BILL.matchesAt(clause, w.range.last + 1)
            }

        // ---------------------------------------------------------------------------------- whose money it is

        /** True when the credit's own words say that the provider gave the money, or it runs out and nobody paid it in. */
        private fun isGift(m: Movement): Boolean {
            val c = t.substring(m.clause)
            if (GIVEN.findAll(c).any { !ADVERT_BEFORE.containsMatchIn(c.substring(0, it.range.first)) }) return true
            if (isHeadedAsGift(m)) return true
            if (GIFT_CARD.containsMatchIn(c) || BY_YOU.containsMatchIn(c) || otherInstrument(c)) return false
            return sentences.any { RUNS_OUT.containsMatchIn(t.substring(it)) && speaksOfCredit(it, m) }
        }

        /** "Cashback received! Rs 50 added to …": the sentence before it, with no figure of its own, says what the money is. */
        private fun isHeadedAsGift(m: Movement): Boolean {
            val heading = sentences.lastOrNull { it.last < m.sentence.first }?.takeIf { h -> figures.none { it.range.first in h } } ?: return false
            return GIFT_HEADING.containsMatchIn(t.substring(heading))
        }

        private fun speaksOfCredit(sentence: IntRange, m: Movement): Boolean {
            if (sentence == m.sentence) return true
            val amount = amount("amount", m.figure)
            return !OF_AN_OFFER.containsMatchIn(t.substring(sentence)) &&
                figures.filter { it.range.first in sentence }.all { it.isRupees && amount("amount", it) == amount }
        }

        private fun sellsElsewhere(m: Movement): Boolean {
            val rest = own.substring(0, m.clause.first) + " " + own.substring(m.clause.last + 1)
            return lexicon.hasPromotionalWording(rest) || lexicon.sentences(rest).any { r -> lexicon.isOffer(rest.substring(r).trimStart(',', ';', ' ')) }
        }

        private fun isEvidenced(m: Movement): Boolean =
            balance() != null || references().isNotEmpty() || expiry(m) != null || HAPPENED.containsMatchIn(own.substring(m.clause)) ||
                otherInstrument(t.substring(m.clause))

        // ------------------------------------------------------------------------------------------- balance

        /** Figures that stand right after a balance label; true for those that are this wallet's balance. */
        private fun balanceFigures(): Map<Lexicon.Money, Boolean> {
            val out = LinkedHashMap<Lexicon.Money, Boolean>()
            val hits = lexicon.labels(plain).filter { it.label == Lexicon.Label.BALANCE || it.label == Lexicon.Label.AVAILABLE }
            for (hit in hits) {
                val sentence = Lexicon.sentenceAt(sentences, hit.range.first) ?: continue
                val figure = figures.firstOrNull { it.range.first > hit.range.last && it.range.first in sentence } ?: continue
                if (!BALANCE_GAP.matches(t.substring(hit.range.last + 1, figure.range.first))) continue
                val before = t.substring(sentence.first, maxOf(sentence.first, hit.range.first))
                val ofAnother = NOT_THE_BALANCE.containsMatchIn(before) || lexicon.maskedTails(plain.substring(sentence)).isNotEmpty()
                out[figure] = !ofAnother
            }
            return out
        }

        private fun balance(): FieldValue.Amount? {
            val stated = labels.filterValues { it }.keys
            return stated.map { amount("available_balance", it) ?: return null }.distinct().singleOrNull()
        }

        private fun balanceAlone(): FieldExtraction? {
            if (figures.isEmpty() || figures.any { labels[it] != true }) return null
            val value = balance() ?: return null
            val said = sentences.filter { s -> figures.any { it.range.first in s } }
            val clear = said.all { r ->
                val s = own.substring(r)
                MARK in s && !s.endsWith("?") && !CONDITION.containsMatchIn(s) && !BOUND.containsMatchIn(s) && !WILL.containsMatchIn(s)
            }
            if (!clear || lexicon.hasPromotionalWording(own) || sentences.any { lexicon.isOffer(own.substring(it)) }) return null
            return extraction(EventType.BALANCE_UPDATE, mapOf("available_balance" to value))
        }

        // -------------------------------------------------------------------------------------------- fields

        private fun convert(field: String, range: IntRange, format: String? = null): FieldValue? =
            (FieldConversion.convertSpan(field, canonical, range.first, range.last + 1, format, receivedAt) as? Conversion.Value)?.value

        /** Null for a figure whose currency or decimal mark is unclear. */
        private fun amount(field: String, figure: Lexicon.Money): FieldValue.Amount? {
            if (!figure.isRupees || "dr" in plain.substring(figure.mark)) return null
            if (ODD_GROUPS.containsMatchIn(plain.substring(figure.number)) || SCALED.matchesAt(plain, figure.range.last + 1)) return null
            return convert(field, figure.number) as? FieldValue.Amount
        }

        private fun merchant(m: Movement): FieldValue? {
            val cue = when (m.kind) {
                Kind.OUT -> PAYEE
                Kind.BACK -> PAYER
                Kind.IN -> return null
            }
            val found = cue.findAll(plain, m.sentence.first).takeWhile { it.range.last < m.sentence.last }.mapNotNull { c ->
                val start = c.range.last + 1
                val stop = NAME_END.find(plain, start)?.range?.first ?: plain.length
                val end = minOf(stop, m.sentence.last + 1, t.indexOf(MARK, start).let { if (it < 0) plain.length else it })
                val raw = plain.substring(start, maxOf(start, end))
                val name = raw.trimEnd(' ', '.', '!', ',', '-', '*')
                val range = start until start + name.length
                val taken = figures.any { it.range.first <= range.last && range.first <= it.range.last } || dates.any { it.range.first <= range.last && range.first <= it.range.last }
                if (name.length !in 2..MAX_NAME || taken || NO_NAME.containsMatchIn(name) || name.split(' ').all { GENERIC.matches(it) }) null else range
            }.toList()
            return found.distinctBy { plain.substring(it) }.singleOrNull()?.let { convert("merchant", it) }
        }

        /** "on 5 Aug 2026" after the verb: the day it happened, never one still to come. */
        private fun transactionDate(m: Movement): DateHit? = dates.filter { hit ->
            hit.range.first in m.sentence && (m.kind == Kind.OUT || hit.range.first > m.verb.last) &&
                ON.containsMatchIn(plain.substring(m.sentence.first, hit.range.first)) && !hit.value.value.isAfter(receivedOn)
        }.distinctBy { it.value }.singleOrNull()

        private fun time(date: DateHit): FieldValue? {
            val m = TIME_AFTER.matchAt(plain, date.range.last + 1) ?: return null
            val time = m.groups[1]!!
            val format = (if (time.value.count { it == ':' } == 2) "HH:mm:ss" else "HH:mm").let { if (m.groupValues[2].isEmpty()) it else it.replace("HH", "hh") + " a" }
            return convert("txn_time", time.range, format)
        }

        private fun references(): Map<String, FieldValue> =
            REFERENCE.findAll(plain).groupBy({ if (it.groupValues[1].startsWith("upi") || it.groupValues[1] == "rrn") "upi_ref" else "txn_ref" }, { it.groups[2]!!.range })
                .mapNotNull { (field, ranges) -> ranges.mapNotNull { convert(field, it) }.distinct().singleOrNull()?.let { field to it } }.toMap()

        /** The last day to spend this credit: right after "expires on" or "valid till", not of an offer or another amount. */
        private fun expiry(m: Movement): FieldValue? {
            val found = EXPIRY.findAll(plain).mapNotNull { c -> dates.firstOrNull { it.range.first == c.range.last + 1 } }
                .filter { hit -> Lexicon.sentenceAt(sentences, hit.range.first)?.let { speaksOfCredit(it, m) } == true }
            return found.map { it.value }.distinct().toList().singleOrNull()?.takeUnless { it.value.isBefore(receivedOn) }
        }

        private val receivedOn get() = receivedAt.atOffset(DateTimeFormats.IST).toLocalDate()

        private fun findDates(): List<DateHit> {
            val all = DATE_SHAPES.flatMap { (format, shape) ->
                shape.findAll(plain).mapNotNull { m -> (convert("txn_date", m.range, format) as? FieldValue.Date)?.let { DateHit(m.range, format, it) } }
            }
            val kept = ArrayList<DateHit>()
            for (hit in all.sortedWith(compareBy({ -(it.range.last - it.range.first) }, { it.range.first }))) {
                fun touches(r: IntRange) = r.first <= hit.range.last && hit.range.first <= r.last
                if (kept.none { touches(it.range) } && figures.none { touches(it.range) }) kept += hit
            }
            return kept.sortedBy { it.range.first }
        }

        private fun IntRange.shift(by: Int) = first + by..last + by
    }

    private companion object {
        const val MAX_LENGTH = 2000
        const val MAX_NAME = 60
        const val MARK = '\u0001'
        const val M = "\u0001+"

        // Everything below matches text after Lexicon.fold: lower-case ASCII letters.

        /** Right before a verb: it is to happen, may happen, or did not. */
        val NOT_DONE_BEFORE = Regex(
            """\b(?:(?:will|shall|can|may|could|would|should|might|must|to|cannot)(?: (?:be|get|have|been|also|soon|now|automatically|instantly|not))*|""" +
                """not(?: (?:be|been|yet|get))*|yet to be|never|being|gets?|getting) $|n['’]t(?: (?:be|been|get))? $|""" +
                // "Rs 100 off on orders paid using …", "users who paid using …": which payments, not that one was made.
                """\b(?:orders|bills|recharges|purchases|payments|users|who|on (?:[a-z]+ )?(?:order|bill|recharge|purchase)) $""",
        )

        private const val WORDS = """(?:(?!(?:and|or|to|into|in|from|using|via|with|through|thru|by|at|for|on|cards?|cc|accounts?|a/c|ac|acct|bank|upi)\b)[a-z0-9&'’.\-]+ ){0,3}"""
        val SUBJECT = Regex("""$M(?: (?:balance|wallet|account|a/c))?(?: (?:is|was|has been))?(?: successfully)? """)

        /** A comma, a dash or "and get …" after a complete statement begins another one. */
        val CLAUSE_END = Regex("""[,;|](?![0-9])| [-–] | \(|\b(?:and|&) (?:get|earn|win|enjoy|save|avail)\b""")

        /** "…, if not you call us": says nothing about the payment. Any other "if" is a condition. */
        val FOOTER = Regex("""\b(?:if (?:not|disputed|un[a-z]+|(?:you|u) (?:did|have|do)(?: not|n['’]t)|this was)|in case|not (?:you|u|done by|by you))\b""")
        /** Around the figure: a bound ("orders above Rs 499"), a discount or a limit is no money that moved. */
        val BOUND_BEFORE = Regex("""\b(?:above|over|below|under|at ?least|min(?:imum)?(?: of)?|up ?to) $""")
        val SAVED_BEFORE = Regex("""\b(?:saved?|earned|won)(?: (?:a|flat|of))? $""")
        val CARD_ADDED = Regex("""(?<!\bgift )(?<!\bgift-)\bcard(?: [x*•.]*[0-9]{3,})? (?:has been|is|was) (?:successfully )?(?:added|linked)\b""")

        val EXPIRY_WORD = Regex("""\bexpir(?:e[sd]?|y|ing)\b""")
        val RUNS_OUT_NOW = Regex(
            """(?: (?:wallet|balance|account|a/c))?(?: on [0-9a-z][0-9a-z/.\- ]{3,12}?)?(?: \([^)]*\))?(?: (?:(?:is|are|has|have|will|about to|going to|set to) )+expir(?:e|ed|ing)| expire[sd])\b""",
        )
        val EXPIRES_SOON = Regex("""\bexpir(?:es?|ing) (?:soon|shortly|tomorrow|(?:in|within) [0-9]+ [a-z]+)\b""")
        val REASON = Regex("""\b(?:as|because|since|due to|for|of|against|towards)\b""")

        val TO_YOU = Regex("""\bto you\b""")

        val ADVERT_BEFORE = Regex("""(?:%|\b(?:get|earn|win|enjoy|avail|up ?to)) (?:[a-z0-9%]+ ){0,2}$""")
        val GIFT_HEADING = Regex("""\b(?:cash ?back|rewards?|bonus) (?:is |was |has been )?(?:received|credited|added|unlocked|earned)\b|\byou(?:['’]ve| have)? won\b""")
        val GIFT_CARD = Regex("""\bgift ?cards?\b|\bvouchers?\b""")
        val BY_YOU = Regex("""\bby you\b|\byou(?:['’]ve| have)?(?: successfully)? (?:added|loaded)\b""")
        val RUNS_OUT = Regex("""\bexpir(?:es|y|ing|e)\b|\bvalid (?:till|until|up ?to|thru|for [0-9]+)\b|\buse (?:it |this )?(?:by|before)\b""")
        val HAPPENED = Regex("""\b(?:has|have) been\b|\b(?:is|was|were) (?:successfully )?(?:added|credited|loaded|refunded|received)\b|\bsuccessful(?:ly)?\b""")

        val BALANCE_GAP = Regex(
            """(?: (?:in|of|on|for)(?: (?:your|the))? $M(?: (?:wallet|account))?)?[ .:=\-]*""" +
                """(?:as (?:on|of|at) [0-9][0-9a-z:/.\-]*(?: [0-9a-z:]{2,8}){0,3}?[ .:=\-]+)?(?:(?:is|now|stands at)[ .:=\-]+)*""",
        )
        val WILL = Regex("""\b(?:will|shall|would|could|may|might)\b""")

        /** "1,00": a comma where a decimal point may be meant. */
        val ODD_GROUPS = Regex(""",[0-9]{1,2}(?![0-9,])|,[0-9]{4,}""")
        val SCALED = Regex("""[a-z%]| ?(?:lakhs?|crores?|lacs?|cr|k|%)(?![a-z])""")

        val PAYEE = Regex("""(?<![a-z0-9])(?:at|to|towards) |(?<= )@ """)
        val PAYER = Regex("""(?<![a-z0-9])(?:from|by|at) """)
        val ON = Regex("""(?<!\bplaced )(?<!\bordered )(?<!\bexpires )(?<!\bexpire )(?<!\border )\bon $""")
        val TIME_AFTER = Regex(""",?(?: at)? ([0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?: ([ap]m))?)(?![0-9a-z:])""")
        val EXPIRY = Regex("""\b(?:expir(?:es?|y|ing)(?: (?:date|on|by|is))*|valid (?:till|until|up ?to|thru)|use (?:it |this )?(?:by|before))[ :]+""")

        /** The dates of 8.6 and those with a one-digit day. One with no year counts only after a word that leads to a date. */
        val DATE_SHAPES: List<Pair<String, Regex>> = run {
            val day = "[0-9]{2}"
            val word = "[a-z]{3}"
            val start = """(?<![0-9a-z])(?<![0-9][.,/\-])"""
            val led = """(?<=\b(?:on|by|till|until|before|upto|thru) )"""
            val end = """(?![0-9a-z])(?![.,/\-:][0-9])"""
            fun shape(body: String, before: String = start) = Regex(before + body + end)
            listOf(
                "dd-MM-yy" to shape("$day-$day-$day"), "dd-MM-yyyy" to shape("$day-$day-[0-9]{4}"),
                "dd/MM/yy" to shape("$day/$day/$day"), "dd/MM/yyyy" to shape("$day/$day/[0-9]{4}"),
                "dd.MM.yy" to shape("""$day\.$day\.$day"""), "dd.MM.yyyy" to shape("""$day\.$day\.[0-9]{4}"""),
                "yyyy-MM-dd" to shape("[0-9]{4}-$day-$day"),
                "d-MMM-yy" to shape("[0-9]{1,2}-$word-$day"), "d-MMM-yyyy" to shape("[0-9]{1,2}-$word-[0-9]{4}"),
                "d MMM yy" to shape("[0-9]{1,2} $word $day"), "d MMM yyyy" to shape("[0-9]{1,2} $word [0-9]{4}"),
                "d MMM, yyyy" to shape("[0-9]{1,2} $word, [0-9]{4}"), "d MMMM yyyy" to shape("[0-9]{1,2} [a-z]{3,9} [0-9]{4}"),
                "MMM d, yyyy" to shape("$word [0-9]{1,2}, [0-9]{4}"), "ddMMMyy" to shape("$day$word$day"), "ddMMMyyyy" to shape("$day$word[0-9]{4}"),
                "d MMM" to shape("[0-9]{1,2} $word", led), "d-MMM" to shape("[0-9]{1,2}-$word", led),
            )
        }
    }
}
