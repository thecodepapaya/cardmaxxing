package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.ports.AdmissionGate

/**
 * The body tests for a sender the catalog and the templates do not name (phone-data-model.md 8.5). They decide from
 * the structure every bank's alert has and hold no bank, card or merchant name.
 *
 * [admits], for a sender in no directory: the message has all of
 *
 * 1. a money figure with its currency mark, in rupees or in another currency. One with no mark never opens a sender: "books
 *    received 2 on …" from a library reads like a payment, and this decides whether a stranger's message is kept (D118);
 * 2. a completed-transaction verb;
 * 3. the masked tail of a card or account, with a card or account word in the message, that is not a wallet's, a
 *    policy's, a loan's and so on ([PaymentSide.isOfHolding]);
 *
 * and none of: a one-time code being delivered, an offer ([isOffer]), a payment that failed, a payment that has not
 * happened yet ([NegativeRules]), a payment told from the other party's side ([PaymentSide]). What a footer says ("Not
 * you? Call …", a link to dispute it) decides nothing: made-up alerts look the same, and what holds those back is that
 * one message never opens a sender.
 *
 * [admitsFromLearned], for a sender the phone learned: the same, where a figure with no mark counts too if its place is certain
 * ([UnmarkedRupees]), or a bill or balance message: a
 * statement, a due date or a labelled balance, with a figure or a date and the masked tail, or "credit card" where a
 * bill names no number. A learned sender may be a shop, so every one of its messages is tested.
 *
 * The words of a party's name are not the message's own and decide nothing ([OwnWording]). An offer that names a sum as if
 * it had been paid states no payment ([Lexicon.isOffer]).
 *
 * The text is tested in memory and nothing about it is kept; the caller drops a message that fails. Pure.
 */
class StructuralAdmissionGate(wording: Wording) : AdmissionGate {
    private val lexicon = wording.lexicon
    private val negativeRules = wording.negativeRules
    private val ownWording = wording.ownWording
    private val paymentSide = wording.paymentSide
    private val DUE = Regex("""\b${lexicon.DUE_CUE}\b""")

    override fun admits(canonicalText: String): Boolean {
        val t = ownWording.of(canonicalText)
        return isTransaction(t, lexicon.figures(t))
    }

    override fun admitsFromLearned(canonicalText: String): Boolean {
        val t = ownWording.of(canonicalText)
        return isTransaction(t, lexicon.unmarked.figures(t)) || isBill(t)
    }

    private fun isTransaction(t: String, money: List<Lexicon.Money>): Boolean {
        if (t.isBlank()) return false
        if (money.isEmpty()) return false
        if (!lexicon.hasCompletedVerb(t)) return false
        if (!hasBankTail(t)) return false
        if (lexicon.deliversOtp(t) || isOffer(t, money)) return false
        // "Get a loan of Rs 5,00,000 credited to your A/c XX1234 instantly": the verb states no payment that happened.
        if (lexicon.sentences(t).map { t.substring(it) }.filter { lexicon.hasCompletedVerb(it) }.let { all -> all.isNotEmpty() && all.all(::statesOffer) }) return false
        if (negativeRules.check(t) != NegativeRules.Verdict.NONE) return false
        // "Order value is Rs 500. The amount is refunded to your A/c XX1234 if …": the only verb says nothing happened.
        if (negativeRules.isCreditUnmade(t) && lexicon.verbs(t).none { it.direction == Lexicon.Direction.OUT }) return false
        return lexicon.sentences(t).none { s ->
            // "Recharge of Rs 125 done. Payment received using credit card XX4321." has its figure in the other sentence.
            paymentSide.isOtherParty(t, s) || (money.any { it.range.first in s } && paymentSide.creditsHolding(t, s))
        }
    }

    /**
     * Offer wording, unless it is a line beside a payment ("To dispute click here", "Apply now for a loan"): another
     * sentence, free of it, says that money left a card or account. A credit beside an offer is mostly the offer.
     */
    private fun isOffer(t: String, money: List<Lexicon.Money>): Boolean {
        if (!lexicon.hasPromotionalWording(t)) return false
        return lexicon.sentences(t).none { s ->
            val text = t.substring(s)
            val verbs = lexicon.verbs(text).filter { it.completed }
            verbs.isNotEmpty() && verbs.all { it.direction == Lexicon.Direction.OUT } && money.any { it.range.first in s } &&
                lexicon.maskedTails(t).any { it.range.first in s } && !lexicon.hasPromotionalWording(lexicon.paymentPart(text))
        }
    }

    private fun statesOffer(sentence: String): Boolean = lexicon.mentionsMoney(sentence) && lexicon.isOffer(sentence)

    private fun isBill(t: String): Boolean {
        if (t.isBlank()) return false
        if (lexicon.deliversOtp(t) || lexicon.hasPromotionalWording(t)) return false
        if (negativeRules.check(t) == NegativeRules.Verdict.FAILED) return false
        if (paymentSide.mentionsHolding(t)) return false
        // A sentence that moves money makes it a transaction, which has its own test.
        val figures = lexicon.unmarked.figures(t)
        if (lexicon.sentences(t).any { s -> figures.any { it.range.first in s } && lexicon.hasCompletedVerb(t.substring(s)) }) return false
        val labels = lexicon.labels(t)
        val names = hasBankTail(t)
        val bill = DUE.containsMatchIn(t) || labels.any { it.label == Lexicon.Label.TOTAL_DUE || it.label == Lexicon.Label.MINIMUM_DUE }
        if (bill) return names || (lexicon.maskedTails(t).isEmpty() && CREDIT_CARD.containsMatchIn(t))
        return names && figures.any { it.isRupees } && labels.isNotEmpty()
    }

    private fun hasBankTail(t: String): Boolean = lexicon.maskedTails(t).any { !paymentSide.isOfHolding(t, it) }

    private companion object {
        val CREDIT_CARD = Regex("""\bcredit ?cards?\b""")
    }
}
