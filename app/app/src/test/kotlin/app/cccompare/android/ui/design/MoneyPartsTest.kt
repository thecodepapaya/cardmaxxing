package app.cccompare.android.ui.design

import app.cccompare.android.ui.common.dueUrgency
import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.format.MoneyParts
import app.cccompare.android.ui.format.moneyCompact
import app.cccompare.core.model.Paise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneyPartsTest {

    @Test
    fun `splits formatted amounts`() {
        assertEquals(MoneyParts("", "", "₹", "1,02,000", ".50"), MoneyParts.parse("₹1,02,000.50"))
        assertEquals(MoneyParts("≈ ", "", "₹", "42,300", ""), MoneyParts.parse("≈ ₹42,300"))
        assertEquals(MoneyParts("", "-", "₹", "50", ""), MoneyParts.parse("-₹50"))
        assertEquals(MoneyParts("", "+", "₹", "7", ".05"), MoneyParts.parse("+₹7.05"))
    }

    @Test
    fun `round-trips every Format money output`() {
        listOf(0L, 5L, 100L, 32499L, 10200000L, -5000L, 123456789L).forEach { p ->
            val s = Format.money(Paise(p))
            assertEquals(s, MoneyParts.parse(s)?.text)
        }
    }

    @Test
    fun `rejects text that is not an amount`() {
        assertNull(MoneyParts.parse("Amount not stated"))
        assertNull(MoneyParts.parse("14th"))
        assertNull(MoneyParts.parse("₹"))
    }

    @Test
    fun `compact amounts use Indian units`() {
        assertEquals("₹950", Format.moneyCompact(Paise(95_000)))
        assertEquals("₹9,999", Format.moneyCompact(Paise(999_900)))
        assertEquals("₹12.5K", Format.moneyCompact(Paise(1_250_000)))
        assertEquals("₹1.02L", Format.moneyCompact(Paise(10_200_000)))
        assertEquals("₹3.4Cr", Format.moneyCompact(Paise(3_400_000_000)))
        assertEquals("-₹2L", Format.moneyCompact(Paise(-20_000_000)))
    }

    @Test
    fun `money annotation keeps the text and marks estimates`() {
        val a = moneyAnnotated("≈ ₹1,02,000.50", androidx.compose.ui.text.TextStyle(), androidx.compose.ui.graphics.Color.Gray)
        assertEquals("≈\u2009₹1,02,000.50", a.text)
        assertEquals("+₹50", moneyAnnotated("₹50", androidx.compose.ui.text.TextStyle(), androidx.compose.ui.graphics.Color.Gray, addPlus = true).text)
        assertEquals("−₹50", moneyAnnotated("-₹50", androidx.compose.ui.text.TextStyle(), androidx.compose.ui.graphics.Color.Gray).text)
    }

    @Test
    fun `due urgency follows the due text`() {
        assertEquals(Tone.Negative, dueUrgency("overdue by 2 days"))
        assertEquals(Tone.Warning, dueUrgency("due today"))
        assertEquals(Tone.Warning, dueUrgency("due in 3 days"))
        assertEquals(Tone.Neutral, dueUrgency("due in 4 days"))
    }
}
