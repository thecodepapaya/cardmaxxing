package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Which messages may make an account, and what becomes of the others (phone-data-model.md 8.7, "Founding an account", P103), through
 * the real sms graph and database. Every bank and message is invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FoundingWiringTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val database = TestDatabase.open(app)
    private val data = DataModule(database)
    private val inbox = FakeInbox(emptyList())
    private val senders = listOf(
        Sender("TDWTRB", "tidewater", SenderKind.TRANSACTIONAL), Sender("NWBKIN", "northwind", SenderKind.TRANSACTIONAL),
    )
    private var pack = TestPacks.pack(parts = TestPacks.parts(TestPacks.catalogOf(senders)))
    private var model: LlmExtraction? = null

    @After
    fun close() = database.close()

    private fun phone(version: Int = dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline.PIPELINE_VERSION, on: DataModule = data) = SmsModule(
        context = app, data = on, engine = DefaultTemplateEngine(), detector = pack.wording.detector,
        llm = object : OnDeviceLlm {
            override suspend fun availability() = if (model == null) LlmAvailability.UNAVAILABLE else LlmAvailability.AVAILABLE
            override suspend fun extract(canonicalText: String, hint: EventType?) = model
        },
        guard = LiteralExtractionGuard(pack.wording.lexicon), scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }, backend = TemplateBackend { error("nothing is sent") },
        factory = DefaultEventFactory({ pack.wording }) { CatalogMerchants { pack }.normaliser },
        pack = { pack }, live = ImportLive(intervalMs = 0, now = { 0L }), inbox = inbox, pipelineVersion = version,
    )

    private var minute = 0L
    private suspend fun SmsModule.arrive(body: String, header: String = TIDEWATER): ParseOutcome =
        onArrival(listOf(incoming(body, header, T0.plusSeconds(60 * ++minute)))).outcomes.single()

    private suspend fun accounts(): List<String> = data.instruments.getAll().map { "${it.issuerId}:${it.last4}" }.sorted()
    private suspend fun rupeesOn(ending: String): List<Long> {
        val id = data.instruments.getAll().single { it.last4 == ending }.id
        return data.events.getAll().filterIsInstance<MoneyEvent>().filter { it.instrumentId == id }.map { it.amount.value / 100 }.sorted()
    }
    private suspend fun waiting(): Int = data.reviewQueue.openWithReasons(ReviewReason.INSTRUMENT_UNKNOWN).size

    @Test
    fun `a message about a stranger's account makes none, moves no money and waits in review`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX2207 on 20-12-26.")
        phone.arrive("Rs 80.00 debited from A/c XX7314 on 20-12-26.", NORTHWIND)
        for (body in STRANGERS) assertTrue(body, phone.arrive(body) !is ParseOutcome.Parsed)
        assertEquals(listOf("northwind:7314", "tidewater:2207"), accounts())
        assertEquals("nothing is booked on the user's only account there, nor on the one elsewhere", listOf(90L) to listOf(80L), rupeesOn("2207") to rupeesOn("7314"))
        assertEquals(STRANGERS.size, data.reviewQueue.open().size)
    }

    @Test
    fun `a credit is filed on a known account, whichever message came first`() = runBlocking {
        val credit = "Rs 500.00 has been credited to A/c XX7314 by RTGS on 20-12-26."
        val phone = phone()
        assertTrue(phone.arrive(credit) is ParseOutcome.Queued)
        assertEquals(emptyList<String>(), accounts())
        phone.arrive("Rs 90.00 debited from A/c XX777314 on 20-12-26.")
        assertEquals("read again once the account was found", listOf(90L, 500L), rupeesOn("777314"))
        assertEquals(0, waiting())
        phone.arrive(credit.replace("500", "600"))
        assertEquals(listOf(90L, 500L, 600L), rupeesOn("777314"))
        assertEquals("the earliest sighting", T0.plusSeconds(60), data.instruments.getAll().single().discoveredAt)
    }

    @Test
    fun `what proves nothing gives an account no more digits`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX7314 on 20-12-26.")
        assertTrue(phone.arrive("Rs 500.00 has been credited to A/c XX667314 by RTGS on 20-12-26.") is ParseOutcome.Queued)
        assertEquals(listOf("tidewater:7314"), accounts())
        phone.arrive("Rs 70.00 debited from A/c XX667314 on 20-12-26.")
        assertEquals(listOf(70L, 90L, 500L), rupeesOn("667314"))
    }

    @Test
    fun `a template and the phone's model pass the same gate`() = runBlocking {
        pack = TestPacks.pack(
            2, TestPacks.parts(TestPacks.catalogOf(senders), templates = listOf(template("txn-to", "Txn of Rs (?<amt>[0-9.]+) to A/c XX(?<acct>[0-9]{4}) done"))),
        )
        PackStore(data, CurrentPack(pack), CatalogKeys.of(emptyMap(), allowTestKey = false), Clock.systemUTC()).load()
        assertTrue(phone().arrive("Txn of Rs 500.00 to A/c XX7314 done") !is ParseOutcome.Parsed)
        model = LlmExtraction(
            EventType.SPEND, Rail.BANK_TRANSFER, FundingSource.BANK_ACCOUNT, listOf(LlmField("amount", "500.00", "50000"), LlmField("account_suffix", "7314", "7314")),
        )
        assertTrue(phone().arrive("Dear Customer, Rs 500.00 paid by IMPS to A/c XX7314") !is ParseOutcome.Parsed)
        assertEquals(emptyList<String>(), accounts())
    }

    @Test
    fun `no word a pack can bring makes a stranger's account the user's`() = runBlocking {
        var packs = 0
        for (list in WordList.entries) for (word in listOf("credited", "successful", "through", "transaction", "mandate", "account")) {
            // A pack the app refuses changes nothing.
            val hostile = runCatching {
                val rules = TestPacks.parseRulesPart(mapOf(list.id to listOf(word)))
                TestPacks.pack(parts = TestPacks.parts(TestPacks.catalogOf(senders), parts = mapOf(PackPart.PARSE_RULES to rules))).also { it.wording }
            }.getOrNull() ?: continue
            packs++
            // Whatever kind of event the words made of it.
            for (body in STRANGERS) for (type in listOf(EventType.SPEND, EventType.PAYMENT_RECEIVED)) {
                val read = FieldExtraction(null, null, type, null, FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(50_000), accountSuffix = "7314"))
                assertNotEquals("${list.id} + $word: $type $body", EndingProof.OWN, hostile.wording.endingOwner.of(body, read, "tidewater", hostile.bankNames))
            }
        }
        assertTrue("$packs", packs > 100)
    }

    @Test
    fun `three digits never join two senders' accounts, except a bank's older header`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX774001 on 20-12-26.")
        // No list has this sender; its account ends in the same three digits.
        for (n in 1..2) phone.arrive("INR 1$n.00 debited from A/c 011-223***-204 on 20-12-26. Avl Bal INR 2,400.00", "AD-CRNRBK-S")
        assertEquals(listOf("sender:CRNRBK:204", "tidewater:774001"), accounts())
        assertEquals(listOf(90L), rupeesOn("774001"))
        // NWBK wrote before the listed NWBKIN.
        for (n in 1..2) phone.arrive("INR 2$n.00 debited from A/c 011-223***-566 on 20-12-26. Avl Bal INR 2,400.00", "AD-NWBK-S")
        phone.arrive("INR 23.00 debited from A/c XX5566 on 20-12-26.", NORTHWIND)
        assertEquals(listOf("northwind:5566", "sender:CRNRBK:204", "tidewater:774001"), accounts())
        assertEquals(listOf(21L, 22L, 23L), rupeesOn("5566"))
    }

    @Test
    fun `a sender that counts on no card waits unasked, and its account takes what waited`() = runBlocking {
        val phone = phone()
        for (n in 1..2) phone.arrive("Rs 50$n.00 credited to A/c XX7314 by NEFT on 20-12-26.", "AD-CRNRBK-S")
        assertEquals(emptyList<String>(), accounts())
        assertEquals("nobody is asked", 0, data.reviewQueue.open().size)
        assertEquals(listOf(ParseStatus.PENDING), data.rawSms.getAll().map { it.status }.distinct())
        phone.arrive("Rs 90.00 debited from A/c XX7314 on 20-12-26.", "AD-CRNRBK-S")
        assertEquals(listOf(90L, 501L, 502L), rupeesOn("7314"))
    }

    @Test
    fun `new rules take away an account only such messages made, and a real one with one message stays`() = runBlocking {
        val bodies = listOf("Rs 90.00 debited from A/c XX2207 on 20-12-26.", "Your A/c XX6643 is credited with Rs 70.00 on 20-12-26.") + STRANGERS
        inbox.rows = bodies.mapIndexed { i, body -> InboxMessage(i + 1L, incoming(body, TIDEWATER, T0.plusSeconds(60L * i))) }
        phone(version = 14).runBackfill({ false }, {}, {})
        // As 0.1.6 left it: an account at the header's bank, with what those messages told booked on it.
        val raws = data.rawSms.getAll().filter { it.body in STRANGERS }
        val phantom = Instrument(
            StoreInstrumentResolver.idFor("tidewater", InstrumentKind.BANK_ACCOUNT, "7314"), InstrumentKind.BANK_ACCOUNT, "tidewater", "7314", null, null,
            raws.first().receivedAt, raws.first().id, null, null, false,
        )
        data.instruments.insert(phantom)
        val real = data.events.getAll().filterIsInstance<dev.thecodepapaya.cardmaxxing.core.model.Spend>().single()
        for (raw in raws) {
            val item = data.reviewQueue.get(raw.id)
            val parsed = raw.copy(status = ParseStatus.PARSED, parsedBy = ParsedBy.STRUCTURAL, parserVersion = (real.source as EventSource.Sms).parserVersion, lastParsedAt = T0)
            val event: Event = real.copy(id = dev.thecodepapaya.cardmaxxing.core.model.EventId("sms:${raw.id.value}:0"), instrumentId = phantom.id, source = EventSource.Sms(raw.id, parsed.parserVersion!!))
            assertTrue("$item", RepositoryRawSmsStore(data).saveParsed(parsed, listOf(event), T0, raw))
        }
        assertEquals(listOf("tidewater:2207", "tidewater:6643", "tidewater:7314"), accounts())

        phone(version = 15).runBackfill({ false }, {}, {})

        assertEquals(listOf("tidewater:2207", "tidewater:6643"), accounts())
        assertEquals("no money moved to another account", listOf(90L) to listOf(70L), rupeesOn("2207") to rupeesOn("6643"))
        assertEquals("the messages wait in review", STRANGERS.size, data.reviewQueue.open().size)
    }

    @Test
    fun `what was filed on no proof is filed again after a rebuild, also from a sender that counts on no card`() = runBlocking {
        val credit = "Rs 50.00 credited to A/c XX7314 by NEFT on 20-12-26."
        inbox.rows = listOf(
            TIDEWATER to "Rs 90.00 debited from A/c XX7314 on 20-12-26.", TIDEWATER to credit.replace("50", "60"),
            "AD-CRNRBK-S" to credit, "AD-CRNRBK-S" to credit.replace("50", "70"),
        ).mapIndexed { i, (header, body) -> InboxMessage(i + 1L, incoming(body, header, T0.plusSeconds(3600L * i))) }
        phone(version = 14).runBackfill({ false }, {}, {})
        assertEquals(listOf("tidewater:7314"), accounts())
        assertEquals(listOf(50L, 60L, 70L, 90L), rupeesOn("7314"))
        val before = data.events.getAll().toSet()

        phone(version = 15).runBackfill({ false }, {}, {})
        assertEquals(listOf("tidewater:7314"), accounts())
        assertEquals(before.map { it.id }.toSet(), data.events.getAll().map { it.id }.toSet())
        assertEquals(0, data.reviewQueue.open().size)
    }

    @Test
    fun `what waited is read once the card the user added is known by a message`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 700.00 credited to Credit Card XX4321 through IMPS on 20-12-26.")
        assertEquals(1, waiting())
        data.instruments.insert(
            Instrument(
                StoreInstrumentResolver.idFor("tidewater", InstrumentKind.CREDIT_CARD, "4321"), InstrumentKind.CREDIT_CARD, "tidewater", "4321", null, null,
                T0, null, null, null, false,
            ),
        )
        phone.arrive("Rs 90.00 spent on Credit Card XX4321 at ACME STORE on 20-12-26.")
        assertEquals(listOf(90L, 700L), rupeesOn("4321"))
        assertEquals(0, waiting())
    }

    @Test
    fun `a transfer between the user's own accounts is joined however late the second one is found, and after a rebuild`() = runBlocking {
        val rows = listOf(
            TIDEWATER to "Rs 500.00 debited from A/c XX2207 on 20-12-26 to TEST USER. UPI Ref 612345678901.",
            NORTHWIND to "Rs 500.00 credited to A/c XX5521 on 20-12-26 by UPI Ref 612345678901.",
            NORTHWIND to "Rs 90.00 debited from A/c XX5521 on 22-12-26.",
        ).mapIndexed { i, (header, body) -> InboxMessage(i + 1L, incoming(body, header, T0.plusSeconds(3600L * i))) }
        suspend fun joined(): List<String> {
            val raws = data.rawSms.getAll().associateBy { it.id }
            val counted = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(data.events.getAll(), data.instruments.getAll()) { id ->
                raws[RawSmsId(id.value.split(':')[1])]?.let { EventOrigin(it.senderKey, true, it.receivedAt) }
            }
            return counted.kept.filterIsInstance<OwnTransfer>().map { "${it.amount.value / 100} to ${it.to.value}" }
        }
        val phone = phone(version = 14)
        rows.take(2).forEach { phone.onArrival(listOf(it.sms)) }
        assertEquals("the second account is not known yet", emptyList<String>(), joined())
        phone.onArrival(listOf(rows[2].sms))
        val late = joined()
        assertEquals(1, late.size)
        val events = data.events.getAll().map { it.id }.toSet()
        assertEquals(3, events.size)

        inbox.rows = rows
        phone(version = 15).runBackfill({ false }, {}, {})
        assertEquals(late, joined())
        assertEquals(events, data.events.getAll().map { it.id }.toSet())
    }

    // ----- "Is this your account?" (P105) -----

    private val tidewater7314 = UnprovenAccount("tidewater", "7314")
    private fun credit(rupees: Int, ending: String = "7314") = "Rs $rupees.00 credited to A/c XX$ending by NEFT on 20-12-26."
    private suspend fun asked(): List<UnprovenAccount?> = data.reviewQueue.open().map { it.account }

    @Test
    fun `a yes makes the account and books everything that waited, as a message that proves it would`() = runBlocking {
        val phone = phone()
        phone.arrive(credit(500))
        phone.arrive(credit(600))
        phone.arrive(credit(700, ending = "2207"))
        phone.arrive(credit(800), NORTHWIND)
        assertEquals(setOf(tidewater7314, UnprovenAccount("tidewater", "2207"), UnprovenAccount("northwind", "7314")), asked().toSet())

        phone.answerAccount(tidewater7314, true)
        assertEquals("one bank's account only", listOf("tidewater:7314"), accounts())
        assertEquals(listOf(500L, 600L), rupeesOn("7314"))
        assertEquals(listOf(UnprovenAccount("tidewater", "2207"), UnprovenAccount("northwind", "7314")).toSet(), asked().toSet())
        phone.arrive(credit(900))
        assertEquals("the next one is not asked about", listOf(500L, 600L, 900L), rupeesOn("7314"))
    }

    @Test
    fun `the events after a yes are those a proving message gives`() = runBlocking {
        suspend fun run(on: DataModule, tell: suspend (SmsModule) -> Unit): Set<Event> {
            minute = 0
            val phone = phone(on = on)
            for (rupees in listOf(500, 250)) phone.arrive(credit(rupees))
            tell(phone)
            return on.events.getAll().toSet()
        }
        val answered = run(data) { it.answerAccount(tidewater7314, true) }
        val other = TestDatabase.open(app)
        val proven = try {
            run(DataModule(other)) { it.arrive("Rs 90.00 debited from A/c XX7314 on 20-12-26.") }
        } finally {
            other.close()
        }
        assertEquals(2, answered.size)
        assertEquals(answered, proven.filterNot { it is MoneyEvent && it.amount.value == 9_000L }.toSet())
    }

    @Test
    fun `a yes survives a new parser version, which finds the account again`() = runBlocking {
        val phone = phone(version = 14)
        phone.arrive(credit(500))
        phone.arrive(credit(600))
        phone.answerAccount(tidewater7314, true)
        val before = data.events.getAll().map { it.id }.toSet()
        assertEquals(2, before.size)

        phone(version = 15).runBackfill({ false }, {}, {})
        assertEquals(listOf("tidewater:7314"), accounts())
        assertEquals(before, data.events.getAll().map { it.id }.toSet())
        assertEquals(0, waiting())
    }

    @Test
    fun `a yes taken back takes the account away, and the messages wait again`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX2207 on 20-12-26.")
        phone.arrive(credit(500))
        phone.arrive(credit(600))
        phone.answerAccount(tidewater7314, true)
        phone.answerAccount(tidewater7314, null)
        assertEquals(listOf("tidewater:2207"), accounts())
        assertEquals(listOf(90L), rupeesOn("2207"))
        assertEquals(listOf(tidewater7314, tidewater7314), asked())
    }

    @Test
    fun `a yes taken back leaves an account a message has proven since`() = runBlocking {
        val phone = phone()
        phone.arrive(credit(500))
        phone.answerAccount(tidewater7314, true)
        phone.arrive("Rs 90.00 debited from A/c XX7314 on 20-12-26.")
        phone.answerAccount(tidewater7314, null)
        assertEquals(listOf(90L, 500L), rupeesOn("7314"))
        assertEquals(0, waiting())
    }

    @Test
    fun `a yes to a longer ending is the account known by the shorter one`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX7314 on 20-12-26.")
        phone.arrive(credit(500, ending = "667314"))
        phone.answerAccount(UnprovenAccount("tidewater", "667314"), true)
        assertEquals(listOf("tidewater:667314"), accounts())
        assertEquals(listOf(90L, 500L), rupeesOn("667314"))
    }

    @Test
    fun `a no makes nothing, is kept over a rebuild, and can be taken back`() = runBlocking {
        val phone = phone(version = 14)
        phone.arrive(credit(500))
        phone.answerAccount(tidewater7314, false)
        phone.arrive(credit(600))
        phone(version = 15).runBackfill({ false }, {}, {})
        assertEquals(emptyList<String>(), accounts())
        assertEquals("they wait for a message that proves it", listOf(tidewater7314, tidewater7314), asked())
        assertEquals(mapOf(tidewater7314 to false), data.accountAnswers.observeAll().first())

        phone.answerAccount(tidewater7314, null)
        assertEquals(emptyMap<UnprovenAccount, Boolean>(), data.accountAnswers.observeAll().first())
    }

    @Test
    fun `the bank's own word beats a no`() = runBlocking {
        val phone = phone()
        phone.arrive(credit(500))
        phone.answerAccount(tidewater7314, false)
        phone.arrive("Rs 90.00 debited from A/c XX7314 on 20-12-26.")
        assertEquals(listOf(90L, 500L), rupeesOn("7314"))
    }

    @Test
    fun `nobody is asked about a stranger's account, a card, or an account beside a bank the phone does not know`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX2207 on 20-12-26.")
        val others = STRANGERS.filterNot { "has been credited" in it || it.startsWith("INR") }
        assertEquals(4, others.size)
        for (body in others) phone.arrive(body)
        phone.arrive("Rs 700.00 credited to Credit Card XX4321 through IMPS on 20-12-26.")
        phone.arrive("Rs 700.00 credited to Harbourmist Bank A/c XX8842 by NEFT on 20-12-26.")
        assertEquals(others.size + 2, asked().size)
        assertEquals(emptyList<UnprovenAccount>(), asked().filterNotNull())
        // Nor would a yes, had there been one, make it the user's.
        phone.answerAccount(tidewater7314, true)
        assertEquals(listOf("tidewater:2207"), accounts())
        assertEquals(listOf(90L), rupeesOn("2207"))
    }

    @Test
    fun `a sender that counts on no card is not asked about`() = runBlocking {
        val phone = phone()
        phone.arrive(credit(500), "AD-CRNRBK-S")
        phone.arrive(credit(600), "AD-CRNRBK-S")
        assertEquals(emptyList<UnprovenAccount?>(), asked())
        assertEquals(emptyList<String>(), accounts())
    }

    @Test
    fun `what the phone's model read is asked about too, and is booked after a yes though the model is gone`() = runBlocking {
        model = LlmExtraction(
            EventType.PAYMENT_RECEIVED, Rail.BANK_TRANSFER, FundingSource.BANK_ACCOUNT, listOf(LlmField("amount", "500.00", "50000"), LlmField("account_suffix", "7314", "7314")),
        )
        val phone = phone()
        val out = phone.arrive("Dear Customer, Rs 500.00 received through IMPS, A/c XX7314 updated")
        val asked = asked()
        assertTrue("$out", asked.isNotEmpty())
        model = null
        phone.answerAccount(tidewater7314, true)
        assertEquals(listOf(tidewater7314), asked)
        assertEquals(listOf(500L), rupeesOn("7314"))
    }

    @Test
    fun `a yes taken back brings together the endings its account had set apart`() = runBlocking {
        val phone = phone()
        phone.arrive("Rs 90.00 debited from A/c XX557314 on 20-12-26.")
        phone.arrive("Rs 50.00 debited from A/c XX7314 on 20-12-26.")
        assertEquals(listOf(50L, 90L), rupeesOn("557314"))
        phone.arrive(credit(500, ending = "667314"))
        phone.answerAccount(UnprovenAccount("tidewater", "667314"), true)
        assertEquals("the short ending could be either", listOf("tidewater:557314", "tidewater:667314", "tidewater:7314"), accounts())
        phone.answerAccount(UnprovenAccount("tidewater", "667314"), null)
        assertEquals(listOf("tidewater:557314"), accounts())
        assertEquals(listOf(50L, 90L), rupeesOn("557314"))
    }

    @Test
    fun `whichever comes first, a yes and the bank's own messages end in the same accounts`() = runBlocking {
        val bodies = listOf(credit(500), "Rs 90.00 debited from A/c XX557314 on 20-12-26.", "Rs 80.00 debited from A/c XX667314 on 20-12-26.")
        val ends = listOf(listOf(0, 1, 2), listOf(1, 0, 2), listOf(2, 1, 0)).map { order ->
            val other = TestDatabase.open(app)
            try {
                val on = DataModule(other)
                val phone = phone(on = on)
                on.accountAnswers.set(tidewater7314, true, T0)
                for (i in order) phone.onArrival(listOf(incoming(bodies[i], TIDEWATER, T0.plusSeconds(60L * i))))
                val endings = on.instruments.getAll().associate { it.id to it.last4 }
                on.events.getAll().filterIsInstance<MoneyEvent>().map { "${endings[it.instrumentId]} ${it.amount.value / 100}" }.sorted()
            } finally {
                other.close()
            }
        }
        assertEquals(List(3) { listOf("557314 90", "667314 80", "7314 500") }, ends)
    }

    @Test
    fun `taking a yes back asks the model nothing about the messages it has nothing to do with`() = runBlocking {
        val phone = phone()
        phone.arrive(UNREAD)
        val other = data.reviewQueue.open().single()
        assertTrue("${other.reason}", other.reason != ReviewReason.INSTRUMENT_UNKNOWN)
        phone.arrive(credit(500))
        phone.answerAccount(tidewater7314, true)
        phone.answerAccount(tidewater7314, null)
        assertEquals(other, data.reviewQueue.open().single { it.rawSmsId == other.rawSmsId })
    }

    @Test
    fun `a yes that could read nothing says so, and holds`() = runBlocking {
        model = LlmExtraction(
            EventType.PAYMENT_RECEIVED, Rail.BANK_TRANSFER, FundingSource.BANK_ACCOUNT, listOf(LlmField("amount", "40.00", "4000"), LlmField("account_suffix", "7314", "7314")),
        )
        val phone = phone()
        phone.arrive(UNREAD)
        assertEquals(listOf(tidewater7314), asked())
        val read = model
        model = null
        assertTrue(runCatching { phone.answerAccount(tidewater7314, true) }.isFailure)
        assertEquals("the question stays", listOf(tidewater7314), asked())
        model = read
        phone.answerAccount(tidewater7314, true)
        assertEquals(listOf(40L), rupeesOn("7314"))
    }

    @Test
    fun `an answer moves to the bank its sender turns out to be, and so does the question`() = runBlocking {
        val own = UnprovenAccount("sender:TDWTRB", "7314")
        val phone = phone()
        phone.arrive(credit(500))
        database.accountAnswerDao().moveQuestions("tidewater", own.issuerId)
        data.accountAnswers.set(own, false, T0)
        data.accountAnswers.set(own.copy(ending = "2207"), false, T0)
        data.accountAnswers.set(UnprovenAccount("tidewater", "2207"), true, T0)
        rekeyForCatalog(data, senders)
        assertEquals(listOf(tidewater7314), asked())
        assertEquals("an answer under the bank stands", mapOf(tidewater7314 to false, UnprovenAccount("tidewater", "2207") to true), data.accountAnswers.observeAll().first())
    }

    /** One that only the phone's model can read. */
    private val UNREAD = "Txn alert: Rs 40.00 credited, NEFT inward, 7314 is the A/c, 9921 the branch"

    private fun template(id: String, pattern: String) = SmsTemplate(
        formatVersion = 1, id = id, version = 1, senders = listOf("TDWTRB"), eventType = EventType.SPEND, rail = Rail.BANK_TRANSFER,
        fundingSource = FundingSource.BANK_ACCOUNT, pattern = pattern, fields = mapOf("amount" to FieldSpec("amt"), "account_suffix" to FieldSpec("acct")),
        priority = 100, status = TemplateStatus.ACTIVE, origin = TemplateOriginKind.CURATED,
    )

    private companion object {
        const val TIDEWATER = "AD-TDWTRB-S"
        const val NORTHWIND = "AD-NWBKIN-S"

        /** What made "Tidewater account 7314" of somebody else's, or of the user's account at Northwind Bank. */
        val STRANGERS = listOf(
            "transaction of Rs 501.00 to A/c XX7314 is successful.",
            "INR 502.00 credited to A/c No XX7314 on 20-12-26 through NEFT with UTR NWBKN52026122012345678 by TEST USER",
            "NEFT of Rs 503.00 has been credited to account XX7314 on 20-12-26.",
            "Rs 504.00 has been credited to A/c XX7314 by RTGS on 20-12-26.",
            "Rs 505.00 debited for credit to A/c XX7314 on 20-12-26.",
            "Rs 506.00 credited to Northwind Bank A/c XX7314 on 20-12-26 through IMPS.",
            "mandate txn of Rs 507.00 from Northwind Bank A/c XX7314 is successful.",
        )
    }
}
