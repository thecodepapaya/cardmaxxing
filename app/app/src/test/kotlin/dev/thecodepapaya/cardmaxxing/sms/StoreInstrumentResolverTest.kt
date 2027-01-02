package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `what proves nothing is filed on a known ending only, and what is another's on nothing`() = runTest {
        suspend fun at(digits: String, proof: EndingProof, issuer: String = ISSUER) = resolver.resolve(
            issuer, extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), accountSuffix = digits)), T0, RawSmsId("a"), proof,
        )
        assertNull(at("7314", EndingProof.UNPROVEN))
        assertNull(at("7314", EndingProof.OTHERS))
        assertTrue(store.items.isEmpty())

        val known = at("7314", EndingProof.OWN)!!
        assertTrue("the messages that waited for it are read again", resolver.onSaved(known))
        assertEquals(known, at("7314", EndingProof.UNPROVEN))
        assertFalse(resolver.onSaved(known))
        assertNull("the same digits, but the message says whose they are", at("7314", EndingProof.OTHERS))
        assertNull("another ending never falls back on the only account", at("7788", EndingProof.UNPROVEN))
        assertNull("no more digits on no proof", at("667314", EndingProof.UNPROVEN))
        assertNull("and no second bank", at("7314", EndingProof.UNPROVEN, "otherbank"))
        assertEquals(listOf("7314"), store.items.values.map { it.last4 })

        assertEquals("667314", at("667314", EndingProof.OWN)!!.last4)
        assertTrue(resolver.onSaved(known))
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
    fun `a provider has one wallet, found by the provider alone, hidden or not`() = runTest {
        store.items["acct"] = card("4821").copy(id = InstrumentId("acct"), kind = InstrumentKind.BANK_ACCOUNT, issuerId = "harbour-pay")
        val first = resolver.wallet("harbour-pay", "Harbour Pay", T0, RawSmsId("a"))
        assertEquals(InstrumentKind.WALLET, first.kind)
        assertEquals(InstrumentId("wallet:harbour-pay"), first.id)
        assertEquals("", first.last4)
        resolver.onSaved(first)
        store.items[first.id.value] = first.copy(archived = true)
        val older = resolver.wallet("harbour-pay", "Harbour Pay+", T0.minusSeconds(60), RawSmsId("b"))
        assertEquals("the name follows the list, the first sighting the messages", first.copy(archived = true, providerName = "Harbour Pay+", discoveredAt = T0.minusSeconds(60), discoveredFrom = RawSmsId("b")), older)
        assertEquals(InstrumentId("wallet:brindle"), resolver.wallet("brindle", "Brindle Money", T0, RawSmsId("c")).id)
        assertEquals(3, store.items.size)
    }

    @Test
    fun `a wallet whose only parse is refused is removed, and one another writer made first is used`() = runTest {
        resolver.onRefused(resolver.wallet("harbour-pay", "Harbour Pay", T0, RawSmsId("a")))
        assertTrue(store.items.isEmpty())
        val theirs = resolver.wallet("harbour-pay", "Harbour Pay", T0, RawSmsId("a"))
        store.items.clear()
        store.failNextInsertWith = theirs
        assertEquals(theirs, resolver.wallet("harbour-pay", "Harbour Pay", T0, RawSmsId("b")))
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

    // ------------------------------------------------------------ 8.7: unknown senders, hand-added cards, joins

    private val templated = extraction().copy(templateId = "t", templateVersion = 1)
    private val debit = extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), cardLast4 = "4821"))
    private val local = "sender:TDWTRB"

    /** A card the user added by hand: no message it was found in, and none has reached it yet. */
    private fun byHand(issuer: String, kind: InstrumentKind = InstrumentKind.CREDIT_CARD, last4: String = "4821") =
        card(last4, kind, issuer).copy(discoveredFrom = null, nickname = "mine").also { store.items[it.id.value] = it }

    @Test
    fun `a card from a sender nobody listed is created under the sender's key`() = runTest {
        val found = resolver.resolve(local, extraction(), T0, RawSmsId("a"))!!
        assertEquals(local, found.issuerId)
        assertEquals(InstrumentId("cc:sender:TDWTRB:4821"), found.id)
        assertNull(found.productId)
        assertTrue(found.needsAnswer)
    }

    @Test
    fun `a parse with no template takes the same issuer's card of the other kind, a template never does`() = runTest {
        val credit = card("4821").also { store.items[it.id.value] = it }
        assertEquals("credit taken for debit by a rule-based parse", credit, resolver.resolve(ISSUER, debit, T0, RawSmsId("a")))
        assertEquals(1, store.items.size)

        val made = resolver.resolve(ISSUER, debit.copy(templateId = "t", templateVersion = 1), T0, RawSmsId("b"))!!
        assertEquals(InstrumentKind.DEBIT_CARD, made.kind)
        assertEquals(2, store.items.size)
    }

    @Test
    fun `a hidden card with the exact identity is found, not made again`() = runTest {
        val hidden = card("4821").copy(archived = true).also { store.items[it.id.value] = it }
        assertEquals(hidden, resolver.resolve(ISSUER, templated, T0, RawSmsId("a")))
        assertEquals(1, store.items.size)
    }

    @Test
    fun `a message from an unlisted sender joins the card added by hand, which keeps its bank`() = runTest {
        val mine = byHand("sender:TDWBNK")
        assertEquals(mine, resolver.resolve(local, extraction(), T0, RawSmsId("a")))
        val listed = byHand(ISSUER, last4 = "9087")
        val joined = resolver.resolve(local, extraction(fields = ParsedFields(amount = Paise(1), cardLast4 = "9087")), T0, RawSmsId("b"))!!
        assertEquals("a catalog issuer is never replaced by a local key", listed, joined)
        assertEquals(2, store.items.size)
        resolver.onSaved(joined)
        assertTrue("a card the user already has is not announced", notifier.seen.isEmpty())
    }

    @Test
    fun `a message from a listed bank joins a card whose bank is not known, which takes that bank and keeps its id`() = runTest {
        val typed = byHand("sender:TDWBNK")
        val joined = resolver.resolve(ISSUER, templated, T0, RawSmsId("a"))!!
        assertEquals(typed.id, joined.id)
        assertEquals(ISSUER, joined.issuerId)
        assertEquals("mine", joined.nickname)
        assertEquals(1, store.items.size)

        // Found again by identity, though its id still says "sender:TDWBNK".
        assertEquals(joined, resolver.resolve(ISSUER, templated, T0, RawSmsId("b")))
        assertEquals(1, store.items.size)
    }

    @Test
    fun `a card found under a sender key joins the listed bank's later message`() = runTest {
        val found = resolver.resolve(local, extraction(), T0, RawSmsId("a"))!!
        store.messages[found.id] = 3
        val joined = resolver.resolve(ISSUER, templated, T0.plusSeconds(60), RawSmsId("b"))!!
        assertEquals(found.id, joined.id)
        assertEquals(ISSUER, joined.issuerId)
        assertEquals(1, store.items.size)
    }

    @Test
    fun `a listed bank's card with messages of its own is not joined by another listed bank`() = runTest {
        val theirs = card("4821", issuer = "otherbank").also { store.items[it.id.value] = it }
        store.messages[theirs.id] = 2
        val made = resolver.resolve(ISSUER, templated, T0, RawSmsId("a"))!!
        assertEquals(ISSUER, made.issuerId)
        assertEquals(2, store.items.size)

        // Nor is one added by hand under a listed bank.
        val hand = byHand("thirdbank", last4 = "9087")
        store.messages[hand.id] = 1
        resolver.resolve(ISSUER, extraction(fields = ParsedFields(amount = Paise(1), cardLast4 = "9087")), T0, RawSmsId("b"))
        assertEquals(4, store.items.size)
    }

    @Test
    fun `a join needs exactly one candidate, of the same kind for a template and either card kind without one`() = runTest {
        byHand("sender:TDWBNK", InstrumentKind.DEBIT_CARD)
        val made = resolver.resolve(ISSUER, templated, T0, RawSmsId("a"))!!
        assertEquals("a template's credit card is not the debit card", InstrumentKind.CREDIT_CARD, made.kind)
        assertEquals(2, store.items.size)
        store.items.remove(made.id.value)

        val joined = resolver.resolve(local, extraction(), T0, RawSmsId("b"))!!
        assertEquals("a rule-based parse may have the kind wrong", InstrumentKind.DEBIT_CARD, joined.kind)
        assertEquals(1, store.items.size)

        // Two cards it could be: neither is taken.
        byHand("sender:MRDBNK", InstrumentKind.CREDIT_CARD)
        val third = resolver.resolve("sender:LKSHOR", extraction(), T0, RawSmsId("c"))!!
        assertEquals("sender:LKSHOR", third.issuerId)
        assertEquals(3, store.items.size)
    }

    @Test
    fun `a bank account is never joined by a card's message`() = runTest {
        card("4821", InstrumentKind.BANK_ACCOUNT, "sender:TDWBNK").copy(discoveredFrom = null).also { store.items[it.id.value] = it }
        val made = resolver.resolve(local, extraction(), T0, RawSmsId("a"))!!
        assertEquals(local, made.issuerId)
        assertEquals(2, store.items.size)
    }

    @Test
    fun `a hidden card takes the messages of its bank's other sender and stays hidden`() = runTest {
        val hidden = card("4821", issuer = "sender:TDWBNK").copy(archived = true)
        store.items[hidden.id.value] = hidden
        val found = resolver.resolve(local, extraction(), T0, RawSmsId("a"))!!
        assertEquals(hidden.id, found.id)
        assertTrue(found.archived)

        // A listed bank names itself: it is still the same card, and still hidden.
        val named = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("b"))!!
        assertEquals(hidden.id to ISSUER, named.id to named.issuerId)
        assertTrue(named.archived)
        assertEquals(1, store.items.size)

        // One that is not hidden comes first.
        val visible = byHand("sender:TDWBNK")
        assertEquals(visible.id, resolver.resolve("sender:LKSHOR", extraction(), T0, RawSmsId("c"))!!.id)
    }

    @Test
    fun `a listed bank's message never takes over another listed bank's card, not even one added by hand`() = runTest {
        val other = byHand("lakeshore").copy(productId = "lakeshore-summit").also { store.items[it.id.value] = it }
        val made = resolver.resolve(ISSUER, extraction(), T0, RawSmsId("a"))!!
        assertEquals(ISSUER to null, made.issuerId to made.productId)
        assertEquals(other, store.items[other.id.value])
        assertEquals(2, store.items.size)
    }

    @Test
    fun `a new card gets the next free id when one that moved to another bank still has it`() = runTest {
        // Found under the sender key, then moved to the listed bank by a catalog: the id stays. With another bank's card
        // of the same digits there, the sender's next one could be either, so it is a new card.
        val moved = card("4821", issuer = local).copy(issuerId = ISSUER)
        store.items[moved.id.value] = moved
        card("4821", issuer = "lakeshore").let { store.items[it.id.value] = it }
        val made = resolver.resolve(local, extraction(), T0, RawSmsId("a"))!!
        assertEquals(InstrumentId("cc:sender:TDWTRB:4821#2"), made.id)
        assertEquals(made, resolver.resolve(local, extraction(), T0, RawSmsId("b")))
        assertEquals(3, store.items.size)
    }

    @Test
    fun `under a sender key the only card is taken for a message with no digits only after two messages`() = runTest {
        val noDigits = extraction(fields = ParsedFields(totalDue = Paise(5000)))
        val found = resolver.resolve(local, extraction(), T0, RawSmsId("a"))!!
        store.messages[found.id] = 1
        assertNull("one message from a shop does not make the card its own", resolver.resolve(local, noDigits, T0, RawSmsId("x")))
        store.messages[found.id] = 2
        assertEquals(found, resolver.resolve(local, noDigits, T0, RawSmsId("x")))
    }

    // ------------------------------------------------------------ 8.7: one account, several endings (P42)

    private suspend fun account(ending: String, issuer: String = ISSUER) =
        resolver.resolve(issuer, extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), accountSuffix = ending)), T0, RawSmsId("$issuer-$ending"))!!

    @Test
    fun `an account printed with 4 and then 6 digits is one, and so is one printed with 6 and then 4`() = runTest {
        val first = account("4082")
        val longer = account("774082")
        assertEquals("the id stays, the longest ending is kept", first.id to "774082", longer.id to longer.last4)
        assertEquals(longer, account("4082"))
        assertEquals(longer, account("082"))
        assertEquals(1, store.items.size)

        val other = account("456778")
        assertEquals(other, account("6778"))
        assertEquals(other, account("778"))
        assertEquals(2, store.items.size)
        resolver.onSaved(longer)
        resolver.onSaved(other)
        assertEquals("one account is announced once", 2, notifier.seen.size)
    }

    @Test
    fun `an ending that could be two accounts is neither`() = runTest {
        val one = account("774082")
        val two = account("664082")
        val either = account("4082")
        assertEquals(3, setOf(one.id, two.id, either.id).size)
        assertEquals("4082", either.last4)
        assertEquals("a shorter one still is that one", either, account("082"))
        assertEquals(listOf(one, two), listOf(account("774082"), account("664082")))
        assertEquals(3, store.items.size)
    }

    @Test
    fun `cards and accounts with one ending stay apart`() = runTest {
        val account = account("994821")
        val credit = resolver.resolve(ISSUER, templated, T0, RawSmsId("a"))!!
        val debitCard = resolver.resolve(ISSUER, debit.copy(templateId = "t", templateVersion = 1), T0, RawSmsId("b"))!!
        assertEquals(3, setOf(account.id, credit.id, debitCard.id).size)
        assertEquals(account, account("4821"))
    }

    @Test
    fun `an account joins its bank's other sender whatever length each prints`() = runTest {
        val found = account("4082", local)
        val joined = account("774082")
        assertEquals(Triple(found.id, ISSUER, "774082"), Triple(joined.id, joined.issuerId, joined.last4))
        assertEquals("the unlisted sender goes on printing 4", joined, account("4082", local))
        assertEquals(1, store.items.size)

        // Another account of this bank fits the sender's short ending as well: no guess.
        account("882402")
        val short = card("2402", InstrumentKind.BANK_ACCOUNT, "sender:LKSHOR").also { store.items[it.id.value] = it }
        val made = account("772402")
        assertEquals(ISSUER, made.issuerId)
        assertEquals(short, store.items[short.id.value])
    }

    @Test
    fun `fewer than three digits name no account`() = runTest {
        val two = extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), accountSuffix = "01"))
        assertNull(resolver.resolve(ISSUER, two, T0, RawSmsId("x")))
        assertTrue(store.items.isEmpty())
    }

    // ------------------------------------------------------------ 8.7: the user named another bank (P76)

    @Test
    fun `messages of the bank a card was moved from stay with the card`() = runTest {
        val moved = card(issuer = "corner").copy(movedFrom = listOf(ISSUER)).also { store.items[it.id.value] = it }
        assertEquals(moved.id, resolver.resolve(ISSUER, templated, T0, RawSmsId("a"))!!.id)
        assertEquals("a parse with no template can take credit for debit", moved.id, resolver.resolve(ISSUER, debit, T0, RawSmsId("b"))!!.id)
        assertEquals("a message with no digits", moved.id, resolver.resolve(ISSUER, extraction(fields = ParsedFields(totalDue = Paise(5000))), T0, RawSmsId("c"))!!.id)
        assertEquals("corner", store.items.values.single().issuerId)
        // Another card of that bank is that bank's.
        assertEquals(ISSUER, resolver.resolve(ISSUER, extraction(fields = ParsedFields(amount = Paise(1), cardLast4 = "9087")), T0, RawSmsId("d"))!!.issuerId)
    }

    @Test
    fun `the bank's own card with the digits comes before one moved from it`() = runTest {
        card(issuer = "corner").copy(movedFrom = listOf(ISSUER)).also { store.items[it.id.value] = it }
        val own = card().also { store.items[it.id.value] = it }
        assertEquals(own.id, resolver.resolve(ISSUER, templated, T0, RawSmsId("a"))!!.id)
    }
}
