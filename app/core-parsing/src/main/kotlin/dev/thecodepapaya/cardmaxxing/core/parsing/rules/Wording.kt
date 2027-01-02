package dev.thecodepapaya.cardmaxxing.core.parsing.rules

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.AccountKindWords
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.EndingOwner
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.NegativeRules
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.OwnWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PaymentSide
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StatedMoney
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StructuralAdmissionGate
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.PaymentSteps
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.parsing.wallet.UnlistedWallet
import dev.thecodepapaya.cardmaxxing.core.parsing.wallet.WalletMessageReader

/**
 * The fallback reader over one pack's words: each part compiles its patterns once, when it is first asked for, and never per
 * message. Immutable, so whoever reads a message takes one [Wording] and all its parts agree.
 */
class Wording(val rules: ParseRules) {
    val lexicon by lazy { Lexicon(rules) }
    val statedMoney by lazy { StatedMoney(rules, lexicon) }
    val negativeRules by lazy { NegativeRules(rules, lexicon) }
    val ownWording by lazy { OwnWording(rules, lexicon) }
    val paymentSide by lazy { PaymentSide(rules, lexicon) }
    val endingOwner by lazy { EndingOwner(lexicon, ownWording, paymentSide) }
    val accountKinds by lazy { AccountKindWords(rules, lexicon, negativeRules) }

    val unlistedWallet by lazy { UnlistedWallet(this) }
    val walletReader by lazy { WalletMessageReader(this) }
    val paymentSteps by lazy { PaymentSteps(this) }

    val guard by lazy { LiteralExtractionGuard(lexicon) }
    val detector by lazy { KeywordEventDetector(this) }
    val admissionGate by lazy { StructuralAdmissionGate(this) }
    val structural by lazy { RuleStructuralExtractor(this) }
}
