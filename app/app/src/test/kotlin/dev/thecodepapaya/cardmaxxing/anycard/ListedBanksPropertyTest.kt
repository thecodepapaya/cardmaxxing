package dev.thecodepapaya.cardmaxxing.anycard

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.instrumentKind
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
 * The reverse of [AnyBankAnyCardPropertyTest]: the same properties for banks the list of cards holds, so reading any
 * bank did not cost the listed ones anything. The banks are the three of the shared sample snapshot (which have real
 * rules) and generated ones the list knows by name only (P37).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ListedBanksPropertyTest {
    @get:Rule val seeds = WorldSeeds()
    private val app: Application = RuntimeEnvironment.getApplication()
    private val phones = mutableListOf<AnyCardPhone>()

    private fun phone() = AnyCardPhone(app).also { phones += it }

    @After
    fun close() = phones.forEach { it.close() }

    private fun ok(problems: List<String>, what: String) = assertTrue("$what: ${problems.report()}", problems.isEmpty())

    /** The sample snapshot's own banks, with a generated card of each kind the list has a card for, and an account. */
    private fun sampleBanks(g: WorldGenerator): List<GenBank> = listOf(
        g.listedBank(900, "Northwind Bank Ltd", "Northwind", "nwb", listOf("NWBANK", "NWBCRD"), listOf(InstrumentKind.CREDIT_CARD, InstrumentKind.CREDIT_CARD, InstrumentKind.BANK_ACCOUNT)),
        g.listedBank(901, "Lakeshore Bank Ltd", "Lakeshore", "lsb", listOf("LKSBNK", "LKSCRD"), listOf(InstrumentKind.CREDIT_CARD, InstrumentKind.BANK_ACCOUNT)),
        g.listedBank(902, "Meridian Bank Ltd", "Meridian", "mrb", listOf("MRDBNK"), listOf(InstrumentKind.DEBIT_CARD, InstrumentKind.BANK_ACCOUNT)),
    )

    private class Listed(val world: GenWorld, val generated: List<GenBank>, val sample: List<GenBank>)

    private fun listedWorld(n: Int, generatedBanks: Int = 10): Listed {
        val g = WorldGenerator(seeds.use(ANY_CARD_SEED + n), GenCatalog.sampleKeys)
        val generated = (0 until generatedBanks).map { g.bank(it) }
        val sample = sampleBanks(g)
        return Listed(GenWorld(ANY_CARD_SEED + n, generated + sample, g.messages(generated + sample)), generated, sample)
    }

    @Test
    fun `the list's own banks are read from their first message, bills included, and filed under the bank`() = runBlocking {
        val l = listedWorld(20)
        val world = l.world
        val phone = phone()
        phone.install(400, l.generated)

        phone.import(world.messages)

        // A listed sender is known from the start: nothing has to be learned, and no bill waits for a transaction.
        val kept = world.keptOnImport(listed = world.keys)
        assertEquals(world.messages.filter { it.effect != null && it.key != null }, kept)
        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK, expectLearned = emptySet()), "what the import left")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        for (i in screens.instruments) {
            val bank = world.banks.single { it.issuerId == i.issuerId }
            val row = screens.cards.find(i.id.value)!!
            assertEquals(bank.shortName, row.issuer)
            assertNull(row.senderCaption)
            if (!i.isCard) continue
            // "Which card is this?" offers the bank's own cards of that kind first, and never asks which bank.
            val asking = screens.cards.asking(i.id.value)!!
            assertEquals(bank.issuerId, asking.bankId)
            val own = screens.catalog.products.filter { it.issuerId == bank.issuerId && it.instrumentKind() == i.kind }.map { it.id }
            assertEquals("${i.id.value}: the bank's cards", own.toSet(), asking.cardsOf(asking.banks.single { it.issuerId == bank.issuerId }).map { it.productId }.toSet())
        }
    }

    @Test
    fun `message by message, a listed bank's bill is kept before any transaction`() = runBlocking {
        val l = listedWorld(21, generatedBanks = 8)
        val world = l.world
        val phone = phone()
        phone.install(400, l.generated)
        val kept = world.keptOnArrival(listed = world.keys)
        val keptSet = kept.toSet()

        val wrong = world.messages.mapNotNull { m ->
            val out = phone.arrive(m)
            if ((out !is ParseOutcome.Ignored) == (m in keptSet)) null else "${m.what} ${m.header} | ${m.body} -> $out"
        }

        ok(wrong, "each arrival")
        assertEquals(world.keptOnImport(listed = world.keys), kept)
        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK, expectLearned = emptySet()), "what the arrivals left")
        ok(screenProblems(phone.screens(), world, kept), "what the screens say")
    }

    @Test
    fun `a listed card matched to the list gets its benefits, and one known by name only gets none and says so`() = runBlocking {
        val l = listedWorld(22, generatedBanks = 6)
        val world = l.world
        val phone = phone()
        val catalog = phone.install(400, l.generated)
        phone.import(world.messages)
        val kept = world.keptOnImport(listed = world.keys)

        // "This is my card" for every card: the first card the list has for its bank and kind.
        val chosen = world.cards.filter { it.kind != InstrumentKind.BANK_ACCOUNT }.mapNotNull { card ->
            val i = phone.data.instruments.getAll().of(card).singleOrNull() ?: return@mapNotNull null
            val product = catalog.products.first { it.issuerId == card.bank.issuerId && it.instrumentKind() == card.kind }
            assertEquals(i.id, phone.ui.chooseProduct(i.id, product.id))
            i.id to product
        }
        assertTrue(chosen.size > 8)

        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK, expectLearned = emptySet()), "after choosing")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "what the screens say")
        assertEquals(0, screens.home.unmappedCards)
        assertTrue(screens.cards.newlyDetected.isEmpty())
        val withRules = catalog.benefitRules.mapTo(HashSet()) { it.productId }
        val listedOnBenefits = (screens.benefits.loungeEntitlements + screens.benefits.otherBenefits).mapTo(HashSet()) { it.instrumentId }
        for ((id, product) in chosen) {
            val page = screens.details.getValue(id)
            assertEquals(product.shortName, screens.names.full(screens.instruments.single { it.id == id }))
            if (product.id in withRules) {
                assertTrue("${product.id} has rules: its card has benefits", page.benefits.isNotEmpty() && id in listedOnBenefits)
            } else {
                assertTrue("${product.id} is known by name only: no benefit is made up for it", page.benefits.isEmpty() && id !in listedOnBenefits)
            }
            assertTrue(!page.needsMapping && !page.unlisted)
        }
        assertTrue("some card had rules", chosen.any { it.second.id in withRules })
    }

    @Test
    fun `a listed card is one card whether it is added by hand before or after its messages`() = runBlocking {
        val l = listedWorld(23, generatedBanks = 8)
        val world = l.world
        val cards = world.cards.filter { it.kind != InstrumentKind.BANK_ACCOUNT }
        val (first, later) = cards.withIndex().partition { it.index % 2 == 0 }.let { (a, b) -> a.map { it.value } to b.map { it.value } }
        val phone = phone()
        val catalog = phone.install(400, l.generated)
        fun productOf(card: GenCard) = catalog.products.first { it.issuerId == card.bank.issuerId && it.instrumentKind() == card.kind }
        val mine = first.associateWith { (phone.ui.addCard(AddCardSpec.Listed(productOf(it).id, it.digits)) as AddCardResult.Added).id }

        phone.import(world.messages)
        val kept = world.keptOnImport(listed = world.keys)
        val results = later.associateWith { phone.ui.addCard(AddCardSpec.Listed(productOf(it).id, it.digits)) }

        val instruments = phone.data.instruments.getAll()
        val wrong = cards.mapNotNull { card ->
            val found = instruments.withDigitsOf(card)
            val seen = kept.any { it.card == card && it.effect != Effect.KeptUnread }
            when {
                found.size != 1 -> "$card: ${found.size} cards ${found.map { it.id.value }}"
                found.single().productId != productOf(card).id -> "$card has product ${found.single().productId}"
                found.single().issuerId != card.bank.issuerId -> "$card is under ${found.single().issuerId}"
                card in first && found.single().id != mine.getValue(card) -> "$card: the hand-added card was replaced"
                // A card the messages had found takes the product and counts as added; it is never a second card.
                card in later && seen && (results.getValue(card) as? AddCardResult.Added)?.id != found.single().id -> "$card: ${results.getValue(card)}"
                else -> null
            }
        }
        ok(wrong, "one card per ending")
        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK, expectLearned = emptySet()), "the ledger")
        ok(screenProblems(phone.screens(), world, kept), "what the screens say")
    }

    @Test
    fun `a P message is never read, also from a sender the list calls promotional`() = runBlocking {
        val l = listedWorld(24, generatedBanks = 2)
        val phone = phone()
        phone.install(400, l.generated)
        val g = WorldGenerator(seeds.use(ANY_CARD_SEED + 240), GenCatalog.sampleKeys)
        val card = l.sample.first().cards.first()

        // NWBOFR is the sample list's promotional sender for Northwind.
        for (header in listOf("AD-NWBOFR-P", "NWBOFR-P", "vm-nwbofr-p")) {
            val m = g.laterSpend(card, WORLD_TODAY.minusDays(2)).copy(header = header)
            assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), phone.arrive(m))
        }
        assertTrue(phone.data.rawSms.getAll().isEmpty() && phone.data.instruments.getAll().isEmpty() && phone.data.learnedSenders.keys().isEmpty())
    }
}
