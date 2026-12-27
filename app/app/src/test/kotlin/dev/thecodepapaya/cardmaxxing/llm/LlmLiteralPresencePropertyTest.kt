package dev.thecodepapaya.cardmaxxing.llm

import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Instant
import kotlin.random.Random
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D20 end to end on the LLM path: whatever the on-device model claims, after [LlmOutputParser] and the literal guard
 * an accepted amount is a number printed in the SMS and an accepted card number is four digits printed in it.
 * The oracle below reads numbers out of the SMS on its own, without the engine's conversion code.
 * All messages and values are synthetic.
 */
class LlmLiteralPresencePropertyTest {

    private val guard = LiteralExtractionGuard(TestPacks.wording.lexicon)
    private val at = Instant.parse("2026-12-20T06:30:00Z")

    /** Paise of every amount-shaped number printed in [text]: digit runs with grouping commas and up to 2 decimals. */
    private fun printedAmounts(text: String): Set<Long> =
        Regex("[0-9]+(?:,[0-9]+)*(?:\\.[0-9]+)?").findAll(text).flatMap { m ->
            val t = m.value
            val dot = t.indexOf('.')
            val whole = (if (dot < 0) t else t.substring(0, dot)).replace(",", "")
            val frac = if (dot < 0) "" else t.substring(dot + 1)
            val candidates = mutableListOf<Long>()
            if (whole.length <= 13) {
                candidates += whole.toLong() * 100
                if (frac.length in 1..2) candidates += whole.toLong() * 100 + frac.padEnd(2, '0').toLong()
            }
            candidates.asSequence()
        }.toSet()

    private fun printedLast4(text: String): Set<String> =
        Regex("(?<![0-9])[0-9]{4}(?![0-9])").findAll(text).map { it.value }.toSet()

    private fun output(amountRaw: String, amountValue: String, cardRaw: String, cardValue: String) = buildJsonObject {
        put("event_type", "spend")
        put("rail", "card")
        put("funding_source", "credit_card")
        putJsonArray("fields") {
            addJsonObject { put("name", "amount"); put("raw", amountRaw); put("value", amountValue) }
            addJsonObject { put("name", "card_last4"); put("raw", cardRaw); put("value", cardValue) }
            addJsonObject { put("name", "merchant"); put("raw", "ACME STORE"); put("value", "ACME STORE") }
        }
    }.toString()

    private fun digits(r: Random, n: Int) = (1..n).joinToString("") { r.nextInt(10).toString() }

    private fun grouped(rupees: Long, r: Random): String {
        val s = rupees.toString()
        return when (r.nextInt(3)) {
            0 -> s
            1 -> s.reversed().chunked(3).joinToString(",").reversed()
            else -> if (s.length <= 3) s else s.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
        }
    }

    @Test
    fun anAcceptedAmountOrCardIsAlwaysPrintedInTheSms() {
        val rnd = Random(8_4_20)
        var accepted = 0
        var rejected = 0
        repeat(4000) {
            val rupees = rnd.nextLong(1, 10_00_000)
            val paise = rnd.nextInt(100)
            val amountText = grouped(rupees, rnd) + if (rnd.nextBoolean()) ".${paise.toString().padStart(2, '0')}" else ""
            val truePaise = rupees * 100 + if (amountText.contains('.')) paise else 0
            val card = digits(rnd, 4)
            val limit = grouped(rnd.nextLong(1000, 5_00_000), rnd)
            val sms = "Rs.$amountText spent on Sample Card XX$card at ACME STORE on 05-12-26. Avl Lmt Rs.$limit"

            // What the model claims: the truth, or one of the usual ways a model gets it wrong.
            val digitsOnly = amountText.filter { it.isDigit() }
            val (amountRaw, amountValue) = when (rnd.nextInt(7)) {
                0 -> amountText to truePaise.toString()
                1 -> amountText to (truePaise + 1).toString() // value off by a paisa
                2 -> amountText to (truePaise * 10).toString() // decimal slip
                3 -> digitsOnly.drop(1).ifEmpty { "7" } to (digitsOnly.drop(1).ifEmpty { "7" }.toLong() * 100).toString() // cut out of the number
                4 -> "${digitsOnly}9" to ("${digitsOnly}9".toLong() * 100).toString() // a digit too many
                5 -> rnd.nextLong(1, 99_999).toString().let { it to (it.toLong() * 100).toString() } // invented
                else -> limit to (limit.replace(",", "").toLong() * 100).toString() // a different number that is printed
            }
            val (cardRaw, cardValue) = when (rnd.nextInt(4)) {
                0, 1 -> card to card
                2 -> digits(rnd, 4).let { it to it }
                else -> card to digits(rnd, 4)
            }

            val extraction = LlmOutputParser.parse(output(amountRaw, amountValue, cardRaw, cardValue))
                ?: throw AssertionError("parser dropped a well-formed answer")
            when (val v = guard.check(sms, at, extraction)) {
                is GuardVerdict.Accepted -> {
                    accepted++
                    val amount = v.extraction.fields.amount!!.value
                    assertTrue("$sms accepted amount $amount", amount in printedAmounts(sms))
                    assertEquals(amountValue.toLong(), amount)
                    val last4 = v.extraction.fields.cardLast4!!
                    assertTrue("$sms accepted card $last4", last4 in printedLast4(sms))
                    assertEquals(cardValue, last4)
                }
                is GuardVerdict.Rejected -> {
                    rejected++
                    // The truth on both fields is never rejected.
                    val truthful = amountRaw == amountText && amountValue == truePaise.toString() && cardRaw == card && cardValue == card
                    assertTrue("$sms rejected a truthful answer: ${v.field}", !truthful)
                }
            }
        }
        // Both branches were exercised.
        assertTrue(accepted > 500)
        assertTrue(rejected > 1500)
    }

    @Test
    fun theWayAModelWritesTheAmountDoesNotMatterOnlyWhatItRead() {
        val sms = "Rs.1,500.75 spent on Sample Card XX4321 at ACME STORE on 05-12-26. Avl Lmt Rs.25,000"
        val cases = listOf(
            // raw, value, accepted?
            Triple("1,500.75", "150075", true),
            Triple("1,500.75", " 150075 ", true), // parser trims the value
            Triple("1500.75", "150075", false), // not printed that way
            Triple("1,500", "150000", false), // cut short of the decimals
            Triple("500.75", "50075", false), // cut out of the number
            Triple("Rs.1,500.75", "150075", false), // raw must be the number alone
            Triple("1,500.75", "1500.75", false), // value must be paise; the parser drops it, then it is missing
            Triple("25,000", "2500000", true), // printed, so it counts as literal even though it is the limit
        )
        for ((raw, value, ok) in cases) {
            val x = LlmOutputParser.parse(output(raw, value, "4321", "4321"))!!
            val v = guard.check(sms, at, x)
            assertEquals("$raw/$value", ok, v is GuardVerdict.Accepted)
            if (!ok) assertEquals("$raw/$value", GuardVerdict.Rejected("amount"), v)
        }
    }

    @Test
    fun aCardNumberClaimedTwiceIsDroppedAndThenMissing() {
        val sms = "Rs.250 spent on Sample Card XX4321 at ACME STORE"
        val text = buildJsonObject {
            put("event_type", "spend"); put("rail", "card"); put("funding_source", "credit_card")
            putJsonArray("fields") {
                addJsonObject { put("name", "amount"); put("raw", "250"); put("value", "25000") }
                addJsonObject { put("name", "card_last4"); put("raw", "4321"); put("value", "4321") }
                addJsonObject { put("name", "card_last4"); put("raw", "4321"); put("value", "4321") }
                add(kotlinx.serialization.json.JsonPrimitive("noise"))
            }
        }.toString()
        assertEquals(GuardVerdict.Rejected("card_last4"), guard.check(sms, at, LlmOutputParser.parse(text)!!))
    }
}
