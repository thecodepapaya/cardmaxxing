package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Cards and accounts of other countries (phone-data-model.md 8.7, P104), from the messages to the stored card, through the real sms
 * graph and database. The pack lists no bank of the messages; banks and endings are invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AbroadWiringTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)
    private val inbox = FakeInbox(emptyList())
    private val pack = TestPacks.pack(parts = TestPacks.parts(TestPacks.catalogOf(emptyList())))
    private val announced = RecordingNotifier()
    private val phone = SmsModule(
        context = app, data = data, engine = DefaultTemplateEngine(), detector = KeywordEventDetector(TestPacks.wording),
        llm = null, guard = LiteralExtractionGuard(TestPacks.wording.lexicon), scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = TemplateBackend { error("nothing is sent") },
        factory = DefaultEventFactory({ TestPacks.wording }) { CatalogMerchants { pack }.normaliser },
        pack = { pack }, live = ImportLive(intervalMs = 0, now = { 0L }), inbox = inbox, notifier = announced,
    )

    @After
    fun close() = database.close()

    private fun import() = runBlocking {
        val messages = listOf(
            "CORALISAE" to "Coralis: AED 50.00 debited from A/c XX3001 at ACME STORE on 20-12-26. Avl Bal AED 1,290.50",
            "CORALISAE" to "Coralis: AED 50.00 debited from A/c XX3001 at ACME STORE on 21-12-26. Avl Bal AED 1,240.50",
            "TDWTRB" to "Rs 25.00 debited from A/c XX5566 at ACME STORE on 20-12-26. Avl Bal Rs 900.00",
            "TDWTRB" to "Rs 35.00 debited from A/c XX5566 at ACME STORE on 21-12-26. Avl Bal Rs 865.00",
        )
        inbox.rows = messages.mapIndexed { n, (header, body) -> InboxMessage(n + 1L, incoming(body, header, T0.plusSeconds(n * 3600L))) }
        phone.runBackfill({ false }, onProgress = {}, onBatch = {})
        data.instruments.getAll().associateBy { it.last4 }
    }

    @Test
    fun `an unknown sender's account in dirhams is another country's, one in rupees is not`() {
        val found = import()
        assertEquals(setOf("3001", "5566"), found.keys)
        val away = found.getValue("3001").away!!
        assertEquals("AED" to "Coralis AE", away.currency to away.name)
        assertEquals(BalanceKind.AVAILABLE_BALANCE to 124_050L, away.balance!!.kind to away.balance!!.hundredths)
        assertFalse(found.getValue("5566").isAbroad)
    }

    @Test
    fun `a new card is announced once its country is known, and only when it is not another one's`() = runBlocking<Unit> {
        fun spend(header: String, money: String, last4: String, day: Int) =
            incoming("$money 50.00 spent on your Credit Card ending $last4 at ACME STORE on $day-12-26. Available limit $money 1,290.50", header, T0.plusSeconds(day * 3600L))
        phone.onArrival(listOf(spend("CORALISAE", "AED", "3001", 20), spend("CORALISAE", "AED", "3001", 21)))
        phone.onArrival(listOf(spend("TDWTRB", "Rs", "5566", 20)))
        phone.onArrival(listOf(spend("TDWTRB", "Rs", "5566", 21)))
        phone.onArrival(listOf(spend("TDWTRB", "Rs", "5566", 22)))
        assertEquals(mapOf("3001" to true, "5566" to false), data.instruments.getAll().associate { it.last4 to it.isAbroad })
        assertEquals(listOf("5566"), announced.seen.map { it.last4 })
    }

    @Test
    fun `it is worked out again each time, and the user's choice stays`() = runBlocking<Unit> {
        val before = import()
        val id = before.getValue("3001").id
        data.instruments.update(id) { it.copy(abroad = null, countsInSpend = true) }
        data.instruments.update(before.getValue("5566").id) { it.copy(abroad = before.getValue("3001").abroad) }
        phone.derived.refresh()
        val after = data.instruments.getAll().associateBy { it.last4 }
        assertEquals(before.getValue("3001").copy(countsInSpend = true), after.getValue("3001"))
        assertEquals(before.getValue("5566"), after.getValue("5566"))

        // A card the user has said something about is not thrown away with its messages.
        data.events.getAll().forEach { e -> data.events.replaceForRawSms((e.source as dev.thecodepapaya.cardmaxxing.core.model.EventSource.Sms).rawSmsId, emptyList()) }
        data.instruments.deleteIfUnused(id)
        data.instruments.deleteIfUnused(before.getValue("5566").id)
        assertEquals(listOf(id), data.instruments.getAll().map { it.id })
    }

    @Test
    fun `naming its bank ends it, and two that become one keep the choice`() = runBlocking<Unit> {
        val account = import().getValue("3001")
        data.instruments.insert(account.copy(id = InstrumentId("other"), issuerId = "sender:CORALIS2", abroad = null, countsInSpend = true))
        assertTrue(data.instrumentMerger.rekey(InstrumentId("other"), "sender:CORALISAE") is RekeyResult.Merged)
        val one = data.instruments.getAll().single { it.last4 == "3001" }
        assertTrue(one.countsInSpend)
        data.instrumentMerger.rekey(one.id, "tidewater")
        assertFalse(data.instruments.get(one.id)!!.isAbroad)
        phone.derived.refresh()
        assertNull(data.instruments.get(one.id)!!.abroad)
    }
}
