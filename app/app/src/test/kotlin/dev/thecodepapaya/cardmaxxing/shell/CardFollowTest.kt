package dev.thecodepapaya.cardmaxxing.shell

import org.junit.Assert.assertEquals
import org.junit.Test

/** A card detail entry shows the card it was opened for until that card became one with another; then the one kept. */
class CardFollowTest {
    @Test fun theOpenedCardUntilItMerged() {
        assertEquals("cc:sender:TDWTRB:4321", shownCardId("cc:sender:TDWTRB:4321", null))
        assertEquals("cc:sender:TDWTRB:4321", shownCardId("cc:sender:TDWTRB:4321", " "))
        assertEquals("cc:nwb:4321", shownCardId("cc:sender:TDWTRB:4321", "cc:nwb:4321"))
    }
}
