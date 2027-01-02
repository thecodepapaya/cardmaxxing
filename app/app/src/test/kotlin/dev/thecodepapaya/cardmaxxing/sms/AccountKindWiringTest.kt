package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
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
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What kind an account is (phone-data-model.md 8.7, P101), from the messages' words to the stored account, through the real
 * sms graph and database. Banks and endings are invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AccountKindWiringTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)
    private val inbox = FakeInbox(emptyList())
    private val parts = TestPacks.parts(
        TestPacks.catalogOf(
            listOf(
                Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL), Sender("TDWTRS", "tidewater", SenderKind.TRANSACTIONAL),
                Sender("NWNDBK", "northwind", SenderKind.TRANSACTIONAL),
            ),
        ),
    )
    private var pack = TestPacks.pack(parts = parts)
    private val phone = SmsModule(
        context = app, data = data, engine = DefaultTemplateEngine(), detector = KeywordEventDetector(TestPacks.wording),
        llm = null, guard = LiteralExtractionGuard(TestPacks.wording.lexicon), scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = TemplateBackend { error("nothing is sent") },
        factory = DefaultEventFactory({ TestPacks.wording }) { CatalogMerchants { pack }.normaliser },
        pack = { pack }, live = ImportLive(intervalMs = 0, now = { 0L }), inbox = inbox,
    )

    @After
    fun close() = database.close()

    private suspend fun import(vararg messages: Pair<String, String>) {
        inbox.rows = messages.mapIndexed { n, (header, body) -> InboxMessage(n + 1L, incoming(body, header, T0.plusSeconds(n * 300L))) }
        phone.runBackfill({ false }, onProgress = {}, onBatch = {})
    }

    private suspend fun kinds() = data.instruments.getAll().associate { "${it.issuerId} ${it.last4}" to it.accountKind }

    private val savings = TIDEWATER to "Rs 25.00 debited from A/c XX5566 at ACME STORE on 20-12-26."
    private val plain = TIDEWATER to "Your A/c XX1234 is credited with INR 40.00 on 20-12-26 by NEFT with UTR TDWT600112345."
    private val named = TIDEWATER to "Your PPF A/c XX1234 is credited with INR 60.00 on 21-12-26."

    @Test
    fun `an account gets the kind its bank calls it, also from a message the rules do not read`() = runBlocking {
        import(savings, plain)
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to null), kinds())
        val before = data.events.getAll()
        phone.onArrival(listOf(incoming(named.second, TIDEWATER, T0.plusSeconds(9000))))
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to AccountKind.PPF), kinds())
        assertEquals("no money is read from it", before, data.events.getAll())
    }

    @Test
    fun `another bank's word about the account does not count`() = runBlocking {
        import(savings, plain, NORTHWIND to "Rs 11.00 debited from A/c XX7788 at ACME STORE on 20-12-26.", NORTHWIND to named.second)
        assertEquals(null, kinds().getValue("tidewater 1234"))
    }

    @Test
    fun `the kind is worked out again each time, and two kinds are none`() = runBlocking {
        import(savings, plain, named)
        val account = data.instruments.getAll().single { it.last4 == "5566" }
        data.instruments.update(account.id) { it.copy(accountKind = AccountKind.FIXED_DEPOSIT) }
        phone.derived.refresh()
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to AccountKind.PPF), kinds())

        phone.onArrival(listOf(incoming("Your FD A/c XX1234 is credited with INR 70.00 on 22-12-26.", TIDEWATER, T0.plusSeconds(9000))))
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to null), kinds())
    }

    // ---- the kind in a message of its own, with no ending

    private val deposit = "Hello, Rs 60.00 has been received in your PPF A/c."

    private fun credit(ending: String, amount: String = "60.00") = "Your A/c XX$ending is credited with INR $amount on 20-12-26 by NEFT."

    /** Seconds after [T0], header and text. */
    private suspend fun importAt(vararg messages: Triple<Long, String, String>) {
        inbox.rows = messages.mapIndexed { n, (at, header, body) -> InboxMessage(n + 1L, incoming(body, header, T0.plusSeconds(at))) }
        phone.runBackfill({ false }, onProgress = {}, onBatch = {})
    }

    @Test
    fun `a deposit told without an ending labels the one account credited with it then`() = runBlocking {
        importAt(Triple(0, TIDEWATER, savings.second), Triple(1000, TIDEWATER_2, deposit), Triple(1090, TIDEWATER, credit("1234")))
        assertEquals("from the bank's other header, before the credit", mapOf("tidewater 5566" to null, "tidewater 1234" to AccountKind.PPF), kinds())
        assertEquals("it gives no event", 2, data.events.getAll().size)
    }

    @Test
    fun `the deposit may come after the credit, up to five minutes`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(300, TIDEWATER, deposit))
        assertEquals(mapOf("tidewater 1234" to AccountKind.PPF), kinds())
    }

    @Test
    fun `outside the window there is no label`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(301, TIDEWATER, deposit))
        assertEquals(mapOf("tidewater 1234" to null), kinds())
    }

    @Test
    fun `another amount gives no label`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234", "60.01")), Triple(60, TIDEWATER, deposit))
        assertEquals(mapOf("tidewater 1234" to null), kinds())
    }

    @Test
    fun `two accounts with that amount then give no label`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(60, TIDEWATER, deposit), Triple(120, TIDEWATER, credit("7788")))
        assertEquals(mapOf("tidewater 1234" to null, "tidewater 7788" to null), kinds())
    }

    @Test
    fun `an account the amount left is a candidate too, and alone it is never labelled`() = runBlocking {
        val debit = "Rs 60.00 debited from A/c XX5566 on 20-12-26 by NEFT."
        importAt(Triple(0, TIDEWATER, debit), Triple(60, TIDEWATER, deposit))
        assertEquals(mapOf("tidewater 5566" to null), kinds())
        phone.onArrival(listOf(incoming(credit("1234"), TIDEWATER, T0.plusSeconds(120))))
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to null), kinds())
    }

    @Test
    fun `the savings account a matured deposit was paid to is not called a deposit`() = runBlocking {
        importAt(
            Triple(0, TIDEWATER, credit("5566")), Triple(60, TIDEWATER, "Maturity proceeds of your FD A/c, Rs 60.00, credited."),
            Triple(70, TIDEWATER_2, "Rs 60.00 received from your PPF A/c."), Triple(80, TIDEWATER, "Rs 60.00 of your FD A/c credited to your savings account."),
        )
        assertEquals(mapOf("tidewater 5566" to null), kinds())
    }

    @Test
    fun `money that came and went on the same account then gives no label`() = runBlocking {
        importAt(
            Triple(0, TIDEWATER, credit("5566")), Triple(60, TIDEWATER, "Rs 60.00 debited from A/c XX5566 on 20-12-26 by NEFT."), Triple(90, TIDEWATER, deposit),
        )
        assertEquals(mapOf("tidewater 5566" to null), kinds())
    }

    @Test
    fun `the same kinds come out when everything is read again from nothing`() = runBlocking {
        val inbox = arrayOf(Triple(0L, TIDEWATER, savings.second), Triple(1000L, TIDEWATER_2, deposit), Triple(1090L, TIDEWATER, credit("1234")))
        importAt(*inbox)
        val before = kinds()
        assertEquals(AccountKind.PPF, before.getValue("tidewater 1234"))
        data.instruments.getAll().forEach { i -> data.instruments.update(i.id) { it.copy(accountKind = null) } }
        pack = TestPacks.pack(parts = parts + (PackPart.PARSE_RULES to TestPacks.parseRulesPart(mapOf("money_out" to listOf("zapped")))))
        assertEquals("other words: every message is read again", true, phone.mustReadAgain())
        phone.runBackfill({ false }, onProgress = {}, onBatch = {})
        assertEquals(before, kinds())
    }

    @Test
    fun `an ending printed shorter or longer is the same account, and hiding it keeps its kind`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("771234")), Triple(9000, TIDEWATER, named.second))
        assertEquals(mapOf("tidewater 771234" to AccountKind.PPF), kinds())
        data.instruments.setArchived(data.instruments.getAll().single().id, true)
        phone.derived.refresh()
        assertEquals(mapOf("tidewater 771234" to AccountKind.PPF), kinds())
    }

    @Test
    fun `the label goes with the message it came from`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(60, TIDEWATER, deposit))
        val told = data.rawSms.getAll().single { it.body == deposit }
        data.rawSms.deleteUnread(told.id)
        phone.derived.refresh()
        assertEquals(mapOf("tidewater 1234" to null), kinds())
    }

    @Test
    fun `another bank's deposit message gives no label`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(60, NORTHWIND, deposit))
        assertEquals(mapOf("tidewater 1234" to null), kinds())
    }

    @Test
    fun `the same amount at another bank does not stand in the way`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(60, TIDEWATER, deposit), Triple(120, NORTHWIND, credit("7788")))
        assertEquals(mapOf("tidewater 1234" to AccountKind.PPF, "northwind 7788" to null), kinds())
    }

    @Test
    fun `a kind at the ending and another from a deposit are none, the same kind twice is one`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(60, TIDEWATER, deposit), Triple(9000, TIDEWATER, named.second))
        assertEquals(mapOf("tidewater 1234" to AccountKind.PPF), kinds())
        phone.onArrival(listOf(incoming("Your FD A/c XX1234 is credited with INR 70.00 on 22-12-26.", TIDEWATER, T0.plusSeconds(19000))))
        assertEquals(mapOf("tidewater 1234" to null), kinds())
    }

    @Test
    fun `two deposits of different kinds are none`() = runBlocking {
        importAt(Triple(0, TIDEWATER, credit("1234")), Triple(60, TIDEWATER, deposit), Triple(90, TIDEWATER, "Rs 60.00 credited to your FD A/c."))
        assertEquals(mapOf("tidewater 1234" to null), kinds())
    }

    @Test
    fun `the worst words a pack can have for a kind give a wrong label and nothing else`() = runBlocking {
        importAt(Triple(0, TIDEWATER, savings.second), Triple(1000, TIDEWATER, credit("1234")), Triple(1060, TIDEWATER, "Hello, Rs 60.00 has been received in your salaried A/c."))
        suspend fun ledger() = Triple(data.events.getAll().toSet(), data.instruments.getAll().map { it.copy(accountKind = null) }.toSet(), data.rawSms.getAll().toSet())
        val before = ledger()
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to null), kinds())
        pack = TestPacks.pack(parts = parts + (PackPart.PARSE_RULES to TestPacks.parseRulesPart(mapOf("ppf_accounts" to listOf("salaried", "received", "credited", "debited")))))
        phone.derived.refresh()
        assertEquals(mapOf("tidewater 5566" to null, "tidewater 1234" to AccountKind.PPF), kinds())
        assertEquals(before, ledger())
    }

    private companion object {
        const val TIDEWATER_2 = "AD-TDWTRS-S"
        const val TIDEWATER = "AD-TDWTRB-S"
        const val NORTHWIND = "AD-NWNDBK-S"
    }
}
