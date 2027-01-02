package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

/**
 * The catch-up when the app opens, and reading everything again by new rules (phone-data-model.md 8.1, P93), through the
 * real sms graph and database. A [phone] is one process of the app: another one is the app started again, or updated.
 * Every bank, card and message is invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ReadAgainTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)
    private val inbox = FakeInbox(emptyList())
    private var pack = pack(1)
    private var uploads = 0
    private var asked = 0

    @After
    fun close() = database.close()

    private fun pack(version: Long, templates: List<SmsTemplate> = emptyList(), withdrawn: Set<String> = emptySet(), parts: Map<PackPart, ByteArray> = emptyMap()) =
        TestPacks.pack(version, TestPacks.parts(parts = parts, templates = templates, withdrawn = withdrawn, catalog = TestPacks.catalogOf(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))))

    /** What a sync does with another pack, as far as reading messages goes. */
    private suspend fun install(vararg templates: SmsTemplate, withdrawn: Set<String> = emptySet(), parts: Map<PackPart, ByteArray> = emptyMap()) {
        pack = pack(pack.version + 1, templates.toList(), withdrawn, parts)
        PackStore(data, CurrentPack(pack), CatalogKeys.of(emptyMap(), allowTestKey = false), Clock.systemUTC()).load()
    }

    /** [misses]: what this version's detector takes for no event. */
    private fun phone(version: Int = OLD, llm: OnDeviceLlm? = null, misses: (String) -> Boolean = { false }): SmsModule {
        return SmsModule(
            context = app, data = data, engine = DefaultTemplateEngine(),
            detector = EventDetector { key, text -> if (misses(text)) Detection(false, null, 0f) else pack.wording.detector.detect(key, text) },
            llm = llm, guard = LiteralExtractionGuard(pack.wording.lexicon), scrubber = RuleScrubber(),
            consent = UploadConsent { _, _, _, _ -> asked++; ConsentDecision.ASK_LATER },
            backend = TemplateBackend { uploads++; error("nothing is sent") },
            factory = DefaultEventFactory({ pack.wording }) { CatalogMerchants { pack }.normaliser },
            pack = { pack }, live = ImportLive(intervalMs = 0, now = { 0L }), inbox = inbox, pipelineVersion = version,
        )
    }

    private suspend fun SmsModule.import(shouldStop: () -> Boolean = { false }) = runBackfill(shouldStop, onProgress = {}, onBatch = {})

    private fun at(minutes: Long): Instant = T0.plusSeconds(minutes * 60)
    private fun spend(rupees: Int, card: String = "4321") = "Rs $rupees.00 spent on Tidewater Bank Credit Card XX$card at ACME STORE on 20-12-26."
    private fun row(id: Long, body: String, header: String = BANK) = InboxMessage(id, incoming(body, header, at(id)))
    private suspend fun amounts() = data.events.getAll().filterIsInstance<MoneyEvent>().map { it.amount.value / 100 }.sorted()
    private suspend fun endings() = data.instruments.getAll().map { it.last4 }.sorted()
    private suspend fun raws(): List<RawSms> = data.rawSms.getAll()

    // ------------------------------------------------------------------ the catch-up

    @Test
    fun `opening the app finds the message the receiver missed, once`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)))
        val phone = phone()
        assertFalse("before the first import there is nothing to catch up with", phone.catchUp())
        assertTrue(raws().isEmpty())
        phone.import()

        // One comes through the receiver, one it never got.
        inbox.rows += listOf(row(2, spend(200)), row(3, spend(300)))
        phone.onArrival(listOf(inbox.rows[1].sms))
        assertEquals(listOf(100L, 200L), amounts())
        assertFalse("read by the rules: no batch needed", phone.catchUp())
        assertEquals(listOf(100L, 200L, 300L), amounts())
        assertTrue("setup still shows the import as done", phone.cursor.stats().finished)

        val before = raws() to data.events.getAll()
        val reads = inbox.calls.size
        phone.catchUp()
        phone().catchUp()
        assertEquals(before, raws() to data.events.getAll())
        assertEquals("nothing new: no message is read", reads, inbox.calls.size)
        // The receiver is late with the one the catch-up read.
        phone.onArrival(listOf(inbox.rows[2].sms))
        assertEquals(before, raws() to data.events.getAll())
    }

    @Test
    fun `the receiver and the catch-up at the same moment give one event each`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)))
        val phone = phone()
        phone.import()
        inbox.rows += (2L..21L).map { row(it, spend(100 + it.toInt())) }
        val both = inbox.rows.drop(1).map { async(Dispatchers.IO) { phone.onArrival(listOf(it.sms)) } } +
            List(2) { async(Dispatchers.IO) { phone.catchUp() } }
        both.awaitAll()
        phone.catchUp()
        assertEquals(listOf(100L) + (102L..121L), amounts())
        assertEquals(21, raws().size)
    }

    @Test
    fun `what only the slow stages can read asks for a batch, and an unknown sender's message is stored nowhere`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)))
        val phone = phone()
        phone.import()
        inbox.rows += row(2, "Your parcel is out for delivery today.", "AD-MRDNBK-S")
        assertFalse(phone.catchUp())
        assertEquals(1, raws().size)
        inbox.rows += row(3, FEE)
        assertTrue(phone.catchUp())
        assertEquals(ParseStatus.IN_REVIEW, raws().last().status)
        assertEquals(0, uploads)
    }

    @Test
    fun `a message the inbox has without its sent time is not stored beside the receiver's`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)))
        val phone = phone()
        phone.import()
        phone.onArrival(listOf(row(2, spend(200)).sms))
        // The inbox only knows when they arrived: seconds after the network's stamp. The third the receiver missed.
        inbox.rows += listOf(2L to 200, 3L to 300).map { (id, rupees) -> InboxMessage(id, incoming(spend(rupees), BANK, at(id).plusSeconds(7)), hasSentTime = false) }
        phone.catchUp()
        assertEquals(listOf(100L, 200L, 300L), amounts())
        phone(NEW).import()
        assertEquals("nor when everything is read again", listOf(100L, 200L, 300L), amounts())
        assertEquals(3, raws().size)
    }

    // ------------------------------------------------------------------ new rules

    @Test
    fun `a row that keeps failing does not have everything read again at every start`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, spend(200)))
        phone { "200.00" in it }.import()
        val new = phone(NEW) { if ("200.00" in it) error("cannot be read") else false }
        val run = new.import()
        assertEquals("it waits for another try", false to 1, run.finished to run.failed)
        assertFalse(new.mustReadAgain())
        assertTrue(phone(NEW).import().finished)
        assertEquals(listOf(100L, 200L), amounts())
    }

    @Test
    fun `a card moved to another bank keeps its payments, and a typed rupee value stays on its payment`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, "USD 20.00 spent on Tidewater Bank Credit Card XX4321 at ACME STORE on 20-12-26."))
        phone().import()
        val card = data.instruments.getAll().single()
        data.instrumentMerger.rekey(card.id, "corner", remember = true)
        val abroad = data.events.getAll().filterIsInstance<Spend>().single { it.foreign != null }
        assertTrue(data.events.setRupees(abroad.id, Paise(170_000), T0))

        phone(NEW).import()

        assertEquals("corner" to card.id, data.instruments.getAll().single().let { it.issuerId to it.id })
        assertEquals(setOf(NEW), raws().map { it.parserVersion?.pipeline }.toSet())
        val after = data.events.getAll().filterIsInstance<Spend>()
        assertEquals(setOf(card.id), after.map { it.instrumentId }.toSet())
        assertEquals(Paise(170_000), after.single { it.id == abroad.id }.amount)
        assertEquals(listOf(100L, 1700L), amounts())
    }


    @Test
    fun `a new version reads the inbox again, and a message dropped before becomes an event`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, spend(200)), row(3, "Your parcel is out for delivery today.", "AD-MRDNBK-S"))
        val old = phone { "200.00" in it }
        old.import()
        assertEquals(listOf(100L), amounts())
        assertFalse(old.mustReadAgain())
        old.catchUp()
        assertEquals("the inbox is not read again for nothing", listOf(100L), amounts())

        val new = phone(NEW)
        assertTrue(new.mustReadAgain())
        val ids = data.events.getAll().map { it.id }
        assertTrue(new.import().finished)
        assertEquals(listOf(100L, 200L), amounts())
        assertTrue(data.events.getAll().map { it.id }.containsAll(ids))
        assertEquals("every stored message says who read it", setOf(NEW), raws().map { it.parserVersion?.pipeline }.toSet())
        assertEquals("a stranger's message is still stored nowhere", setOf("TDWTRB"), raws().map { it.senderKey }.toSet())
        assertFalse(new.mustReadAgain())

        val done = raws() to data.events.getAll()
        val reads = inbox.calls.size
        new.import()
        assertEquals("once", done, raws() to data.events.getAll())
        assertEquals("only the look for new rows", reads + 1, inbox.calls.size)
        assertEquals(0, uploads)
        assertEquals(0, asked)
    }

    @Test
    fun `another pack's words are new rules too, and a message its bank words in a new way becomes an event`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, spend(200).replace("spent", "zapped")))
        phone().import()
        assertEquals(listOf(100L), amounts())

        install(parts = mapOf(PackPart.PARSE_RULES to TestPacks.parseRulesPart(mapOf("money_out" to listOf("zapped")))))
        val taught = phone()
        assertTrue(taught.mustReadAgain())
        taught.import()
        assertEquals("the same version of the app", listOf(100L, 200L), amounts())
        assertFalse(taught.mustReadAgain())
        assertEquals(0, uploads)
    }

    @Test
    fun `an account old rules made up is gone after the rebuild, and what the user said about another stays`() = runBlocking {
        // The old template takes the wrong account of the two money left through.
        install(transfer("via A/c XX(?<acct>[0-9]{4})"), unnamed())
        inbox.rows = listOf(
            row(1, "Rs 300000.00 sent from A/c XX8842 via A/c XX5517 on 20-12-26."),
            row(2, spend(100)),
            row(3, spend(75, card = "9999")),
            // Names no account: goes to the bank's only one, which is the wrong one.
            row(4, "Rs 450.00 due: statement sent for your account on 21-12-26."),
        )
        val old = phone()
        old.import()
        assertEquals(listOf("4321", "5517", "9999"), endings())
        val wrong = data.instruments.getAll().single { it.last4 == "5517" }.id
        assertEquals(2, data.events.getAll().count { it.instrumentId == wrong })
        assertEquals(listOf(75L, 100L, 300000L), amounts())
        val card = data.instruments.getAll().single { it.last4 == "9999" }
        data.instruments.update(card.id) { it.copy(nickname = "Travel card") }

        install(transfer("from A/c XX(?<acct>[0-9]{4})").copy(id = "tdw-transfer-v2"), unnamed(), withdrawn = setOf("tdw-transfer-v1"))
        val new = phone()
        assertTrue("another pack's templates are new rules too", new.mustReadAgain())
        new.import()

        assertEquals(listOf("4321", "8842", "9999"), endings())
        assertEquals("Travel card", data.instruments.get(card.id)?.nickname)
        assertEquals(listOf(75L, 100L, 300000L), amounts())
        val right = data.instruments.getAll().single { it.last4 == "8842" }.id
        assertEquals("the one that names no account follows", 2, data.events.getAll().count { it.instrumentId == right })
        assertTrue(data.reviewQueue.open().isEmpty())
        assertTrue(data.derivedCaches.anchors().all { a -> data.instruments.get(a.instrumentId) != null })
        assertEquals(0, uploads)
    }

    @Test
    fun `a message that is no event by the new rules loses its event and its card, and keeps its row`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, spend(200, card = "7777")))
        phone().import()
        assertEquals(listOf("4321", "7777"), endings())

        phone(NEW) { "200.00" in it }.import()
        assertEquals(listOf(100L), amounts())
        assertEquals(listOf("4321"), endings())
        assertEquals("raw messages are never lost", 2, raws().size)
        assertTrue("and nobody is asked about it", data.reviewQueue.open().isEmpty())

        phone(NEW + 1).import()
        assertEquals("the next rules read it again", listOf(100L, 200L), amounts())
        assertEquals(listOf("4321", "7777"), endings())
    }

    @Test
    fun `what the user added, skipped, hid or declined stays as it is`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, spend(200, card = "7777")), row(3, FEE), row(4, spend(400)))
        val old = phone()
        old.import()
        val byHand = card("1111", issuer = "corner").copy(discoveredFrom = null)
        data.instruments.insert(byHand)
        val hidden = data.instruments.getAll().single { it.last4 == "7777" }
        data.instruments.setArchived(hidden.id, true)
        val skipped = raws()[3]
        data.rawSms.update(skipped.copy(status = ParseStatus.DISMISSED))
        data.events.replaceForRawSms(skipped.id, emptyList())
        val fee = data.reviewQueue.open().single().copy(reason = ReviewReason.UPLOAD_DECLINED)
        data.reviewQueue.put(fee)

        phone(NEW).import()

        assertEquals(listOf(100L, 200L), amounts())
        assertEquals(listOf("1111", "4321", "7777"), endings())
        assertTrue(data.instruments.get(hidden.id)!!.archived)
        assertEquals(ParseStatus.DISMISSED, data.rawSms.get(skipped.id)!!.status)
        assertEquals(ReviewReason.UPLOAD_DECLINED, data.reviewQueue.open().single().reason)
        assertEquals(0, asked)
    }

    @Test
    fun `what the phone's model read stays while the rules cannot read it`() = runBlocking {
        inbox.rows = listOf(row(1, spend(100)), row(2, FEE))
        phone().import()
        val fee = raws()[1]
        val spent = data.events.getAll().single() as Spend
        val source = (spent.source as EventSource.Sms).copy(rawSmsId = fee.id)
        data.rawSms.update(fee.copy(status = ParseStatus.PARSED, parsedBy = ParsedBy.ON_DEVICE_LLM))
        data.reviewQueue.remove(fee.id)
        data.events.replaceForRawSms(fee.id, listOf(spent.copy(id = EventId("sms:${fee.id.value}:0"), source = source)))

        val model = object : OnDeviceLlm {
            override suspend fun availability() = LlmAvailability.AVAILABLE
            override suspend fun extract(canonicalText: String, hint: EventType?) = error("not in an import")
        }
        phone(NEW, model).import()
        assertEquals(2, data.events.getAll().size)
        assertEquals(ParsedBy.ON_DEVICE_LLM, data.rawSms.get(fee.id)!!.parsedBy)
        assertTrue(data.reviewQueue.open().isEmpty())
    }

    @Test
    fun `a read that was cut short goes on at the next start, wherever it stopped`() = runBlocking {
        val rows = (1L..12L).map { row(it, spend(100 + it.toInt())) }
        inbox.rows = rows
        phone { "105.00" in it || "111.00" in it }.import()
        assertEquals(10, amounts().size)

        // Killed after 1, 2, 3... questions; a new process each time.
        var starts = 0
        while (phone(NEW).mustReadAgain()) {
            var left = ++starts
            phone(NEW).import(shouldStop = { left-- <= 0 })
            assertTrue("no payment is missing meanwhile", amounts().size >= 10)
            assertTrue("it gets there", starts < 40)
        }
        assertTrue(starts > 2)
        assertEquals((101L..112L).toList(), amounts())
        assertEquals(12, raws().size)
        assertEquals(setOf(NEW), raws().map { it.parserVersion?.pipeline }.toSet())
    }

    private fun transfer(account: String) = spendTemplate("tdw-transfer-v1").copy(
        version = pack.version + 1,
        senders = listOf("TDWTRB"),
        eventType = EventType.SPEND,
        rail = Rail.BANK_TRANSFER,
        fundingSource = FundingSource.BANK_ACCOUNT,
        pattern = "^Rs (?<amt>[0-9.]+) .*sent .*$account.*$",
        fields = mapOf("amount" to FieldSpec("amt"), "account_suffix" to FieldSpec("acct")),
    )

    /** The same bank's words when it names no account. */
    private fun unnamed() = transfer("your account").copy(id = "tdw-statement-v1", eventType = EventType.STATEMENT_GENERATED, rail = null, fields = mapOf("total_due" to FieldSpec("amt")))

    private companion object {
        const val BANK = "AD-TDWTRB-S"
        const val OLD = DefaultParsePipeline.PIPELINE_VERSION
        const val NEW = OLD + 1

        /** A card's own kind of message that no rule reads. */
        const val FEE = "Annual fee of Rs 590 charged to your Credit Card XX4321."
    }
}
