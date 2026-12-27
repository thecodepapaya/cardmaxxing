package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Figures in other currencies (phone-data-model.md 8.8). Synthetic text, invented names. */
class ForeignCurrencyTest {
    private fun read(text: String): List<Pair<String?, Long?>> =
        bundledWording.lexicon.foreignMoney(Lexicon.fold(text)).map { it.currency to it.hundredths }

    @Test
    fun `numbers that say one thing`() {
        for ((n, v) in listOf(
            "25" to 2500L, "25.00" to 2500L, "25.5" to 2550L, "14,50" to 1450L, "1234,5" to 123450L, "1,234" to 123400L, "1,234.56" to 123456L,
            "1.234,56" to 123456L, "12.345.678,90" to 1234567890L, "1,234,567" to 123456700L, "1.234.567" to 123456700L, "1,25,000" to 12500000L,
            "1,25,000.50" to 12500050L, "0.99" to 99L, "0,99" to 99L,
        )) assertEquals(v, ForeignCurrency.hundredths(n, "USD"), n)
        assertEquals(99L, ForeignCurrency.hundredths(".99", "USD"))
        for (n in listOf(".9", ".999", ",99")) assertNull(ForeignCurrency.hundredths(n, "USD"), n)
        assertEquals(1234L, ForeignCurrency.hundredths("12.340", "KWD"))
        assertEquals(1234L, ForeignCurrency.hundredths("12.34", "KWD"))
    }

    @Test
    fun `numbers that can be read two ways, or not at all, are not guessed`() {
        for (n in listOf("1.234", "0,500", "1,23,45", "12,3456", "1.2.3", "1,234.5678", "1234,567.00", "1.234.56", "12345678901234")) {
            assertNull(ForeignCurrency.hundredths(n, "USD"), n)
        }
        for (n in listOf("12.345", "1,234")) assertNull(ForeignCurrency.hundredths(n, "KWD"), n)
    }

    @Test
    fun `codes, symbols and names, before and after`() {
        for ((text, want) in listOf(
            "USD 25.00 spent" to ("USD" to 2500L), "usd25 spent" to ("USD" to 2500L), "USD. 25 spent" to ("USD" to 2500L), "25.00 USD spent" to ("USD" to 2500L),
            "spent $12.99 at" to ("USD" to 1299L), "spent$12.99 at" to ("USD" to 1299L), "US$ 25" to ("USD" to 2500L), "U.S.$25" to ("USD" to 2500L),
            "S$ 8.50" to ("SGD" to 850L), "A$8" to ("AUD" to 800L), "HK$ 90" to ("HKD" to 9000L), "\u20AC14,50" to ("EUR" to 1450L), "14,50 \u20AC paid" to ("EUR" to 1450L),
            "\u00A39.99" to ("GBP" to 999L), "\u00A55,000" to ("JPY" to 500000L), "25 US dollars" to ("USD" to 2500L), "9 euros" to ("EUR" to 900L),
            "AED 300.00" to ("AED" to 30000L), "TRY 1.250,00" to ("TRY" to 125000L), "EUR 1.234" to ("EUR" to null), "R$ 5" to (null to null),
            "25.00 US$ spent" to ("USD" to 2500L), "25.00 (USD) spent" to ("USD" to 2500L), "USD-25.00" to ("USD" to 2500L), "MXN 500.00" to ("MXN" to 50000L),
            "MAD 90.00" to ("MAD" to 9000L), "25 dollars" to (null to null), "300 dirhams" to (null to null), "Dhs. 300" to (null to null), "RM 50.00" to (null to null),
        )) assertEquals(listOf(want), read(text), text)
    }

    @Test
    fun `what is no figure in another currency`() {
        for (s in listOf("Rs 500", "INR 25.00", "card XX4321", "try 2 more", "RM 2 MART", "PEN 5", "cupusd 5", "on 21-12-26", "USD spent")) {
            assertEquals(emptyList<Any>(), read(s), s)
        }
    }

    @Test
    fun `a number between two marks with a number before them belongs to neither for certain`() {
        fun currencies(s: String) = bundledWording.lexicon.figures(Lexicon.fold(s)).map { it.currency }
        assertEquals(listOf(null), currencies("Txn of 25.00 USD 2,104.55 INR on card"))
        assertEquals(listOf(null), currencies("Txn of 2,104.55 INR 25.00 USD on card"))
        assertEquals(listOf("INR", "USD"), currencies("INR 2,104.55 USD 25.00 on card"))
        assertEquals(listOf("USD", "INR"), currencies("25.00 USD / 2,104.55 INR on card"))
    }

    private fun same(text: String): Boolean {
        val t = Lexicon.fold(text)
        val (a, b) = bundledWording.lexicon.figures(t).also { assertEquals(2, it.size, text) }
        return bundledWording.statedMoney.isSameSum(t, a, b)
    }

    @Test
    fun `one sum in two currencies`() {
        for (s in listOf(
            "INR 2,104.55 (USD 25.00) debited", "USD 25.00 (INR 2,104.55) spent", "USD 25.00/INR 2,104.55", "USD 25.00 = Rs 2,104.55", "USD 25.00 approx. Rs 2,104.55",
            "Txn of GBP 9.99 at BOOKNOOK converted to INR 1,065.20", "GBP 9.99 at BOOKNOOK, equivalent to INR 1,065.20", "GBP 9.99 spent. INR amount: INR 1,065.20",
            "GBP 9.99 at BOOKNOOK billed as Rs 1,065.20",
        )) assertTrue(same(s), s)
        for (s in listOf(
            "USD 25.00 spent and Rs 73 charged", "USD 25.00, Rs 73", "USD 25.00 spent. Avl limit Rs 1,45,000", "USD 25.00 with markup equivalent to Rs 73.66",
            "USD 25.00 or USD 30.00", "USD 25.00 at ACME, fee approx Rs 73", "EUR 1.234 (INR 1,04,000)",
        )) assertFalse(same(s), s)
    }

    @Test
    fun `exchange rates are no amounts`() {
        fun rates(text: String) = Lexicon.fold(text).let { t -> bundledWording.lexicon.figures(t).filter { bundledWording.statedMoney.isRate(t, it) }.map { t.substring(it.number) } }
        assertEquals(listOf("84.18"), rates("USD 25.00 spent @ INR 84.18"))
        assertEquals(listOf("1", "84.18"), rates("USD 25.00 spent. 1 USD = INR 84.18"))
        assertEquals(listOf("84.18"), rates("USD 25.00 spent, rate: Rs 84.18"))
        assertEquals(listOf("84.18"), rates("USD 25.00 spent at Rs 84.18/USD"))
        assertEquals(emptyList<String>(), rates("USD 25.00 = INR 2,104.55"))
        assertEquals(emptyList<String>(), rates("INR 2,104.55/USD 25.00"))
    }

    @Test
    fun `a message calls its own transaction international`() {
        fun says(s: String) = bundledWording.statedMoney.saysInternational(Lexicon.fold(s))
        for (s in listOf("Rs 2,104.55 spent on card XX1234. Intl txn.", "International transaction of Rs 500 on card XX1234", "Overseas purchase Rs 500")) assertTrue(says(s), s)
        for (s in listOf(
            "Rs 500 spent on card XX1234", "Rs 500 spent. To enable international transaction visit the app and choose your card there",
            "Rs 500 spent. Includes intl txns.", "Free international lounge visit", "Rs 73.66 fee charged for international txn",
        )) assertFalse(says(s), s)
    }

    @Test
    fun `sentences keep a dotted code with its number`() {
        assertEquals(2, bundledWording.lexicon.sentences("spent usd. 25 at acme. not you?").size)
        assertEquals(2, bundledWording.lexicon.sentences("spent 25 usd. not you?").size)
    }
}
