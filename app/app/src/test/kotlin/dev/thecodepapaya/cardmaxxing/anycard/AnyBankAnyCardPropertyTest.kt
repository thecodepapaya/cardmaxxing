package dev.thecodepapaya.cardmaxxing.anycard

import android.app.Application
import dev.thecodepapaya.cardmaxxing.sms.resolve
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.home.AttentionKind
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * "Don't overfit to specific scenarios. Assume any bank and any card" (P34 to P36), proved on the phone side with
 * banks that are in no list of cards and no template: generated names, generated DLT headers, generated cards and
 * messages ([WorldGenerator], seed [ANY_CARD_SEED]). Each test runs a generated world through the real sms graph,
 * database and UI source ([AnyCardPhone]) and checks properties, not examples: what is stored, which cards exist,
 * what each screen says. The same properties are then checked for banks the list of cards does hold.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AnyBankAnyCardPropertyTest {
    @get:Rule val seeds = WorldSeeds()
    private val app: Application = RuntimeEnvironment.getApplication()
    private val phones = mutableListOf<AnyCardPhone>()

    private fun phone(pickable: () -> List<GenBank> = { emptyList() }) = AnyCardPhone(app, pickable).also { phones += it }

    @After
    fun close() = phones.forEach { it.close() }

    private fun generator(n: Int, reserved: Set<String> = emptySet()) = WorldGenerator(seeds.use(ANY_CARD_SEED + n), GenCatalog.sampleKeys + reserved)

    private fun ok(problems: List<String>, what: String) = assertTrue("$what: ${problems.report()}", problems.isEmpty())

    /** Keys the phone learns from an import of [world]: those some kept transaction comes from. */
    private fun learnedBy(kept: List<GenMessage>): Set<String> = kept.filter { it.admitsAlone }.mapNotNullTo(HashSet()) { it.key }

    // ------------------------------------------------------------------------------------------ no list of cards

    @Test
    fun `with no list of cards, every generated bank's messages are read and its cards appear`() = runBlocking {
        val world = generator(1).world(bankCount = 16)
        assertTrue("the world has cards of every kind", world.cards.map { it.kind }.toSet().size == 3 && world.banks.any { it.cards.isEmpty() } && world.banks.any { it.keys.size == 2 })
        val phone = phone()

        phone.import(world.messages)

        assertTrue(phone.current.pack.catalog.products.isEmpty())
        val kept = world.keptOnImport()
        assertTrue("a world worth testing: ${kept.size} of ${world.messages.size}", kept.size > 100 && world.dropped.size > 60)
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER, expectLearned = learnedBy(kept)), "what the import left")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        // Nobody has named these banks: each card says where it came from, and asks which card it is.
        for (i in screens.instruments) {
            val key = IssuerKeys.senderOf(i.issuerId)!!
            val row = screens.cards.find(i.id.value)!!
            assertEquals(Format.FOUND_IN_MESSAGES, row.senderCaption)
            assertNull(row.issuer)
            assertEquals(Format.FOUND_IN_MESSAGES, screens.details.getValue(i.id).issuerLine)
            if (i.isCard) assertTrue(row.needsMapping && row.bankId == null)
        }
        assertTrue(screens.benefits.loungeEntitlements.isEmpty() && screens.benefits.otherBenefits.isEmpty() && screens.offers.isEmpty())
    }

    @Test
    fun `message by message with no list of cards, a bank is read from its second transaction on, the first included`() = runBlocking {
        val world = generator(2).world(bankCount = 12)
        val phone = phone()
        val kept = world.keptOnArrival()
        val keptSet = kept.toSet()

        val wrong = world.messages.mapNotNull { m ->
            val out = phone.arrive(m)
            val held = out is ParseOutcome.Ignored && out.reason == IgnoreReason.SENDER_NOT_CONFIRMED
            val stored = out !is ParseOutcome.Ignored
            when {
                held != (m in kept.held || m in kept.waited) -> "${m.what} held=$held: ${m.header} | ${m.body}"
                stored != (m in keptSet && !held) -> "${m.what} ${m.header} | ${m.body} -> $out"
                out is ParseOutcome.Ignored && out.reason == IgnoreReason.ALREADY_STORED -> "stored twice: ${m.body}"
                else -> null
            }
        }

        ok(wrong, "each arrival")
        // A bill that came before its bank's second transaction is not kept this way; the import is what goes back for it.
        assertTrue(kept.size < world.keptOnImport().size)
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER, expectLearned = learnedBy(kept)), "what the arrivals left")
        ok(screenProblems(phone.screens(), world, kept), "what the screens say")
    }

    // ------------------------------------------------------------------------------------------ a list without them

    @Test
    fun `with a list of cards that lacks them, the same banks are read and nothing is promised`() = runBlocking {
        val others = generator(3)
        val listed = (0 until 6).map { others.bank(100 + it, cardCount = 2) }
        val world = generator(4, reserved = listed.flatMap { it.keys }.toSet()).world(bankCount = 14)
        val phone = phone { world.banks }
        phone.install(200, listed)

        phone.import(world.messages)

        val kept = world.keptOnImport()
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER, expectLearned = learnedBy(kept)), "what the import left")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        val cards = screens.instruments.filter { it.isCard }
        assertTrue(cards.size > 10)
        assertEquals(cards.size, screens.benefits.unmappedCards)
        assertTrue("no benefit is listed for a card nobody matched", screens.benefits.loungeEntitlements.isEmpty() && screens.benefits.otherBenefits.isEmpty())
        // The question can be answered: with any bank's card, of the list or not.
        for (i in cards) {
            val row = screens.cards.asking(i.id.value)
            assertTrue("${i.id.value} can be answered for", row != null && row.bankId == null && row.banks.map { it.issuerId }.containsAll((listed + world.banks).map { it.issuerId }))
        }

        // "It's a different Vormith credit card" and the name on it, for every one of them.
        for (card in world.cards.filter { it.kind != InstrumentKind.BANK_ACCOUNT }) {
            val i = screens.instruments.of(card).single()
            assertEquals(i.id, phone.ui.markUnlisted(i.id, card.bank.issuerId))
            phone.ui.setCardDetails(i.id, CardDetails(cardName = "Zephyr", network = null, creditLimit = null))
        }
        val after = phone.screens()
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER), "after answering")
        ok(screenProblems(after, world, kept), "the screens after answering")
        assertEquals(0, after.home.unmappedCards)
        assertEquals(0, after.benefits.unmappedCards)
        assertTrue("\"No benefits listed yet\", not a prompt", after.benefits.isEmpty && after.benefits.hasCards)
        assertTrue(after.cards.newlyDetected.isEmpty())
        assertTrue("nothing on the list is theirs", after.offers.isEmpty() && after.cards.nowListed == null)
        for (card in world.cards.filter { it.kind != InstrumentKind.BANK_ACCOUNT }) {
            val i = after.instruments.of(card).single()
            assertEquals("${card.bank.shortName} Zephyr", after.names.full(i))
            assertEquals(card.bank.shortName, after.cards.find(i.id.value)!!.issuer)
            assertNull(after.cards.find(i.id.value)!!.senderCaption)
            assertTrue(after.details.getValue(i.id).unlisted)
        }
    }

    // ------------------------------------------------------------------------------------------ added by hand

    /** A world of banks with one card each, cards only, for adding by hand. */
    private fun cardsWorld(n: Int, banks: Int = 10): GenWorld {
        val g = generator(n)
        val made = generateSequence(0) { it + 1 }.map { g.bank(it, cardCount = 1) }.filter { it.cards.single().kind != InstrumentKind.BANK_ACCOUNT }.take(banks).toList()
        return GenWorld(ANY_CARD_SEED + n, made, g.messages(made))
    }

    private fun byHand(card: GenCard, kind: InstrumentKind = card.kind, name: String? = null) =
        dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec.Unlisted(card.bank.issuerId, kind, card.digits, cardName = name)

    private fun otherKind(kind: InstrumentKind) = if (kind == InstrumentKind.CREDIT_CARD) InstrumentKind.DEBIT_CARD else InstrumentKind.CREDIT_CARD

    @Test
    fun `a card added by hand before its messages is the one card they join`() = runBlocking {
        val world = cardsWorld(5)
        val phone = phone { world.banks }
        val mine = world.cards.associateWith { (phone.ui.addCard(byHand(it, name = "Zephyr")) as dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult.Added).id }

        phone.import(world.messages)

        val kept = world.keptOnImport()
        val instruments = phone.data.instruments.getAll()
        val events = phone.data.events.getAll()
        val wrong = world.cards.mapNotNull { card ->
            val found = instruments.withDigitsOf(card)
            val want = kept.count { it.card == card && it.effect != Effect.KeptUnread }
            when {
                found.size != 1 -> "$card: ${found.size} cards ${found.map { it.id.value }}"
                found.single().id != mine.getValue(card) -> "$card: the hand-added card was replaced by ${found.single().id.value}"
                found.single().issuerId != card.bank.issuerId || found.single().cardName != "Zephyr" -> "$card lost what the user typed: ${found.single()}"
                events.count { it.instrumentId == found.single().id } != want -> "$card has ${events.count { it.instrumentId == found.single().id }} events, want $want"
                else -> null
            }
        }
        ok(wrong, "one card per ending")
        assertEquals(world.cards.size, instruments.size)
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        assertEquals("a card the user described needs no answer", 0, screens.home.unmappedCards)
    }

    @Test
    fun `a card added by hand after its messages is offered back, not made twice`() = runBlocking {
        val world = cardsWorld(6)
        val phone = phone { world.banks }
        phone.import(world.messages)
        val kept = world.keptOnImport()
        val before = phone.data.instruments.getAll()
        assertEquals(world.cards.size, before.size)

        val wrong = world.cards.mapNotNull { card ->
            val had = before.withDigitsOf(card).single()
            val result = phone.ui.addCard(byHand(card, name = "Zephyr"))
            val now = phone.data.instruments.getAll().withDigitsOf(card)
            when {
                result !is dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult.AlreadyAdded -> "$card: $result"
                result.card.id != had.id -> "$card: offered ${result.card.id.value}, the phone had ${had.id.value}"
                now.size != 1 -> "$card: ${now.size} cards"
                now.single().issuerId != card.bank.issuerId || now.single().cardName != "Zephyr" || !now.single().unlisted -> "$card did not take what the user said: ${now.single()}"
                else -> null
            }
        }

        ok(wrong, "adding by hand")
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER), "nothing else changed")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        assertEquals(0, screens.home.unmappedCards)
        // A later message still finds the one card.
        val g = generator(60)
        for (card in world.cards) phone.arrive(g.laterSpend(card.copy(), WORLD_TODAY.minusDays(1)))
        assertEquals(world.cards.size, phone.data.instruments.getAll().size)
    }

    @Test
    fun `a card added by hand as the other kind of card is still one card, in either order`() = runBlocking {
        val world = cardsWorld(7)
        val (first, later) = world.cards.withIndex().partition { it.index % 2 == 0 }.let { (a, b) -> a.map { it.value } to b.map { it.value } }
        val phone = phone { world.banks }
        for (card in first) phone.ui.addCard(byHand(card, kind = otherKind(card.kind)))

        phone.import(world.messages)
        for (card in later) phone.ui.addCard(byHand(card, kind = otherKind(card.kind)))

        val kept = world.keptOnImport()
        val instruments = phone.data.instruments.getAll()
        val events = phone.data.events.getAll()
        val wrong = world.cards.mapNotNull { card ->
            val found = instruments.withDigitsOf(card)
            val want = kept.count { it.card == card && it.effect != Effect.KeptUnread }
            when {
                found.size != 1 -> "$card (${if (card in first) "by hand first" else "messages first"}): ${found.size} cards ${found.map { "${it.id.value} ${it.kind}" }}"
                events.count { it.instrumentId == found.single().id } != want -> "$card: ${events.count { it.instrumentId == found.single().id }} events, want $want"
                else -> null
            }
        }
        ok(wrong, "one card per ending")
        ok(namingProblems(phone.screens(), world.keys), "names")
    }

    // ------------------------------------------------------------------------------------------ the list arrives later

    @Test
    fun `when a list that holds the bank arrives later, every card moves to it and nothing is lost`() = runBlocking {
        val world = generator(8).world(bankCount = 14)
        val phone = phone { world.banks }
        phone.import(world.messages)
        val kept = world.keptOnImport()
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER), "before the list")

        // What the user did meanwhile, to the cards in turn: a name of their own, a bill date, "not listed" with the name on the card.
        val cards = world.cards.filter { it.kind != InstrumentKind.BANK_ACCOUNT && phone.data.instruments.getAll().of(it).isNotEmpty() }
        assertTrue(cards.size >= 9)
        val saidNotListed = cards.filterIndexed { n, _ -> n % 3 == 0 }
        for ((n, card) in cards.withIndex()) {
            val id = phone.data.instruments.getAll().of(card).single().id
            when (n % 3) {
                0 -> { phone.ui.markUnlisted(id, card.bank.issuerId); phone.ui.setCardDetails(id, CardDetails(cardName = "Zephyr", network = null, creditLimit = null)) }
                1 -> { phone.ui.renameInstrument(id, "My card $n"); if (card.kind == InstrumentKind.CREDIT_CARD) phone.ui.setStatementDayOverride(id, 1 + n % 28) }
                else -> phone.ui.setDueDayOverride(id, 1 + n % 28)
            }
        }
        val instrumentsBefore = phone.data.instruments.getAll().associateBy { it.id }
        val eventsBefore = phone.data.events.getAll().toSet()
        val rawBefore = phone.data.rawSms.getAll().toSet()
        assertTrue(phone.screens().offers.isEmpty())

        val catalog = phone.install(300, world.banks)

        // Same cards, same ids, now under their banks; everything the user said and every message and event as before.
        val instrumentsAfter = phone.data.instruments.getAll().associateBy { it.id }
        assertEquals(instrumentsBefore.keys, instrumentsAfter.keys)
        val moved = instrumentsBefore.values.mapNotNull { was ->
            val now = instrumentsAfter.getValue(was.id)
            // Already where the user put it.
            val bank = world.banks.singleOrNull { b -> IssuerKeys.senderOf(was.issuerId) in b.keys } ?: return@mapNotNull if (now == was) null else "${was.id.value}: was $was, is $now"
            if (now == was.copy(issuerId = bank.issuerId, countedSenders = listOf(IssuerKeys.senderOf(was.issuerId)!!))) null else "${was.id.value}: was $was, is $now"
        }
        ok(moved, "every card moved and kept what it had")
        // A payment's category follows the list's own categories; nothing else about it changes.
        fun Event.plain() = when (this) {
            is Spend -> copy(category = null)
            is Refund -> copy(category = null)
            else -> this
        }
        val eventsAfter = phone.data.events.getAll()
        assertEquals(eventsBefore.map { it.plain() }.toSet(), eventsAfter.map { it.plain() }.toSet())
        val categories = eventsAfter.mapNotNull { (it as? Spend)?.category }
        assertTrue("payments read before the list have a category of it", categories.isNotEmpty() && categories.all { c -> catalog.spendCategories.any { it.id == c } })
        assertEquals(rawBefore, phone.data.rawSms.getAll().toSet())
        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK), "after the list")

        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        for (i in screens.instruments) {
            val bank = world.banks.single { it.issuerId == i.issuerId }
            val row = screens.cards.find(i.id.value)!!
            assertEquals(bank.shortName, row.issuer)
            assertNull("the bank has a name now", row.senderCaption)
        }

        // "Now listed": every card the user said was not listed, and whose bank the list now has a card for, is offered it.
        val wantOffers = saidNotListed.associate { card -> screens.instruments.of(card).single().id to GenCatalog.products(card.bank).single { it.kind == card.kind }.id }
        assertEquals(wantOffers, screens.offers.associate { it.card.id to it.products.single().id })
        for (offer in screens.offers) {
            assertEquals(offer.card.issuerId, offer.bank.id)
            assertTrue(screens.details.getValue(offer.card.id).canLookAgain)
        }
        assertTrue(screens.home.attention.any { it.kind == AttentionKind.NOW_LISTED })
        assertEquals(screens.offers.first().card.id, screens.cards.nowListed?.id)
        // A card still waiting for an answer is asked about with its own bank's cards first.
        for (card in cards - saidNotListed.toSet()) {
            val i = screens.instruments.of(card).single()
            val product = GenCatalog.products(card.bank).single { it.kind == card.kind }
            val row = screens.cards.asking(i.id.value)!!
            assertEquals(card.bank.issuerId, row.bankId)
            assertEquals(product.id, row.cardsOf(row.banks.single { it.issuerId == card.bank.issuerId }).first().productId)
        }

        // "This is my card" ends the offer, and later messages find the same card.
        for ((id, productId) in wantOffers) assertEquals(id, phone.ui.chooseProduct(id, productId))
        val g = generator(80)
        val later = world.cards.filter { phone.data.instruments.getAll().of(it).isNotEmpty() }.map { g.laterSpend(it, WORLD_TODAY.minusDays(1)) }
        later.forEach { assertTrue(phone.arrive(it) is ParseOutcome.Parsed) }
        val end = phone.screens()
        assertTrue(end.offers.isEmpty() && end.cards.nowListed == null)
        assertEquals(instrumentsBefore.keys, end.instruments.map { it.id }.toSet())
        assertEquals(eventsBefore.size + later.size, phone.data.events.getAll().size)
        for ((id, productId) in wantOffers) {
            val i = end.instruments.single { it.id == id }
            assertEquals(productId, i.productId)
            assertEquals(catalog.products.single { it.id == productId }.shortName, end.names.full(i))
        }
        ok(screenProblems(end, world, kept + later), "the screens at the end")
    }

    @Test
    fun `a card added by hand under a bank the app ships is the listed bank's, and stays with its next message`() = runBlocking {
        val world = cardsWorld(9, banks = 8)
        val phone = phone { world.banks }
        val mine = world.cards.associateWith { (phone.ui.addCard(byHand(it, name = "Zephyr")) as dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult.Added).id }
        phone.import(world.messages)
        val eventsBefore = phone.data.events.getAll().size

        phone.install(300, world.banks)
        val g = generator(90)
        val later = world.cards.map { g.laterSpend(it, WORLD_TODAY.minusDays(1)) }
        later.forEach { assertTrue(phone.arrive(it) is ParseOutcome.Parsed) }

        val instruments = phone.data.instruments.getAll()
        val wrong = world.cards.mapNotNull { card ->
            val found = instruments.withDigitsOf(card)
            when {
                found.size != 1 || found.single().id != mine.getValue(card) -> "$card: ${found.map { it.id.value }}"
                found.single().issuerId != card.bank.issuerId -> "$card is still under ${found.single().issuerId}"
                found.single().cardName != "Zephyr" -> "$card lost its name"
                else -> null
            }
        }
        ok(wrong, "the hand-added cards")
        assertEquals(eventsBefore + later.size, phone.data.events.getAll().size)
        ok(namingProblems(phone.screens(), world.keys), "names")
    }

    @Test
    fun `a card added by hand under a bank the app ships is offered the listed bank's cards as soon as the list arrives`() = runBlocking {
        val world = cardsWorld(10, banks = 8)
        val phone = phone { world.banks }
        for (card in world.cards) phone.ui.addCard(byHand(card, name = "Zephyr"))
        phone.import(world.messages)

        phone.install(300, world.banks)

        // The owner's property: once a list that holds the bank is installed, the card is under that bank. These
        // cards' messages all came from senders the list now names.
        val instruments = phone.data.instruments.getAll()
        val wrong = world.cards.mapNotNull { card ->
            val i = instruments.withDigitsOf(card).single()
            if (i.issuerId == card.bank.issuerId) null else "$card is still under ${i.issuerId}"
        }
        ok(wrong, "hand-added cards after the list arrived")
        val screens = phone.screens()
        assertEquals(world.cards.map { screens.instruments.withDigitsOf(it).single().id }.toSet(), screens.offers.map { it.card.id }.toSet())
    }

    // ------------------------------------------------------------------------------------------ rebuild

    @Test
    fun `a rebuild from the stored messages gives the same cards and events`() = runBlocking {
        val world = generator(11).world(bankCount = 10)
        val phone = phone()
        phone.import(world.messages)
        val kept = world.keptOnImport()
        val cardsBefore = phone.data.instruments.getAll().toSet()
        val eventsBefore = phone.data.events.getAll().toSet()

        phone.data.events.resetDerived()
        assertTrue(phone.data.events.getAll().isEmpty())
        for (raw in phone.data.rawSms.getAll()) {
            phone.data.rawSms.update(raw.copy(status = ParseStatus.PENDING, parsedBy = null, templateId = null, parserVersion = null, lastParsedAt = null))
            phone.sms.pipeline.retry(raw.id, ParseMode.BACKFILL)
        }

        assertEquals(cardsBefore, phone.data.instruments.getAll().toSet())
        assertEquals(eventsBefore, phone.data.events.getAll().toSet())
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER), "after the rebuild")
    }

    // ------------------------------------------------------------------------------------------ a card by its digits only

    @Test
    fun `hiding a card that is not the user's takes its spending out of every total`() = runBlocking {
        val world = generator(12).world(bankCount = 8)
        val phone = phone()
        phone.import(world.messages)
        val kept = world.keptOnImport()
        val hidden = world.cards.filter { phone.data.instruments.getAll().of(it).isNotEmpty() }.filterIndexed { n, _ -> n % 2 == 0 }
        for (card in hidden) phone.ui.archiveInstrument(phone.data.instruments.getAll().of(card).single().id, true)

        val screens = phone.screens()

        val counted = kept.filter { it.card !in hidden }
        assertEquals(Format.money(spentThisMonth(counted, screens.instruments)), screens.home.spent?.amount)
        ok(namingProblems(screens, world.keys), "names")
        assertEquals(hidden.size, screens.cards.archived.size)
        // Its sender is refused, unless a card that is still shown counts what it says (a bank with two cards here); then the
        // message goes to the hidden card. Either way no second card appears.
        val g = generator(120)
        val visible = screens.instruments.filterNot { it.archived }.map { it.id }.toSet()
        val answers = hidden.map { card ->
            val key = IssuerKeys.senderOf(screens.instruments.of(card).single().issuerId)!!
            val stillCounts = screens.reporters.filterKeys { it in visible }.values.flatten().any { it.senderKey == key && it.counts }
            val outcome = phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(1), from = key))
            assertEquals("$card from $key: $outcome", stillCounts, outcome is ParseOutcome.Parsed)
            stillCounts
        }
        assertTrue("the world has only one of the two cases", answers.toSet().size == 2)
        assertEquals(screens.instruments.toSet(), phone.data.instruments.getAll().toSet())
        assertEquals(Format.money(spentThisMonth(counted, screens.instruments)), phone.screens().home.spent?.amount)
    }

    @Test
    fun `a hidden card stays one card when its bank writes from its other sender`() = runBlocking {
        // The smallest case: one bank nobody lists, two sender keys, one account.
        val g = generator(13)
        val bank = generateSequence(0) { it + 1 }.map { g.bank(it, cardCount = 1) }.first { it.keys.size == 2 }
        val card = bank.cards.single()
        val phone = phone()
        suspend fun twoFrom(key: String, minute: Int) {
            // The first message of a sender waits for a second (8.5).
            phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(3), minute, from = key))
            phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(3), minute + 1, from = key))
        }
        twoFrom(bank.keys[0], 0)
        val one = phone.data.instruments.getAll().single()
        phone.ui.archiveInstrument(one.id, true)
        val before = phone.data.rawSms.getAll().size

        twoFrom(bank.keys[1], 2)
        assertEquals("the other sender's two are on the hidden card", before + 2, phone.data.rawSms.getAll().size)
        twoFrom(bank.keys[1], 4)
        twoFrom(bank.keys[0], 6)
        assertEquals("from then on both are refused", before + 2, phone.data.rawSms.getAll().size)

        val after = phone.data.instruments.getAll()
        assertEquals("the hidden card came back as a second card: ${after.map { "${it.id.value} archived=${it.archived}" }}", listOf(one.id), after.map { it.id })
        assertEquals(Format.money(Paise(0)), phone.screens().home.spent?.amount)
    }

    @Test
    fun `a card added by hand while its message is read is one card`() = runBlocking {
        val bank = generator(9).bank(0, cardCount = 1)
        val phone = phone { listOf(bank) }
        val endings = (1000..1039).map { it.toString() }
        for (digits in endings) {
            val seen = FieldExtraction(null, null, EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, ParsedFields(amount = Paise(100), cardLast4 = digits))
            coroutineScope {
                launch(Dispatchers.Default) { phone.sms.resolver.resolve("sender:TDWTRB", seen, WORLD_NOW, RawSmsId("raw-$digits")) }
                launch(Dispatchers.Default) { phone.ui.addCard(AddCardSpec.Unlisted(bank.issuerId, InstrumentKind.CREDIT_CARD, digits)) }
            }
        }
        assertEquals("one card per ending", endings, phone.data.instruments.getAll().map { it.last4 }.sorted())
    }

    // ------------------------------------------------------------------------------------------ senders that are not banks

    /**
     * What [others] must not have done: a message told from the other side of a payment is stored nowhere; one worded
     * like a bank's is, at most, a spend or refund of its own amount on the user's card; none makes a card.
     */
    private suspend fun AnyCardPhone.otherSenderProblems(others: List<WorldGenerator.OtherSender>, cards: Collection<GenCard>): List<String> {
        val problems = mutableListOf<String>()
        val raws = data.rawSms.getAll().associateBy { it.senderHeader to it.body }
        val events = data.events.getAll().groupBy { (it.source as EventSource.Sms).rawSmsId }
        val instruments = data.instruments.getAll()
        for (o in others) for (m in o.messages) {
            val raw = raws[m.header to m.body] ?: continue
            if (m.effect == null) problems += "stored (${o.what}): ${m.body}"
            for (e in events[raw.id].orEmpty()) {
                val right = when (val want = m.effect) {
                    is Effect.Spend -> e is Spend && e.amount == want.amount
                    is Effect.Refund -> e is Refund && e.amount == want.amount
                    else -> false
                }
                if (!right) problems += "a ${o.what}'s message is ${e::class.simpleName}: ${m.body}"
                if (instruments.single { it.id == e.instrumentId }.last4 != o.card.digits) problems += "on the wrong card (${o.what}): ${m.body}"
            }
        }
        val known = cards.mapTo(HashSet()) { it.digits }
        instruments.filter { it.last4 !in known }.forEach { problems += "a card from nowhere: ${it.id.value}" }
        instruments.groupBy { it.last4 }.filterValues { it.size > 1 }.forEach { (d, all) -> problems += "$d is ${all.size} cards" }
        if (uploads.isNotEmpty()) problems += "${uploads.size} messages were sent to the backend"
        return problems
    }

    /** [world] with, for every card, a message from each of its bank's senders that says what is available on it. */
    private fun GenWorld.withAvailable(g: WorldGenerator) =
        GenWorld(seed, banks, (messages + cards.flatMap { g.availableFromEach(it, WORLD_TODAY.minusDays(4)) }).sortedBy { it.at })

    private fun GenWorld.othersFrom(g: WorldGenerator) =
        g.otherSenders(cards, messages.filter { it.effect is Effect.Spend && it.key != null }.groupBy { it.card!! })

    private fun List<GenMessage>.with(others: List<WorldGenerator.OtherSender>) = (this + others.flatMap { it.messages }).sortedBy { it.at }

    @Test
    fun `businesses that write about the user's card add nothing to any total, with no list of cards`() = runBlocking {
        for (n in listOf(14, 15, 16)) {
            val g = generator(n)
            val world = g.world(bankCount = 8).withAvailable(g)
            val others = world.othersFrom(g)
            assertTrue(others.map { it.what }.distinct().size >= 14)
            val phone = phone()

            phone.import(world.messages.with(others))

            val kept = world.keptOnImport()
            ok(phone.otherSenderProblems(others, world.cards), "what they left")
            val screens = phone.screens()
            ok(oneSenderEach(screens), "who counts before anybody was asked")
            phone.nameTheBanks(world)
            assertEquals("the banks' own messages, and only they, make the month", Format.money(spentThisMonth(kept, screens.instruments, listed = world.keys)), phone.screens().home.spent?.amount)
            ok(namingProblems(screens, world.keys + others.map { it.key }), "names")
        }
    }

    @Test
    fun `message by message, a business that writes first keeps its place until the user or the list names the bank`() = runBlocking {
        val g = generator(17)
        val world = g.world(bankCount = 6).withAvailable(g)
        // All of them before the bank's first message.
        val others = g.otherSenders(world.cards, from = LocalDate.of(2026, 10, 1))
        val phone = phone()

        others.flatMap { it.messages }.sortedBy { it.at }.forEach { phone.arrive(it) }
        world.messages.forEach { phone.arrive(it) }

        ok(phone.otherSenderProblems(others, world.cards), "what they left")
        ok(oneSenderEach(phone.screens()), "who counts before anybody was asked")
        phone.nameTheBanks(world)
        assertEquals(Format.money(spentThisMonth(world.keptOnArrival(), phone.data.instruments.getAll(), listed = world.keys)), phone.screens().home.spent?.amount)
        // The list that names the banks finds every card, whoever wrote about it first.
        phone.install(300, world.banks)
        val kept = world.keptOnArrival()
        val wrong = phone.data.instruments.getAll().mapNotNull { i ->
            val card = world.cards.single { it.digits == i.last4 }
            if (i.issuerId == card.bank.issuerId || kept.none { it.card == card }) null else "$card is under ${i.issuerId}"
        }
        ok(wrong, "cards after the list")
        assertEquals(Format.money(spentThisMonth(kept, phone.data.instruments.getAll(), listed = world.keys)), phone.screens().home.spent?.amount)
    }

    @Test
    fun `an update that reads the inbox again changes no total of a user with listed cards and history`() = runBlocking {
        for (n in listOf(18, 19)) {
            val g = generator(n)
            val world = g.world(bankCount = 8)
            val others = world.othersFrom(g)
            val phone = phone()
            phone.install(200, world.banks)
            // The history 0.1.0 has: the listed banks' messages. It passed every other sender over.
            phone.import(world.messages)
            val cardsBefore = phone.data.instruments.getAll().toSet()
            val eventsBefore = phone.data.events.getAll().toSet()
            val before = phone.screens()
            val kept = world.keptOnImport(listed = world.keys)
            assertEquals(Format.money(spentThisMonth(kept, before.instruments, listed = world.keys)), before.home.spent?.amount)

            phone.updatedFrom010()
            phone.import(world.messages.with(others))

            ok(phone.otherSenderProblems(others, world.cards), "what they left")
            val after = phone.data.instruments.getAll()
            assertEquals("no card moved, changed or came", cardsBefore, after.toSet())
            assertTrue("no event was lost", phone.data.events.getAll().containsAll(eventsBefore))
            val screens = phone.screens()
            assertEquals(before.home.spent?.amount, screens.home.spent?.amount)
            assertEquals("the ledger the screens use", before.events.map { it.id }.toSet(), screens.events.map { it.id }.toSet())
            assertEquals(before.balances.toSet(), screens.balances.toSet())
            ok(screenProblems(screens, world, kept), "what the screens say")
        }
    }

    /** On Card detail the user counts every sender of the card's bank and stops counting the others. */
    private suspend fun AnyCardPhone.nameTheBanks(world: GenWorld) {
        for (i in data.instruments.getAll()) {
            val bank = world.cards.single { it.digits == i.last4 }.bank
            val keys = screens().reporters[i.id].orEmpty().map { it.senderKey }
            if (keys.none { it in bank.keys }) continue
            keys.filter { it in bank.keys }.forEach { ui.setSenderCounted(i.id, it, true) }
            keys.filter { it !in bank.keys }.forEach { ui.setSenderCounted(i.id, it, false) }
        }
    }

    /** With no list and no answer from the user, one sender counts on each card, and the page says who is left out. */
    private fun oneSenderEach(screens: Screens): List<String> = screens.instruments.mapNotNull { i ->
        val all = screens.reporters[i.id].orEmpty()
        when {
            all.count { it.counts } != 1 -> "${i.id.value}: $all"
            (all.size > 1) != (screens.details.getValue(i.id).senders != null) -> "the page of ${i.id.value} says ${screens.details.getValue(i.id).senders} for $all"
            else -> null
        }
    }

    @Test
    fun `whatever arrives, a card's total comes from the same sender all along`() = runBlocking {
        val g = generator(21)
        val world = g.world(bankCount = 6).withAvailable(g)
        val others = g.otherSenders(world.cards)
        val phone = phone()
        val counting = HashMap<InstrumentId, String>()
        val changed = mutableListOf<String>()
        world.messages.with(others).forEachIndexed { n, m ->
            phone.arrive(m)
            if (n % 3 != 0) return@forEachIndexed
            for ((id, all) in phone.screens().reporters) {
                val now = all.single { it.counts }.senderKey
                val was = counting.put(id, now)
                if (was != null && was != now) changed += "${id.value}: $was, then $now after ${m.body}"
            }
        }
        assertTrue(counting.isNotEmpty())
        ok(changed, "the sender that counts")
    }

    private fun Instrument.brief() = "${id.value} $issuerId"
}
