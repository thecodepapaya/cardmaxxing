package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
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
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Messages of prepaid wallets (phone-data-model.md 8.5, "Wallets"; P95), from the text to what is counted, through the real
 * sms graph and database, on a pack of its own. Every wallet, bank, shop and message is invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WalletMessagesWiringTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)
    private val inbox = FakeInbox(emptyList())
    private var pack = pack(1, WALLETS)
    private var asked = 0
    private var uploads = 0
    private var consent = ConsentDecision.ASK_LATER

    @After
    fun close() = database.close()

    /** The wallet's shop is in the header-class file, as real ones are; TDWTRB is a bank's header that sends for a wallet too. */
    private fun pack(version: Long, wallets: String) = TestPacks.pack(
        version,
        TestPacks.parts(
            TestPacks.catalogOf(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL))),
            shops = listOf("KITSHP"),
            parts = mapOf(PackPart.WALLETS to wallets.toByteArray()),
        ),
    )

    private fun phone(version: Int = DefaultParsePipeline.PIPELINE_VERSION, detector: EventDetector = KeywordEventDetector(TestPacks.wording)) = SmsModule(
        context = app, data = data, engine = DefaultTemplateEngine(), detector = detector,
        llm = null, guard = LiteralExtractionGuard(TestPacks.wording.lexicon), scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> asked++; consent },
        backend = TemplateBackend { uploads++; error("nothing is sent") },
        factory = DefaultEventFactory({ TestPacks.wording }) { CatalogMerchants { pack }.normaliser },
        pack = { pack }, live = ImportLive(intervalMs = 0, now = { 0L }), inbox = inbox, pipelineVersion = version,
    )

    private var rows = 0L
    private fun add(vararg messages: Pair<String, String>) {
        inbox.rows += messages.map { (header, body) -> rows++; InboxMessage(rows, incoming(body, header, T0.plusSeconds(rows * 300L))) }
    }

    private suspend fun SmsModule.import() = runBackfill({ false }, onProgress = {}, onBatch = {})
    private suspend fun import(vararg messages: Pair<String, String>) { add(*messages); phone().import() }
    private suspend fun raws(): List<RawSms> = data.rawSms.getAll()
    private suspend fun events(): List<Event> = data.events.getAll().sortedBy { it.occurredAt }
    private suspend fun wallets(): List<Instrument> = data.instruments.getAll().filter { it.isWallet }

    private suspend fun assertNothingLeft() {
        assertTrue(raws().isEmpty())
        assertTrue(events().isEmpty())
        assertTrue(data.instruments.getAll().isEmpty())
        assertTrue(data.reviewQueue.open().isEmpty())
        assertTrue("never learned", data.learnedSenders.keys().isEmpty())
        assertNothingOffered()
    }

    private fun assertNothingOffered() = assertEquals("neither asked about nor sent", 0 to 0, asked to uploads)

    private suspend fun counted(): List<Event> {
        val raws = raws()
        val listed = data.syncState.listedSenders()
        return CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(data.events.getAll(), data.instruments.getAll()) { id ->
            raws.first { "sms:${it.id.value}:0" == id.value }.let { EventOrigin(it.senderKey, it.senderKey in listed, it.receivedAt) }
        }.kept.sortedBy { it.occurredAt }
    }

    @Test
    fun `each kind of wallet message becomes its event, on one wallet`() = runBlocking {
        import(
            SHOP to "Rs 500 added to your Orchard Money wallet via UPI. Updated balance is Rs 500",
            SHOP to "Payment of Rs 120 using Orchard Money is successful at KITE CAFE. Updated balance is Rs 380.",
            SHOP to "Rs 75 added to Orchard Money. This balance expires on 15 Jan 2027.",
            SHOP to "Refund of Rs 20 has been credited to your Orchard Money.",
            SHOP to "Your Orchard Money balance is Rs 475",
        )
        val all = events()
        val (added, spend, gift, refund, balance) = all
        assertEquals(50000L to false, (added as PaymentReceived).let { it.amount.value to it.promotional })
        assertEquals("KITE CAFE" to 38000L, (spend as Spend).let { it.merchantRaw to it.balanceAfter?.amount?.value })
        assertEquals(LocalDate.of(2027, 1, 15) to true, (gift as PaymentReceived).let { it.expiresOn to it.promotional })
        assertEquals(2000L, (refund as Refund).amount.value)
        assertEquals(47500L, (balance as BalanceUpdate).reading.amount.value)
        val wallet = data.instruments.getAll().single()
        assertEquals(Triple(InstrumentKind.WALLET, "orchard-money", "Orchard Money"), Triple(wallet.kind, wallet.issuerId, wallet.providerName))
        assertTrue(all.all { it.instrumentId == wallet.id })
        assertTrue("kept like any parsed message", raws().size == 5 && raws().all { it.status == ParseStatus.PARSED && it.templateId == null })
        assertTrue("with the parser's version", raws().all { it.parserVersion?.pipeline == DefaultParsePipeline.PIPELINE_VERSION })
        assertTrue(data.learnedSenders.keys().isEmpty())
        assertNothingOffered()
    }

    @Test
    fun `whatever else a wallet's header writes leaves nothing behind`() = runBlocking {
        // Even a user who would send everything is not asked.
        consent = ConsentDecision.ALLOW
        val phone = phone()
        val bodies = listOf(
            "Rs 300 paid for your order using Card XX4321. Thank you for shopping",
            "Rs 300 spent on Credit Card XX4321 at KITE SHOP",
            "Your order of Rs 300 is out for delivery",
            "482910 is your OTP to pay Rs 300 using Orchard Money",
            "Get Rs 100 added to Orchard Money on your next order",
            "Rs 100 will be credited to your Orchard Money",
            "Payment of Rs 100 using Orchard Money has failed",
            "Rs 100 paid using Orchard Money and card XX4321",
            "Rs 1,00 paid using Orchard Money",
            "Rs 100 moved between Orchard Money and Lantern Cash",
        )
        add(*bodies.map { SHOP to it }.toTypedArray())
        phone.import()
        phone.onArrival(bodies.map { incoming(it, SHOP, T0.plusSeconds(90_000)) })
        assertNothingLeft()
        phone.runBacklog(reparse = true, canReadInbox = true, shouldStop = { false })
        assertNothingLeft()
        val logged = ShadowLog.getLogs().mapNotNull { it.msg }
        assertTrue("no text in the log", logged.none { line -> bodies.any { it in line } || "Orchard Money" in line })
    }

    @Test
    fun `what waited in review from before the list named the wallet is deleted, not sent`() = runBlocking {
        val unread = "Rs 1,00 added to Orchard Money from your account"
        for (path in listOf<suspend (SmsModule, RawSms) -> Unit>(
            { phone, raw -> phone.retryWithConsent(raw.id, RuleScrubber().scrub(unread).scrubbedText) },
            { phone, _ -> phone.runBacklog(reparse = false, canReadInbox = false, shouldStop = { false }) },
            { phone, _ -> phone.runBacklog(reparse = true, canReadInbox = false, shouldStop = { false }) },
        )) {
            val raw = RawSms(
                RawSmsId("waiting"), SHOP, "KITSHP", T0, unread, ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null, lastParsedAt = null,
            )
            data.rawSms.insertIfAbsent(raw)
            data.reviewQueue.put(ReviewItem(raw.id, ReviewReason.BACKEND_UNAVAILABLE, EventType.PAYMENT_RECEIVED, T0, attempts = 0, resolvedAt = null, resolution = null))
            consent = ConsentDecision.ALLOW
            path(phone(), raw)
            assertNothingLeft()
        }
    }

    @Test
    fun `a bank's alert that names the wallet as payee stays the bank's debit`() = runBlocking {
        import(
            BANK to "Rs 500.00 paid to Harbour Pay wallet from A/c XX5566 on 20-12-26. Avl bal Rs 900.00",
            BANK to "Rs 510.00 debited from A/c XX5566 on 20-12-26 to HARBOUR PAY. UPI Ref 700000000001",
            BANK to "Dear Customer, your A/c XX5566 is debited by Rs 520.00 on 20-12-26 for Harbour Pay.",
        )
        val account = data.instruments.getAll().single()
        assertEquals(InstrumentKind.BANK_ACCOUNT, account.kind)
        assertEquals(listOf(50000L, 51000L, 52000L), events().map { (it as Spend).amount.value }.sorted())
    }

    @Test
    fun `a promotional header is refused before the wallet is looked for`() = runBlocking {
        import("AD-KITSHP-P" to "Rs 500 paid using Orchard Money")
        assertNothingLeft()
    }

    @Test
    fun `a header that is a bank's and a wallet's sends for both`() = runBlocking {
        import(
            BANK to "Rs 40 paid using Harbour Pay. Updated balance is Rs 60",
            BANK to "Rs 70.00 spent on Tidewater Bank Credit Card XX4321 at ACME STORE on 20-12-26.",
            BANK to "Rs 90.00 debited from A/c XX5566 at HARBOUR PAY on 20-12-26.",
            BANK to "Win Rs 500 in Harbour Pay",
        )
        assertEquals(
            listOf(InstrumentKind.WALLET to 4000L, InstrumentKind.CREDIT_CARD to 7000L, InstrumentKind.BANK_ACCOUNT to 9000L).toSet(),
            events().map { e -> data.instruments.get(e.instrumentId)!!.kind to (e as Spend).amount.value }.toSet(),
        )
        assertEquals(3, raws().size)
        assertNothingOffered()
    }

    @Test
    fun `a hidden wallet's messages are not read, and are when it is shown again`() = runBlocking {
        import(SHOP to "Rs 40 paid using Orchard Money. Updated balance is Rs 60")
        val wallet = wallets().single()
        data.instruments.setArchived(wallet.id, true)

        import(SHOP to "Rs 10 paid using Orchard Money. Updated balance is Rs 50")
        phone().onArrival(listOf(inbox.rows.last().sms))
        assertEquals(1, raws().size)
        assertTrue(wallets().single().archived)

        // Reading everything again keeps the hidden wallet's own history and adds nothing to it.
        pack = pack(2, WALLETS.replace("lantern cash", "lantern coin"))
        assertTrue(phone().mustReadAgain())
        phone().import()
        assertEquals(listOf(4000L), events().map { (it as Spend).amount.value })
        assertTrue(wallets().single().archived)

        data.instruments.setArchived(wallet.id, false)
        phone().import()
        assertEquals(listOf(4000L, 1000L), events().map { (it as Spend).amount.value })
        assertNothingOffered()
    }

    @Test
    fun `a pack that names another wallet has the inbox read again`() = runBlocking {
        pack = pack(1, """{"format":1,"providers":[]}""")
        import(SHOP to "Rs 40 paid using Orchard Money. Updated balance is Rs 60")
        assertNothingLeft()
        assertFalse(phone().mustReadAgain())

        pack = pack(2, WALLETS)
        assertTrue(phone().mustReadAgain())
        phone().import()
        assertEquals(4000L, (events().single() as Spend).amount.value)
        assertFalse(phone().mustReadAgain())
    }

    @Test
    fun `money loaded from a card is spent once, when the wallet pays`() = runBlocking {
        import(
            BANK to "Rs 500.00 spent on Tidewater Bank Credit Card XX4321 at ORCHARD MONEY on 20-12-26.",
            SHOP to "Rs 500 added to your Orchard Money wallet. Updated balance is Rs 500",
            SHOP to "Rs 120 paid at KITE CAFE using Orchard Money. Updated balance is Rs 380",
            SHOP to "Rs 80 paid at KITE CAFE using Orchard Money. Updated balance is Rs 300",
        )
        val kept = counted()
        val (loads, spent) = kept.filterIsInstance<Spend>().partition { it.loadedTo != null }
        assertEquals(wallets().single().id to 50000L, loads.single().let { it.loadedTo to it.amount.value })
        assertEquals(listOf(12000L, 8000L), spent.map { it.amount.value })
        val balance = DefaultBalanceTracker().estimateAll(wallets(), kept, LocalDate.of(2026, 12, 21)).single()
        assertEquals(30000L, balance.amount.value)
    }

    @Test
    fun `money in a wallet no list has is not kept, whoever tells it`() = runBlocking {
        import(
            BANK to "Rs.500.00 deposited in your Digital Coin wallet *****5566@tdwt on date 20/12/2026",
            BANK to "Rs.200.00 withdrawn from your Digital Coin wallet *****5566@tdwt on date 20/12/2026",
        )
        assertNothingLeft()
    }

    @Test
    fun `one that an older version put in review is deleted when everything is read again`() = runBlocking {
        add(BANK to "Rs.500.00 deposited in your Digital Coin wallet *****5566@tdwt on date 20/12/2026")
        phone(version = 1, detector = { _, _ -> Detection(true, EventType.PAYMENT_RECEIVED, 1f) }).import()
        assertEquals(1, data.reviewQueue.open().size)
        val offered = asked

        phone().import()
        assertTrue(raws().isEmpty() && data.reviewQueue.open().isEmpty())
        assertEquals(offered to 0, asked to uploads)
    }

    private companion object {
        const val SHOP = "AD-KITSHP-S"
        const val BANK = "AD-TDWTRB-S"
        const val WALLETS = """{"format":1,"providers":[""" +
            """{"headers":["TDWTRB"],"id":"harbour-pay","name":"Harbour Pay","phrases":["harbour pay"]},""" +
            """{"headers":["KITSHP"],"id":"lantern-cash","name":"Lantern Cash","phrases":["lantern cash"]},""" +
            """{"headers":["KITSHP"],"id":"orchard-money","name":"Orchard Money","phrases":["orchard money"]}]}"""
        val T0: java.time.Instant = java.time.Instant.parse("2026-12-20T06:00:00Z")
    }
}
