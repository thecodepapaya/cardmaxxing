package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.ForeignCurrency
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.UnmarkedRupees
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import java.time.Instant

/**
 * The literal-presence guard of D20 and template-format.md 8.4, using the template engine's own conversion
 * ([FieldConversion.checkLiteral]):
 *
 * - each claimed value must come from a raw substring present in the canonical text (digit-isolated for numeric
 *   types) that converts to exactly the claimed value;
 * - an amount in another currency is accepted only with its currency, whose mark stands at that figure, and is read by
 *   phone-data-model.md 8.8; one claimed as rupees that has only another currency's mark is rejected;
 * - an `amount`, `available_balance` or `available_limit` with no currency mark at it is accepted only where its place in the
 *   sentence says that it is money ([UnmarkedRupees], D118);
 * - a failing `amount`, `currency` or `card_last4` rejects the whole extraction; any other failing field is dropped;
 * - fields not allowed for the event type (section 3), repeated fields, and fields the funding source forbids
 *   (section 4) are dropped;
 * - the result must still satisfy the event type's required fields and sets (section 3) and the rail rule
 *   (section 4 rule 1); otherwise it is rejected, naming the first missing field.
 */
class LiteralExtractionGuard(private val lexicon: Lexicon) : ExtractionGuard {

    override fun check(canonicalText: String, receivedAt: Instant, extraction: LlmExtraction): GuardVerdict {
        val rules = FieldTypes.rulesFor(extraction.eventType)
        val forbidden = forbiddenFor(extraction.fundingSource)
        val values = LinkedHashMap<String, FieldValue>()
        val dropped = mutableListOf<String>()
        val money = if ("amount" in rules.allowed) claimedMoney(canonicalText, extraction) else Money.Rupees
        if (money is Money.Refused) return GuardVerdict.Rejected(money.field)
        val unmarked by lazy { Unmarked(canonicalText) }
        for (field in extraction.fields) {
            val name = field.name
            if (name !in rules.allowed || name in forbidden || name in values) {
                dropped += name
                continue
            }
            val value = when {
                money is Money.Foreign && name == "amount" -> FieldValue.Amount(money.hundredths)
                money is Money.Foreign && name == "currency" -> FieldValue.Text(money.currency)
                name in NEEDS_A_PLACE && !unmarked.allows(field.raw) -> null
                else -> FieldConversion.checkLiteral(name, field.raw, field.value, canonicalText, receivedAt)
            }
            if (value == null) {
                if (name in CRITICAL) return GuardVerdict.Rejected(name)
                dropped += name
                continue
            }
            values[name] = value
        }
        rules.required.firstOrNull { it !in values }?.let { return GuardVerdict.Rejected(it) }
        rules.requiredSets.firstOrNull { set -> set.none { it in values } }?.let { return GuardVerdict.Rejected(it.first()) }
        val railRequired = extraction.eventType in RAIL_REQUIRED
        if (railRequired != (extraction.rail != null)) return GuardVerdict.Rejected("rail")
        if (extraction.rail == Rail.ATM &&
            (extraction.eventType != EventType.SPEND || extraction.fundingSource != FundingSource.BANK_ACCOUNT)
        ) {
            return GuardVerdict.Rejected("rail")
        }
        return GuardVerdict.Accepted(
            FieldExtraction(
                templateId = null,
                templateVersion = null,
                eventType = extraction.eventType,
                rail = extraction.rail,
                fundingSource = extraction.fundingSource,
                fields = DefaultTemplateEngine.toParsedFields(values),
            ),
            dropped,
        )
    }

    /** Whether a number may be money: it has a mark somewhere ("Rupees 500" is one too), or stands unmarked where only rupees can. */
    private inner class Unmarked(text: String) {
        private val numbers = Lexicon.fold(text).let { t ->
            (lexicon.unmarked.figures(t).map { it.number } + RUPEES.findAll(t).map { m -> m.groups.drop(1).firstNotNullOf { it }.range }).mapTo(HashSet()) { text.substring(it) }
        }
        fun allows(raw: String) = raw in numbers
    }

    /** What the claimed amount and currency are together. */
    private sealed interface Money {
        /** In rupees, or with no mark at all: the ordinary checks decide. */
        data object Rupees : Money

        data class Foreign(val hundredths: Long, val currency: String) : Money

        data class Refused(val field: String) : Money
    }

    private fun claimedMoney(text: String, extraction: LlmExtraction): Money {
        val amount = extraction.fields.firstOrNull { it.name == "amount" } ?: return Money.Rupees
        val claimed = extraction.fields.firstOrNull { it.name == "currency" }
        val t = Lexicon.fold(text)
        val all = lexicon.figures(t)
        val figures = all.filter { text.substring(it.number) == amount.raw }
        if (claimed == null || claimed.value == "INR") {
            // Every mark at the amount is a rupee one; with no mark there, the message has no other currency's figure at all.
            return if (figures.ifEmpty { all }.all { it.isRupees }) Money.Rupees else Money.Refused("currency")
        }
        if (claimed.raw.isEmpty() || claimed.raw !in text || ForeignCurrency.codeOf(claimed.raw) != claimed.value) return Money.Refused("currency")
        val figure = figures.firstOrNull { it.currency == claimed.value } ?: return Money.Refused("currency")
        val value = figure.hundredths?.takeIf { it.toString() == amount.value } ?: return Money.Refused("amount")
        return Money.Foreign(value, claimed.value)
    }

    private companion object {
        val CRITICAL = setOf("amount", "currency", "card_last4")
        val NEEDS_A_PLACE = setOf("amount", "available_balance", "available_limit")
        const val NUMBER = """([0-9]+(?:,[0-9]+)*(?:\.[0-9]{1,2})?)(?![0-9])"""
        val RUPEES = Regex("""\brupees? $NUMBER|(?<![0-9.,])$NUMBER rupees?\b""")
        val RAIL_REQUIRED = setOf(EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED)

        fun forbiddenFor(source: FundingSource): Set<String> = when (source) {
            FundingSource.CREDIT_CARD -> setOf("account_suffix", "available_balance")
            FundingSource.BANK_ACCOUNT ->
                setOf("available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date")
        }
    }
}
