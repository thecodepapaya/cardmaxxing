package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.ports.AdmissionGate

/**
 * The body test for a business header in no directory (phone-data-model.md 8.5). It decides from the structure every
 * bank's alert has and holds no bank, card or merchant name. A message passes when it has all of:
 *
 * 1. a rupee figure;
 * 2. a completed-transaction verb;
 * 3. a masked instrument tail, with a card or account word in the message;
 *
 * and none of: a one-time code being delivered, promotional wording (which always fails here, even beside a real
 * payment), a payment that failed, a payment that has not happened yet ([NegativeRules]).
 *
 * The text is tested in memory and nothing about it is kept; the caller drops a message that fails. Pure.
 */
class StructuralAdmissionGate : AdmissionGate {
    override fun admits(canonicalText: String): Boolean {
        val t = Lexicon.fold(canonicalText)
        if (t.isBlank()) return false
        if (Lexicon.money(t).isEmpty()) return false
        if (!Lexicon.hasCompletedVerb(t)) return false
        if (Lexicon.maskedTails(t).isEmpty()) return false
        if (Lexicon.deliversOtp(t) || Lexicon.hasPromotionalWording(t)) return false
        return NegativeRules.check(t) == NegativeRules.Verdict.NONE
    }
}
