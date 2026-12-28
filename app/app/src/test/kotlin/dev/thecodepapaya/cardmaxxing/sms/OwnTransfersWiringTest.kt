package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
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
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Money moved between the user's own cards and accounts (phone-data-model.md 8.2, P94), from the messages' words to what
 * is counted, through the real sms graph and database. Banks, people, endings and references are invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OwnTransfersWiringTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)
    private val inbox = FakeInbox(emptyList())
    private val pack = TestPacks.pack(
        parts = TestPacks.parts(TestPacks.catalogOf(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL), Sender("NWNDBK", "northwind", SenderKind.TRANSACTIONAL)))),
    )

    @After
    fun close() = database.close()

    private fun phone(version: Int = DefaultParsePipeline.PIPELINE_VERSION) = SmsModule(
        context = app, data = data, engine = DefaultTemplateEngine(), detector = KeywordEventDetector(TestPacks.wording),
        llm = null, guard = LiteralExtractionGuard(TestPacks.wording.lexicon), scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = TemplateBackend { error("nothing is sent") },
        factory = DefaultEventFactory({ TestPacks.wording }) { CatalogMerchants { pack }.normaliser },
        pack = { pack }, live = ImportLive(intervalMs = 0, now = { 0L }), inbox = inbox, pipelineVersion = version,
    )

    /** Header to body, five minutes apart. */
    private suspend fun import(vararg messages: Pair<String, String>) {
        inbox.rows = messages.mapIndexed { n, (header, body) -> InboxMessage(n + 1L, incoming(body, header, T0.plusSeconds(n * 300L))) }
        phone().runBackfill({ false }, onProgress = {}, onBatch = {})
    }

    private suspend fun counted(): List<Event> {
        val raws = data.rawSms.getAll().associateBy { it.id }
        val listed = data.syncState.listedSenders()
        val events = data.events.getAll()
        val source = events.associate { it.id to (it.source as EventSource.Sms).rawSmsId }
        return CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, data.instruments.getAll(), data.events.observeSaidSpends().first()) { id ->
            raws.getValue(source.getValue(id)).let { EventOrigin(it.senderKey, it.senderKey in listed, it.receivedAt) }
        }.kept
    }

    private suspend fun ending(e: Event) = data.instruments.get(e.instrumentId)!!.last4
    private suspend fun spent() = counted().filterIsInstance<Spend>().map { ending(it) to it.amount.value / 100 }
    private suspend fun moved() = counted().filterIsInstance<OwnTransfer>().map { Triple(ending(it), it.amount.value / 100, data.instruments.get(it.to)!!.last4) }

    @Test
    fun `a NEFT to someone else stays spent when the bank confirms it reached their account`() = runBlocking {
        val reached: List<(String) -> String> = listOf(
            { "Dear Customer, your NEFT transaction with reference number TDWT60011234$it for INR 4$it.00 has been credited to the NWBK A/c XX9087 of TEST USER on 20-12-26." },
            { "Your NEFT of INR 4$it.00 with UTR TDWT60011234$it has been credited to the A/c XX9087 of TEST USER on 20-12-26." },
            { "Your NEFT transfer of INR 4$it.00, ref TDWT60011234$it, has been credited to the A/c XX9087." },
        )
        // The worst case: the user has an account of the same ending, at that bank and at the other.
        val own = listOf(TIDEWATER, NORTHWIND).map { it to "Rs 11.00 debited from A/c XX9087 at ACME STORE on 20-12-26." }
        import(*(own + reached.flatMapIndexed { n, confirmation ->
            listOf(
                TIDEWATER to "A/c XX5566 is debited with INR 4$n.00 on 20-12-26 with UTR TDWT60011234$n as NEFT to NWBK A/c XX9087 TEST USER.",
                TIDEWATER to confirmation("$n"),
            )
        }).toTypedArray())

        assertEquals(3, data.instruments.getAll().size)
        assertEquals(
            listOf("TDWT600112340", "TDWT600112341", "TDWT600112342"),
            data.events.getAll().filterIsInstance<Spend>().mapNotNull { it.reference }.sorted(),
        )
        assertTrue("no confirmation is money received", data.events.getAll().none { it is PaymentReceived })
        assertEquals(emptyList<Any>(), moved())
        assertEquals(listOf("5566" to 40L, "5566" to 41L, "5566" to 42L, "9087" to 11L, "9087" to 11L), spent().sortedWith(compareBy({ it.first }, { it.second })))
    }

    @Test
    fun `a transfer to one's other account and a card bill are the same after everything is read again`() = runBlocking {
        import(
            TIDEWATER to "A/c XX5566 is debited with INR 40.00 on 20-12-26 with UTR TDWT600112345 as NEFT to NWND A/c XX1234.",
            NORTHWIND to "Your A/c XX1234 is credited with INR 40.00 on 20-12-26 by NEFT with UTR TDWT600112345.",
            TIDEWATER to "Rs 70.00 debited from A/c XX5566 on 20-12-26 by UPI/700000000001/TEST BILLS.",
            NORTHWIND to "Payment of Rs 70.00 received on your Credit Card XX4321 on 20-12-26.",
            TIDEWATER to "Rs 25.00 debited from A/c XX5566 at ACME STORE on 20-12-26.",
        )
        val expected = setOf(Triple("5566", 40L, "1234"), Triple("5566", 70L, "4321"))
        assertEquals(expected, moved().toSet())
        assertEquals(listOf("5566" to 25L), spent())
        val before = counted()
        assertTrue("the ledger holds the debits as they were told", data.events.getAll().none { it is OwnTransfer })

        val newer = phone(DefaultParsePipeline.PIPELINE_VERSION + 1)
        assertTrue(newer.mustReadAgain())
        assertTrue(newer.runBackfill({ false }, onProgress = {}, onBatch = {}).finished)

        assertTrue(data.events.getAll().none { it is OwnTransfer })
        assertEquals(expected, moved().toSet())
        assertEquals(before.map { it.id }, counted().map { it.id })
        assertEquals(listOf("5566" to 25L), spent())
    }

    @Test
    fun `money a shop gives back, or promises, is never what the account paid`() = runBlocking {
        import(
            TIDEWATER to "Rs 40.00 debited from A/c XX5566 on 20-12-26 by UPI/700000000001/TEST USER.",
            NORTHWIND to "Refund of Rs 40.00 from ACME STORE is credited back to your Credit Card XX4321 on 20-12-26.",
            NORTHWIND to "Refund of Rs 40.00 from ACME STORE will be credited to your Credit Card XX4321 in 5 days.",
        )
        assertEquals(emptyList<Any>(), moved())
        assertEquals(listOf("5566" to 40L), spent())
        assertEquals(1, data.events.getAll().filterIsInstance<Refund>().size)
        assertEquals(2, data.events.getAll().filterIsInstance<MoneyEvent>().size)
    }

    @Test
    fun `a debit delivered twice and then confirmed is one payment, also after everything is read again`() = runBlocking {
        val debit = "A/c XX5566 is debited with INR 40.00 on 20-12-26 with UTR TDWT600112345 as NEFT to NWND A/c XX9087 TEST USER."
        inbox.rows = listOf(
            Triple(TIDEWATER, debit, 0L),
            Triple("JD-TDWTRB-S", debit, 3L),
            Triple(TIDEWATER, "Your NEFT transaction of INR 40.00 from A/c XX5566 with UTR TDWT600112345 has been credited to the A/c XX9087 of TEST USER on 20-12-26.", 900L),
            // The same amount again, later: a payment of its own.
            Triple(TIDEWATER, debit.replace("112345", "112399"), 1200L),
        ).mapIndexed { n, (header, body, at) -> InboxMessage(n + 1L, incoming(body, header, T0.plusSeconds(at))) }
        phone().runBackfill({ false }, onProgress = {}, onBatch = {})
        assertEquals("every message is kept", 4, data.events.getAll().filterIsInstance<Spend>().size)
        assertEquals(listOf("5566" to 40L, "5566" to 40L), spent())
        val before = counted().map { it.id }

        phone().catchUp()
        phone(DefaultParsePipeline.PIPELINE_VERSION + 1).runBackfill({ false }, onProgress = {}, onBatch = {})
        assertEquals(before, counted().map { it.id })
    }

    private companion object {
        const val TIDEWATER = "AD-TDWTRB-S"
        const val NORTHWIND = "AD-NWNDBK-S"
    }

    @Test
    fun `a payment the user said was a spend stays one after everything is read again`() = runBlocking {
        import(
            TIDEWATER to "Rs 70.00 debited from A/c XX5566 on 20-12-26 by UPI/700000000001/TEST USER.",
            NORTHWIND to "Payment of Rs 70.00 received on your Credit Card XX4321 on 20-12-26.",
        )
        val transfer = counted().filterIsInstance<OwnTransfer>().single()
        assertTrue(data.events.setSaidSpend(transfer.id, true, T0))
        assertEquals(emptyList<Any>(), moved())
        assertEquals(listOf("5566" to 70L), spent())

        assertTrue(phone(DefaultParsePipeline.PIPELINE_VERSION + 1).runBackfill({ false }, onProgress = {}, onBatch = {}).finished)
        assertEquals(transfer.to, counted().filterIsInstance<Spend>().single().saidNotTo)

        assertTrue(data.events.setSaidSpend(transfer.id, false, T0))
        assertEquals(listOf(Triple("5566", 70L, "4321")), moved())
        assertEquals(emptyList<Any>(), spent())
    }
}
