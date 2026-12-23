package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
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
 * - a failing `amount` or `card_last4` rejects the whole extraction; any other failing field is dropped;
 * - fields not allowed for the event type (section 3), repeated fields, and fields the funding source forbids
 *   (section 4) are dropped;
 * - the result must still satisfy the event type's required fields and sets (section 3) and the rail rule
 *   (section 4 rule 1); otherwise it is rejected, naming the first missing field.
 */
class LiteralExtractionGuard : ExtractionGuard {

    override fun check(canonicalText: String, receivedAt: Instant, extraction: LlmExtraction): GuardVerdict {
        val rules = FieldTypes.rulesFor(extraction.eventType)
        val forbidden = forbiddenFor(extraction.fundingSource)
        val values = LinkedHashMap<String, FieldValue>()
        val dropped = mutableListOf<String>()
        for (field in extraction.fields) {
            val name = field.name
            if (name !in rules.allowed || name in forbidden || name in values) {
                dropped += name
                continue
            }
            val value = FieldConversion.checkLiteral(name, field.raw, field.value, canonicalText, receivedAt)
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

    private companion object {
        val CRITICAL = setOf("amount", "card_last4")
        val RAIL_REQUIRED = setOf(EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED)

        fun forbiddenFor(source: FundingSource): Set<String> = when (source) {
            FundingSource.CREDIT_CARD -> setOf("account_suffix", "available_balance")
            FundingSource.BANK_ACCOUNT ->
                setOf("available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date")
        }
    }
}
