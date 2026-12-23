package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType

/** Value types of template-format.md section 7. */
enum class FieldType { AMOUNT, CURRENCY, LAST4, ACCOUNT_SUFFIX, REF, VPA, TEXT, DATE, TIME, INTEGER }

/** The canonical field vocabulary (section 7) and the event-type field rules (section 3). */
object FieldTypes {

    /** Canonical field name to its type, in the order of the section 7 table. */
    val TYPES: Map<String, FieldType> = linkedMapOf(
        "amount" to FieldType.AMOUNT,
        "currency" to FieldType.CURRENCY,
        "card_last4" to FieldType.LAST4,
        "account_suffix" to FieldType.ACCOUNT_SUFFIX,
        "upi_ref" to FieldType.REF,
        "txn_ref" to FieldType.REF,
        "vpa" to FieldType.VPA,
        "merchant" to FieldType.TEXT,
        "txn_date" to FieldType.DATE,
        "txn_time" to FieldType.TIME,
        "available_balance" to FieldType.AMOUNT,
        "available_limit" to FieldType.AMOUNT,
        "total_outstanding" to FieldType.AMOUNT,
        "total_due" to FieldType.AMOUNT,
        "minimum_due" to FieldType.AMOUNT,
        "due_date" to FieldType.DATE,
        "statement_date" to FieldType.DATE,
        "fee_description" to FieldType.TEXT,
        "emi_tenure_months" to FieldType.INTEGER,
        "emi_amount" to FieldType.AMOUNT,
        "points" to FieldType.INTEGER,
        "points_balance" to FieldType.INTEGER,
        "voucher_code" to FieldType.REF,
        "voucher_count" to FieldType.INTEGER,
        "valid_until" to FieldType.DATE,
        "effective_date" to FieldType.DATE,
        "product_name" to FieldType.TEXT,
    )

    fun typeOf(field: String): FieldType? = TYPES[field]

    /** Required, required-sets and optional fields of one event type (section 3 table). */
    data class EventRules(
        val required: Set<String>,
        /** At least one field of each set must be present. */
        val requiredSets: List<Set<String>>,
        val optional: Set<String>,
    ) {
        val allowed: Set<String> = required + requiredSets.flatten() + optional
    }

    private val INSTRUMENT = setOf("card_last4", "account_suffix")
    private val MONEY_MOVE_OPTIONAL = setOf(
        "currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
        "available_balance", "available_limit", "total_outstanding",
    )

    val RULES: Map<EventType, EventRules> = mapOf(
        EventType.SPEND to EventRules(setOf("amount"), listOf(INSTRUMENT), MONEY_MOVE_OPTIONAL),
        EventType.REFUND to EventRules(setOf("amount"), listOf(INSTRUMENT), MONEY_MOVE_OPTIONAL),
        EventType.PAYMENT_RECEIVED to EventRules(setOf("amount"), listOf(INSTRUMENT), MONEY_MOVE_OPTIONAL),
        EventType.STATEMENT_GENERATED to EventRules(
            setOf("total_due"), emptyList(),
            setOf("card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"),
        ),
        EventType.DUE_REMINDER to EventRules(
            setOf("due_date"), emptyList(),
            setOf("card_last4", "account_suffix", "currency", "total_due", "minimum_due"),
        ),
        EventType.BALANCE_UPDATE to EventRules(
            emptySet(),
            listOf(INSTRUMENT, setOf("available_balance", "available_limit", "total_outstanding")),
            setOf("currency", "txn_date", "txn_time"),
        ),
        EventType.FEE_CHARGED to EventRules(
            setOf("amount"), listOf(INSTRUMENT),
            setOf("currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"),
        ),
        EventType.EMI_CONVERSION to EventRules(
            setOf("amount"), listOf(INSTRUMENT),
            setOf("currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"),
        ),
        EventType.REWARD_POINTS_CREDITED to EventRules(
            setOf("points"), emptyList(),
            setOf("card_last4", "account_suffix", "points_balance", "txn_date"),
        ),
        EventType.LOUNGE_VOUCHER_ISSUED to EventRules(
            emptySet(), emptyList(),
            setOf("card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"),
        ),
        EventType.TERMS_CHANGE to EventRules(
            emptySet(), emptyList(),
            setOf("card_last4", "account_suffix", "effective_date", "product_name"),
        ),
    )

    fun rulesFor(type: EventType): EventRules = RULES.getValue(type)

    /** Section 8.2 required_missing: true when every required field and one of each required set is present. */
    fun requirementsMet(type: EventType, present: Set<String>): Boolean {
        val r = rulesFor(type)
        return present.containsAll(r.required) && r.requiredSets.all { set -> set.any { it in present } }
    }
}
