package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the "new card" notification says: what was found and what a tap gives, no amounts. */
class NewCardNotificationTest {
    private fun title(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId) =
        NotificationInstrumentNotifier.title(FakeData.instruments.first { it.id == id })

    @Test fun namesTheKindOfCardAndItsDigits() {
        assertEquals("New credit card found, ending 9087", title(FakeData.NEW_CARD))
        assertEquals("New debit card found, ending 5566", title(FakeData.COMPASS))
        assertEquals("Tap to see its benefits.", NotificationInstrumentNotifier.TEXT)
    }
}
