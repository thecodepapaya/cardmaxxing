package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PaymentSide.Role
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf

/**
 * What a message proves about the card or account whose ending was read from it (phone-data-model.md 8.7, "Founding an account",
 * P103): that it is the user's at the sender's bank, that it is not, or neither. Asked once for every reading, whoever made it: a
 * template, the rules or the phone's model.
 *
 * What proves ownership are [FixedWords], so no pack can make a stranger's account the user's; a pack's words only take away
 * ([PaymentSide.isCounterparty]). It knows wordings, and banks' names only through [BankNames]. Pure.
 */
class EndingOwner(private val lexicon: Lexicon, private val ownWording: OwnWording, private val side: PaymentSide) {

    fun of(canonical: String, extraction: FieldExtraction, issuerId: String, banks: BankNames): EndingProof {
        val kind = instrumentKindOf(extraction.fundingSource, extraction.fields) ?: return EndingProof.UNPROVEN
        val account = kind == InstrumentKind.BANK_ACCOUNT
        val digits = (if (account) extraction.fields.accountSuffix else extraction.fields.cardLast4) ?: return EndingProof.UNPROVEN
        val message = message(canonical, extraction, account)
        // The best of what its places in the message say, but a place that names another bank settles it.
        val said = message.places(digits).map { tail -> message.judge(tail, banks, issuerId) ?: return EndingProof.OTHERS }
        return said.minByOrNull { it.ordinal } ?: EndingProof.UNPROVEN
    }

    /**
     * The ending of the bank account the user can be asked about (8.7, "Is this your account?", P105) when [of] gave
     * [EndingProof.UNPROVEN]: null for a card, for an ending the message does not print, and for an account with something called a
     * bank beside it that the phone does not know, which may well be elsewhere.
     */
    fun toAskAbout(canonical: String, extraction: FieldExtraction, issuerId: String, banks: BankNames): String? {
        if (instrumentKindOf(extraction.fundingSource, extraction.fields) != InstrumentKind.BANK_ACCOUNT) return null
        val digits = extraction.fields.accountSuffix ?: return null
        val message = message(canonical, extraction, account = true)
        val places = message.places(digits)
        return digits.takeIf { places.isNotEmpty() && places.none { message.beside(it, banks, issuerId) == BankNames.Beside.UNKNOWN } }
    }

    private fun message(canonical: String, extraction: FieldExtraction, account: Boolean) =
        Message(Lexicon.fold(canonical), ownWording.of(canonical), extraction.eventType, account)

    /** [raw] and [t] have the same length; in [t] the words of the other party's name decide nothing. */
    private inner class Message(private val raw: String, private val t: String, private val type: EventType, private val account: Boolean) {
        private val sentences = lexicon.sentences(t)
        private val words = lexicon.instrumentWords(t)
        private val tails = lexicon.endings(t)
        /** The endings printed, but for the payer's ("Sender A/c XX1234"). */
        private val endings = tails.filterNot(::isPayers).mapNotNull { ending(t.substring(it.digits)) }.distinct()

        private fun ending(run: String): String? = if (account) FieldConversion.accountSuffix(run) else FieldConversion.last4(run)

        private fun isPayers(tail: Lexicon.MaskedTail): Boolean =
            words.lastOrNull { it.range.last < tail.digits.first }?.let { PAYERS.containsMatchIn(t.substring(0, it.range.first)) } == true

        /** Where [digits] are printed: as a masked ending, else (a template may read an unmasked number) as a run of digits. */
        fun places(digits: String): List<Lexicon.MaskedTail> =
            tails.filter { ending(t.substring(it.digits)) == digits }.ifEmpty {
                val runs = DIGITS.findAll(t).filter { ending(it.value) == digits }.map { Lexicon.MaskedTail(it.range, it.range) }.toList()
                runs.filter { run -> words.any { it.range.last < run.range.first && run.range.first - it.range.last <= NEAR } }.ifEmpty { runs }
            }

        private fun sentenceOf(tail: Lexicon.MaskedTail): IntRange = Lexicon.sentenceAt(sentences, tail.range.first) ?: t.indices

        /** Where what is said of [tail] alone begins: after an earlier ending of its sentence. */
        private fun from(tail: Lexicon.MaskedTail, sentence: IntRange): Int =
            tails.lastOrNull { it.digits.last < tail.range.first && it.digits.first >= sentence.first }?.let { it.digits.last + 1 } ?: sentence.first

        /** Where the word the ending follows begins ("A/c XX1234"), not one of an earlier ending; the ending's own start when there is none. */
        private fun start(tail: Lexicon.MaskedTail, from: Int): Int =
            words.lastOrNull { it.range.first >= from && it.range.last < tail.digits.first && tail.range.first - it.range.last <= NEAR }?.range?.first ?: tail.range.first

        fun beside(tail: Lexicon.MaskedTail, banks: BankNames, issuerId: String): BankNames.Beside =
            banks.beside(raw, start(tail, from(tail, sentenceOf(tail))), tail.digits.last + 1, issuerId)

        /** Null when another bank is named beside an account. */
        fun judge(tail: Lexicon.MaskedTail, banks: BankNames, issuerId: String): EndingProof? {
            val sentence = sentenceOf(tail)
            val from = from(tail, sentence)
            val start = start(tail, from)
            val beside = beside(tail, banks, issuerId)
            if (account && beside == BankNames.Beside.ANOTHER) return null
            val elsewhere = beside == BankNames.Beside.ANOTHER || beside == BankNames.Beside.UNKNOWN

            val yours = YOUR.containsMatchIn(t.substring(from, start))
            val role = side.roleAt(t, sentence, start)
            // "TEST USER has received Rs 500 from your A/c XX1234": told from the payee's side, and still the user's account.
            if (type == EventType.SPEND && yours && role == Role.SOURCE && !elsewhere) return EndingProof.OWN
            if (side.isCounterparty(t, sentence, tail, yours)) return EndingProof.OTHERS
            val before = t.substring(sentence.first, start)
            val after = t.substring(tail.digits.last + 1, sentence.last + 1)
            val into = role == Role.DESTINATION || role == Role.BENEFIT

            // "Debited to" and "charged … to" name what paid.
            val paid = role == Role.DESTINATION && (type == EventType.SPEND || type == EventType.FEE_CHARGED) && CHARGED_TO.containsMatchIn(before)
            if (type == EventType.SPEND && !paid) {
                // Money left, and went there: whatever it left is another account, which the message does not print.
                if (role == Role.DESTINATION && !(yours && DEBITED.containsMatchIn(before))) return EndingProof.OTHERS
                // "NEFT txn of Rs 500 successful. TEST USER A/c XX1234 credited."
                if (account && role == Role.SUBJECT && !yours && !DEBITED_RIGHT_BEFORE.containsMatchIn(before) && IS_MOVED.find(after)?.let { !OUT.containsMatchIn(it.groupValues[1]) } == true) return EndingProof.OTHERS
            }
            // Another bank's card can have its own sender under another name, so a name alone only takes the proof away.
            if (elsewhere && (account || into)) return EndingProof.UNPROVEN
            val here = beside == BankNames.Beside.OWN && arrived(start, sentence)
            val own = yours || paid || here || (if (account) isOwnAccount(tail, start, sentence, role, before, after) else isOwnCard(into, before))
            return if (own) EndingProof.OWN else EndingProof.UNPROVEN
        }

        /** Money came in, and nothing up to the end of the [sentence] tells of a payment the user made. */
        private fun arrived(start: Int, sentence: IntRange): Boolean =
            (type == EventType.PAYMENT_RECEIVED || type == EventType.REFUND) && !OUT.containsMatchIn(t.substring(0, sentence.last + 1)) &&
                !(if (account) MADE else MADE_TO_A_CARD).containsMatchIn(t.substring(0, start))

        private fun isOwnAccount(tail: Lexicon.MaskedTail, start: Int, sentence: IntRange, role: Role, before: String, after: String): Boolean = when {
            role == Role.SOURCE && (type == EventType.SPEND || type == EventType.REFUND || type == EventType.FEE_CHARGED) -> true
            role == Role.PLACE && type == EventType.SPEND && LEFT_ON.containsMatchIn(before) -> true
            role == Role.SUBJECT && isSubject(start, sentence, before, after) -> true
            FROM_A_PAYER.containsMatchIn(after) && arrived(start, sentence) -> true
            else -> statesItsBalance(tail, role)
        }

        /** "A/c XX1234 is credited", "A/c XX1234 debited", "debited A/c XX1234", "credited A/c XX1234". A credit after a debit is where the money went. */
        private fun isSubject(start: Int, sentence: IntRange, before: String, after: String): Boolean {
            if (TO_SOMEBODY.containsMatchIn(before)) return false
            // Before what follows: "debited A/c XX1234 and credited to TEST USER".
            if (type == EventType.SPEND && DEBITED_RIGHT_BEFORE.containsMatchIn(before)) return true
            val verb = IS_MOVED.find(after) ?: return CREDITED_RIGHT_BEFORE.containsMatchIn(before) && arrived(start, sentence)
            val told = t.substring(0, sentence.first) + before
            return OUT.containsMatchIn(verb.groupValues[1]) || !(OUT.containsMatchIn(told) || SENT_SUM.containsMatchIn(told))
        }

        /**
         * The message states a balance, in any currency, and it can only be this account's: no other ending is printed (but for the payer's) and money came
         * to it, or the balance names it ("Avl Bal in A/c XX1234 is …").
         */
        private fun statesItsBalance(tail: Lexicon.MaskedTail, role: Role): Boolean {
            if (side.mentionsHolding(t)) return false
            val figures = lexicon.unmarked.figures(t)
            return BALANCE.findAll(t).any { label ->
                val figure = figures.firstOrNull { it.range.first > label.range.last } ?: return@any false
                val gap = t.substring(label.range.last + 1, figure.range.first)
                when {
                    gap.length > FAR || !BALANCE_GAP.matches(gap) || OUT.containsMatchIn(gap) -> false
                    tail.range.first > label.range.last && tail.digits.last < figure.range.first -> true
                    endings.any { it != ending(t.substring(tail.digits)) } -> false
                    else -> role != Role.DESTINATION || (!OUT.containsMatchIn(t) && (CAME.containsMatchIn(t) || !SENT_SUM.containsMatchIn(t)))
                }
            }
        }

        /**
         * A card shows itself by nearly all its bank writes: spent on it, billed for it, paid back to it. Only "credited to Card XX1234"
         * can as well come from the bank that paid its bill, unless the message knows its limit or dues.
         */
        private fun isOwnCard(into: Boolean, before: String): Boolean = when {
            !into -> true
            type == EventType.PAYMENT_RECEIVED -> RECEIVED.containsMatchIn(t) || KNOWS_THE_CARD.containsMatchIn(t)
            type == EventType.SPEND -> !PAID.containsMatchIn(before)
            else -> true
        }
    }

    private companion object {
        /** From the account word to its ending: "A/c no. ending with XX1234". */
        const val NEAR = 24

        /** From "balance" to its figure: "Avl Bal in A/c XX1234 as on 05-Nov-26 is Rs 500". */
        const val FAR = 70

        val DIGITS = Regex("""(?<![0-9])[0-9]{3,18}(?![0-9])""")
        const val PLAIN = """(?:(?!(?:and|or|to|from|for|by|on|is|was|has)\b)[a-z0-9&.'’\-]+ )"""
        val YOUR = Regex("""\b(?:your|ur) $PLAIN{0,8}$""")
        val OUT = Regex("""\b${FixedWords.LEFT_VERBS}\b(?! ?cards?\b)""")
        val CAME = Regex("""\b(?:${FixedWords.CAME_VERBS}|cr)\b""")
        val DEBITED = Regex("""\b(?:debited|charged)\b""")
        val CHARGED_TO = Regex("""\b(?:debited to|charged(?: [^ ]+){0,3} to) $PLAIN{0,8}$""")
        val DEBITED_RIGHT_BEFORE = Regex("""\b(?:debited|debit|withdrawn):? $""")
        val PAYERS = Regex("""\b${FixedWords.PAYER_NOUNS}(?:['’]s)?[ :\-]+$""")

        /** "Fund transfer of Rs 500 is successful. A/c XX1234 is credited": not "Transaction alert! A/c XX1234 is credited". */
        val SENT_SUM = Regex("""\b(?:transfer|transaction|txn|payment|neft|imps|rtgs) of (?:${FixedWords.RUPEE_MARKS}|₹)""")
        val CREDITED_RIGHT_BEFORE = Regex("""\b(?:credited|deposited):? $""")

        /** Said before the account: the reader may have sent this money. */
        val MADE = Regex("""\b(?:transfer|transaction|txn|payment|remittance|request|instruction|mandate)\b""")

        /** Paying a card is what puts money on it, so "payment" alone says nothing there. */
        val MADE_TO_A_CARD = Regex("""\b(?:transfer|transaction|txn|request|instruction|mandate)\b""")

        /** The payer's UPI address after the account: whoever was paid is told it, not whoever paid. */
        val FROM_A_PAYER = Regex("""^[^.!?;]*?\b(?:from|by) (?:a/c linked to )?(?:vpa )?[a-z0-9._\-]+@[a-z]""")
        val LEFT_ON = Regex("""\b(?:debited|debit|spent|withdrawn|withdrawal|charged|used|txn|transaction|purchase)\b""")
        val PAID = Regex("""\b(?:paid|sent|transferred|transfer|payment|debited|deducted)\b""")
        val RECEIVED = Regex("""\breceived\b""")
        val KNOWS_THE_CARD = Regex("""\b(?:limit|lmt|outstanding|due|dues)\b""")

        /** The first thing said of the account after its ending; a figure and a date may stand between. */
        val IS_MOVED = Regex(
            """^[ :,\-]*(?:\([^)]{0,30}\) )?(?:(?:is|was|has|have|been|now|successfully|an?|with|for|by|of|rs\.?|inr|₹|[a-z]{3}) ?|[0-9][0-9,.]* ?|[:\-] ?){0,6}""" +
                """\b(${FixedWords.LEFT_VERBS}|${FixedWords.CAME_VERBS})\b(?! ?cards?\b)""",
        )

        /** "to TEST USER, A/c XX1234", "sent to TEST USER: A/c XX1234": the comma does not part the account from whose it is. */
        val TO_SOMEBODY = Regex("""\b(?:to|from|by) [a-z0-9&.'’\- ]{2,50}[,:;] $PLAIN{0,3}$""")
        val BALANCE = Regex("""\b${FixedWords.BALANCE_NOUNS}\b""")
        val BALANCE_GAP = Regex("""[^!?;]*""")
    }
}
