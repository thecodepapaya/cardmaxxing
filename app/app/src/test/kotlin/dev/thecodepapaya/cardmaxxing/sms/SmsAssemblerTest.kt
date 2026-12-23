package dev.thecodepapaya.cardmaxxing.sms

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsAssemblerTest {

    @Test
    fun `parts from one sender are joined in order with the first part's time`() {
        val out = SmsAssembler.assemble(
            listOf(
                SmsPart("AD-NWBANK-S", "Spent Rs.10.00 on Newbank ", 1_000),
                SmsPart("AD-NWBANK-S", "Credit Card XX4821 at SAMPLE STORE.", 1_200),
            ),
        )
        assertEquals(1, out.size)
        assertEquals("AD-NWBANK-S", out[0].senderHeader)
        assertEquals("Spent Rs.10.00 on Newbank Credit Card XX4821 at SAMPLE STORE.", out[0].body)
        assertEquals(Instant.ofEpochMilli(1_000), out[0].receivedAt)
    }

    @Test
    fun `different senders give different messages`() {
        val out = SmsAssembler.assemble(
            listOf(SmsPart("AD-NWBANK-S", "one", 1), SmsPart("VM-OTHRBK", "two", 2), SmsPart("AD-NWBANK-S", "three", 3)),
        )
        assertEquals(listOf("one", "two", "three"), out.map { it.body })
        assertEquals(listOf(1L, 2L, 3L), out.map { it.receivedAt.toEpochMilli() })
    }

    @Test
    fun `parts without address or body are dropped`() {
        val out = SmsAssembler.assemble(
            listOf(SmsPart(null, "orphan", 1), SmsPart("AD-NWBANK-S", null, 2), SmsPart(" ", "blank", 3)),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `empty input gives nothing`() {
        assertTrue(SmsAssembler.assemble(emptyList()).isEmpty())
    }
}
