package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.ports.FxRate
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Estimated rupees of a payment in another currency (phone-data-model.md 8.8). Rates and payments are invented. */
class ForeignEstimatorTest {
    private fun day(d: String) = LocalDate.parse(d)

    private fun table(vararg days: String, currencies: String = """["EUR","USD"]""", format: Int = 1) =
        FxRatesTable.parse("""{"currencies":$currencies,"days":[${days.joinToString(",")}],"format":$format,"source":"ecb"}""".toByteArray())

    /** Friday the 4th and Monday the 7th; no euro on Monday. */
    private val rates = table("""{"date":"2026-12-04","rates":[95000000,84000000]}""", """{"date":"2026-12-07","rates":[null,85000000]}""")
    private val card = instrument(CARD).copy(productId = "nw-aurora")

    private suspend fun estimate(event: Event, markups: Map<String, Int> = emptyMap()) =
        ForeignEstimator({ rates }, { markups }).estimate(listOf(event), listOf(card)).singleOrNull()

    private fun abroad(date: String = "2026-12-07", hundredths: Long = 2500, currency: String = "USD") =
        spend(CARD, date, Paise.ZERO, foreign = ForeignAmount(hundredths, currency))

    @Test
    fun `the amount times the rate of the day, plus the card's fee and GST when the catalog states one`() = runTest {
        val e = estimate(abroad(), mapOf("nw-aurora" to 200, "other" to 100))!!
        assertEquals(rupees(2125) + Paise(4_250 + 765) to RupeeSource.ESTIMATED, e.amount to e.foreign!!.rupees)
        assertEquals(RupeeEstimate(85_000_000, day("2026-12-07"), 200), e.foreign!!.estimate)
        assertEquals(rupees(2125) to RupeeEstimate(85_000_000, day("2026-12-07"), 0), estimate(abroad(), mapOf("nw-aurora" to 0))!!.let { it.amount to it.foreign!!.estimate }, "a stated zero is a fee that is known")
    }

    @Test
    fun `a card whose fee is not known takes the default of 3,5 percent, and the estimate says so`() = runTest {
        val e = estimate(abroad(), mapOf("other" to 100))!!
        assertEquals(350, RupeeEstimate.DEFAULT_MARKUP_BP)
        assertEquals(Paise(221_276), e.amount, "2,125 and 4.13% (3.5% and 18% of it) are 2,212.7625")
        assertEquals(Paise(88_511), estimate(abroad(hundredths = 1000))!!.amount, "885.105, half up")
        assertEquals(RupeeEstimate(85_000_000, day("2026-12-07"), 350, markupAssumed = true), e.foreign!!.estimate)
        val noProduct = ForeignEstimator({ rates }, { mapOf("nw-aurora" to 0) }).estimate(listOf(abroad()), listOf(card.copy(productId = null))).single()
        assertEquals(Paise(221_276), noProduct.amount, "a card not in the catalog")
    }

    @Test
    fun `one half-up rounding at the end, whatever the fee, the currency or the size`() {
        fun paise(hundredths: Long, micros: Long, bp: Int) = RupeeEstimate(micros, day("2026-12-07"), bp).rupeesFor(hundredths).value
        assertEquals(217_490, paise(2500, 85_000_000, 199), "1.99%: 2,125 x 1.023482 = 2,174.89925")
        assertEquals(218_769, paise(2500, 85_000_000, 250), "2.5%: 2,125 x 1.0295 = 2,187.6875")
        assertEquals(90_047, paise(1012, 85_450_000, 350), "86,475.4 x 1.0413 = 90,046.83; rounded before the fee too it would be 90,046")
        assertEquals(172_075, paise(300_000, 573_584, 0), "JPY 3,000, no fee: the rate alone")
        assertEquals(179_182, paise(300_000, 573_584, 350), "JPY 3,000")
        assertEquals(391_987, paise(1234, 305_057_000, 350), "KWD 12.340")
        assertEquals(31_765_585_410_000, paise(100_000_000_000, 305_057_000, 350), "a billion dinars")
    }

    @Test
    fun `a refund of the whole payment takes back what its estimate added, fee and GST too`() = runTest {
        val back = estimate(refund(CARD, "2026-12-07", Paise.ZERO, foreign = ForeignAmount(2500, "USD")))!!
        assertEquals(Paise(221_276), back.amount)
        assertEquals(Paise.ZERO, estimatedNet(listOf(estimate(abroad())!!, back)))
    }

    @Test
    fun `nothing on a card of another country is estimated`() = runTest {
        val away = card.copy(productId = null, issuerId = "sender:CORALISAE", abroad = Abroad("AED", "Coralis AE"))
        assertTrue(ForeignEstimator({ rates }, { error("not needed") }).estimate(listOf(abroad()), listOf(away)).isEmpty())
        assertEquals(Paise(221_276), ForeignEstimator({ rates }, { emptyMap() }).estimate(listOf(abroad()), listOf(away.copy(abroad = null))).single().amount)
    }

    @Test
    fun `a day without a rate takes the last one before it, a week back at most`() = runTest {
        assertEquals(day("2026-12-04"), estimate(abroad("2026-12-06"))!!.foreign!!.estimate!!.rateOn)
        assertEquals(day("2026-12-04"), estimate(abroad("2026-12-07", currency = "EUR"))!!.foreign!!.estimate!!.rateOn, "a day without this currency")
        assertEquals(FxRate(85_000_000, day("2026-12-07")), rates.latest("USD", day("2026-12-14")))
        assertNull(rates.latest("USD", day("2026-12-15")))
        assertNull(rates.latest("USD", day("2026-12-03")), "never a later rate")
        assertNull(estimate(abroad(currency = "LKR")), "no rate: not in rupees yet")
    }

    @Test
    fun `only a payment with no rupee value is estimated, and the catalog is read only for one`() = runTest {
        val own = listOf(
            spend(CARD, "2026-12-07", rupees(100)),
            spend(CARD, "2026-12-07", rupees(100), foreign = ForeignAmount(2500, "USD", RupeeSource.STATED)),
            spend(CARD, "2026-12-07", rupees(100), foreign = ForeignAmount(2500, "USD", RupeeSource.USER)),
            estimate(abroad())!!,
            abroad(currency = "LKR"),
            abroad(hundredths = 1_000_000_000_001),
        )
        assertTrue(ForeignEstimator({ rates }, { error("not needed") }).estimate(own, listOf(card)).isEmpty())
    }

    @Test
    fun `an estimate is written and read back as it is`() = runTest {
        for (fees in listOf(emptyMap(), mapOf("nw-aurora" to 200))) {
            val e = estimate(abroad(), fees) as Event
            assertEquals(e, CoreJson.decodeFromString(Event.serializer(), CoreJson.encodeToString(Event.serializer(), e)))
        }
    }

    @Test
    fun `the estimated part of a total is spends less refunds`() = runTest {
        val free = mapOf("nw-aurora" to 0)
        val back = estimate(refund(CARD, "2026-12-07", Paise.ZERO, foreign = ForeignAmount(1000, "USD")), free)!!
        assertEquals(rupees(2125 - 850), estimatedNet(listOf(estimate(abroad(), free)!!, back, spend(CARD, "2026-12-07", rupees(1)))))
        assertNull(estimatedNet(listOf(abroad(), spend(CARD, "2026-12-07", rupees(1)))))
        assertTrue(abroad().isUnconverted)
    }

    @Test
    fun `a table that breaks a rule is refused whole`() {
        val good = """{"date":"2026-12-04","rates":[1,2]}"""
        fun refused(read: () -> FxRatesTable) = assertThrows(IllegalArgumentException::class.java) { read() }
        refused { table() }
        refused { table(good, format = 2) }
        refused { table(good, good) }
        refused { table(good, currencies = """["USD","EUR"]""") }
        refused { table(good, currencies = """["EUR","INR"]""") }
        refused { table("""{"date":"2026-12-04","rates":[1]}""") }
        refused { table("""{"date":"2026-12-04","rates":[1,0]}""") }
        refused { table("""{"date":"2026-02-30","rates":[1,2]}""") }
        refused { table("""{"date":"2026-12-04","rates":[1,2],"x":1}""") }
        refused { FxRatesTable.parse("""{"currencies":["EUR","USD"],"days":[$good],"format":1,"source":"elsewhere"}""".toByteArray()) }
        refused { FxRatesTable.parse("[]".toByteArray()) }
    }
}
