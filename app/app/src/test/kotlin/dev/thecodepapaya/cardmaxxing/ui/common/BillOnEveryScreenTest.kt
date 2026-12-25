package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One bill, one due date: Home, Cards and Card detail say the same, and none of them shows a bill of nothing. */
class BillOnEveryScreenTest {
    /** Bill date 12, "Pay by" 2; a bank that is not on the list. */
    private val card = FakeUiSource.unlistedCard.copy(issuerId = "user:tidewater", bankName = "Tidewater")
    private val today = LocalDate.of(2027, 2, 20)
    private val now = today.atTime(9, 0).atZone(INDIA).toInstant()
    private val bill = StatementGenerated(
        EventId("s"), card.id, LocalDate.of(2027, 2, 12).atTime(12, 0).atZone(INDIA).toInstant(), EventSource.Manual,
        statementDate = LocalDate.of(2027, 2, 12), totalDue = Paise(845_000), minimumDue = null, dueDate = null,
    )

    private fun home(events: List<Event>) = upcomingDues(listOf<Instrument>(card), events, emptyList(), Names(TestPacks.noCatalog, listOf(card)), today)
    private fun cards(events: List<Event>) = CardsPresenter.build(TestPacks.noCatalog, listOf(card), emptyList(), now, today, events = events).creditCards.single().glance!!
    private fun detail(events: List<Event>) = CardDetailPresenter.build(card.id, TestPacks.noCatalog, listOf(card), events, emptyList(), emptyList(), null, now, today).cycle!!

    @Test fun theBillOfTheTwelfthPaidByTheSecondIsDueOnTheSecond() {
        assertEquals(LocalDate.of(2027, 3, 2), home(listOf(bill)).single().dueDate)
        assertEquals("₹8,450 due in 10 days", cards(listOf(bill)).bill?.replace('\u00A0', ' '))
        val d = detail(listOf(bill))
        assertEquals("2", d.dueDay)
        assertEquals("Mar", d.dueMonth)
        assertTrue(d.dueWhen!!, d.dueWhen!!.replace('\u00A0', ' ').contains("10 days"))
    }

    @Test fun nothingToBillIsSaidNowhere() {
        assertTrue(home(emptyList()).isEmpty())
        assertNull(cards(emptyList()).bill)
        assertNull(detail(emptyList()).predictedStatement)
        assertNull(detail(emptyList()).dueDate)
    }
}
