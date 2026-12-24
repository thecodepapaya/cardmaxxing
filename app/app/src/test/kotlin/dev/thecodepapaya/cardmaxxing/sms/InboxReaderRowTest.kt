package dev.thecodepapaya.cardmaxxing.sms

import java.time.Instant
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxReaderRowTest {
    private fun row(address: String?, body: String?, sent: Long?, date: Long?) =
        ContentResolverInboxReader.inboxRow(7, address, body, sent, date)

    @Test
    fun `date_sent is the message time when present`() {
        val m = row(SENDER_HEADER, MATCHING_BODY, sent = 1_700_000_000_000, date = 1_700_000_005_000)
        assertEquals(7L, m.rowId)
        assertEquals(incoming(MATCHING_BODY, at = Instant.ofEpochMilli(1_700_000_000_000)), m.sms)
    }

    @Test
    fun `date is used when date_sent is missing or zero`() {
        assertEquals(Instant.ofEpochMilli(1_700_000_005_000), row(SENDER_HEADER, "x", sent = null, date = 1_700_000_005_000).sms.receivedAt)
        assertEquals(Instant.ofEpochMilli(1_700_000_005_000), row(SENDER_HEADER, "x", sent = 0, date = 1_700_000_005_000).sms.receivedAt)
    }

    @Test
    fun `rows without address or body keep their id but are rejected by the sender filter`() {
        for (m in listOf(row(null, "x", 1, 1), row(" ", "x", 1, 1), row(SENDER_HEADER, null, 1, 1), row(SENDER_HEADER, "", 1, 1))) {
            assertEquals(7L, m.rowId)
            assertEquals("", m.sms.senderHeader)
            assertTrue(senderFilter().classify(m.sms.senderHeader) is SenderVerdict.Rejected)
        }
    }
}
