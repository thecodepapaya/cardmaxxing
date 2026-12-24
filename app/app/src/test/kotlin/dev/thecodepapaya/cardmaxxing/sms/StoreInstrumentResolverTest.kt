package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreInstrumentResolverTest {
    private val store = MemoryInstrumentStore()
    private val notifier = RecordingNotifier()
    private val resolver = StoreInstrumentResolver(store, notifier)

    @Test
    fun `a new credit card is created unmapped and announced once`() = runTest {
        val first = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("a"))!!
        assertEquals(InstrumentKind.CREDIT_CARD, first.kind)
        assertEquals("4821", first.last4)
        assertEquals(InstrumentId("cc:newbank:4821"), first.id)
        assertNull(first.productId)
        assertEquals(RawSmsId("a"), first.discoveredFrom)

        val again = resolver.resolve(ISSUER, extraction(), T0.plusSeconds(60), RawSmsId("b"))!!
        assertEquals(first, again)
        assertTrue("nothing is announced before a parse is saved", notifier.seen.isEmpty())
        resolver.onSaved(again)
        resolver.onSaved(again)
        assertEquals(listOf(first), notifier.seen)
        assertEquals(1, store.items.size)
    }

    @Test
    fun `a card whose only parse is refused is removed, unless something else needs it`() = runTest {
        val first = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("a"))!!
        resolver.onRefused(first)
        assertTrue(store.items.isEmpty())

        // Two messages about a new card at once: refusing one leaves the card for the other.
        val a = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("a"))!!
        val b = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("b"))!!
        resolver.onRefused(a)
        assertEquals(1, store.items.size)
        resolver.onSaved(b)
        assertEquals(listOf(b), notifier.seen)

        // A card known from before is never removed.
        resolver.onRefused(resolver.resolve(ISSUER, extraction(), T0, RawSmsId("c"))!!)
        assertEquals(1, store.items.size)
    }

    @Test
    fun `bank account funding with card digits is a debit card, with account suffix a bank account`() = runTest {
        val debit = resolver.resolve(
            ISSUER,
            extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), cardLast4 = "7788")),
            T0,
            RawSmsId("a"),
        )!!
        assertEquals(InstrumentKind.DEBIT_CARD, debit.kind)

        val account = resolver.resolve(
            ISSUER,
            extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), accountSuffix = "345")),
            T0,
            RawSmsId("b"),
        )!!
        assertEquals(InstrumentKind.BANK_ACCOUNT, account.kind)
        assertEquals("345", account.last4)
        resolver.onSaved(debit)
        resolver.onSaved(account)
        assertEquals(2, notifier.seen.size)
    }

    @Test
    fun `a message naming no instrument uses the issuer's only matching one, else nothing`() = runTest {
        val noDigits = extraction(fields = ParsedFields(totalDue = Paise(5000)))
        assertNull(resolver.resolve(ISSUER, noDigits, T0, RawSmsId("x")))

        val only = card("4821")
        store.items[only.id.value] = only
        assertEquals(only, resolver.resolve(ISSUER, noDigits, T0, RawSmsId("x")))

        val second = card("9087")
        store.items[second.id.value] = second
        assertNull(resolver.resolve(ISSUER, noDigits, T0, RawSmsId("x")))
        assertTrue(notifier.seen.isEmpty())
    }

    @Test
    fun `malformed digits never create an instrument`() = runTest {
        val bad = extraction(fields = ParsedFields(amount = Paise(1), cardLast4 = "48A1"))
        assertNull(resolver.resolve(ISSUER, bad, T0, RawSmsId("x")))
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `an older sighting moves discoveredAt back`() = runTest {
        resolver.resolve(ISSUER, extraction(), T0, RawSmsId("new"))
        val older = T0.minusSeconds(86_400 * 30)
        val result = resolver.resolve(ISSUER, extraction(), older, RawSmsId("old"))!!
        assertEquals(older, store.items[result.id.value]!!.discoveredAt)
        assertEquals(RawSmsId("old"), store.items[result.id.value]!!.discoveredFrom)
    }

    @Test
    fun `losing an insert race returns the winner and announces nothing`() = runTest {
        val winner = card("4821").copy(nickname = "inserted elsewhere")
        store.failNextInsertWith = winner
        val result = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("a"))
        assertSame(winner, result)
        resolver.onSaved(result!!)
        assertTrue(notifier.seen.isEmpty())
    }
}
