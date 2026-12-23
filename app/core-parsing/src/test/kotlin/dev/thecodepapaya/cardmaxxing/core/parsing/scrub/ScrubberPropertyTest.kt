package dev.thecodepapaya.cardmaxxing.core.parsing.scrub

import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubberTest.Companion.assertScrubbedSafely
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * Property-style tests with fixed seeds (reproducible): for generated bank-like messages and for random noise,
 * the scrubbed text contains no run of 4 or more digits, no amount, and none of the sensitive values put in.
 * All generated values are synthetic.
 */
class ScrubberPropertyTest {
    private val scrubber = RuleScrubber()

    @Test
    fun `generated bank messages never leak numbers, amounts or ids`() {
        val rnd = Random(20261223)
        repeat(3000) { i ->
            val v = Values.random(rnd)
            val sms = TEMPLATES[i % TEMPLATES.size](v)
            val result = scrubber.scrub(sms)
            assertScrubbedSafely(sms, result)
            val out = result.scrubbedText
            for (secret in v.secrets()) {
                assertFalse(out.contains(secret), "'$secret' leaked from: $sms -> $out")
            }
        }
    }

    @Test
    fun `random noise never throws and never leaks a digit`() {
        val rnd = Random(42)
        val alphabet = "0123456789 ,.:-/@XxRrSsINRAavlBbtTo₹*#;()\u00A0\u0966\u0967abcdefghijklmnop"
        repeat(5000) {
            val len = rnd.nextInt(0, 160)
            val s = buildString { repeat(len) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
                .replace(Regex("\\s+"), " ").trim()
            val result = scrubber.scrub(s)
            assertScrubbedSafely(s, result)
        }
    }

    @Test
    fun `numbers glued to words and punctuation are hidden`() {
        val rnd = Random(7)
        repeat(2000) {
            val digits = (1..rnd.nextInt(4, 19)).joinToString("") { rnd.nextInt(10).toString() }
            val prefix = listOf("", "A", "XX", "Rs", "INR", "₹", "Ref", "#", "x", "*", "(", "/").random(rnd)
            val suffix = listOf("", ".", ",", "/-", ")", "Z", ".5", ",00", "a").random(rnd)
            val s = "Paid $prefix$digits$suffix today"
            val result = scrubber.scrub(s)
            assertScrubbedSafely(s, result)
            assertFalse(result.scrubbedText.contains(digits), result.scrubbedText)
        }
    }

    @Test
    fun `scrubbing is deterministic`() {
        val rnd = Random(99)
        repeat(200) { i ->
            val sms = TEMPLATES[i % TEMPLATES.size](Values.random(rnd))
            assertEquals(scrubber.scrub(sms), scrubber.scrub(sms))
        }
    }

    private class Values(
        val amount: String,
        val balance: String,
        val card: String,
        val acct: String,
        val ref: String,
        val phone: String,
        val vpa: String,
        val merchant: String,
        val name: String,
        val date: String,
        val time: String,
    ) {
        /** Values that must never survive scrubbing. Short account digits are checked through the digit rule. */
        fun secrets(): List<String> = listOf(amount, balance, card, ref, phone, vpa, date, time, name) +
            (if (acct.length >= 4) listOf(acct) else emptyList())

        companion object {
            private val MERCHANTS = listOf("ACME STORE", "BLUE KETTLE CAFE", "SAMPLE MART", "TEST TRAVELS", "DEMO FOODS")
            private val NAMES = listOf(
                "Sunita Devi", "Neha Joshi", "amit kumar", "Ravi Sharma", "priya nair", "TEST PAYEE", "Kiran Rao",
            )
            private val VPA_DOMAINS = listOf("oksample", "ybl", "okdemo", "testbank")
            private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

            fun random(r: Random): Values {
                val rupees = r.nextLong(1, 9_99_99_999)
                val withPaise = r.nextBoolean()
                return Values(
                    amount = indian(rupees, r) + if (withPaise) "." + r.nextInt(0, 100).toString().padStart(2, '0') else "",
                    balance = indian(r.nextLong(0, 99_99_999), r) + "." + r.nextInt(0, 100).toString().padStart(2, '0'),
                    card = digits(r, 4),
                    acct = digits(r, r.nextInt(3, 7)),
                    ref = digits(r, 12),
                    phone = "9" + digits(r, 9),
                    vpa = "user" + digits(r, 3) + "@" + VPA_DOMAINS.random(r),
                    merchant = MERCHANTS.random(r),
                    name = NAMES.random(r),
                    date = when (r.nextInt(4)) {
                        0 -> "${pad(r.nextInt(1, 29))}-${pad(r.nextInt(1, 13))}-20${pad(r.nextInt(20, 30))}"
                        1 -> "${pad(r.nextInt(1, 29))}-${MONTHS.random(r)}-${pad(r.nextInt(20, 30))}"
                        2 -> "20${pad(r.nextInt(20, 30))}-${pad(r.nextInt(1, 13))}-${pad(r.nextInt(1, 29))}"
                        else -> "${pad(r.nextInt(1, 29))}/${pad(r.nextInt(1, 13))}/${pad(r.nextInt(20, 30))}"
                    },
                    time = "${pad(r.nextInt(0, 24))}:${pad(r.nextInt(0, 60))}:${pad(r.nextInt(0, 60))}",
                )
            }

            private fun pad(n: Int) = n.toString().padStart(2, '0')
            private fun digits(r: Random, n: Int) = (1..n).joinToString("") { r.nextInt(10).toString() }

            /** Indian (1,23,456), western (123,456) or ungrouped. */
            private fun indian(n: Long, r: Random): String {
                val s = n.toString()
                return when (r.nextInt(3)) {
                    0 -> s
                    1 -> s.reversed().chunked(3).joinToString(",").reversed()
                    else -> if (s.length <= 3) s else {
                        val head = s.dropLast(3)
                        head.reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
                    }
                }
            }
        }
    }

    private companion object {
        val TEMPLATES: List<(Values) -> String> = listOf(
            { v -> "Spent Rs.${v.amount} On Sample Bank Card ${v.card} At ${v.merchant} On ${v.date}:${v.time} Not You? Call ${v.phone}" },
            { v -> "INR ${v.amount} debited from A/c XX${v.acct} on ${v.date} to VPA ${v.vpa}. UPI Ref No ${v.ref}. Avl Bal INR ${v.balance}" },
            { v -> "Rs ${v.amount} credited to your Sample Bank Credit Card XX${v.card} on ${v.date} ${v.time}. Avl limit Rs ${v.balance}." },
            { v -> "₹${v.amount} spent using Sample Card ending ${v.card} at ${v.merchant} on ${v.date}. Ref:${v.ref}" },
            { v -> "Your statement: Total due Rs.${v.amount}, Min due Rs.${v.balance}, due by ${v.date}. SMS BLOCK ${v.card} to ${v.phone}" },
            { v -> "Acct XX${v.acct} debited with INR ${v.amount}/- on ${v.date}; Avl Bal: INR ${v.balance}. Call ${v.phone}" },
            { v -> "Payment of ${v.amount} INR received on card **${v.card} at ${v.time}. Outstanding Rs. ${v.balance}" },
            { v -> "Rs.${v.amount} sent to ${v.vpa} from Sample Bank a/c ${v.acct} on ${v.date}. RRN ${v.ref}" },
            { v -> "Amt Rs ${v.amount} debited from A/c XX${v.acct} on ${v.date} Info: UPI/P2P/${v.ref}/${v.name}" },
            { v -> "Hi ${v.name}, Rs. ${v.amount} credited to your A/c XX${v.acct} on ${v.date}. Avl Bal Rs ${v.balance}" },
            { v -> "Rs ${v.amount} sent to ${v.name} on ${v.date} from A/c XX${v.acct}. UPI Ref ${v.ref}" },
            { v -> "Dear ${v.name}, Rs.${v.amount} received from ${v.name} via UPI on ${v.date} ${v.time}" },
            { v -> "INR ${v.amount} debited. Info: UPI/P2M/${v.ref}/${v.merchant}/Payment. Avl Bal INR ${v.balance}" },
        )
    }
}
