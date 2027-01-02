package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Messages are invented. */
class AccountKindWordsTest {
    private fun of(body: String) = bundledWording.accountKinds.of(body).associate { it.ending to it.kind }

    @Test
    fun `words that touch the account's own ending say what it is`() {
        val cases = mapOf(
            "Your PPF A/c XX1234 is credited with Rs 500.00 on 20-12-26." to AccountKind.PPF,
            "Rs 500.00 deposited in PPF account no. XXXX1234." to AccountKind.PPF,
            "Rs 500.00 credited to your Public Provident Fund (PPF) A/c ending 1234." to AccountKind.PPF,
            "Rs 500.00 credited to PPF Scheme Acct *1234." to AccountKind.PPF,
            "Your A/c XX1234 (PPF) is credited with Rs 500.00." to AccountKind.PPF,
            "Rs 500.00 moved from A/c XX5566 to PPF-A/c XX1234." to AccountKind.PPF,
            "Rs 500.00 credited to Sukanya Samriddhi A/c XX1234." to AccountKind.SUKANYA_SAMRIDDHI,
            "Rs 500.00 credited to SSY Account XX1234." to AccountKind.SUKANYA_SAMRIDDHI,
            "Instalment of Rs 500.00 credited to Recurring Deposit A/c XX1234." to AccountKind.RECURRING_DEPOSIT,
            "Interest of Rs 500.00 credited to FD A/c XX1234." to AccountKind.FIXED_DEPOSIT,
            "Your Fixed Deposit account XX1234 has been renewed." to AccountKind.FIXED_DEPOSIT,
        )
        for ((body, kind) in cases) assertEquals(mapOf("1234" to kind), of(body), body)
    }

    @Test
    fun `words about something else say nothing of the account`() {
        for (body in listOf(
            "Rs 500.00 received in your PPF A/c.",
            "Rs 500.00 debited from A/c XX1234 for PPF.",
            "Rs 500.00 debited from A/c XX1234 to PPF.",
            "FD of Rs 500.00 opened from your A/c XX1234.",
            "Open a PPF today. Your A/c XX1234 is eligible.",
            "Interest on your FD, A/c XX1234 credited with Rs 500.00.",
            "PPF or FD A/c XX1234 can be linked.",
            "PPF/FD A/c XX1234 can be linked.",
            "Rs 500.00 withdrawn at TEST RD A/c XX1234.",
            "Your Savings A/c XX1234 is credited with Rs 500.00.",
            "Loan A/c XX1234 is debited with Rs 500.00.",
            "Your card XX1234 was used at PPF STORE.",
        )) assertEquals(emptyMap<String, AccountKind>(), of(body), body)
    }

    @Test
    fun `each ending gets its own kind, and one called two things none`() {
        assertEquals(
            mapOf("5566" to AccountKind.FIXED_DEPOSIT, "1234" to AccountKind.PPF),
            of("Rs 500.00 moved from FD A/c XX5566 to PPF A/c XX1234."),
        )
        assertEquals(emptyMap<String, AccountKind>(), of("PPF A/c XX1234 is now FD A/c XX1234."))
    }

    @Test
    fun `a deposit told with no ending gives its kind and amount`() {
        for ((body, kind) in mapOf(
            "Rs 500.00 received in your PPF A/c." to AccountKind.PPF,
            "Hello, INR 500.00 was credited to your Public Provident Fund (PPF) account on 20-12-26." to AccountKind.PPF,
            "Rs. 500 deposited in SSY A/c. Thank you." to AccountKind.SUKANYA_SAMRIDDHI,
            "Instalment of Rs 500.00 credited to your Recurring Deposit account." to AccountKind.RECURRING_DEPOSIT,
            "Interest of Rs 500.00 credited to your FD A/c." to AccountKind.FIXED_DEPOSIT,
            "Rs 500.00 credited on 20-12-26 to your Meridian Bank PPF A/c." to AccountKind.PPF,
            "Rs 500.00 received and deposited in PPF acc." to AccountKind.PPF,
            "Dear Customer, your PPF A/c has been credited with Rs 500.00." to AccountKind.PPF,
            "Your SSY account is credited by Rs 500.00." to AccountKind.SUKANYA_SAMRIDDHI,
        )) assertEquals(AccountKindWords.Deposit(kind, Paise(50000)), bundledWording.accountKinds.depositOf(body), body)
    }

    /** The account beside it in time is the one that was paid, often a savings account: it must not take the other's name. */
    @Test
    fun `money that came out of a deposit, or for one, says nothing of the account it went to`() {
        for (body in listOf(
            "Maturity proceeds of your FD A/c of Rs 500.00 credited to your savings account.",
            "Maturity amount of Rs 500.00 of your FD A/c has been credited.",
            "Maturity amount of your FD A/c has been credited: Rs 500.00.",
            "Rs 500.00 received from your RD A/c.",
            "Rs 500.00 received from your Recurring Deposit A/c.",
            "Rs 500.00 credited from your PPF A/c.",
            "Rs 500.00 credited to you from your FD A/c.",
            "Rs 500.00 credited to your savings on closure of your PPF A/c.",
            "Rs 500.00 credited to your savings linked to your FD A/c.",
            "Interest on your FD A/c is credited: Rs 500.00.",
            "Interest of Rs 500.00 for your FD A/c has been credited.",
            "Interest of Rs 500.00 credited towards your FD A/c.",
            "Your FD A/c has matured. Rs 500.00 is credited to your savings.",
            "Rs 500.00 credited to your FD A/c linked savings account.",
            "Rs 500.00 credited to your account. Open an FD A/c now.",
        )) assertEquals(null, bundledWording.accountKinds.depositOf(body), body)
    }

    @Test
    fun `anything but one completed deposit of one kind is none`() {
        for (body in listOf(
            "Your PPF A/c XX1234 is credited with Rs 500.00.",
            "Rs 500.00 moved from A/c XX5566 and credited to your PPF A/c.",
            "Rs 500.00 received for PPF.",
            "Rs 500.00 debited from your PPF A/c.",
            "Rs 500.00 debited and credited to your PPF A/c.",
            "Rs 500.00 will be credited to your PPF A/c.",
            "Rs 500.00 could not be credited to your PPF A/c.",
            "Rs 500.00 will be credited to your PPF A/c if the cheque is approved.",
            "Rs 500.00 credited to your PPF A/c. Balance Rs 900.00.",
            "USD 500.00 credited to your PPF A/c.",
            "Rs 500.00 from your matured FD credited to your PPF A/c.",
            "Rs 500.00 credited to your PPF or FD A/c.",
            "Your PPF A/c statement is ready.",
            "Rs 500.00 credited to your Savings A/c.",
        )) assertEquals(null, bundledWording.accountKinds.depositOf(body), body)
    }
}
