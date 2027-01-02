package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * phone-data-model.md 8.7 "Merge", the unlisted-card columns and the queries the resolver needs, on the real schema.
 * Invented banks (Northwind, Meridian), sender key ZZTEST, sample digits; no real data.
 */
class InstrumentMergerTest {
    private val db = TestDatabase.open()
    private val data = DataModule(db)
    private val merger = data.instrumentMerger
    private val t0 = Instant.parse("2026-12-20T09:15:00Z")
    private val pv = ParserVersion(1, 11)
    private val senderKey = IssuerKeys.forSender("ZZTEST")
    private val northwind = "northwind"

    @After
    fun close() = db.close()

    private fun <T> run(block: suspend () -> T): T = runBlocking { block() }

    private fun card(
        id: String,
        issuer: String?,
        last4: String = "4821",
        kind: InstrumentKind = InstrumentKind.CREDIT_CARD,
        at: Instant = t0,
        from: String? = "raw-$id",
    ) = Instrument(InstrumentId(id), kind, issuer, last4, null, null, at, from?.let(::RawSmsId), null, null, false)

    private fun spend(raw: String, on: Instrument, at: Instant = t0) = Spend(
        EventId("sms:$raw:0"), on.id, at, EventSource.Sms(RawSmsId(raw), pv), Paise(1_000), Rail.CARD, "ACME STORE", "acme store", null, null, null,
    )

    private fun manual(id: String, on: Instrument) =
        ManualEntry(EventId(id), t0, BenefitUsageLogged(EventId(id), on.id, t0, EventSource.Manual, BenefitType.DOMESTIC_AIRPORT_LOUNGE, 1))

    private suspend fun saveSms(vararg events: Event) = events.forEach { e ->
        data.events.replaceForRawSms((e.source as EventSource.Sms).rawSmsId, listOf(e))
    }

    // ------------------------------------------------------------------ re-key in place

    @Test
    fun withNoOtherInstrumentTheIssuerKeyIsRewrittenInPlace() = run {
        val found = card("a", senderKey).copy(nickname = "Daily", cardName = "Signature", unlisted = true)
        val other = card("b", senderKey, last4 = "0042")
        data.instruments.insert(found)
        data.instruments.insert(other)
        saveSms(spend("raw-1", found))
        data.events.saveManual(manual("m-1", found))

        assertEquals(RekeyResult.Rekeyed(found.id), merger.rekey(found.id, northwind))

        // Same row, same id, every field as it was; only the issuer key moved, and the sender it named still reports (8.7).
        assertEquals(found.copy(issuerId = northwind, countedSenders = listOf("ZZTEST")), data.instruments.get(found.id))
        assertEquals(other, data.instruments.get(other.id))
        assertEquals(listOf<Event>(manual("m-1", found).event, spend("raw-1", found)), data.events.getAll().sortedBy { it.id.value })
        assertNull(data.instruments.find(senderKey, found.kind, found.last4))
        assertEquals(found.id, data.instruments.find(northwind, found.kind, found.last4)?.id)
    }

    @Test
    fun rekeyIsIdempotentAndAnUnknownIdIsNotFound() = run {
        val found = card("a", senderKey)
        data.instruments.insert(found)
        assertEquals(RekeyResult.Rekeyed(found.id), merger.rekey(found.id, northwind))
        val after = data.instruments.getAll()
        assertEquals(RekeyResult.Unchanged(found.id), merger.rekey(found.id, northwind))
        assertEquals(after, data.instruments.getAll())
        assertEquals(RekeyResult.NotFound, merger.rekey(InstrumentId("gone"), northwind))
        assertNull(RekeyResult.NotFound.id)
    }

    @Test
    fun aCatalogIssuerIsNeverReplacedByALocalKey() = run {
        val listed = card("a", northwind)
        val old = card("b", null, last4 = "0042")
        data.instruments.insert(listed)
        data.instruments.insert(old)
        assertTrue(runCatching { merger.rekey(listed.id, senderKey) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { merger.rekey(listed.id, senderKey, remember = true) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(listed, data.instruments.get(listed.id))
        // Catalog to catalog (the bank that sends a card's messages is its issuer), and a row from before issuer keys.
        assertEquals(RekeyResult.Rekeyed(listed.id), merger.rekey(listed.id, "meridian"))
        assertEquals(RekeyResult.Rekeyed(old.id), merger.rekey(old.id, senderKey))
    }

    // ------------------------------------------------------------------ merge

    @Test
    fun mergeKeepsTheSurvivorsIdAndEveryUserFieldAndRepointsEverything() = run {
        // The user added the card by hand and mapped it; later the phone found the same card under a sender key.
        val mapped = card("hand", northwind, at = t0.plusSeconds(3_600), from = null).copy(
            productId = "northwind-gold", nickname = "Gold", statementDayOverride = 12, declinedProductIds = listOf("p-1"),
        )
        val found = card("found", senderKey, at = t0).copy(
            nickname = "From messages", cardSince = LocalDate.of(2024, 2, 29), statementDayOverride = 20, dueDayOverride = 5,
            cardName = "Signature", network = Network.VISA, unlisted = true,
            creditLimit = Paise(25_000_000), declinedProductIds = listOf("p-2", "p-1"),
        )
        val bystander = card("other", senderKey, last4 = "0042")
        listOf(mapped, found, bystander).forEach { data.instruments.insert(it) }
        saveSms(spend("raw-1", found), spend("raw-2", found, t0.plusSeconds(60)), spend("raw-3", mapped), spend("raw-4", bystander))
        data.events.markDuplicates(mapOf(EventId("sms:raw-2:0") to EventId("sms:raw-1:0")))
        data.events.saveManual(manual("m-found", found))
        data.events.saveManual(manual("m-mapped", mapped))
        data.events.saveManual(manual("m-other", bystander))
        data.derivedCaches.replaceAnchors(
            listOf(
                BalanceAnchor(found.id, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(70_000), t0.plusSeconds(60), EventId("sms:raw-2:0")),
                BalanceAnchor(found.id, BalanceKind.OUTSTANDING, Paise(5_000), t0, EventId("sms:raw-1:0")),
                BalanceAnchor(mapped.id, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(90_000), t0, EventId("sms:raw-3:0")),
                BalanceAnchor(bystander.id, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(1), t0, EventId("sms:raw-4:0")),
            ),
        )
        val foundEstimate = BillingCycleEstimate(found.id, 20, BillingCycleMethod.USER_OVERRIDE, 1.0, 0, 0, null, null, null)
        data.derivedCaches.replaceBillingCycles(listOf(foundEstimate), t0)

        // The one with a product survives although it is the younger, and although the other one is the one moving.
        assertEquals(RekeyResult.Merged(mapped.id, removed = found.id), merger.rekey(found.id, northwind))

        val expected = mapped.copy(
            discoveredAt = t0, discoveredFrom = found.discoveredFrom, cardSince = LocalDate.of(2024, 2, 29), dueDayOverride = 5,
            cardName = "Signature", network = Network.VISA, creditLimit = Paise(25_000_000),
            declinedProductIds = listOf("p-1", "p-2"), countedSenders = listOf("ZZTEST"),
        )
        // Survivor's own values win (nickname, bill day); the other fills the gaps; a product ends "not listed".
        assertEquals(expected, data.instruments.get(mapped.id))
        assertFalse(expected.unlisted)
        assertNull(data.instruments.get(found.id))
        assertEquals(listOf(mapped.id, bystander.id), data.instruments.getAll().map { it.id })

        // Every event is still there under its own id; the other's now sit on the survivor, in the column and the payload.
        val events = data.events.getAll().associateBy { it.id.value }
        assertEquals(setOf("sms:raw-1:0", "sms:raw-2:0", "sms:raw-3:0", "sms:raw-4:0", "m-found", "m-mapped", "m-other"), events.keys)
        assertEquals(spend("raw-1", mapped), events["sms:raw-1:0"])
        assertEquals(spend("raw-2", mapped, t0.plusSeconds(60)), events["sms:raw-2:0"])
        assertEquals(bystander.id, events.getValue("sms:raw-4:0").instrumentId)
        db.eventDao().getAll().forEach { row -> assertEquals(row.id, row.toModel().instrumentId.value, row.instrumentId) }
        assertEquals("sms:raw-1:0", db.eventDao().getAll().single { it.id == "sms:raw-2:0" }.duplicateOf)
        assertEquals(setOf("sms:raw-1:0", "sms:raw-3:0", "sms:raw-4:0", "m-found", "m-mapped", "m-other"), data.events.getCounted().map { it.id.value }.toSet())

        // Manual entries are user data: all three kept, the moved one re-pointed, and a rebuild puts them back the same.
        assertEquals(listOf(manual("m-found", mapped), manual("m-mapped", mapped), manual("m-other", bystander)), data.events.manualEntries().sortedBy { it.id.value })
        data.events.resetDerived()
        assertEquals(listOf(mapped.id, mapped.id, bystander.id), data.events.getAll().sortedBy { it.id.value }.map { it.instrumentId })

        // Caches: the later reading per kind, nothing left under the removed id.
        assertEquals(
            setOf(
                BalanceAnchor(mapped.id, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(70_000), t0.plusSeconds(60), EventId("sms:raw-2:0")),
                BalanceAnchor(mapped.id, BalanceKind.OUTSTANDING, Paise(5_000), t0, EventId("sms:raw-1:0")),
                BalanceAnchor(bystander.id, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(1), t0, EventId("sms:raw-4:0")),
            ),
            data.derivedCaches.anchors().toSet(),
        )
        assertEquals(listOf(foundEstimate.copy(instrumentId = mapped.id)), data.derivedCaches.billingCycles())

        // Again, either way round: nothing changes.
        val settled = data.instruments.getAll()
        assertEquals(RekeyResult.NotFound, merger.rekey(found.id, northwind))
        assertEquals(RekeyResult.Unchanged(mapped.id), merger.rekey(mapped.id, northwind))
        assertEquals(settled, data.instruments.getAll())
    }

    @Test
    fun withNoProductTheOlderSurvivesWhicheverOneMoves() = run {
        for (olderMoves in listOf(true, false)) {
            val suffix = if (olderMoves) "1" else "2"
            val last4 = "482$suffix"
            val older = card("older-$suffix", senderKey, last4, at = t0).copy(unlisted = true)
            val younger = card("younger-$suffix", "sender:ZZALT", last4, at = t0.plusSeconds(60), from = null).copy(nickname = "Mine", cardName = "One")
            data.instruments.insert(older)
            data.instruments.insert(younger)
            saveSms(spend("raw-o-$suffix", older), spend("raw-y-$suffix", younger))
            data.derivedCaches.replaceBillingCycles(
                listOf(
                    BillingCycleEstimate(older.id, 3, BillingCycleMethod.STATEMENT_HISTORY, 0.5, 1, 2, null, null, null),
                    BillingCycleEstimate(younger.id, 9, BillingCycleMethod.STATEMENT_HISTORY, 0.5, 1, 2, null, null, null),
                ),
                t0,
            )

            val result = if (olderMoves) merger.rekey(older.id, "sender:ZZALT") else merger.rekey(younger.id, senderKey)

            assertEquals(RekeyResult.Merged(older.id, removed = younger.id), result)
            val target = if (olderMoves) "sender:ZZALT" else senderKey
            // "Not listed" is an answer the user gave: it is kept while there is no product.
            assertEquals(older.copy(issuerId = target, nickname = "Mine", cardName = "One", countedSenders = listOf("ZZTEST", "ZZALT")), data.instruments.get(older.id))
            assertNull(data.instruments.get(younger.id))
            assertEquals(setOf(older.id), listOf("raw-o-$suffix", "raw-y-$suffix").flatMap { data.events.forRawSms(RawSmsId(it)) }.map { it.instrumentId }.toSet())
            assertEquals(3, data.derivedCaches.billingCycle(older.id)?.statementDay)
            assertNull(data.derivedCaches.billingCycle(younger.id))
        }
    }

    @Test
    fun whoeverCountedOnEitherCardStillCountsOnTheOne() = run {
        // The user had handed the first card from the shop that made it to the bank's two senders; the second was found from a third.
        val chosen = card("a", senderKey).copy(countedSenders = listOf("TDWTRB", "TDWALT"))
        val found = card("b", IssuerKeys.forSender("TDWNEW"), at = t0.plusSeconds(1))
        listOf(chosen, found).forEach { data.instruments.insert(it) }
        merger.rekey(chosen.id, northwind)
        assertEquals(listOf("TDWTRB", "TDWALT"), data.instruments.get(chosen.id)!!.countedSenders)
        merger.rekey(found.id, northwind)
        assertEquals(listOf("TDWTRB", "TDWALT", "TDWNEW"), data.instruments.getAll().single().countedSenders)
    }

    @Test
    fun archivedOnlyIfBothWere() = run {
        val cases = listOf(Triple(true, true, true), Triple(true, false, false), Triple(false, true, false), Triple(false, false, false))
        cases.forEachIndexed { n, (a, b, expected) ->
            val last4 = "000$n"
            val one = card("one-$n", senderKey, last4).copy(archived = a)
            val two = card("two-$n", northwind, last4, at = t0.plusSeconds(1)).copy(archived = b)
            data.instruments.insert(one)
            data.instruments.insert(two)
            assertEquals(RekeyResult.Merged(one.id, removed = two.id), merger.rekey(one.id, northwind))
            assertEquals("case $n", expected, data.instruments.get(one.id)?.archived)
        }
    }

    @Test
    fun aFailedMergeChangesNothing() = run {
        val found = card("found", senderKey)
        val listed = card("listed", northwind, at = t0.plusSeconds(1))
        data.instruments.insert(found)
        data.instruments.insert(listed)
        saveSms(spend("raw-1", listed))
        data.events.saveManual(manual("m-1", listed))
        // A manual entry that no longer decodes stops the merge after the events were already moved.
        db.manualEntryDao().setPayload("m-1", "{}")
        val before = Triple(data.instruments.getAll(), db.eventDao().getAll(), db.manualEntryDao().getAll())

        assertTrue(runCatching { merger.rekey(found.id, northwind) }.isFailure)

        assertEquals(before, Triple(data.instruments.getAll(), db.eventDao().getAll(), db.manualEntryDao().getAll()))
        assertEquals(2, before.second.size)
    }

    @Test
    fun aCatalogThatMapsASenderMovesEveryCardOfThatSender() = run {
        val merges = card("merges", senderKey, "4821", at = t0.plusSeconds(5))
        val moves = card("moves", senderKey, "0042", kind = InstrumentKind.DEBIT_CARD)
        val account = card("account", senderKey, "123456", kind = InstrumentKind.BANK_ACCOUNT)
        val already = card("already", northwind, "4821").copy(productId = "northwind-gold")
        // Same digits, other kind: a different identity, so it is left alone.
        val otherKind = card("other-kind", northwind, "0042", kind = InstrumentKind.CREDIT_CARD)
        val elsewhere = card("elsewhere", IssuerKeys.forSender("NWBANK"), "4821")
        listOf(merges, moves, account, already, otherKind, elsewhere).forEach { data.instruments.insert(it) }
        saveSms(spend("raw-1", merges), spend("raw-2", account))

        val results = merger.rekeyIssuer(senderKey, northwind)

        assertEquals(
            setOf(RekeyResult.Merged(already.id, removed = merges.id), RekeyResult.Rekeyed(moves.id), RekeyResult.Rekeyed(account.id)),
            results.toSet(),
        )
        assertEquals(emptyList<Instrument>(), data.instruments.withIssuer(senderKey))
        assertEquals(setOf(already.id, moves.id, account.id, otherKind.id), data.instruments.withIssuer(northwind).map { it.id }.toSet())
        assertEquals(elsewhere, data.instruments.get(elsewhere.id))
        assertEquals(already.id, data.events.forRawSms(RawSmsId("raw-1")).single().instrumentId)
        assertEquals(account.id, data.events.forRawSms(RawSmsId("raw-2")).single().instrumentId)
        // The next catalog install finds nothing left to do.
        assertEquals(emptyList<RekeyResult>(), merger.rekeyIssuer(senderKey, northwind))
        assertEquals(emptyList<RekeyResult>(), merger.rekeyIssuer(northwind, northwind))
    }

    // ------------------------------------------------------------------ identity index and repository queries

    @Test
    fun theUniqueIndexHoldsWithLocalKeys() = run {
        val typed = "sender:ZZALT"
        data.instruments.insert(card("a", senderKey))
        data.instruments.insert(card("b", typed))
        // Same kind and digits under different keys are different identities; so are two kinds under one key.
        data.instruments.insert(card("c", senderKey, kind = InstrumentKind.DEBIT_CARD))
        assertTrue(runCatching { data.instruments.insert(card("d", senderKey)) }.isFailure)
        assertTrue(runCatching { data.instruments.insert(card("e", typed)) }.isFailure)
        assertTrue(runCatching { db.instrumentDao().update(card("b", senderKey).toEntity()) }.isFailure)
        assertEquals(listOf("a", "b", "c"), data.instruments.getAll().map { it.id.value })
        assertEquals("a", data.instruments.find(senderKey, InstrumentKind.CREDIT_CARD, "4821")?.id?.value)
        assertEquals("b", data.instruments.find(typed, InstrumentKind.CREDIT_CARD, "4821")?.id?.value)
    }

    // ------------------------------------------------------------------ one account, several endings (P42)

    private fun account(id: String, last4: String, issuer: String? = northwind, at: Instant = t0) =
        card(id, issuer, last4, InstrumentKind.BANK_ACCOUNT, at)

    /** A stored message about [on] that prints the account as [printed], and its event. */
    private suspend fun told(raw: String, printed: String, on: Instrument, at: Instant = t0) {
        data.rawSms.insertIfAbsent(
            RawSms(RawSmsId(raw), "AD-ZZTEST-S", "ZZTEST", at, "Rs 10.00 debited from A/c $printed at ACME STORE.", ParseStatus.PARSED, ParsedBy.STRUCTURAL, null, pv, at),
        )
        saveSms(spend(raw, on, at))
    }

    private suspend fun accountOf(raw: String) = data.events.forRawSms(RawSmsId(raw)).single().instrumentId

    @Test
    fun accountsStoredOncePerEndingBecomeOneWithEverythingOnThem() = run {
        val short = account("short", "4082", at = t0).copy(nickname = "Salary", countedSenders = listOf("ZZTEST"))
        val long = account("long", "774082", at = t0.plusSeconds(60)).copy(archived = true, countedSenders = listOf("ZZALT"))
        val card = card("card", northwind, last4 = "4082")
        val debit = card("debit", northwind, last4 = "4082", kind = InstrumentKind.DEBIT_CARD)
        val otherBank = account("other", "4082", issuer = "meridian")
        listOf(short, long, card, debit, otherBank).forEach { data.instruments.insert(it) }
        told("raw-1", "XXXX4082", short)
        told("raw-2", "XX774082", long, t0.plusSeconds(60))
        data.events.saveManual(manual("m-1", long))
        data.derivedCaches.replaceAnchors(listOf(BalanceAnchor(long.id, BalanceKind.AVAILABLE_BALANCE, Paise(70_000), t0.plusSeconds(60), EventId("sms:raw-2:0"))))
        data.reviewQueue.put(ReviewItem(RawSmsId("raw-2"), ReviewReason.INSTRUMENT_UNKNOWN, null, t0, 1, null, null))
        val queue = data.reviewQueue.open()

        assertTrue(merger.settleEndings())

        val one = data.instruments.get(short.id)!!
        assertEquals(short.copy(last4 = "774082", countedSenders = listOf("ZZTEST", "ZZALT")), one)
        assertFalse("one of them was shown", one.archived)
        assertNull(data.instruments.get(long.id))
        assertEquals(mapOf(long.id to short.id), merger.merged.value)
        assertEquals("every event once, all on the one account", listOf(short.id, short.id, short.id), data.events.getAll().map { it.instrumentId })
        assertEquals(short.id, data.events.manualEntries().single().event.instrumentId)
        assertEquals(short.id, data.derivedCaches.anchors().single().instrumentId)
        assertEquals("review items hang on the message, not on the account", queue, data.reviewQueue.open())
        assertEquals("cards and another bank's account stand apart", setOf(short.id, card.id, debit.id, otherBank.id), data.instruments.getAll().map { it.id }.toSet())

        val settled = data.instruments.getAll()
        assertFalse(merger.settleEndings())
        assertEquals(settled, data.instruments.getAll())
    }

    @Test
    fun accountsUnderOneSenderKeyMergeWithoutAnyoneHavingChosenASender() = run {
        listOf(account("a", "082", senderKey), account("b", "4082", senderKey), account("c", "774082", senderKey)).forEach { data.instruments.insert(it) }
        assertTrue(merger.settleEndings())
        val one = data.instruments.getAll().single()
        assertEquals("774082" to emptyList<String>(), one.last4 to one.countedSenders)
    }

    @Test
    fun anEndingThatCouldBeTwoAccountsStaysApart() = run {
        val short = account("short", "4082")
        val one = account("one", "774082")
        val two = account("two", "664082")
        listOf(short, one, two).forEach { data.instruments.insert(it) }
        told("raw-1", "XX4082", short)
        assertFalse(merger.settleEndings())
        assertEquals(setOf("4082", "774082", "664082"), data.instruments.getAll().map { it.last4 }.toSet())
        assertEquals(short.id, accountOf("raw-1"))
    }

    @Test
    fun messagesASecondAccountMakesAmbiguousGetAnAccountOfTheirOwn() = run {
        val one = account("one", "774082").copy(archived = true, countsInSpend = true, nickname = "Salary")
        val two = account("two", "664082", at = t0.plusSeconds(60))
        listOf(one, two).forEach { data.instruments.insert(it) }
        told("raw-short", "XX4082", one, t0.plusSeconds(5))
        told("raw-long", "XX774082", one)
        told("raw-two", "XX664082", two)
        data.events.saveManual(manual("m-1", one))

        assertTrue(merger.separateEndings(northwind))

        val apart = data.instruments.getAll().single { it.last4 == "4082" }
        assertEquals(InstrumentId("acct:northwind:4082"), apart.id)
        assertEquals(RawSmsId("raw-short"), apart.discoveredFrom)
        assertEquals("the user named and hid the other one; it stays hidden", null to true, apart.nickname to apart.archived)
        assertTrue("and so does their choice to count it", apart.countsInSpend)
        assertEquals(listOf(apart.id, one.id, two.id), listOf("raw-short", "raw-long", "raw-two").map { accountOf(it) })
        assertEquals("what the user entered stays", one.id, data.events.getAll().single { it.source == EventSource.Manual }.instrumentId)
        assertFalse(merger.separateEndings(northwind))
        assertFalse(merger.settleEndings())
    }

    @Test
    fun aListedBankTakesOverAnAccountKnownByAnotherLength() = run {
        val found = account("found", "4082", senderKey)
        val listed = account("listed", "774082", at = t0.plusSeconds(1))
        listOf(found, listed).forEach { data.instruments.insert(it) }
        assertEquals(RekeyResult.Merged(found.id, removed = listed.id), merger.rekey(found.id, northwind))
        assertEquals("774082", data.instruments.getAll().single().last4)

        // An ending that could be two of the sender's accounts joins neither, whichever was found first.
        val key = IssuerKeys.forSender("ZZMANY")
        listOf(account("s", "2402", key), account("l1", "772402", key), account("l2", "662402", key)).forEach { data.instruments.insert(it) }
        merger.rekeyIssuer(key, "meridian")
        assertEquals(setOf("2402", "772402", "662402"), data.instruments.withIssuer("meridian").map { it.last4 }.toSet())
    }

    @Test
    fun onlyMessagesCountAsMessagesOfACard() = run {
        val byHand = card("hand", northwind, from = null)
        val local = card("local", senderKey, last4 = "0042")
        listOf(byHand, local).forEach { data.instruments.insert(it) }

        assertEquals(0, data.instruments.smsMessageCount(byHand.id))

        // A manual entry is not a message.
        data.events.saveManual(manual("m-1", byHand))
        assertEquals(0, data.instruments.smsMessageCount(byHand.id))

        saveSms(spend("raw-1", byHand))
        assertEquals(1, data.instruments.smsMessageCount(byHand.id))
        saveSms(spend("raw-2", byHand, t0.plusSeconds(60)), spend("raw-3", local))
        assertEquals(2, data.instruments.smsMessageCount(byHand.id))
        assertEquals(1, data.instruments.smsMessageCount(local.id))
    }

    @Test
    fun updateChangesUserFieldsInPlaceAndRefusesIdentityChanges() = run {
        val found = card("a", senderKey)
        data.instruments.insert(found)
        saveSms(spend("raw-1", found))

        val named = data.instruments.update(found.id) { it.copy(unlisted = true, declinedProductIds = listOf("p-1")) }
        assertEquals(found.copy(unlisted = true, declinedProductIds = listOf("p-1")), named)
        assertEquals(named, data.instruments.get(found.id))
        assertEquals(1, data.events.getAll().size)

        assertNull(data.instruments.update(InstrumentId("gone")) { it })
        assertTrue(runCatching { data.instruments.update(found.id) { it.copy(issuerId = northwind) } }.isFailure)
        assertTrue(runCatching { data.instruments.update(found.id) { it.copy(last4 = "0042") } }.isFailure)
        assertEquals(named, data.instruments.get(found.id))
    }

    @Test
    fun mappingAProductEndsNotListedAndUnmappingDoesNotBringItBack() = run {
        val found = card("a", senderKey).copy(unlisted = true, cardName = "Signature")
        data.instruments.insert(found)
        assertTrue(data.instruments.setProduct(found.id, "northwind-gold"))
        assertEquals(found.copy(productId = "northwind-gold", unlisted = false), data.instruments.get(found.id))
        assertTrue(data.instruments.setProduct(found.id, null))
        assertEquals(found.copy(unlisted = false), data.instruments.get(found.id))
        // Unmapping leaves an answer already given alone.
        val answered = data.instruments.update(found.id) { it.copy(unlisted = true) }
        assertTrue(data.instruments.setProduct(found.id, null))
        assertEquals(answered, data.instruments.get(found.id))
    }

    @Test
    fun anInstrumentTheUserTouchedIsNeverDeletedAsUnused() = run {
        val edits: List<(Instrument) -> Instrument> = listOf(
            { it.copy(cardName = "Signature") },
            { it.copy(network = Network.VISA) },
            { it.copy(unlisted = true) },
            { it.copy(creditLimit = Paise(100)) },
            { it.copy(dueDayOverride = 5) },
            { it.copy(declinedProductIds = listOf("p-1")) },
        )
        edits.forEachIndexed { n, edit ->
            val touched = edit(card("touched-$n", senderKey, last4 = "100$n"))
            data.instruments.insert(touched)
            assertFalse("edit $n", data.instruments.deleteIfUnused(touched.id))
            assertEquals(touched, data.instruments.get(touched.id))
        }
        val untouched = card("untouched", senderKey)
        data.instruments.insert(untouched)
        assertTrue(data.instruments.deleteIfUnused(untouched.id))
    }

    // ------------------------------------------------------------------ the user names another bank (P76)

    @Test
    fun theUsersBankReplacesAListedOneAndTheCardRemembersIt() = run {
        val found = card("a", northwind)
        data.instruments.insert(found)
        assertEquals(RekeyResult.Rekeyed(found.id), merger.rekey(found.id, "corner", remember = true))
        assertEquals(found.copy(issuerId = "corner", movedFrom = listOf(northwind)), data.instruments.get(found.id))
        merger.rekey(found.id, "meridian", remember = true)
        merger.rekey(found.id, "lakeshore", remember = true)
        assertEquals(listOf(northwind, "corner", "meridian"), data.instruments.get(found.id)!!.movedFrom)
        // Back to the first bank: it is the card's own again.
        merger.rekey(found.id, northwind, remember = true)
        assertEquals(northwind to listOf("corner", "meridian", "lakeshore"), data.instruments.get(found.id)!!.let { it.issuerId to it.movedFrom })
    }

    @Test
    fun aCardMovedOntoOneThatIsThereLeavesOneCardThatAnswersToBothBanks() = run {
        val hand = card("hand", "meridian", from = null).copy(productId = "meridian-orbit")
        val found = card("found", northwind)
        data.instruments.insert(hand)
        data.instruments.insert(found)
        saveSms(spend("raw-1", found))
        assertEquals(RekeyResult.Merged(hand.id, removed = found.id), merger.rekey(found.id, "meridian", remember = true))
        val one = data.instruments.getAll().single()
        assertEquals("meridian" to listOf(northwind), one.issuerId to one.movedFrom)
        assertEquals(hand.id, data.events.getAll().single().instrumentId)
    }

    @Test
    fun aCardTheUserCallsTheOtherKindLosesWhatOnlyACreditCardHasAndMergesWithTheCardOfThatKind() = run {
        val credit = card("credit", northwind).copy(creditLimit = Paise(100_000), statementDayOverride = 4, dueDayOverride = 20)
        data.instruments.insert(credit)
        assertEquals(RekeyResult.Rekeyed(credit.id), merger.rekey(credit.id, northwind, cardKind = InstrumentKind.DEBIT_CARD))
        val debit = credit.copy(kind = InstrumentKind.DEBIT_CARD, creditLimit = null, statementDayOverride = null, dueDayOverride = null)
        assertEquals(debit, data.instruments.get(credit.id))
        assertEquals(RekeyResult.Unchanged(credit.id), merger.rekey(credit.id, northwind, cardKind = InstrumentKind.DEBIT_CARD))
        // The same digits as a credit card are another card, until the user says that it is this one.
        data.instruments.insert(card("other", northwind, at = t0.plusSeconds(60)))
        assertEquals(RekeyResult.Merged(credit.id, removed = InstrumentId("other")), merger.rekey(InstrumentId("other"), northwind, cardKind = InstrumentKind.DEBIT_CARD))
    }
}
