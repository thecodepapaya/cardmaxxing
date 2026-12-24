package dev.thecodepapaya.cardmaxxing.shell

import org.junit.Assert.assertEquals
import org.junit.Test

/** The bottom bar has four tabs; Settings opens from Home's top bar, and the messages the app couldn't read from Settings. */
class TopLevelDestinationTest {
    @Test fun fourTabsInOrder() = assertEquals(
        listOf("Home", "Spend", "Benefits", "Cards"),
        TopLevelDestination.entries.filter { it.inBottomBar }.map { it.label },
    )

    @Test fun settingsAndReviewAreNotTabs() = assertEquals(
        listOf("Messages we couldn't read", "Settings"),
        TopLevelDestination.entries.filterNot { it.inBottomBar }.map { it.label },
    )
}
