package dev.thecodepapaya.cardmaxxing.net

import android.app.Application
import dev.thecodepapaya.cardmaxxing.anycard.ANY_CARD_SEED
import dev.thecodepapaya.cardmaxxing.anycard.AnyCardPhone
import dev.thecodepapaya.cardmaxxing.anycard.Filing
import dev.thecodepapaya.cardmaxxing.anycard.GenWorld
import dev.thecodepapaya.cardmaxxing.anycard.WorldGenerator
import dev.thecodepapaya.cardmaxxing.anycard.WorldSeeds
import dev.thecodepapaya.cardmaxxing.anycard.ledgerProblems
import dev.thecodepapaya.cardmaxxing.anycard.of
import dev.thecodepapaya.cardmaxxing.anycard.report
import dev.thecodepapaya.cardmaxxing.anycard.screenProblems
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerification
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
 * The shared snapshot whose cards are known by name only (P37, `catalog/known-product-snapshot.json`): two cards
 * with no benefit rule, one bank with no card at all, beside one card that has a rule. The app must accept it as
 * signed, and a card matched to a name-only product must show no benefit and say so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KnownProductSnapshotTest {
    @get:Rule val seeds = WorldSeeds()
    private val app: Application = RuntimeEnvironment.getApplication()
    private val bytes = Fixtures.bytes("catalog/known-product-snapshot.json")
    private val envelope = CoreJson.decodeFromString(SignatureEnvelope.serializer(), Fixtures.bytes("catalog/known-product-snapshot.sig.json").toString(Charsets.UTF_8))
    private val phones = mutableListOf<AnyCardPhone>()

    @After
    fun close() = phones.forEach { it.close() }

    private fun ok(problems: List<String>, what: String) = assertTrue("$what: ${problems.report()}", problems.isEmpty())

    @Test
    fun `the app's verifier accepts it, with its name-only cards and its bank without cards`() {
        val verified = SignedSnapshotVerifier(Fixtures.testKeys).verify(bytes, envelope, null)

        assertTrue("$verified", verified is SnapshotVerification.Valid)
        val snapshot = (verified as SnapshotVerification.Valid).snapshot
        val withRules = snapshot.benefitRules.mapTo(HashSet()) { it.productId }
        assertEquals(setOf("nwb-aurora-credit"), withRules)
        assertEquals(setOf("mrd-compass-debit", "nwb-zenith-credit"), snapshot.products.map { it.id }.toSet() - withRules)
        assertTrue("a bank with no card", snapshot.issuers.any { issuer -> snapshot.products.none { it.issuerId == issuer.id } })
        // An older list never replaces a newer one.
        assertTrue(SignedSnapshotVerifier(Fixtures.testKeys).verify(bytes, envelope, snapshot.snapshotVersion) !is SnapshotVerification.Valid)
    }

    @Test
    fun `a card matched to a name-only product shows no benefit and no prompt, and the bank without cards still files its card`() = runBlocking {
        val phone = AnyCardPhone(app).also { phones += it }
        val catalog = phone.installSigned(bytes, envelope)
        val g = WorldGenerator(seeds.use(ANY_CARD_SEED + 60), catalog.senders.mapTo(HashSet()) { it.key })
        val northwind = g.listedBank(0, "Northwind Bank", "Northwind", "nwb", listOf("NWBANK", "NWBTDX"), listOf(InstrumentKind.CREDIT_CARD, InstrumentKind.CREDIT_CARD))
        val meridian = g.listedBank(1, "Meridian Bank", "Meridian", "mrd", listOf("MRDNBK"), listOf(InstrumentKind.DEBIT_CARD))
        val tidewater = g.listedBank(2, "Tidewater Small Finance Bank", "Tidewater", "tdw", listOf("TDWTRB"), listOf(InstrumentKind.CREDIT_CARD, InstrumentKind.BANK_ACCOUNT))
        val banks = listOf(northwind, meridian, tidewater)
        val world = GenWorld(ANY_CARD_SEED + 60, banks, g.messages(banks))

        phone.import(world.messages)

        val kept = world.keptOnImport(listed = world.keys)
        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK, expectLearned = emptySet()), "what the import left")
        val before = phone.screens()
        ok(screenProblems(before, world, kept), "the screens before any answer")
        suspend fun idOf(bank: Int, card: Int) = phone.data.instruments.getAll().of(banks[bank].cards[card]).single().id
        val aurora = idOf(0, 0)
        val zenith = idOf(0, 1)
        val compass = idOf(1, 0)
        val tide = idOf(2, 0)
        // The bank the list has no card for is still a bank the phone knows: its card is filed and named under it,
        // and "Which card is this?" does not ask which bank.
        assertEquals("Tidewater", before.cards.find(tide.value)!!.issuer)
        assertNull(before.cards.find(tide.value)!!.senderCaption)
        assertTrue(!before.cards.asking(tide.value)!!.askBank)
        assertTrue(before.cards.asking(tide.value)!!.mappingOptions.none { o -> catalog.products.single { it.id == o.productId }.issuerId == "tdw" })

        assertEquals(aurora, phone.ui.chooseProduct(aurora, "nwb-aurora-credit"))
        assertEquals(zenith, phone.ui.chooseProduct(zenith, "nwb-zenith-credit"))
        assertEquals(compass, phone.ui.chooseProduct(compass, "mrd-compass-debit"))
        assertEquals(tide, phone.ui.markUnlisted(tide, cardName = "Zephyr"))

        ok(phone.ledgerProblems(world, kept, Filing.BY_LISTED_BANK, expectLearned = emptySet()), "after the answers")
        val screens = phone.screens()
        ok(screenProblems(screens, world, kept), "the screens after the answers")
        assertEquals(0, screens.home.unmappedCards)
        assertEquals(0, screens.benefits.unmappedCards)
        assertTrue(screens.cards.newlyDetected.isEmpty())
        val onBenefits = (screens.benefits.loungeEntitlements + screens.benefits.otherBenefits).mapTo(HashSet()) { it.instrumentId }
        val onHome = screens.home.benefitTotals.flatMap { it.byCard }.mapTo(HashSet()) { it.instrumentId }
        for (id in listOf(zenith, compass, tide)) {
            val page = screens.details.getValue(id)
            assertTrue("${id.value}: no benefit is made up for a card with no rule", page.benefits.isEmpty() && id !in onBenefits && id !in onHome)
            assertTrue("${id.value}: answered, so nothing asks again", !page.needsMapping)
        }
        assertTrue(screens.names.full(screens.instruments.single { it.id == zenith }).contains("Zenith"))
        assertTrue(screens.names.full(screens.instruments.single { it.id == compass }).contains("Compass"))
        assertEquals("Tidewater Zephyr", screens.names.full(screens.instruments.single { it.id == tide }))
        // The one card with a rule still has its benefit.
        assertTrue(screens.details.getValue(aurora).benefits.isNotEmpty() && onBenefits == setOf(aurora))
    }

    @Test
    fun `with only name-only cards matched, Benefits says no benefits listed yet`() = runBlocking {
        val phone = AnyCardPhone(app).also { phones += it }
        val catalog = phone.installSigned(bytes, envelope)
        val g = WorldGenerator(seeds.use(ANY_CARD_SEED + 61), catalog.senders.mapTo(HashSet()) { it.key })
        val northwind = g.listedBank(0, "Northwind Bank", "Northwind", "nwb", listOf("NWBANK"), listOf(InstrumentKind.CREDIT_CARD))
        val meridian = g.listedBank(1, "Meridian Bank", "Meridian", "mrd", listOf("MRDNBK"), listOf(InstrumentKind.DEBIT_CARD))
        val banks = listOf(northwind, meridian)
        val world = GenWorld(ANY_CARD_SEED + 61, banks, g.messages(banks))
        phone.import(world.messages)
        val zenith = phone.data.instruments.getAll().of(northwind.cards[0]).single().id
        val compass = phone.data.instruments.getAll().of(meridian.cards[0]).single().id

        phone.ui.chooseProduct(zenith, "nwb-zenith-credit")
        phone.ui.chooseProduct(compass, "mrd-compass-debit")

        val screens = phone.screens()
        ok(screenProblems(screens, world, world.keptOnImport(listed = world.keys)), "the screens")
        assertTrue("\"No benefits listed yet\", not a prompt", screens.benefits.catalogReady && screens.benefits.isEmpty && screens.benefits.hasCards && screens.benefits.unmappedCards == 0)
        assertTrue(screens.home.benefitTotals.all { it.byCard.isEmpty() })
    }
}
