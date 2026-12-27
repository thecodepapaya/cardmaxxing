package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * One account under several endings (phone-data-model.md 8.7, P42), through the real sms graph and database. The bank,
 * its sender and every number are invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AccountEndingsWiringTest {
    private class Phone(val data: DataModule, val sms: SmsModule)

    private val app: Application = RuntimeEnvironment.getApplication()

    private val pack = TestPacks.pack(parts = TestPacks.parts(TestPacks.catalogOf(listOf(Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL)))))

    private fun module(data: DataModule) = SmsModule(
        context = app,
        data = data,
        engine = DefaultTemplateEngine(),
        detector = KeywordEventDetector(TestPacks.wording),
        llm = null,
        guard = LiteralExtractionGuard(TestPacks.wording.lexicon),
        scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = TemplateBackend { TemplateBackendResult.Unavailable(null) },
        factory = DefaultEventFactory({ TestPacks.wording }) { CatalogMerchants { pack }.normaliser },
        pack = { pack },
        live = ImportLive(intervalMs = 0, now = { 0L }),
    )

    private fun onPhone(block: suspend (Phone) -> Unit) {
        val database = TestDatabase.open(app)
        try {
            val data = DataModule(database)
            runBlocking { block(Phone(data, module(data))) }
        } finally {
            database.close()
        }
    }

    /** One payment per printed ending; the amount says which message it was. */
    private suspend fun Phone.arrive(n: Int, printed: String) {
        val body = "Rs ${n + 10}.00 debited from A/c $printed at ACME STORE on 20-12-26."
        val outcome = sms.onArrival(listOf(incoming(body, "AD-TDWTRB-S", T0.plusSeconds(n * 3_600L)))).outcomes.single()
        assertTrue("$body: $outcome", outcome is ParseOutcome.Parsed)
    }

    private suspend fun Phone.accounts(): List<Instrument> = data.instruments.getAll()

    /** Message number to the ending of the account its payment is on. */
    private suspend fun Phone.filed(): Map<Int, String> {
        val endings = accounts().associate { it.id to it.last4 }
        val spends = data.events.getAll().map { it as Spend }
        assertEquals("every payment once", spends.size, spends.map { it.amount }.distinct().size)
        return spends.associate { (it.amount.value / 100 - 10).toInt() to endings.getValue(it.instrumentId) }.toSortedMap()
    }

    private fun <T> permutations(of: List<T>): List<List<T>> =
        if (of.isEmpty()) listOf(emptyList()) else of.flatMap { first -> permutations(of - first).map { listOf(first) + it } }

    @Test
    fun `four digits then six, and six then four, make one account`() {
        for (order in listOf(listOf("XXXX4082", "XX774082"), listOf("XX774082", "XXXX4082"))) onPhone { phone ->
            order.forEachIndexed { n, printed -> phone.arrive(n, printed) }
            val account = phone.accounts().single()
            assertEquals(InstrumentKind.BANK_ACCOUNT to "774082", account.kind to account.last4)
            assertEquals(mapOf(0 to "774082", 1 to "774082"), phone.filed())
        }
    }

    @Test
    fun `a transfer is on the user's account whichever way it is masked, and the other party's never becomes one`() = onPhone { phone ->
        phone.arrive(0, "XX5566")
        phone.arrive(1, "011-223***-566")
        suspend fun outcome(n: Int, body: String) =
            phone.sms.onArrival(listOf(incoming(body, "AD-TDWTRB-S", T0.plusSeconds(n * 3_600L)))).outcomes.single()
        val out = "TDWT: A/c 011-223***-566 is debited with INR 12.00- on 20-12-26 with UTR 600112345678 as NEFT via Online to NWBK A/c ***9087 Test User . Avl Bal is INR 2,400.00 ."
        assertTrue(outcome(2, out) is ParseOutcome.Parsed)
        val reached = "Dear Customer, your NEFT transaction for INR 12.00 has been credited to the NWBK A/c XXXXXX9087 of TEST USER on 20-12-26."
        assertTrue(outcome(3, reached) !is ParseOutcome.Parsed)
        assertEquals("5566", phone.accounts().single().last4)
        assertEquals(mapOf(0 to "5566", 1 to "5566", 2 to "5566"), phone.filed())
    }

    @Test
    fun `which account a message is on does not depend on the order the messages came in`() {
        val messages = listOf(0 to "XX082", 1 to "XX4082", 2 to "XX774082", 3 to "XX664082", 4 to "XX5566")
        val expected = mapOf(0 to "4082", 1 to "4082", 2 to "774082", 3 to "664082", 4 to "5566")
        for (order in permutations(messages)) onPhone { phone ->
            order.forEach { (n, printed) -> phone.arrive(n, printed) }
            assertEquals("$order", expected, phone.filed())
            assertEquals("$order", 4, phone.accounts().size)

            // Read again from the stored messages, with the accounts kept (section 10): the same.
            val stored = phone.data.rawSms.getAll()
            phone.data.events.resetDerived()
            for (raw in stored) phone.data.rawSms.update(raw.copy(status = dev.thecodepapaya.cardmaxxing.core.model.ParseStatus.PENDING, parsedBy = null))
            phone.sms.pipeline.reparse(stored.map { it.id })
            assertEquals("rebuilt, $order", expected, phone.filed())
            assertEquals(4, phone.accounts().size)
        }
    }

    @Test
    fun `an update makes the two accounts an older version stored one, before the next message is read`() = onPhone { phone ->
        phone.arrive(0, "XX774082")
        phone.arrive(1, "XX774082")
        // As version 5 left it: the second message's account under its own ending.
        val long = phone.accounts().single()
        val short = long.copy(id = StoreInstrumentResolver.idFor("tidewater", InstrumentKind.BANK_ACCOUNT, "4082"), last4 = "4082", nickname = "Salary", discoveredFrom = RawSmsId("x"))
        phone.data.instruments.insert(short)
        val second = phone.data.events.getAll().map { it as Spend }.single { it.amount.value == 1_100L }
        phone.data.events.replaceForRawSms((second.source as dev.thecodepapaya.cardmaxxing.core.model.EventSource.Sms).rawSmsId, listOf(second.copy(instrumentId = short.id)))
        assertEquals(mapOf(0 to "774082", 1 to "4082"), phone.filed())

        val updated = Phone(phone.data, module(phone.data))
        updated.sms.settleAccounts()

        val one = updated.accounts().single()
        assertEquals("774082" to "Salary", one.last4 to one.nickname)
        assertEquals(mapOf(0 to "774082", 1 to "774082"), updated.filed())
        updated.arrive(2, "XXXX4082")
        assertEquals(one.id, updated.accounts().single().id)
    }
}
