package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.statement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class StatementHistoryTest {

    private fun dates(day: Int?, vararg events: dev.thecodepapaya.cardmaxxing.core.model.Event) =
        StatementHistory.statements(CARD, events.toList(), d("2030-01-01"), day).map { it.statementDate }

    @Test
    fun `an unstated date snaps back to the statement day within the tolerance`() {
        assertEquals(listOf(d("2027-03-15")), dates(15, statement(CARD, "2027-03-17")))
        assertEquals(listOf(d("2027-03-15")), dates(15, statement(CARD, "2027-03-15")))
        assertEquals(listOf(d("2027-03-18")), dates(15, statement(CARD, "2027-03-18")))
        // Early arrival keeps its own date.
        assertEquals(listOf(d("2027-03-14")), dates(15, statement(CARD, "2027-03-14")))
        // Without a statement day the arrival date stands.
        assertEquals(listOf(d("2027-03-17")), dates(null, statement(CARD, "2027-03-17")))
    }

    @Test
    fun `month-end and leap-year statements arriving the next month snap back`() {
        assertEquals(listOf(d("2027-03-31")), dates(31, statement(CARD, "2027-04-01")))
        assertEquals(listOf(d("2024-02-29")), dates(31, statement(CARD, "2024-03-02")))
        assertEquals(listOf(d("2023-02-28")), dates(30, statement(CARD, "2023-03-01")))
        // 3 Mar is 3 days after 28 Feb: beyond the tolerance.
        assertEquals(listOf(d("2027-03-03")), dates(31, statement(CARD, "2027-03-03")))
    }

    @Test
    fun `a stated date is never moved and marks the merged statement as stated`() {
        val s = StatementHistory.statements(
            CARD,
            listOf(
                statement(CARD, "2027-03-17", total = rupees(10)),
                statement(CARD, "2027-03-18", statementDate = "2027-03-16", minimum = rupees(1)),
            ),
            d("2027-03-20"),
            15,
        )
        assertEquals(1, s.size)
        assertEquals(d("2027-03-16"), s[0].statementDate)
        assertTrue(s[0].dateStated)
        assertEquals(rupees(10), s[0].totalDue)
        assertEquals(rupees(1), s[0].minimumDue)
        assertFalse(StatementHistory.statements(CARD, listOf(statement(CARD, "2027-03-17")), d("2027-03-20"), 15)[0].dateStated)
    }
}
