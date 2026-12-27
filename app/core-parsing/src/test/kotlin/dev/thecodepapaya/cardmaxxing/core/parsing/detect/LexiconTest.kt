package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Direction
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.InstrumentWordKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Label
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The shared words and shapes of phone-data-model.md 8.5 and 8.6. Synthetic text, invented names. */
class LexiconTest {

    private fun numbers(text: String): List<String> = Lexicon.fold(text).let { t -> bundledWording.lexicon.money(t).map { t.substring(it.number) } }

    private fun foreign(text: String): List<String> = Lexicon.fold(text).let { t -> bundledWording.lexicon.foreignMoney(t).map { t.substring(it.number) } }

    private fun tails(text: String): List<String> = Lexicon.fold(text).let { t -> bundledWording.lexicon.maskedTails(t).map { t.substring(it.digits) } }

    private fun sentences(text: String): List<String> = bundledWording.lexicon.sentences(text).map { text.substring(it) }

    @Test
    fun `fold lowers ASCII letters only and keeps the length`() {
        assertEquals("rs.500 spent at acme store", Lexicon.fold("Rs.500 Spent At ACME STORE"))
        val odd = "\u0130STANBUL ÄB ₹5 Ǆ"
        assertEquals(odd.length, Lexicon.fold(odd).length)
        assertEquals("\u0130stanbul Äb ₹5 Ǆ", Lexicon.fold(odd))
        assertEquals("", Lexicon.fold(""))
    }

    @Test
    fun `rupee figures, mark first`() {
        assertEquals(listOf("500"), numbers("Rs 500 spent"))
        assertEquals(listOf("500.00"), numbers("Rs.500.00 spent"))
        assertEquals(listOf("1,234.50"), numbers("Rs. 1,234.50 spent"))
        assertEquals(listOf("1,00,000"), numbers("INR 1,00,000 debited"))
        assertEquals(listOf("100,000.00"), numbers("INR100,000.00 debited"))
        assertEquals(listOf("75"), numbers("₹75 paid"))
        assertEquals(listOf("75.5"), numbers("paid ₹ 75.5."))
        assertEquals(listOf("500"), numbers("Rs.500. Avl bal low"))
        assertEquals(listOf("500", "9,870.55"), numbers("Rs 500 debited. Avl bal Rs 9,870.55"))
    }

    @Test
    fun `rupee figures, number first`() {
        assertEquals(listOf("500.00"), numbers("debited by 500.00 INR on 21-12-26"))
        assertEquals(listOf("500"), numbers("paid 500 Rs. to ACME STORE"))
        assertEquals(listOf("500"), numbers("paid 500rs"))
        assertEquals(listOf("75"), numbers("paid 75₹"))
        // A number between two marks belongs to the mark before it; a masked tail is never an amount.
        assertEquals(listOf("500"), numbers("debited from A/c XX4321 INR 500"))
        assertEquals(listOf("500"), numbers("Card *4321 INR 500 spent"))
    }

    @Test
    fun `what is not a rupee figure`() {
        for (s in listOf(
            "Spent on something", "cars 500", "printer 20", "offers 3", "card XX4321", "ref 123456", "on 21-12-26", "500", "USD 20.00 spent",
            "winr 5", "Rs. spent",
        )) {
            assertEquals(emptyList<String>(), numbers(s), s)
        }
    }

    @Test
    fun `foreign figures are told apart from rupee ones`() {
        assertEquals(listOf("20.00"), foreign("USD 20.00 spent on card XX4321"))
        assertEquals(listOf("20"), foreign("spent $20 at ACME STORE"))
        assertEquals(listOf("15.5"), foreign("spent 15.5 EUR"))
        assertEquals(emptyList<String>(), foreign("Rs 500 spent"))
        assertEquals(emptyList<String>(), numbers("EUR 15.50 spent"))
    }

    @Test
    fun `the wide money test also takes a bare two-decimal number`() {
        assertTrue(bundledWording.lexicon.mentionsMoney("txn of 1,234.00 declined"))
        assertTrue(bundledWording.lexicon.mentionsMoney("usd 20 spent"))
        assertTrue(bundledWording.lexicon.mentionsMoney("rs 5"))
        assertFalse(bundledWording.lexicon.mentionsMoney("card xx4321 blocked"))
    }

    @Test
    fun `verbs and their direction`() {
        fun dirs(s: String) = bundledWording.lexicon.verbs(Lexicon.fold(s)).map { it.direction to it.completed }
        for (v in listOf("spent", "debited", "paid", "sent", "withdrawn", "purchase", "txn of", "transaction of", "charged")) {
            assertEquals(listOf(Direction.OUT to true), dirs("Rs 5 $v x"), v)
        }
        for (v in listOf("credited", "received", "deposited")) assertEquals(listOf(Direction.IN to true), dirs("Rs 5 $v"), v)
        for (v in listOf("refunded", "reversed")) assertEquals(listOf(Direction.REFUND to true), dirs("Rs 5 $v"), v)
        for (v in listOf("refund", "reversal")) assertEquals(listOf(Direction.REFUND to false), dirs("$v of Rs 5"), v)
        assertEquals(listOf(Direction.OUT to true, Direction.IN to true), dirs("Rs 5 debited and credited"))
        assertEquals(emptyList<Any>(), dirs("unspent present resent prepaid purchases discredited txn"))
        assertTrue(bundledWording.lexicon.hasCompletedVerb("rs 5 spent"))
        assertFalse(bundledWording.lexicon.hasCompletedVerb("refund of rs 5 initiated"))
        assertFalse(bundledWording.lexicon.hasCompletedVerb("your payment is due"))
    }

    @Test
    fun `card and account words`() {
        fun kinds(s: String) = bundledWording.lexicon.instrumentWords(Lexicon.fold(s)).map { it.kind }
        assertEquals(listOf(InstrumentWordKind.CARD), kinds("Northwind Credit Card XX4321"))
        assertEquals(listOf(InstrumentWordKind.CARD), kinds("your CC 4321"))
        for (w in listOf("A/c", "a/c.", "AC", "Acct", "account", "accounts")) assertEquals(listOf(InstrumentWordKind.ACCOUNT), kinds("from $w XX556"), w)
        assertEquals(listOf(InstrumentWordKind.ACCOUNT, InstrumentWordKind.CARD), kinds("A/c XX556 linked to card XX4321"))
        assertEquals(emptyList<Any>(), kinds("discard the backpack, accept, cardio, accrued"))
    }

    @Test
    fun `masked tails`() {
        assertEquals(listOf("4321"), tails("card XX4321"))
        assertEquals(listOf("4321"), tails("card x4321"))
        assertEquals(listOf("4321"), tails("card *4321"))
        assertEquals(listOf("4321"), tails("card **4321."))
        assertEquals(listOf("4321"), tails("card ••••4321"))
        assertEquals(listOf("4401"), tails("A/c ...4401"))
        assertEquals(listOf("556"), tails("A/c XX556"))
        assertEquals(listOf("5566"), tails("A/c no. XXXXXXXX5566"))
        assertEquals(listOf("54321"), tails("Card XX54321 used"))
        assertEquals(listOf("5566"), tails("A/c 5012XXXXXXXX5566"))
        assertEquals(listOf("4321"), tails("card ending 4321"))
        assertEquals(listOf("4321"), tails("card ending with 4321"))
        assertEquals(listOf("4321"), tails("card ending in 4321"))
        assertEquals(listOf("556", "4321"), tails("A/c XX556 to card XX4321"))
        assertEquals(listOf("000000015566"), tails("account XXXX000000015566"))
        assertEquals(listOf("566"), tails("A/c 011-223***-566 is"))
        assertEquals(listOf("4321"), tails("card no. XXXX-XXXX-XXXX-4321"))
        assertEquals(listOf("54321"), tails("card ** 54321 at"))
        assertEquals(listOf("4321"), tails("card ending *** 4321"))
    }

    @Test
    fun `what is not a masked tail`() {
        for (s in listOf(
            "card 4321", "card XX43", "card XX1234567890123456789", "card Rs.4321", "card no. 4321", "card tax4321", "card box 4321",
            "card on 21.12.2026", "card ref 998877", "card pending 4321",
            // No card or account word in the message.
            "order XX4321", "ticket ending 4321", "UPI ref *4321",
        )) {
            assertEquals(emptyList<String>(), tails(s), s)
        }
    }

    @Test
    fun `labels`() {
        fun labels(s: String) = bundledWording.lexicon.labels(Lexicon.fold(s)).map { Triple(it.label, it.available, Lexicon.fold(s).substring(it.range)) }
        assertEquals(listOf(Triple(Label.BALANCE, true, "avl bal")), labels("Avl Bal Rs 5"))
        assertEquals(listOf(Triple(Label.BALANCE, true, "available balance")), labels("Available balance is Rs 5"))
        assertEquals(listOf(Triple(Label.BALANCE, false, "bal")), labels("Bal: Rs 5"))
        assertEquals(listOf(Triple(Label.LIMIT, true, "avl limit")), labels("Avl limit Rs 5"))
        assertEquals(listOf(Triple(Label.LIMIT, true, "available credit limit")), labels("Available credit limit Rs 5"))
        assertEquals(listOf(Triple(Label.LIMIT, false, "limit")), labels("limit Rs 5"))
        assertEquals(listOf(Triple(Label.AVAILABLE, true, "avl")), labels("Avl Rs 5"))
        assertEquals(listOf(Triple(Label.OUTSTANDING, false, "total outstanding")), labels("total outstanding Rs 5"))
        assertEquals(listOf(Triple(Label.OUTSTANDING, false, "outstanding")), labels("outstanding is Rs 5"))
        assertEquals(listOf(Triple(Label.TOTAL_DUE, false, "total due")), labels("Total due: Rs 5"))
        assertEquals(listOf(Triple(Label.TOTAL_DUE, false, "total amount due")), labels("Total amount due Rs 5"))
        assertEquals(listOf(Triple(Label.TOTAL_DUE, false, "amount due")), labels("amount due Rs 5"))
        assertEquals(listOf(Triple(Label.MINIMUM_DUE, false, "min due")), labels("Min due Rs 5"))
        assertEquals(listOf(Triple(Label.MINIMUM_DUE, false, "minimum amount due")), labels("Minimum amount due Rs 5"))
        assertEquals(listOf(Triple(Label.MINIMUM_DUE, false, "min")), labels("min Rs 5"))
        assertEquals(
            listOf(Label.TOTAL_DUE, Label.MINIMUM_DUE, Label.LIMIT),
            bundledWording.lexicon.labels("total due rs 5, min due rs 1. avl limit rs 9").map { it.label },
        )
        assertEquals(emptyList<Any>(), labels("Rs 5 spent at ACME STORE on card XX4321, unlimited minutes, global"))
    }

    @Test
    fun `sentences end at a stop followed by a space or the end`() {
        assertEquals(listOf("rs 500 spent.", "not you?", "call us!", "thanks"), sentences("rs 500 spent. not you? call us! thanks"))
        assertEquals(listOf("one."), sentences("one."))
        assertEquals(listOf("one"), sentences("one"))
        assertEquals(emptyList<String>(), sentences(""))
        assertEquals(emptyList<String>(), sentences(" "))
        assertEquals(listOf("a b.c d"), sentences("a b.c d"))
        assertEquals(listOf("see example.com/x now"), sentences("see example.com/x now"))
    }

    @Test
    fun `a dot after rs, a-c and the like, a single letter, or inside a number ends nothing`() {
        assertEquals(listOf("rs. 500 spent on a/c. xx556.", "avl bal rs.9,870.55"), sentences("rs. 500 spent on a/c. xx556. avl bal rs.9,870.55"))
        assertEquals(listOf("inr. 500 paid, ref. 1234, txn. 77, acct. xx556, ac. xx556, no. 9"), sentences("inr. 500 paid, ref. 1234, txn. 77, acct. xx556, ac. xx556, no. 9"))
        assertEquals(listOf("w.e.f. 01-feb-2027 fees change.", "see t&c."), sentences("w.e.f. 01-feb-2027 fees change. see t&c."))
        assertEquals(listOf("spent rs.1,234.00 at acme store.", "bal rs 5.5"), sentences("spent rs.1,234.00 at acme store. bal rs 5.5"))
        assertEquals(listOf("a/c ...4401 debited rs 5.", "ok"), sentences("a/c ...4401 debited rs 5. ok"))
        // "cars." and "refs." are not the abbreviations.
        assertEquals(listOf("two cars.", "three refs.", "end"), sentences("two cars. three refs. end"))
    }

    @Test
    fun `sentence ranges cover everything but the spaces between them`() {
        val r = Random(20261225)
        val alphabet = "ab rs.a/c!? 5.0x*"
        repeat(5000) {
            val t = (0 until r.nextInt(0, 60)).joinToString("") { alphabet[r.nextInt(alphabet.length)].toString() }
            val ranges = bundledWording.lexicon.sentences(t)
            var at = 0
            for (range in ranges) {
                assertTrue(t.substring(at, range.first).all { it == ' ' }, "'$t'")
                assertTrue(range.first <= range.last && t[range.first] != ' ', "'$t'")
                assertEquals(range, Lexicon.sentenceAt(ranges, range.first))
                at = range.last + 1
            }
            assertTrue(t.substring(at).all { it == ' ' }, "'$t'")
        }
    }

    @Test
    fun `payments told without a plain verb`() {
        fun completed(text: String) = bundledWording.lexicon.verbs(Lexicon.fold(text)).filter { it.completed }.map { it.direction }
        for (text in listOf(
            "Your Credit Card XX4321 has been used for Rs.500 at ACME STORE", "Card ending 4321 was used at ACME STORE for Rs.500",
            "Your card XX4321 was swiped for Rs.500 at ACME STORE", "Thank you for using your Tidewater Bank Credit Card ending 4321 for Rs.500", "Thanks for using Debit Card XX9087 for Rs.500",
            "Cash withdrawal of Rs.500 from A/c XX5566 at ATM", "ATM WDL of Rs.500 from A/c XX5566",
            "Auto-debit of Rs.500 from your Credit Card XX4321 was successful", "Debit of Rs.500 from A/c XX5566 has been processed",
        )) {
            assertEquals(listOf(Direction.OUT), completed(text), text)
            assertTrue(bundledWording.lexicon.hasCompletedVerb(Lexicon.fold(text)), text)
        }
        for (text in listOf(
            "Credit Card XX4321 can be used for Rs.500 at ACME STORE", "Your coupon has been used for Rs.500", "Credit Card XX4321 not used for Rs.500",
            "Thank you for using Credit Card XX4321.", "Thank you for using our app. Rs.500", "Your request for withdrawal of Rs.500 from A/c XX5566",
            "Free limit for withdrawal of Rs.500 a day on A/c XX5566", "Auto-debit of Rs.500 from your Credit Card XX4321", "Auto-debit of Rs.500 was unsuccessful",
        )) {
            assertEquals(emptyList<Direction>(), completed(text), text)
            assertFalse(bundledWording.lexicon.hasCompletedVerb(Lexicon.fold(text)), text)
        }
    }

    @Test
    fun `an offer states no payment, and a payment is no offer for what follows it`() {
        for (text in listOf(
            "Get a loan of Rs.5,00,000 credited to your A/c XX1234 instantly", "Dear Customer, get Rs.5,00,000 credited to A/c XX1234",
            "Avail Rs.5,00,000 credited to A/c XX1234", "Win Rs.500 credited to your card XX4321", "You are eligible for Rs.500 credited to A/c XX1234",
            "Pre-approved: Rs.5,00,000 credited to A/c XX1234", "Up to Rs.5,00,000 credited to A/c XX1234", "Rs.5,00,000 credited to your A/c XX1234 instantly",
            "Rs.5,00,000 credited to your A/c XX1234 in 10 minutes", "Rs.5,00,000 loan credited to your A/c XX1234 on approval", "Spend Rs.500 on Credit Card XX4321 to get Rs.50 credited to it",
        )) assertTrue(bundledWording.lexicon.isOffer(Lexicon.fold(text)), text)
        for (text in listOf(
            "Rs.500 credited to your A/c XX1234", "Rs.500 credited to your A/c XX1234 instantly via IMPS", "Rs.500 has been instantly credited to your A/c XX1234",
            "Rs.500 credited to A/c XX1234 on 05-11-26, get a loan instantly", "Rs.500 spent on Credit Card XX4321 at ACME STORE, avail EMI",
            "Rs.500 credited to A/c XX1234. Avail Bal Rs.900", "Dear Customer, Rs.500 debited from A/c XX1234", "Rs.500 instantly debited from A/c XX1234",
        )) assertFalse(bundledWording.lexicon.isOffer(Lexicon.fold(text)), text)
        assertEquals("rs.500 spent on card xx4321 at acme store", bundledWording.lexicon.beforeOffer("rs.500 spent on card xx4321 at acme store, get up to 10% off"))
        assertEquals("rs.500 spent on card xx4321, at acme store", bundledWording.lexicon.beforeOffer("rs.500 spent on card xx4321, at acme store"))
    }

    @Test
    fun `nothing throws on arbitrary text, and every range is inside it`() {
        val r = Random(20261226)
        val alphabet = "aAxX*•. ₹$,0123456789/-rsinRSINcardending bal min due\u0130\uD83D\uDE00"
        repeat(5000) {
            val raw = (0 until r.nextInt(0, 80)).joinToString("") { alphabet[r.nextInt(alphabet.length)].toString() }
            val t = Lexicon.fold(raw)
            assertEquals(raw.length, t.length)
            val ranges = bundledWording.lexicon.money(t).flatMap { listOf(it.range, it.number) } + bundledWording.lexicon.foreignMoney(t).map { it.range } +
                bundledWording.lexicon.verbs(t).map { it.range } + bundledWording.lexicon.instrumentWords(t).map { it.range } +
                bundledWording.lexicon.maskedTails(t).flatMap { listOf(it.range, it.digits) } + bundledWording.lexicon.labels(t).map { it.range } + bundledWording.lexicon.sentences(t)
            for (range in ranges) assertTrue(range.first >= 0 && range.last < t.length && range.first <= range.last, "'$raw'")
            for (m in bundledWording.lexicon.money(t)) assertTrue(t.substring(m.number).all { it in '0'..'9' || it == ',' || it == '.' }, "'$raw'")
            for (m in bundledWording.lexicon.maskedTails(t)) {
                val digits = t.substring(m.digits)
                assertTrue(digits.length in 3..18 && digits.all { it in '0'..'9' }, "'$raw'")
                // Digit-isolated: no digit on either side of the run.
                assertFalse(m.digits.first > 0 && t[m.digits.first - 1] in '0'..'9', "'$raw'")
                assertFalse(m.digits.last + 1 < t.length && t[m.digits.last + 1] in '0'..'9', "'$raw'")
            }
            bundledWording.lexicon.deliversOtp(t)
            bundledWording.lexicon.hasPromotionalWording(t)
            bundledWording.lexicon.mentionsMoney(t)
            bundledWording.lexicon.isOffer(t)
            assertTrue(t.startsWith(bundledWording.lexicon.beforeOffer(t)), "'$raw'")
        }
    }
}
