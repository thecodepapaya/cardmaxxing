package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.generatedTemplate
import dev.thecodepapaya.cardmaxxing.sms.rawSms
import dev.thecodepapaya.cardmaxxing.sms.rekeyForCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the phone keeps about senders nobody listed (phone-data-model.md 8.1, 8.5, 8.7), on the real schema. Invented data. */
class AnySenderStorageTest {
    private val db = TestDatabase.open()
    private val data = DataModule(db)

    @After
    fun close() = db.close()

    private suspend fun card(id: String, issuer: String?, last4: String = "4821", archived: Boolean = false): Instrument =
        Instrument(InstrumentId(id), InstrumentKind.CREDIT_CARD, issuer, last4, null, null, T0, null, null, null, archived)
            .also { data.instruments.insert(it) }

    /** A message from [sender] that is a spend on [on]. */
    private suspend fun spend(id: String, sender: String, on: Instrument, key: String? = "acme store", category: String? = null, by: ParsedBy = ParsedBy.STRUCTURAL) {
        data.rawSms.insertIfAbsent(rawSms(id, ParseStatus.PARSED, parsedBy = by).copy(senderKey = sender))
        val event = Spend(EventId("sms:$id:0"), on.id, T0, EventSource.Sms(RawSmsId(id), ParserVersion(3, 0)), Paise(1_000), Rail.CARD, "ACME STORE", key, category, null, null)
        data.events.replaceForRawSms(RawSmsId(id), listOf(event))
    }

    // ------------------------------------------------------------------ learned senders

    @Test
    fun aSenderWhoseOnlyCardsAreHiddenIsForgottenUntilOneIsShown() = runBlocking {
        val one = card("one", "sender:TDWTRB")
        val two = card("two", "sender:TDWTRB", last4 = "0042")
        data.learnedSenders.learn("TDWTRB", T0)
        data.learnedSenders.learn("LKSHOR", T0)
        assertEquals("no event yet: in force", setOf("TDWTRB", "LKSHOR"), data.learnedSenders.keys())
        spend("m1", "TDWTRB", one)
        spend("m2", "TDWTRB", two)

        data.instruments.setArchived(one.id, true)
        assertEquals("it still has a card the user keeps", setOf("TDWTRB", "LKSHOR"), data.learnedSenders.keys())
        data.instruments.setArchived(two.id, true)
        assertEquals(setOf("LKSHOR"), data.learnedSenders.keys())
        assertFalse(data.learnedSenders.learn("TDWTRB", T0.plusSeconds(60)))
        assertEquals("writing again does not undo the user's answer", setOf("LKSHOR"), data.learnedSenders.keys())

        data.instruments.setArchived(two.id, false)
        assertEquals(setOf("TDWTRB", "LKSHOR"), data.learnedSenders.keys())
    }

    // ------------------------------------------------------------------ directly fetched templates

    private suspend fun senders(id: String) = data.templates.get(id)!!.template.senders

    @Test
    fun aDirectlyFetchedTemplateKeepsItsSenderUntilASyncedVersionNamesIt() = runBlocking {
        val direct = generatedTemplate()
        data.templates.saveDirect(direct, T0, askedBy = "TDWTRB")
        assertEquals("known here although the server has not verified it", setOf("NWBANK", "TDWTRB"), senders(direct.id).toSet())
        assertEquals(1, data.templates.forSender("TDWTRB").size)

        // The daily sync brings the same template: its senders do not include the unverified one.
        data.templates.upsert(listOf(direct.copy(version = direct.version + 1)), T0)
        assertEquals(setOf("NWBANK", "TDWTRB"), senders(direct.id).toSet())

        // A version that names it: from now on the server's word is the only one.
        data.templates.upsert(listOf(direct.copy(version = direct.version + 2, senders = listOf("NWBANK", "TDWTRB"))), T0)
        assertEquals(setOf("NWBANK", "TDWTRB"), senders(direct.id).toSet())
        data.templates.upsert(listOf(direct.copy(version = direct.version + 3)), T0)
        assertEquals("taken off by the server", listOf("NWBANK"), senders(direct.id))
        assertTrue(data.templates.forSender("TDWTRB").isEmpty())
    }

    @Test
    fun aTemplateFetchedForTwoSendersKeepsEachUntilItIsNamed() = runBlocking {
        val direct = generatedTemplate()
        data.templates.saveDirect(direct, T0, askedBy = "TDWTRB")
        data.templates.saveDirect(direct, T0, askedBy = "LKSHOR")
        data.templates.upsert(listOf(direct.copy(version = direct.version + 1, senders = listOf("NWBANK", "TDWTRB"))), T0)
        data.templates.upsert(listOf(direct.copy(version = direct.version + 2)), T0)
        assertEquals(setOf("NWBANK", "LKSHOR"), senders(direct.id).toSet())
    }

    // ------------------------------------------------------------------ categories, queries

    @Test
    fun recategorisingKeepsDuplicateMarksAndTouchesOnlyWhatChanges() = runBlocking {
        val one = card("one", "sender:TDWTRB")
        spend("m1", "TDWTRB", one)
        spend("m2", "ACMEST", one, category = "dining")
        data.events.markDuplicates(mapOf(EventId("sms:m1:0") to EventId("sms:m2:0")))

        assertEquals(1, data.events.recategorise { _, category -> category ?: "shopping" })

        assertEquals(mapOf("sms:m1:0" to "shopping", "sms:m2:0" to "dining"), data.events.getAll().associate { it.id.value to (it as Spend).category })
        assertEquals("the duplicate is still one", listOf("sms:m2:0"), data.events.getCounted().map { it.id.value })
        assertEquals(0, data.events.recategorise { _, category -> category })
    }

    @Test
    fun structuralParsesAreFoundBySender() = runBlocking {
        val one = card("one", "sender:TDWTRB")
        spend("m1", "TDWTRB", one)
        spend("m2", "LKSHOR", one)
        spend("m3", "TDWTRB", one, by = ParsedBy.TEMPLATE)
        data.rawSms.insertIfAbsent(rawSms("m4", ParseStatus.PENDING).copy(senderKey = "TDWTRB"))
        suspend fun ids(keys: Set<String>?) = data.rawSms.parsedStructurally(keys).map { it.id.value }
        assertEquals(listOf("m1", "m2"), ids(null))
        assertEquals(listOf("m1"), ids(setOf("TDWTRB")))
        assertEquals("more keys than one query takes", listOf("m1", "m2"), ids((1..2_000).map { "KEY$it" }.toSet() + "TDWTRB" + "LKSHOR"))
        assertEquals(emptyList<String>(), ids(emptySet()))
        assertEquals(listOf("m1", "m3", "m4"), data.rawSms.fromSender("TDWTRB").map { it.id.value })
        assertEquals(mapOf(RawSmsId("m2") to ("LKSHOR" to T0)), data.rawSms.arrivals(listOf(RawSmsId("m2"), RawSmsId("gone"))))
    }

    // ------------------------------------------------------------------ a list of cards arrives

    private fun listed(key: String, issuer: String, kind: SenderKind = SenderKind.TRANSACTIONAL) = Sender(key, issuer, kind)

    @Test
    fun aCardUnderATypedBankMovesToTheListedBankWhoseMessagesReachedIt() = runBlocking {
        val typed = card("typed", "user:tidewater")
        val untouched = card("untouched", "user:tidewater", last4 = "0042")
        spend("m1", "TDWTRB", typed)
        spend("m2", "TDWALT", typed)
        spend("m3", "ACMEST", typed)

        assertTrue(rekeyForCatalog(data, listOf(listed("TDWTRB", "tidewater"), listed("TDWALT", "tidewater"))))

        assertEquals("tidewater", data.instruments.get(typed.id)!!.issuerId)
        assertEquals("no message says which bank this is", "user:tidewater", data.instruments.get(untouched.id)!!.issuerId)
        assertFalse(rekeyForCatalog(data, listOf(listed("TDWTRB", "tidewater"))))
    }

    @Test
    fun aCardThatTwoListedBanksWriteAboutStaysWhereItIs() = runBlocking {
        val typed = card("typed", "user:tidewater")
        spend("m1", "TDWTRB", typed)
        spend("m2", "MRDNBK", typed)
        val list = listOf(listed("TDWTRB", "tidewater"), listed("MRDNBK", "meridian"))
        assertTrue("which senders are listed is news", rekeyForCatalog(data, list))
        assertFalse(rekeyForCatalog(data, list))
        assertEquals("user:tidewater", data.instruments.get(typed.id)!!.issuerId)
        assertTrue(rekeyForCatalog(data, listOf(listed("TDWTRB", "tidewater", SenderKind.PROMOTIONAL))))
        assertEquals("a promotional sender is nobody's bank", "user:tidewater", data.instruments.get(typed.id)!!.issuerId)
        assertEquals("what an earlier list named still counts, unless this one calls it promotional", setOf("MRDNBK"), data.syncState.listedSenders())
    }

    @Test
    fun aMessageNothingWasReadFromIsDeletedWithItsReviewItemAndNoOther() = runBlocking {
        for (status in ParseStatus.entries) data.rawSms.insertIfAbsent(rawSms("m-$status", status))
        data.reviewQueue.put(ReviewItem(RawSmsId("m-IN_REVIEW"), ReviewReason.BACKEND_UNAVAILABLE, null, T0, 1, null, null))
        for (status in ParseStatus.entries) {
            val unread = status == ParseStatus.PENDING || status == ParseStatus.IN_REVIEW
            assertEquals("$status", unread, data.rawSms.deleteUnread(RawSmsId("m-$status")))
        }
        assertEquals(setOf(ParseStatus.PARSED, ParseStatus.DISMISSED), data.rawSms.getAll().map { it.status }.toSet())
        assertTrue(data.reviewQueue.open().isEmpty())
        assertFalse(data.rawSms.deleteUnread(RawSmsId("gone")))
    }
}
