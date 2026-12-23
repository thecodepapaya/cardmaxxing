package dev.thecodepapaya.cardmaxxing.llm

import dev.thecodepapaya.cardmaxxing.core.model.EventType

/** Field names allowed per event type (template-format.md section 3) and each field's value type (section 7). */
internal object LlmFieldCatalog {
    private val INSTRUMENT = listOf("card_last4", "account_suffix")
    private val MONEY_OPTIONAL = listOf(
        "currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
        "available_balance", "available_limit", "total_outstanding",
    )

    val allowed: Map<EventType, Set<String>> = mapOf(
        EventType.SPEND to (listOf("amount") + INSTRUMENT + MONEY_OPTIONAL).toSet(),
        EventType.REFUND to (listOf("amount") + INSTRUMENT + MONEY_OPTIONAL).toSet(),
        EventType.PAYMENT_RECEIVED to (listOf("amount") + INSTRUMENT + MONEY_OPTIONAL).toSet(),
        EventType.STATEMENT_GENERATED to setOf(
            "total_due", "card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit",
        ),
        EventType.DUE_REMINDER to setOf("due_date", "card_last4", "account_suffix", "currency", "total_due", "minimum_due"),
        EventType.BALANCE_UPDATE to setOf(
            "card_last4", "account_suffix", "available_balance", "available_limit", "total_outstanding", "currency", "txn_date", "txn_time",
        ),
        EventType.FEE_CHARGED to setOf(
            "amount", "card_last4", "account_suffix", "currency", "fee_description", "txn_ref", "txn_date", "txn_time",
            "available_balance", "available_limit",
        ),
        EventType.EMI_CONVERSION to setOf(
            "amount", "card_last4", "account_suffix", "currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date",
        ),
        EventType.REWARD_POINTS_CREDITED to setOf("points", "card_last4", "account_suffix", "points_balance", "txn_date"),
        EventType.LOUNGE_VOUCHER_ISSUED to setOf("card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"),
        EventType.TERMS_CHANGE to setOf("card_last4", "account_suffix", "effective_date", "product_name"),
    )

    /** Event types whose rail must be non-null (template-format.md section 4, rule 1). */
    val railRequired: Set<EventType> = setOf(EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED)

    enum class Kind { AMOUNT, INTEGER, LAST4, ACCOUNT_SUFFIX, REF, VPA, TEXT, CURRENCY, DATE, TIME }

    val kinds: Map<String, Kind> = mapOf(
        "amount" to Kind.AMOUNT, "currency" to Kind.CURRENCY, "card_last4" to Kind.LAST4,
        "account_suffix" to Kind.ACCOUNT_SUFFIX, "upi_ref" to Kind.REF, "txn_ref" to Kind.REF, "vpa" to Kind.VPA,
        "merchant" to Kind.TEXT, "txn_date" to Kind.DATE, "txn_time" to Kind.TIME, "available_balance" to Kind.AMOUNT,
        "available_limit" to Kind.AMOUNT, "total_outstanding" to Kind.AMOUNT, "total_due" to Kind.AMOUNT,
        "minimum_due" to Kind.AMOUNT, "due_date" to Kind.DATE, "statement_date" to Kind.DATE,
        "fee_description" to Kind.TEXT, "emi_tenure_months" to Kind.INTEGER, "emi_amount" to Kind.AMOUNT,
        "points" to Kind.INTEGER, "points_balance" to Kind.INTEGER, "voucher_code" to Kind.REF,
        "voucher_count" to Kind.INTEGER, "valid_until" to Kind.DATE, "effective_date" to Kind.DATE,
        "product_name" to Kind.TEXT,
    )
}
