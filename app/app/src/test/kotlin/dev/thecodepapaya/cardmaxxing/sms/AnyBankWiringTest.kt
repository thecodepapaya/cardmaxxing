package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Any bank, any card (P34 to P36), through the real sms graph: the database, the parse pipeline with the admission
 * gate and the structural extractor, the resolver, the merger and the stored views. No bank here is in any list
 * until a test installs a catalog. Every name, sender and number is invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AnyBankWiringTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)

    /** On a phone that knows no bank and no card until a test says otherwise. */
    private var pack = TestPacks.pack()
    private val uploads = mutableListOf<TemplateRequest>()
    /** What the wiring was told each time the directory grew: whether only the phone learned the key. */
    private val grew = mutableListOf<Boolean>()
    private val backend = TemplateBackend { request ->
        uploads += request
        TemplateBackendResult.Unavailable(null)
    }
    private val live = ImportLive(intervalMs = 0, now = { 0L })
    private val sms = SmsModule(
        context = app,
        data = data,
        engine = DefaultTemplateEngine(),
        detector = KeywordEventDetector(),
        llm = null,
        guard = LiteralExtractionGuard(),
        scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = backend,
        factory = DefaultEventFactory(CatalogMerchants { pack }.normaliser),
        pack = { pack },
        onDirectoryGrew = { learned -> grew += learned },
        live = live,
    )

    @After
    fun close() {
        database.close()
    }

    private val spend = "Rs 640.50 spent on Tidewater Bank Credit Card XX4321 at BLUE KETTLE CAFE on 20-12-26."
    private val secondSpend = "Rs 1,250.00 spent on Tidewater Bank Credit Card XX4321 at ACME STORE on 21-12-26."
    private val reminder = "Tidewater Bank: payment of Rs 5,000.00 for Credit Card XX4321 is due on 28-12-2026. Min due Rs 250.00."
    private val shopCopy = "Rs 640.50 paid using Credit Card XX4321 at ACME STORE. Thank you for shopping with us."
    private val bank = "AD-TDWTRB-S"
    private val shop = "VM-ACMEST-S"

    /** The next pack: its catalog lists [senders]. */
    private fun lists(senders: List<Sender>, banks: Map<String, List<String>> = emptyMap()) {
        pack = TestPacks.pack(pack.version + 1, TestPacks.parts(TestPacks.catalogOf(senders), banks = banks))
    }

    /** The next pack: its bank-sender list has these (D104). */
    private fun ships(vararg senders: Pair<String, String>) {
        pack = TestPacks.pack(pack.version + 1, TestPacks.parts(banks = senders.groupBy({ it.second }, { it.first })))
    }

    private fun at(minutes: Long): Instant = T0.plusSeconds(minutes * 60)

    private suspend fun arrive(body: String, header: String = bank, at: Instant = T0): ParseOutcome =
        sms.onArrival(listOf(incoming(body, header, at))).outcomes.single()

    /** The bank's two payments: the second confirms the sender, and the first is read with it (8.5). */
    private suspend fun arriveBoth(at: Instant = T0) {
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), arrive(spend, at = at))
        assertTrue(arrive(secondSpend, at = at.plusSeconds(3_600)) is ParseOutcome.Parsed)
    }

    private suspend fun cards(): List<Instrument> = data.instruments.getAll()

    /** The payments the screens and the stored views count, as DerivedViewsRefresher decides it. */
    private suspend fun counted(): List<Event> {
        val senders = data.rawSms.getAll().associate { it.id to it }
        val events = data.events.getAll()
        val listed = data.syncState.listedSenders()
        val source = events.associate { it.id to (it.source as EventSource.Sms).rawSmsId }
        return CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, cards()) { id ->
            senders.getValue(source.getValue(id)).let { EventOrigin(it.senderKey, it.senderKey in listed, it.receivedAt) }
        }.kept
    }

    private suspend fun senderOf(e: Event): String = data.rawSms.getAll().single { it.id == (e.source as EventSource.Sms).rawSmsId }.senderKey

    private fun byHand(issuer: String, product: String? = null) = Instrument(
        id = InstrumentId("hand:$issuer:4321"),
        kind = InstrumentKind.CREDIT_CARD,
        issuerId = issuer,
        last4 = "4321",
        productId = product,
        nickname = "Travel card",
        discoveredAt = T0.minusSeconds(86_400),
        discoveredFrom = null,
        cardSince = null,
        statementDayOverride = 12,
        archived = false,
    )

    @Test
    fun `with no catalog a card from a bank nobody listed appears with its second message, and nothing is sent`() = runBlocking {
        // One message proves nothing about who sent it: it waits, and no card and no sender comes of it.
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), arrive(spend))
        assertEquals(ParseStatus.PENDING, data.rawSms.getAll().single().status)
        assertTrue(cards().isEmpty() && data.learnedSenders.keys().isEmpty() && data.events.getAll().isEmpty())
        // Nor does the same text again.
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), arrive(spend, at = at(1)))
        assertTrue(cards().isEmpty())

        val outcome = arrive(secondSpend, at = at(60))

        assertEquals(ParsedBy.STRUCTURAL, (outcome as ParseOutcome.Parsed).by)
        val card = cards().single()
        assertEquals("sender:TDWTRB", card.issuerId)
        assertEquals(InstrumentKind.CREDIT_CARD to "4321", card.kind to card.last4)
        assertTrue(card.needsAnswer)
        val events = data.events.getAll().map { it as Spend }
        assertEquals("the held message was read with it, and its repeat was not stored", listOf(64050L, 125000L), events.map { it.amount.value }.sorted())
        assertEquals(setOf(card.id), events.map { it.instrumentId }.toSet())
        assertEquals(setOf("TDWTRB"), data.learnedSenders.keys())
        assertEquals("the key is stored normalised, as the screens read it", setOf("TDWTRB"), data.rawSms.getAll().map { it.senderKey }.toSet())
        assertTrue("nothing left the phone", uploads.isEmpty())
    }

    @Test
    fun `a message from an unknown sender that is not a transaction is stored nowhere`() = runBlocking {
        for (body in listOf("Your parcel is out for delivery today.", "Your OTP is 482913. Do not share it.", reminder)) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), arrive(body, "AD-MRDNBK-S"))
        }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), arrive(spend, "+919000000001"))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), arrive(spend, "AD-MRDNBK-P"))
        assertTrue(data.rawSms.getAll().isEmpty())
        assertTrue(data.learnedSenders.keys().isEmpty())
        assertTrue(cards().isEmpty())
        assertTrue(data.reviewQueue.open().isEmpty())
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `once a sender is learned its bills are kept too`() = runBlocking {
        arriveBoth()
        val outcome = arrive(reminder, at = at(65))
        assertFalse(outcome is ParseOutcome.Ignored)
        // Not whatever it sends: every message of a learned sender is tested.
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive("Your parcel is out for delivery today.", at = at(66)))
        assertEquals(3, data.rawSms.getAll().size)
        assertEquals(1, cards().size)
    }

    /** A sender no list names, whose card the user has said the bank of (D114): it goes on finding the card. */
    @Test
    fun `the messages of an unknown sender stay with its card once the user says the bank`() = runBlocking {
        arriveBoth()
        val card = cards().single()
        data.instrumentMerger.rekey(card.id, "corner")
        // Another bank's card with the same digits, so the digits alone do not say which.
        data.instruments.insert(byHand("lakeshore"))
        assertTrue(arrive(spend.replace("ACME STORE", "BLUE KETTLE CAFE"), at = at(200)) is ParseOutcome.Parsed)
        val bill = arrive("Reminder: total due Rs 5,000.00 on your credit card is due on 28-12-2026.", at = at(300))
        assertTrue("$bill", bill is ParseOutcome.Parsed)
        assertEquals(listOf("corner", "lakeshore"), cards().map { it.issuerId!! }.sorted())
        assertEquals(setOf(card.id), data.events.getAll().map { it.instrumentId }.toSet())
        assertEquals(3, counted().count { it is Spend })
    }

    @Test
    fun `a card added by hand first and its messages end as one card`() = runBlocking {
        val mine = byHand("corner")
        data.instruments.insert(mine)

        arrive(spend)
        arrive(secondSpend, at = at(60))

        val card = cards().single()
        assertEquals(mine.id, card.id)
        assertEquals("corner", card.issuerId)
        assertEquals("Travel card", card.nickname)
        assertEquals(setOf(mine.id), data.events.getAll().map { it.instrumentId }.toSet())
        assertEquals(2, data.events.getAll().size)
    }

    @Test
    fun `a catalog that arrives later moves the card to its bank, and the next message finds it there`() = runBlocking {
        arriveBoth()
        val found = cards().single()

        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()

        val moved = cards().single()
        assertEquals("the id never changes", found.id, moved.id)
        assertEquals("tidewater", moved.issuerId)

        arrive("Rs 99.00 spent on Tidewater Bank Credit Card XX4321 at BLUE KETTLE CAFE on 22-12-26.", at = at(120))
        assertEquals(1, cards().size)
        assertEquals(setOf(found.id), data.events.getAll().map { it.instrumentId }.toSet())
        assertEquals(3, data.events.getAll().size)
    }

    @Test
    fun `a catalog that arrives later merges the card from messages into the listed one, and nothing is lost`() = runBlocking {
        arrive(spend)
        arrive(secondSpend, at = at(60))
        val found = cards().single()
        // The same card under its bank, with what the user said about it. (addCard offers the found card back; a
        // restored backup or an older install can still hold both.)
        val listed = byHand("tidewater", product = "tidewater-summit")
        data.instruments.insert(listed)

        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()

        val card = cards().single()
        assertEquals("the one with a product survives", listed.id, card.id)
        assertEquals("tidewater" to "tidewater-summit", card.issuerId to card.productId)
        assertEquals("Travel card" to 12, card.nickname to card.statementDayOverride)
        assertEquals(found.discoveredFrom, card.discoveredFrom)
        val events = data.events.getAll()
        assertEquals(2, events.size)
        assertEquals(setOf(listed.id), events.map { it.instrumentId }.toSet())
        assertEquals(2, data.rawSms.getAll().count { it.status == ParseStatus.PARSED })

        // Later messages, and a second look at the catalog, change nothing more.
        arrive("Rs 99.00 spent on Tidewater Bank Credit Card XX4321 at BLUE KETTLE CAFE on 22-12-26.", at = at(120))
        sms.directoryChanged()
        assertEquals(listOf(card.id), cards().map { it.id })
        assertEquals(3, data.events.getAll().size)
    }

    @Test
    fun `a rebuild from the stored messages gives the same cards and events`() = runBlocking {
        data.instruments.insert(byHand("tidewater"))
        arrive(spend)
        arrive(secondSpend, at = at(60))
        arrive("Rs 300.00 debited from A/c XX8842 towards LAKESHORE POWER on 21-12-26. Avl bal Rs 12,000.00", "JD-LKSHOR-S", at(90))
        arrive("Rs 450.00 debited from A/c XX8842 towards LAKESHORE WATER on 22-12-26. Avl bal Rs 11,550.00", "JD-LKSHOR-S", at(95))
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()
        // The card added by hand is the listed bank's, and its messages found it (8.7).
        assertEquals("tidewater", cards().single { it.last4 == "4321" }.issuerId)
        arrive("Rs 99.00 spent on Tidewater Bank Credit Card XX4321 at BLUE KETTLE CAFE on 22-12-26.", at = at(120))
        val cardsBefore = cards().toSet()
        val eventsBefore = data.events.getAll().toSet()
        assertEquals(2, cardsBefore.size)
        assertEquals(5, eventsBefore.size)

        data.events.resetDerived()
        assertTrue(data.events.getAll().isEmpty())
        for (raw in data.rawSms.getAll()) {
            data.rawSms.update(raw.copy(status = ParseStatus.PENDING, parsedBy = null, templateId = null, parserVersion = null, lastParsedAt = null))
            assertTrue(sms.pipeline.retry(raw.id, ParseMode.BACKFILL) is ParseOutcome.Parsed)
        }

        assertEquals(cardsBefore, cards().toSet())
        assertEquals(eventsBefore.map(::comparable).toSet(), data.events.getAll().map(::comparable).toSet())
    }

    /** An event without the time it was parsed at, which a rebuild is allowed to change. */
    private fun comparable(e: Event): Triple<String, InstrumentId, String> = Triple(e.id.value, e.instrumentId, e.toString().substringAfter("amount="))

    @Test
    fun `a header the header list registers to a shop is never read, so it founds no card and stores nothing`() = runBlocking {
        pack = TestPacks.pack(2, TestPacks.parts(shops = listOf("ACMEST")))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), arrive(shopCopy, shop, at(0)))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), arrive(shopCopy.replace("640.50", "880.00"), shop, at(1)))
        assertTrue(cards().isEmpty())
        assertTrue(data.rawSms.getAll().isEmpty())
        assertTrue(data.learnedSenders.keys().isEmpty())
        assertTrue(uploads.isEmpty())
        // A bank the list does not class is read as before.
        arriveBoth(at(10))
        assertEquals(1, cards().size)
        assertEquals(setOf("TDWTRB"), data.learnedSenders.keys())
    }

    @Test
    fun `a shop that reports payments on the card adds none, whichever is read first`() = runBlocking {
        // The shop is confirmed first, so for a while its word is the only one there is.
        arrive(shopCopy, shop, at(0))
        arrive("Rs 880.00 paid using Credit Card XX4321 at ACME STORE. Thank you for shopping with us.", shop, at(1))
        assertEquals(listOf(64050L, 88000L), counted().map { (it as Spend).amount.value }.sorted())

        arriveBoth(at(2))
        arrive("Rs 99.00 spent on Tidewater Bank Credit Card XX4321 at BLUE KETTLE CAFE on 22-12-26. Avl limit Rs 90,000.00", at = at(120))

        assertEquals("the shop's messages did not invent a second card", 1, cards().size)
        assertEquals(5, data.events.getAll().size)
        assertEquals("the card was found from the shop, and nothing the bank sends changes that by itself", listOf(64050L, 88000L), counted().map { (it as Spend).amount.value }.sorted())
        // Card detail: the user counts the bank and stops counting the shop.
        data.instruments.update(cards().single().id) { it.copy(countedSenders = listOf("TDWTRB")) }
        assertEquals(setOf("TDWTRB"), counted().map { senderOf(it) }.toSet())
        assertEquals(listOf(9900L, 64050L, 125000L), counted().map { (it as Spend).amount.value }.sorted())
    }

    @Test
    fun `once the catalog lists the bank only its reports count`() = runBlocking {
        arrive(shopCopy, shop, at(0))
        arrive("Rs 880.00 paid using Credit Card XX4321 at ACME STORE. Thank you for shopping with us.", shop, at(1))
        arrive("Rs 70.00 paid using Credit Card XX4321 at ACME STORE. Thank you for shopping with us.", shop, at(2))
        arriveBoth(at(3))
        assertEquals("nobody said which is the bank: the one the card was found from", setOf("VM-ACMEST-S"), data.rawSms.getAll().filter { it.senderKey == senderOf(counted().first()) }.map { it.senderHeader }.toSet())

        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()

        assertEquals(setOf("TDWTRB"), counted().map { senderOf(it) }.toSet())
        assertEquals(2, counted().size)
        assertEquals("tidewater", cards().single().issuerId)
    }

    @Test
    fun `messages told from the other side of a payment book nothing, on a new phone and on one with a listed bank`() = runBlocking {
        val others = listOf(
            "Payment of Rs 599.00 received via Credit Card ending 4321 for your mobile bill. Thank you.",
            "Rs 2,400.00 received towards policy XX9911 from your Credit Card XX4321.",
            "Rs 5,000.00 paid towards your Credit Card XX4321 bill. Txn id 600112345.",
            "Rs 1,000.00 credited to your wallet from Credit Card XX4321.",
        )
        suspend fun sendAll(from: Long) = others.forEachIndexed { n, body ->
            assertTrue(body, arrive(body, "VM-OTHRS$n-S", at(from + n)) is ParseOutcome.Ignored)
            assertTrue(arrive(body.replace("Rs ", "Rs 1"), "VM-OTHRS$n-S", at(from + 10 + n)) is ParseOutcome.Ignored)
        }
        sendAll(0)
        assertTrue(cards().isEmpty() && data.rawSms.getAll().isEmpty())

        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()
        arrive(spend, at = at(100))
        sendAll(200)
        assertEquals(1, data.events.getAll().size)
        assertEquals(1, data.rawSms.getAll().size)
    }

    @Test
    fun `a held message waits 45 days for a second one, then it is deleted`() = runBlocking {
        arrive(spend)
        lists(listOf(Sender("NWBANK", "northwind", SenderKind.TRANSACTIONAL)))
        // Waiting too, but its sender is known: that is work left over, not a stranger's message.
        data.rawSms.insertIfAbsent(rawSms("known", ParseStatus.PENDING).copy(senderHeader = "AD-NWBANK-S", senderKey = "NWBANK", receivedAt = T0))
        sms.directoryChanged()
        fun held(at: Instant) = HeldMessages(sms.queries, sms.senders.filter, sms.inFlight, data.rawSms::deleteUnread, java.time.Clock.fixed(at, java.time.ZoneOffset.UTC))

        assertEquals(0, held(T0.plus(HeldMessages.KEPT_FOR)).expire())
        assertEquals(2, data.rawSms.getAll().size)
        assertEquals(1, held(T0.plus(HeldMessages.KEPT_FOR).plusSeconds(1)).expire())
        assertEquals(listOf("known"), data.rawSms.getAll().map { it.id.value })
    }

    @Test
    fun `old held messages are deleted also when the batch before it throws, and what it threw is not swallowed`() = runBlocking {
        arrive(spend)
        var now = T0.plus(HeldMessages.KEPT_FOR).plusSeconds(1)
        val clock = object : java.time.Clock() {
            override fun getZone() = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = now
        }
        val held = HeldMessages(sms.queries, sms.senders.filter, sms.inFlight, data.rawSms::deleteUnread, clock)

        val thrown = runCatching { held.expiringAfter { error("the batch broke") } }.exceptionOrNull()
        assertEquals("the batch broke", thrown?.message)
        assertTrue(data.rawSms.getAll().isEmpty())

        // A batch that was stopped is over at once; the next one deletes.
        now = T0
        arrive(spend)
        now = T0.plus(HeldMessages.KEPT_FOR).plusSeconds(1)
        assertTrue(runCatching { held.expiringAfter { throw kotlinx.coroutines.CancellationException("stopped") } }.isFailure)
        assertEquals(1, data.rawSms.getAll().size)
        assertEquals("done", held.expiringAfter { "done" })
        assertTrue(data.rawSms.getAll().isEmpty())
    }

    @Test
    fun `what a third party wrote and only the phone's model could read is deleted after 45 days too`() = runBlocking {
        data.learnedSenders.learn("ACMEST", T0)
        sms.senders.refresh()
        data.rawSms.insertIfAbsent(rawSms("shop", ParseStatus.PENDING).copy(senderHeader = shop, senderKey = "ACMEST", receivedAt = T0))
        fun held(countsNowhere: Boolean) = HeldMessages(
            sms.queries, sms.senders.filter, sms.inFlight, data.rawSms::deleteUnread,
            java.time.Clock.fixed(T0.plus(HeldMessages.KEPT_FOR).plusSeconds(1), java.time.ZoneOffset.UTC), countsNowhere = { countsNowhere },
        )
        assertEquals("a card's own sender: work left over", 0, held(countsNowhere = false).expire())
        assertEquals(1, held(countsNowhere = true).expire())
        assertTrue(data.rawSms.getAll().isEmpty())
    }

    @Test
    fun `hiding a card refuses the sender it came from, and showing it again takes the sender back`() = runBlocking {
        arriveBoth()
        val card = cards().single()
        data.instruments.setArchived(card.id, true)
        val before = data.rawSms.getAll().map { it.id }.toSet()

        // Another ending, twice: no new card. The hidden one's own ending: nothing new on it either.
        val other = secondSpend.replace("XX4321", "XX8765")
        for ((n, body) in listOf(other, other.replace("ACME STORE", "BLUE KETTLE CAFE"), spend.replace("640.50", "75.00"), reminder).withIndex()) {
            assertEquals(body, ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), arrive(body, at = at(100L + n)))
        }
        assertEquals(listOf(card.id), cards().map { it.id })
        assertEquals(before, data.rawSms.getAll().map { it.id }.toSet())
        assertTrue(data.reviewQueue.open().isEmpty() && uploads.isEmpty())

        data.instruments.setArchived(card.id, false)
        assertTrue(arrive(spend.replace("640.50", "85.00"), at = at(200)) is ParseOutcome.Parsed)
        assertEquals(3, data.events.getAll().size)
    }

    @Test
    fun `a learned sender with nothing readable is not queued, not offered and not kept`() = runBlocking {
        arriveBoth()
        data.learnedSenders.learn("ACMEST", T0)
        sms.senders.refresh()
        val before = data.rawSms.getAll()
        val unreadable = "Late payment fee of Rs 99.00 charged on Credit Card XX4321."
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive(unreadable, shop, at(90)))
        assertEquals(before, data.rawSms.getAll())
        assertTrue(data.reviewQueue.open().isEmpty() && uploads.isEmpty())
    }

    @Test
    fun `the daily batch leaves a held message alone and deletes an old one`() = runBlocking {
        arrive(spend, at = Instant.now().minusSeconds(3_600))
        arrive(spend.replace("4321", "8765"), "AD-MRDNBK-S", Instant.now().minus(java.time.Duration.ofDays(46)))
        val waiting = data.rawSms.getAll().single { it.senderKey == "TDWTRB" }

        val report = sms.runBacklog(reparse = true, canReadInbox = false, shouldStop = { false })

        assertEquals("nothing to try again", 0, report.reparsed + report.retried)
        assertEquals(listOf(waiting), data.rawSms.getAll())
        assertTrue(cards().isEmpty() && uploads.isEmpty())
    }

    @Test
    fun `what cannot be read of a sender that counts on no card is not kept, and nobody is asked about it`() = runBlocking {
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()
        arrive(spend)
        arrive(shopCopy, shop, at(1))
        arrive(shopCopy.replace("640.50", "880.00"), shop, at(2))
        assertEquals("the shop is known now, and counts for nothing", setOf("TDWTRB"), counted().map { senderOf(it) }.toSet())
        val before = data.rawSms.getAll()

        val unreadable = "Late payment fee of Rs 99.00 charged on Credit Card XX4321."
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive(unreadable, shop, at(3)))

        assertEquals(before, data.rawSms.getAll())
        assertTrue(data.reviewQueue.open().isEmpty() && uploads.isEmpty())
        // The same words from the bank are the user's to see.
        assertTrue(arrive(unreadable, at = at(4)) is ParseOutcome.Queued)
        // Nor does a shop's reminder become a bill on the bank's card.
        arrive(reminder.replace("Tidewater Bank: p", "P"), shop, at(5))
        assertTrue(counted().none { it is dev.thecodepapaya.cardmaxxing.core.model.DueReminder })
    }

    @Test
    fun `after an update the new rules read messages the user declined to send, and nothing is sent`() = runBlocking {
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        // What 0.1.0 left: a message its extractor could not read, sent nowhere because the user said "Not now", and
        // one no rule reads even now.
        suspend fun left(id: String, body: String, attempts: Int) {
            data.rawSms.insertIfAbsent(rawSms(id, ParseStatus.IN_REVIEW).copy(senderHeader = bank, senderKey = "TDWTRB", body = body))
            data.reviewQueue.put(reviewItem(id, ReviewReason.UPLOAD_DECLINED, attempts))
        }
        left("old-1", spend, attempts = 7)
        left("old-2", reminder.replace("due", "owed"), attempts = 2)

        sms.runBacklog(reparse = false, canReadInbox = false, shouldStop = { false })

        assertEquals(Paise(64050), (data.events.getAll().single() as Spend).amount)
        assertEquals(1, cards().size)
        val waiting = data.reviewQueue.open().single()
        assertEquals("the user's answer stands", "old-2" to ReviewReason.UPLOAD_DECLINED, waiting.rawSmsId.value to waiting.reason)
        assertTrue(uploads.isEmpty())
        assertEquals(DefaultParsePipeline.PIPELINE_VERSION, data.syncState.reviewOfferedTo())
    }

    @Test
    fun `the first import completes with no catalog, and reads the inbox once more for the senders it learned`() = runBlocking {
        val inbox = FakeInbox(
            listOf(
                InboxMessage(1, incoming("See you at 6?", "+919000000001", at(0))),
                // Before the bank's first transaction: not admitted in the first read, kept in the second.
                InboxMessage(2, incoming(reminder, bank, at(1))),
                InboxMessage(3, incoming("Flat 20% off this weekend only!", "AD-ACMEST-P", at(2))),
                InboxMessage(4, incoming(spend, bank, at(3))),
                InboxMessage(5, incoming(secondSpend, bank, at(4))),
                InboxMessage(6, incoming("Your parcel is out for delivery today.", "AD-MRDNBK-S", at(5))),
                InboxMessage(7, incoming("Rs 300.00 debited from A/c XX8842 towards LAKESHORE POWER on 21-12-26. Avl bal Rs 12,000.00", "JD-LKSHOR-S", at(6))),
            ),
        )
        val cursor = MemoryCursor()
        val backfill = InboxBackfill(inbox, sms.senders.filter, sms.pipeline, cursor, sms.derived, sms.senders::knownKeys, { true }, batchSize = 4, live = live, isLearned = sms.senders::isLearned)
        sms.senders.refresh()
        val seen = mutableListOf<ImportProgress?>()

        val run = backfill.run(onProgress = { seen += it })

        assertTrue(run.finished)
        assertTrue(cursor.saved.finished)
        assertEquals("one message does not make a bank of its sender", setOf("TDWTRB"), cursor.keys)
        assertEquals("the second read starts at the bank's first row", listOf(0L, 4L, 7L, 1L, 5L, 7L), inbox.calls.map { it.first })
        assertEquals(
            listOf("LKSHOR" to ParseStatus.PENDING, "TDWTRB" to ParseStatus.PARSED, "TDWTRB" to ParseStatus.PARSED, "TDWTRB" to ParseStatus.PARSED),
            data.rawSms.getAll().map { it.senderKey to it.status }.sortedBy { it.first },
        )
        assertEquals(7, cursor.saved.read)
        assertEquals(setOf("sender:TDWTRB"), cards().map { it.issuerId }.toSet())
        // The count goes up to the end once and never back to zero.
        val counts = seen.filterNotNull()
        assertEquals(counts.sortedBy { it.done }, counts)
        assertEquals(ImportProgress(7, 7), seen.last())
        assertTrue("no count while the inbox is read again", null in seen)
        assertTrue(uploads.isEmpty())

        backfill.run()
        assertEquals("nothing new: no third read", 7, inbox.calls.size)
    }

    @Test
    fun `learning a sender on arrival asks for the inbox to be read again only when it was read before`() = runBlocking {
        arriveBoth()
        assertEquals("no import yet: it will read everything anyway", emptyList<Boolean>(), grew)

        sms.cursor.setSenderKeys(setOf("TDWTRB"))
        arrive("Rs 300.00 debited from A/c XX8842 towards LAKESHORE POWER on 21-12-26. Avl bal Rs 12,000.00", "JD-LKSHOR-S", at(5))
        assertTrue("held: not learned yet", grew.isEmpty())
        arrive("Rs 450.00 debited from A/c XX8842 towards LAKESHORE WATER on 22-12-26. Avl bal Rs 11,550.00", "JD-LKSHOR-S", at(9))
        assertEquals("only learned: the read can wait for others", listOf(true), grew)
        assertNotNull(cards().singleOrNull { it.issuerId == "sender:LKSHOR" })

        // A listed sender is worth reading for at once.
        lists(listOf(Sender("MRDNBK", "meridian", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()
        assertEquals(listOf(true, false), grew)
        assertNull(cards().singleOrNull { it.issuerId == "sender:MRDNBK" })
    }

    // ------------------------------------------------------------------ the banks' headers the app ships (D104)

    @Test
    fun `a bank on the list the app ships shows up with its first message, under its bank`() = runBlocking {
        ships("TDWTRB" to "tidewater")
        assertTrue(arrive(spend) is ParseOutcome.Parsed)
        assertEquals("tidewater", cards().single().issuerId)
        assertTrue(data.learnedSenders.keys().isEmpty())
        // The catalog names the same bank later: nothing moves and nothing is counted anew.
        val before = cards() to counted()
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
        sms.directoryChanged()
        assertEquals(before, cards() to counted())
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `its codes, offers and failed payments found nothing`() = runBlocking {
        ships("TDWTRB" to "tidewater")
        for (body in listOf(
            "482913 is your OTP for Rs 640.50 at ACME STORE on Tidewater Bank Credit Card XX4321. Do not share it.",
            "Get a loan of Rs 5,00,000 credited to your A/c XX1234 instantly. Apply now.",
            "Your Tidewater Bank Credit Card XX4321 payment of Rs 640.50 at ACME STORE was declined.",
            "Your cheque book is on its way.",
        )) assertEquals(body, ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive(body))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), arrive(spend, "AD-TDWTRB-P"))
        assertTrue(cards().isEmpty() && data.rawSms.getAll().isEmpty() && data.reviewQueue.open().isEmpty() && uploads.isEmpty())
    }

    @Test
    fun `what the bank writes about other things than cards is not kept, and what nothing can read waits only once a card is its`() = runBlocking {
        ships("TDWTRB" to "tidewater")
        // The detector takes each of these for a reminder, a statement or changed terms.
        for (body in listOf(
            "EMI of Rs 12,500 for your home loan a/c XX5678 is due on 05-01-27. Keep funds ready.",
            "Rs 12,500 received towards your loan a/c XX5678 on 05-12-26. Thank you.",
            "Your KYC is due on 31-12-26. Visit the branch with your PAN to update it.",
            "Reminder: update KYC for A/c XX1234 to avoid restrictions.",
            "Premium of Rs 8,400 for policy XX9911 is due on 12-01-27. Pay now.",
            "SIP of Rs 5,000 in folio 12345678 is due on 05-01-27. Keep balance in A/c XX1234.",
            "Your FD XX7788 for Rs 1,00,000 is due for maturity on 12-12-26. Renew in the app.",
            "Locker rent of Rs 2,500 is due on 01-01-27 for locker 114.",
            "Charges for locker rent will be revised w.e.f. 01-01-2027. See website.",
            "Your annual statement is ready. Download it from NetBanking.",
        )) assertEquals(body, ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive(body))
        // A card's own kind of message that no rule reads: nobody is asked about it while the sender counts on no card.
        val fee = "Annual fee of Rs 590 charged to your Credit Card XX4321."
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive(fee))
        assertTrue(cards().isEmpty() && data.rawSms.getAll().isEmpty() && data.reviewQueue.open().isEmpty())
        assertTrue(arrive(spend, at = at(1)) is ParseOutcome.Parsed)
        assertTrue(arrive(fee, at = at(2)) is ParseOutcome.Queued)
        assertEquals(1, data.reviewQueue.open().size)
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `an update keeps what the user said about a card, and one that was cut short is finished by the next`() = runBlocking {
        arriveBoth()
        arrive(shopCopy, shop, at(1))
        arrive(shopCopy.replace("640.50", "75.00"), shop, at(90))
        val card = cards().single()
        data.instruments.update(card.id) { it.copy(nickname = "Travel card", cardName = "Summit", unlisted = true, countedSenders = listOf("TDWTRB")) }
        val said = data.instruments.get(card.id)!!
        val before = counted().toSet()
        ships("TDWTRB" to "tidewater")
        // The process dies after the cards moved and before the inbox was read again: a new one does the step once more.
        rekeyForCatalog(data, emptyList(), pack.bankSenders.issuers, pack.bankSenders.issuers)
        sms.senders.refresh()
        sms.runBacklog(reparse = false, canReadInbox = false, shouldStop = { true })
        sms.runBacklog(reparse = false, canReadInbox = false, shouldStop = { false })
        assertEquals(said.copy(issuerId = "tidewater"), cards().single())
        assertEquals(before, counted().toSet())
        assertFalse(rekeyForCatalog(data, emptyList(), pack.bankSenders.issuers, pack.bankSenders.issuers))
    }

    @Test
    fun `an extra sender the user counted leaves the totals as it does when a catalog lists the bank`() = runBlocking {
        suspend fun totalsAfter(list: suspend () -> Unit): Set<String> {
            list()
            sms.senders.refresh()
            return counted().map { senderOf(it) }.toSet()
        }
        arriveBoth()
        arrive(secondSpend.replace("1,250.00", "75.00"), "AD-TDWXTR-S", at(300))
        arrive(secondSpend.replace("1,250.00", "85.00"), "AD-TDWXTR-S", at(400))
        data.instruments.update(cards().single().id) { it.copy(countedSenders = listOf("TDWTRB", "TDWXTR")) }
        assertEquals(setOf("TDWTRB", "TDWXTR"), counted().map { senderOf(it) }.toSet())
        assertEquals(setOf("TDWTRB"), totalsAfter { ships("TDWTRB" to "tidewater") })
        // The catalog alone, on a phone that never had the list.
        data.syncState.setListedSenders(emptySet())
        assertEquals(setOf("TDWTRB", "TDWXTR"), counted().map { senderOf(it) }.toSet())
        assertEquals(
            setOf("TDWTRB"),
            totalsAfter {
                lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))
            },
        )
        assertEquals("the choice itself is kept", listOf("TDWTRB", "TDWXTR"), cards().single().countedSenders)
    }

    /** D116: only `-P` refuses a message of a bank's header; a known sender's `-G` is read too. */
    @Test
    fun `the service and transactional messages of one header are one sender in the totals`() = runBlocking {
        ships("TDWTRB" to "tidewater")
        for ((n, header) in listOf("AD-TDWTRB-S", "VM-TDWTRB-T", "JD-TDWTRB-G", "TDWTRB").withIndex()) {
            assertTrue(header, arrive(spend.replace("640.50", "7$n.00"), header, at(n * 60L)) is ParseOutcome.Parsed)
        }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), arrive(spend.replace("640.50", "79.00"), "AD-TDWTRB-P", at(300)))
        assertEquals("tidewater", cards().single().issuerId)
        assertEquals(setOf("TDWTRB"), data.rawSms.getAll().map { it.senderKey }.toSet())
        assertEquals(listOf(7000L, 7100L, 7200L, 7300L), counted().map { (it as Spend).amount.value }.sorted())
    }

    /** P89: a header the catalog calls promotional may carry payments too. */
    @Test
    fun `a payment on a header the catalog lists as promotional counts, an offer on it is dropped, and a P message is never read`() = runBlocking {
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL), Sender("TDWOFR", "tidewater", SenderKind.PROMOTIONAL)))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), arrive(spend, "AD-TDWOFR-P"))
        for (offer in listOf(
            "Get a loan of Rs 5,00,000 credited to your A/c XX1234 instantly. Apply now.",
            "Amt due Rs 5,000 on Tidewater Bank Credit Card XX4321? Pay with TidePay and get 10% cashback. Apply now.",
            "Shop for Rs 2,000 with your Tidewater Bank Credit Card XX4321 and win a voucher.",
        )) assertEquals(offer, ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), arrive(offer, "AD-TDWOFR-S"))
        assertTrue(cards().isEmpty() && data.rawSms.getAll().isEmpty() && data.reviewQueue.open().isEmpty() && uploads.isEmpty())

        assertTrue(arrive(spend, "AD-TDWOFR-S", at(10)) is ParseOutcome.Parsed)
        assertTrue(arrive(secondSpend, bank, at(3_000)) is ParseOutcome.Parsed)
        assertEquals("tidewater", cards().single().issuerId)
        assertEquals(setOf("TDWOFR", "TDWTRB"), counted().map { senderOf(it) }.toSet())
        assertTrue(data.learnedSenders.keys().isEmpty())
    }

    @Test
    fun `every sender of the bank counts on its card, and a shop beside them does not`() = runBlocking {
        ships("TDWTRB" to "tidewater", "TDWALT" to "tidewater")
        // The shop is confirmed first, so the card is found from it.
        arrive(shopCopy, shop, at(0))
        arrive(shopCopy.replace("640.50", "75.00"), shop, at(60))
        assertEquals("sender:ACMEST", cards().single().issuerId)
        assertEquals(2, counted().size)
        arrive(secondSpend, bank, at(3_000))
        arrive(spend.replace("640.50", "99.00"), "VM-TDWALT-S", at(6_000))
        assertEquals("tidewater", cards().single().issuerId)
        assertEquals(setOf("TDWTRB", "TDWALT"), counted().map { senderOf(it) }.toSet())
    }

    @Test
    fun `after an update the cards, held messages and passed-over messages of a listed header get their bank`() = runBlocking {
        val lake = "Rs 300.00 debited from A/c XX8842 towards LAKESHORE POWER on 21-12-26. Avl bal Rs 12,000.00"
        val inbox = FakeInbox(
            listOf(
                InboxMessage(1, incoming(spend, bank, at(0))),
                InboxMessage(2, incoming(secondSpend, bank, at(60))),
                InboxMessage(3, incoming(lake, "JD-LKSHOR-S", at(61))),
                InboxMessage(4, incoming(reminder.replace("Tidewater", "Meridian"), "AD-MRDNBK-S", at(62))),
            ),
        )
        val cursor = MemoryCursor()
        fun backfill() = InboxBackfill(inbox, sms.senders.filter, sms.pipeline, cursor, sms.derived, sms.senders::knownKeys, { true }, live = live, isLearned = sms.senders::isLearned)
        // The version before: one bank learned, one message held, a bill of an unknown sender passed over.
        sms.senders.refresh()
        assertTrue(backfill().run().finished)
        val found = cards().single()
        assertEquals("sender:TDWTRB", found.issuerId)
        assertEquals(ParseStatus.PENDING, data.rawSms.getAll().single { it.senderKey == "LKSHOR" }.status)
        assertTrue(data.rawSms.getAll().none { it.senderKey == "MRDNBK" })
        val totals = counted().toSet()
        sms.cursor.setSenderKeys(cursor.keys!!)

        ships("TDWTRB" to "tidewater", "LKSHOR" to "lakeshore", "MRDNBK" to "meridian")
        sms.senders.refresh()

        assertEquals("the inbox is read again, at the next batch and not six hours later", listOf(false), grew)
        val moved = cards().single()
        assertEquals(found.id to "tidewater", moved.id to moved.issuerId)
        assertEquals("the same payments count", totals, counted().toSet())
        sms.runBacklog(reparse = false, canReadInbox = false, shouldStop = { false })
        assertEquals("the held message is read", ParseStatus.PARSED, data.rawSms.getAll().single { it.senderKey == "LKSHOR" }.status)
        assertTrue(backfill().run().finished)
        assertEquals(setOf("tidewater", "lakeshore", "meridian"), cards().map { it.issuerId }.toSet())
        assertEquals(DefaultParsePipeline.PIPELINE_VERSION, data.syncState.reviewOfferedTo())
        val after = Triple(cards(), counted(), data.rawSms.getAll())
        sms.senders.refresh()
        sms.runBacklog(reparse = true, canReadInbox = false, shouldStop = { false })
        assertTrue(backfill().run().finished)
        assertEquals("doing it all again changes nothing", after, Triple(cards(), counted(), data.rawSms.getAll()))
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `a sender refused by hiding its card before the update is still refused after it`() = runBlocking {
        arriveBoth()
        data.instruments.setArchived(cards().single().id, true)
        sms.senders.refresh()
        ships("TDWTRB" to "tidewater")
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), arrive(spend.replace("4321", "8765"), at = at(120)))
        val hidden = cards().single()
        assertEquals("sender:TDWTRB", hidden.issuerId)
        data.instruments.setArchived(hidden.id, false)
        assertTrue(arrive(spend.replace("4321", "8765"), at = at(121)) is ParseOutcome.Parsed)
        assertEquals(setOf("tidewater"), cards().map { it.issuerId }.toSet())
    }

    @Test
    fun `where the catalog gives a header to another bank the card made meanwhile moves to it`() = runBlocking {
        ships("TDWTRB" to "wrong-bank")
        arrive(spend)
        val made = cards().single()
        assertEquals("wrong-bank", made.issuerId)
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)), mapOf("wrong-bank" to listOf("TDWTRB")))
        sms.directoryChanged()
        arrive(secondSpend, at = at(60))
        val card = cards().single()
        assertEquals(made.id to "tidewater", card.id to card.issuerId)
        assertEquals(2, counted().size)
    }

    @Test
    fun `a card the user gave a product stays where it is when the catalog moves its header`() = runBlocking {
        ships("TDWTRB" to "wrong-bank")
        arrive(spend)
        data.instruments.update(cards().single().id) { it.copy(productId = "wrong-card") }
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)), mapOf("wrong-bank" to listOf("TDWTRB")))
        sms.directoryChanged()
        assertEquals("wrong-bank", cards().single().issuerId)
    }

    // ------------------------------------------------------------------ the user names another bank (P76)

    @Test
    fun `a listed bank the user picks wins over the shipped list from then on`() = theUsersBankStands("lakeshore")

    @Test
    fun `a bank only the shipped list has wins over it too`() = theUsersBankStands("corner")

    /** The next message and every later catalog leave the card under [chosen], and the sender's messages count there. */
    private fun theUsersBankStands(chosen: String) = runBlocking {
        ships("TDWTRB" to "tidewater")
        arrive(spend)
        val made = cards().single()
        assertEquals("tidewater", made.issuerId)
        data.instrumentMerger.rekey(made.id, chosen, remember = true)
        suspend fun stands(step: String) {
            assertEquals(step, listOf(made.id to chosen), cards().map { it.id to it.issuerId })
            assertEquals(step, 2, counted().size)
        }
        arrive(secondSpend, at = at(60))
        stands("the next message")
        // The catalog comes to name the sender's bank, the same one and then another.
        for (issuer in listOf("tidewater", "meridian")) {
            lists(listOf(Sender("TDWTRB", issuer, SenderKind.TRANSACTIONAL)), mapOf("tidewater" to listOf("TDWTRB")))
            sms.directoryChanged()
            stands("listed under $issuer")
        }
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `a card moved to a listed bank keeps its messages when the catalog corrects the header`() = runBlocking {
        ships("TDWTRB" to "wrong-bank")
        arrive(spend)
        val made = cards().single()
        data.instrumentMerger.rekey(made.id, "lakeshore", remember = true)
        lists(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)), mapOf("wrong-bank" to listOf("TDWTRB")))
        sms.directoryChanged()
        arrive(secondSpend, at = at(60))
        assertEquals(listOf(made.id to "lakeshore"), cards().map { it.id to it.issuerId })
        assertEquals(2, counted().size)
    }

    @Test
    fun `of two cards of one sender the one that is moved takes its own messages along and no others`() = runBlocking {
        ships("TDWTRB" to "tidewater")
        arrive(spend)
        arrive(spend.replace("4321", "8765"), at = at(30))
        val (moved, stays) = listOf("4321", "8765").map { d -> cards().single { it.last4 == d } }
        data.instrumentMerger.rekey(moved.id, "lakeshore", remember = true)
        arrive(secondSpend, at = at(60))
        arrive(secondSpend.replace("4321", "8765"), at = at(90))
        assertEquals(mapOf(moved.id to "lakeshore", stays.id to "tidewater"), cards().associate { it.id to it.issuerId })
        assertEquals(mapOf(moved.id to 2, stays.id to 2), counted().groupingBy { it.instrumentId }.eachCount())
        // And back: one bank again, with every payment still counted once.
        data.instrumentMerger.rekey(moved.id, "tidewater", remember = false)
        arrive(secondSpend.replace("ACME STORE", "BLUE KETTLE CAFE"), at = at(200))
        assertEquals(mapOf(moved.id to 3, stays.id to 2), counted().groupingBy { it.instrumentId }.eachCount())
        assertTrue(cards().all { it.issuerId == "tidewater" && it.movedFrom.isEmpty() })
    }

    @Test
    fun `a payment both banks report on a moved card is counted once, and different ones all count`() = runBlocking {
        ships("TDWTRB" to "tidewater", "LKSHOR" to "lakeshore")
        arrive(spend)
        val card = cards().single()
        data.instrumentMerger.rekey(card.id, "lakeshore", remember = true)
        arrive(spend.replace("Tidewater", "Lakeshore"), "AD-LKSHOR-S", at(1))
        arrive(secondSpend.replace("Tidewater", "Lakeshore"), "AD-LKSHOR-S", at(60))
        assertEquals(listOf(card.id), cards().map { it.id })
        assertEquals(3, data.events.getAll().size)
        assertEquals(2, counted().size)
    }
}
