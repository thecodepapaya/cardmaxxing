package dev.thecodepapaya.cardmaxxing.anycard

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.home.AttentionKind
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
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
    private val app: Application = RuntimeEnvironment.getApplication()
    private val phones = mutableListOf<AnyCardPhone>()

    private fun phone() = AnyCardPhone(app).also { phones += it }

    @After
    fun close() = phones.forEach { it.close() }

    private fun generator(n: Int, reserved: Set<String> = emptySet()) = WorldGenerator(ANY_CARD_SEED + n, GenCatalog.sampleKeys + reserved)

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

        assertNull(phone.activeCatalog())
        val kept = world.keptOnImport()
        assertTrue("a world worth testing: ${kept.size} of ${world.messages.size}", kept.size > 100 && world.dropped.size > 60)
        ok(phone.ledgerProblems(world, kept, Filing.BY_SENDER, expectLearned = learnedBy(kept)), "what the import left")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        // Nobody has named these banks: each card says where it came from, and asks which card it is.
        for (i in screens.instruments) {
            val key = IssuerKeys.senderOf(i.issuerId)!!
            val row = screens.cards.find(i.id.value)!!
            assertEquals(Format.fromSender(key), row.senderCaption)
            assertNull(row.issuer)
            assertEquals(Format.fromSender(key), screens.details.getValue(i.id).issuerLine)
            if (i.isCard) assertTrue(row.needsMapping && row.askBank && row.mappingOptions.isEmpty())
        }
        assertFalse(screens.benefits.catalogReady)
        assertTrue(screens.benefits.loungeEntitlements.isEmpty() && screens.benefits.otherBenefits.isEmpty() && screens.offers.isEmpty())
    }

    @Test
    fun `message by message with no list of cards, a bank is read from its first transaction on`() = runBlocking {
        val world = generator(2).world(bankCount = 12)
        val phone = phone()
        val kept = world.keptOnArrival()
        val keptSet = kept.toSet()

        val wrong = world.messages.mapNotNull { m ->
            val out = phone.arrive(m)
            val stored = out !is ParseOutcome.Ignored
            when {
                stored != (m in keptSet) -> "${m.what} ${m.header} | ${m.body} -> $out"
                out is ParseOutcome.Ignored && out.reason == IgnoreReason.ALREADY_STORED -> "stored twice: ${m.body}"
                else -> null
            }
        }

        ok(wrong, "each arrival")
        // A bill that came before its bank's first transaction is not kept this way; the import is what goes back for it.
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
        val phone = phone()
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
        // The question can be answered: with a card of the list (any bank's), or "not listed".
        for (i in cards) {
            val row = screens.cards.asking(i.id.value)
            assertTrue("${i.id.value} can be answered for", row != null && row.askBank && row.banks.isNotEmpty() && row.mappingOptions.isNotEmpty())
        }

        // "My card isn't listed", with the bank and the name on the card, for every one of them.
        for (card in world.cards.filter { it.kind != InstrumentKind.BANK_ACCOUNT }) {
            val i = screens.instruments.of(card).single()
            assertEquals(i.id, phone.ui.markUnlisted(i.id, cardName = "Zephyr", bank = BankRef.Typed(card.bank.name)))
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
            assertEquals("${card.bank.name} Zephyr", after.names.full(i))
            assertEquals(card.bank.name, after.cards.find(i.id.value)!!.issuer)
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
        dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec.Unlisted(BankRef.Typed(card.bank.name), kind, card.digits, cardName = name)

    private fun otherKind(kind: InstrumentKind) = if (kind == InstrumentKind.CREDIT_CARD) InstrumentKind.DEBIT_CARD else InstrumentKind.CREDIT_CARD

    @Test
    fun `a card added by hand before its messages is the one card they join`() = runBlocking {
        val world = cardsWorld(5)
        val phone = phone()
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
                found.single().bankName != card.bank.name || found.single().cardName != "Zephyr" -> "$card lost what the user typed: ${found.single()}"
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
        val phone = phone()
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
                now.single().bankName != card.bank.name || now.single().cardName != "Zephyr" || !now.single().unlisted -> "$card did not take what the user said: ${now.single()}"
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
        val phone = phone()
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
        val phone = phone()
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
                0 -> phone.ui.markUnlisted(id, cardName = "Zephyr")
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
            val bank = world.banks.single { b -> IssuerKeys.senderOf(was.issuerId) in b.keys }
            val now = instrumentsAfter.getValue(was.id)
            if (now == was.copy(issuerId = bank.issuerId)) null else "${was.id.value}: was $was, is $now"
        }
        ok(moved, "every card moved and kept what it had")
        assertEquals(eventsBefore, phone.data.events.getAll().toSet())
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
            assertEquals(offer.card.issuerId, offer.bank?.id)
            assertTrue(screens.details.getValue(offer.card.id).canLookAgain)
        }
        assertTrue(screens.home.attention.any { it.kind == AttentionKind.NOW_LISTED })
        assertEquals(screens.offers.first().card.id, screens.cards.nowListed?.id)
        // A card still waiting for an answer is asked about with its own bank's cards first.
        for (card in cards - saidNotListed.toSet()) {
            val i = screens.instruments.of(card).single()
            val product = GenCatalog.products(card.bank).single { it.kind == card.kind }
            val row = screens.cards.asking(i.id.value)!!
            assertEquals(product.id, row.mappingOptions.first().productId)
            assertTrue(row.mappingOptions.first().sameIssuer && !row.askBank)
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
    fun `a card added by hand under a typed bank moves to the listed bank with its next message`() = runBlocking {
        val world = cardsWorld(9, banks = 8)
        val phone = phone()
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

    @Ignore("finding 1: a card added by hand under a typed bank stays under user:<bank> when a list naming its sender is installed; it moves only at its next message (sms/RepositoryStores.kt rekeyForCatalog)")
    @Test
    fun `a card added by hand under a typed bank moves to the listed bank as soon as the list arrives`() = runBlocking {
        val world = cardsWorld(10, banks = 8)
        val phone = phone()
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
        assertEquals(Format.money(spentThisMonth(counted)), screens.home.spent?.amount)
        ok(namingProblems(screens, world.keys), "names")
        assertEquals(hidden.size, screens.cards.archived.size)
        // Its messages are still read, onto the hidden card: no second card appears.
        val g = generator(120)
        hidden.forEach { card ->
            val key = IssuerKeys.senderOf(screens.instruments.of(card).single().issuerId)!!
            assertTrue(phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(1), from = key)) is ParseOutcome.Parsed)
        }
        assertEquals(screens.instruments.toSet(), phone.data.instruments.getAll().toSet())
        assertEquals(Format.money(spentThisMonth(counted)), phone.screens().home.spent?.amount)
    }

    @Ignore("finding 2: a hidden card of an unlisted bank comes back as a second, visible card when the bank's other sender writes about it; the join of 8.7 step 3 skips archived cards (sms/StoreInstrumentResolver.kt:91)")
    @Test
    fun `a hidden card stays one card when its bank writes from its other sender`() = runBlocking {
        // The smallest case: one bank nobody lists, two sender keys, one account.
        val g = generator(13)
        val bank = generateSequence(0) { it + 1 }.map { g.bank(it, cardCount = 1) }.first { it.keys.size == 2 }
        val card = bank.cards.single()
        val phone = phone()
        assertTrue(phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(3), 0, from = bank.keys[0])) is ParseOutcome.Parsed)
        // Not hidden: the other sender's message joins the same card (8.7 step 3).
        assertTrue(phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(3), 1, from = bank.keys[1])) is ParseOutcome.Parsed)
        val one = phone.data.instruments.getAll().single()
        phone.ui.archiveInstrument(one.id, true)

        assertTrue(phone.arrive(g.laterSpend(card, WORLD_TODAY.minusDays(2), 2, from = bank.keys[1])) is ParseOutcome.Parsed)

        val after = phone.data.instruments.getAll()
        assertEquals("the hidden card came back as a second card: ${after.map { "${it.id.value} archived=${it.archived}" }}", listOf(one.id), after.map { it.id })
        assertEquals(Format.money(Paise(0)), phone.screens().home.spent?.amount)
    }

    private fun Instrument.brief() = "${id.value} $issuerId"
}
