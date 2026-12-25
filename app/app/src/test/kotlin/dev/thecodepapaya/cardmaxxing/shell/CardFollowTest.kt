package dev.thecodepapaya.cardmaxxing.shell

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

/** A card page shows the card it was opened for until that card became one with another; then the one kept. */
class CardFollowTest {
    private val found = "cc:sender:TDWTRB:4321"

    @Test fun theOpenedCardUntilItMerged() {
        val moves = CardMoves()
        assertEquals(found, moves.shown(found))
        moves.moved(found, " ")
        moves.moved(found, found)
        assertEquals(found, moves.shown(found))
        moves.moved(found, "cc:nwb:4321")
        assertEquals("cc:nwb:4321", moves.shown(found))
        assertEquals("another card is not touched", "cc:nwb:7001", moves.shown("cc:nwb:7001"))
    }

    @Test fun aCardThatMovedTwiceIsFollowedToTheEndAndNeverInACircle() {
        val moves = CardMoves()
        moves.moved("a", "b")
        moves.moved("b", "c")
        assertEquals("c", moves.shown("a"))
        moves.moved("c", "a")
        for (id in listOf("a", "b", "c")) assertEquals("a", moves.shown(id))
    }

    @Test fun aCardOpenedFromAListIsThatCard() {
        val moves = CardMoves()
        moves.moved("a", "b")
        moves.opened("a")
        assertEquals("a", moves.shown("a"))
    }

    @Test fun theMovesSurviveTheAppBeingClosedInTheBackground() {
        val moves = CardMoves()
        moves.moved("a", "b")
        moves.moved("b", "c")
        val saved = with(CardMoves.Saver) { SaverScope { true }.save(moves) }!!
        assertEquals("c", CardMoves.Saver.restore(saved)!!.shown("a"))
    }
}
