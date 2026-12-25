package dev.thecodepapaya.cardmaxxing.llm

import dev.thecodepapaya.cardmaxxing.core.model.EventType

/** Prompt text for field extraction. The SMS stays on the device: it goes only into the local model. */
internal object LlmPrompt {
    const val MAX_OUTPUT_TOKENS = 512

    val SYSTEM: String = """
        You extract fields from one Indian bank or card SMS. Answer with one JSON object and nothing else.
        Shape:
        {"event_type": E, "rail": R, "funding_source": F, "fields": [{"name": N, "raw": S, "value": V}]}
        E is one of: spend, refund, payment_received, statement_generated, due_reminder, balance_update,
          fee_charged, emi_conversion, reward_points_credited, lounge_voucher_issued, terms_change;
          or null when the SMS is none of these (OTP, offer, advertisement).
        R is card, upi, bank_transfer, atm or other for spend, refund and payment_received; null otherwise.
        F is credit_card or bank_account. A debit card is bank_account.
        N is a field name: amount, currency, card_last4, account_suffix, upi_ref, txn_ref, vpa, merchant, txn_date,
          txn_time, available_balance, available_limit, total_outstanding, total_due, minimum_due, due_date,
          statement_date, fee_description, emi_tenure_months, emi_amount, points, points_balance, voucher_code,
          voucher_count, valid_until, effective_date, product_name.
        S is the exact substring of the SMS the value was read from, copied character for character.
          For amounts copy only the number, without Rs, INR or the rupee sign. For currency copy only the mark
          beside the amount, such as USD, US$, $ or EUR.
        V is the value as a string: amounts in paise as an integer ("Rs.1,234.50" gives "123450"),
          dates as YYYY-MM-DD, times as HH:MM:SS in 24-hour form, currency as a 3-letter code (Rs means INR, $ means USD),
          amounts in another currency in hundredths ("USD 25.00" gives "2500", "EUR 14,50" gives "1450"),
          card_last4 as 4 digits, account_suffix as the digits shown, vpa in lower case, text as printed.
        When the amount is not in rupees always include currency. When the SMS also states it in rupees, the rupee
        figure is the amount. Never convert an amount yourself.
        Include only fields that appear in the SMS. Never guess a value that is not written in the SMS.
    """.trimIndent()

    fun user(canonicalText: String, hint: EventType?): String = buildString {
        if (hint != null) append("Likely event type: ").append(hint.wireName()).append('\n')
        append("SMS: ").append(canonicalText)
    }

    private fun EventType.wireName(): String = name.lowercase()
}
