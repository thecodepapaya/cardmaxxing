package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The short card names used where a row or chip has no room for "ending 4401". Synthetic data only. */
class NamesTest {
    private val f = FakeData
    private val nbsp = '\u00A0'

    private fun tight(id: InstrumentId, names: Names = Names(f.catalog, f.instruments)) = names.tight(id).replace(nbsp, ' ')

    @Test fun tightNamesKeepTheWordThatTellsCardsApart() {
        assertEquals("Aurora ··4401", tight(f.AURORA))
        assertEquals("Compass ··5566", tight(f.COMPASS))
        // Without a product the bank is the name.
        assertEquals("Meridian ··778", tight(f.SAVINGS))
        assertEquals("Northwind ··9087", tight(f.NEW_CARD))
        assertEquals("Card", tight(InstrumentId("nope")))
    }

    @Test fun tightNamesWithoutACatalog() {
        assertEquals("Card ··4401", tight(f.AURORA, Names(null, f.instruments)))
        assertEquals("Account ··778", tight(f.SAVINGS, Names(null, f.instruments)))
    }

    @Test fun aNicknameIsKeptWhole() {
        val named = f.instruments.map { if (it.id == f.AURORA) it.copy(nickname = "Travel credit") else it }
        assertEquals("Travel credit ··4401", tight(f.AURORA, Names(f.catalog, named)))
    }

    @Test fun aProductNamedOnlyByItsKindKeepsIt() {
        val catalog = f.catalog.copy(products = f.catalog.products.map { if (it.id == "nwb-aurora-credit") it.copy(shortName = "Northwind Credit Card") else it })
        assertEquals("Credit ··4401", tight(f.AURORA, Names(catalog, f.instruments)))
    }

    // ----- The one naming rule for any card of any bank (ui-design.md "Card names"). Invented banks and senders only. -----

    private val base = f.instruments.first { it.id == f.NEW_CARD }
    private val sender = IssuerKeys.forSender("TDWTRB")
    private val typed = IssuerKeys.forTypedBank("Tidewater")

    private fun card(
        issuer: String? = "nwb",
        product: String? = null,
        nickname: String? = null,
        bankName: String? = null,
        cardName: String? = null,
        kind: InstrumentKind = InstrumentKind.CREDIT_CARD,
        last4: String = "7001",
    ) = base.copy(
        id = InstrumentId("t"), kind = kind, issuerId = issuer, last4 = last4, productId = product, nickname = nickname,
        bankName = bankName, cardName = if (kind == InstrumentKind.BANK_ACCOUNT) null else cardName,
        unlisted = product == null && kind != InstrumentKind.BANK_ACCOUNT && cardName != null,
    )

    private fun names(i: Instrument, catalog: CatalogSnapshot? = f.catalog) = Names(catalog, listOf(i))
    private fun full(i: Instrument, catalog: CatalogSnapshot? = f.catalog) = names(i, catalog).full(i)

    @Test fun theFullNameIsTheFirstThatExists() {
        // 1. The nickname, whatever else is known.
        assertEquals("Travel card", full(card(product = "nwb-aurora-credit", nickname = "Travel card", cardName = "Summit")))
        // 2. The product's name on the list.
        assertEquals("Northwind Aurora Credit", full(card(product = "nwb-aurora-credit", cardName = "Summit")))
        // 3. The bank and the card name the user typed: a listed bank, then a bank the user typed.
        assertEquals("Northwind Summit", full(card(cardName = "Summit")))
        assertEquals("Tidewater Summit", full(card(issuer = typed, bankName = "Tidewater", cardName = "Summit")))
        // 4. The bank and the kind.
        assertEquals("Northwind credit card", full(card()))
        assertEquals("Tidewater debit card", full(card(issuer = typed, bankName = "Tidewater", kind = InstrumentKind.DEBIT_CARD)))
        assertEquals("Tidewater bank account", full(card(issuer = typed, bankName = "Tidewater", kind = InstrumentKind.BANK_ACCOUNT, last4 = "778")))
        // 5. The kind alone.
        assertEquals("Credit card", full(card(issuer = sender)))
        assertEquals("Debit card", full(card(issuer = null, kind = InstrumentKind.DEBIT_CARD)))
        assertEquals("Bank account", full(card(issuer = sender, kind = InstrumentKind.BANK_ACCOUNT, last4 = "778")))
    }

    @Test fun aTypedCardNameThatStartsWithTheBankDoesNotSayItTwice() {
        assertEquals("Tidewater Summit", full(card(issuer = typed, bankName = "Tidewater", cardName = "Tidewater Summit")))
        assertEquals("tidewater summit", full(card(issuer = typed, bankName = "Tidewater", cardName = "tidewater summit")))
        assertEquals("Northwind Summit", full(card(cardName = "Northwind Summit")))
        // Only a whole word counts as the bank's name.
        assertEquals("Tide Tidewater Summit", full(card(issuer = IssuerKeys.forTypedBank("Tide"), bankName = "Tide", cardName = "Tidewater Summit")))
        // With no bank known the typed card name stands alone.
        assertEquals("Summit", full(card(issuer = sender, cardName = "Summit")))
    }

    @Test fun theBankIsTheListsNameThenTheTypedOneAndNeverTheSender() {
        // The list's short name wins over what was typed.
        assertEquals("Northwind", names(card(bankName = "My Northwind")).bankName(card(bankName = "My Northwind")))
        assertEquals("Tidewater", names(card(issuer = typed, bankName = " Tidewater ")).bankName(card(issuer = typed, bankName = " Tidewater ")))
        val found = card(issuer = sender)
        assertNull(names(found).bankName(found))
        assertNull(names(found).issuerName(found))
        for (text in listOf(names(found).full(found), names(found).withEnding(found), names(found).short(found), names(found).tight(found.id))) {
            assertFalse(text, text.contains("TDWTRB", ignoreCase = true))
        }
        // With no list on the phone a listed bank has no name yet.
        assertNull(Names(null, listOf(card())).bankName(card()))
        assertEquals("Credit card", full(card(), catalog = null))
    }

    @Test fun aProductTheListDoesNotHoldCountsAsNone() {
        val stale = card(product = "nwb-gone-credit")
        assertNull(names(stale).product(stale))
        assertEquals("Northwind credit card", full(stale))
        assertEquals("Northwind ··7001", tight(stale.id, names(stale)))
        assertTrue("it is asked about again", names(stale).needsAnswer(stale))
        // The stored id is kept: with no list on the phone the card is taken as it stands.
        assertFalse(Names(null, listOf(stale)).needsAnswer(stale))
        assertEquals("nwb-gone-credit", stale.productId)
    }

    @Test fun aCardNeedsAnAnswerUntilItHasOneEitherWay() {
        fun needs(i: Instrument, catalog: CatalogSnapshot? = f.catalog) = names(i, catalog).needsAnswer(i)
        assertTrue(needs(card()))
        assertTrue(needs(card(issuer = sender)))
        assertTrue("the sheet has an answer with no list at all", needs(card(issuer = sender), catalog = null))
        assertFalse(needs(card(product = "nwb-aurora-credit")))
        assertFalse("the user said it is not listed", needs(card().copy(unlisted = true)))
        assertFalse(needs(card().copy(archived = true)))
        assertFalse(needs(card(kind = InstrumentKind.BANK_ACCOUNT, last4 = "778")))
    }

    @Test fun aBankOnlyTheAppsOwnListKnowsIsNamedByIt() {
        fun named(i: Instrument, catalog: CatalogSnapshot? = f.catalog) = Names(catalog, listOf(i)) { id -> mapOf("tidewater" to "Tidewater", "nwb" to "Not this")[id] }
        val found = card(issuer = "tidewater")
        for (list in listOf(f.catalog, null)) {
            assertEquals("Tidewater", named(found, list).issuerLine(found))
            assertEquals("Tidewater credit card", named(found, list).full(found))
            assertNull(named(found, list).senderCaption(found))
        }
        assertTrue("the list of cards still does not have the bank", named(found).bankNotListed(found))
        // The catalog's name and the user's own word come first.
        assertEquals("Northwind", named(card()).bankName(card()))
        val typedOver = found.copy(bankName = "My bank")
        assertEquals("My bank", named(typedOver).bankName(typedOver))
        assertNull(named(card(issuer = sender)).bankName(card(issuer = sender)))
    }

    @Test fun aCardWithNoBankYetCarriesTheSenderCaption() {
        val found = card(issuer = sender)
        assertEquals("Found in your messages", names(found).senderCaption(found))
        assertEquals("Found in your messages", names(found).issuerLine(found))
        // Once the user says which bank it is, the caption goes.
        val named = found.copy(bankName = "Tidewater")
        assertNull(names(named).senderCaption(named))
        assertEquals("Tidewater", names(named).issuerLine(named))
        // A listed bank, a typed bank and a card with no issuer at all have none.
        assertNull(names(card()).senderCaption(card()))
        assertEquals("Northwind", names(card()).issuerLine(card()))
        assertNull(names(card(issuer = null)).issuerLine(card(issuer = null)))
        // A sender the list has since given a bank is that bank's.
        val listed = f.catalog.copy(issuers = f.catalog.issuers + f.catalog.issuers.first().copy(id = sender, shortName = "Tidewater"))
        assertNull(Names(listed, listOf(found)).senderCaption(found))
    }

    @Test fun shortAndTightNamesDropTheBank() {
        val summit = card(issuer = typed, bankName = "Tidewater", cardName = "Summit")
        assertEquals("Summit", names(summit).short(summit))
        assertEquals("Summit ending 7001", names(summit).shortWithDigits(summit.id))
        assertEquals("Summit ··7001", tight(summit.id, names(summit)))
        val debit = card(issuer = typed, bankName = "Tidewater", cardName = "Tidewater Harbour Debit", kind = InstrumentKind.DEBIT_CARD)
        assertEquals("Harbour Debit", names(debit).short(debit))
        assertEquals("Harbour ··7001", tight(debit.id, names(debit)))
        // A name that is only the bank and the kind is already as short as it gets; tight it is the bank.
        val plain = card(issuer = typed, bankName = "Tidewater")
        assertEquals("Tidewater credit card", names(plain).short(plain))
        assertEquals("Tidewater ··7001", tight(plain.id, names(plain)))
        val found = card(issuer = sender)
        assertEquals("Card ··7001", tight(found.id, names(found)))
        // A card name that is nothing but the bank's name stays whole.
        val same = card(issuer = typed, bankName = "Tidewater", cardName = "Tidewater")
        assertEquals("Tidewater", names(same).short(same))
    }

    @Test fun textWithNoGlyphBesideItSaysTheEnding() {
        val summit = card(issuer = typed, bankName = "Tidewater", cardName = "Summit")
        assertEquals("Tidewater Summit ending 7001", names(summit).withEnding(summit))
        assertEquals("Tidewater Summit ending 7001", names(summit).withEnding(summit.id))
        assertEquals("Tidewater Summit ending 7001", names(summit).of(summit))
        assertEquals("Tidewater Summit ending\u00A07001", Names.keepEnding(names(summit).withEnding(summit)))
        assertEquals("Tidewater Summit", Names.keepEnding("Tidewater Summit"))
        assertEquals("Northwind Aurora Credit ending 4401", Names(f.catalog, f.instruments).withEnding(f.AURORA))
        // The older way of asking gives the same words.
        assertEquals("Tidewater Summit ending 7001", Format.instrumentName(summit, null, "Tidewater"))
        assertEquals("Northwind credit card ending 7001", Format.instrumentName(card(), null, "Northwind"))
        assertEquals("Credit card ending 7001", Format.instrumentName(card(), null, null))
    }

    @Test fun anAccountIsShownByItsLastFourUnlessAnotherOfItsBankSharesThem() {
        val long = card(kind = InstrumentKind.BANK_ACCOUNT, last4 = "991301")
        assertEquals("Northwind bank account ending 1301", names(long).withEnding(long))
        assertEquals("Northwind ··1301", tight(long.id, names(long)))
        assertEquals("301", names(long.copy(last4 = "301")).ending(long.copy(last4 = "301")))

        val twin = long.copy(id = InstrumentId("twin"), last4 = "881301")
        val either = long.copy(id = InstrumentId("either"), last4 = "1301")
        val elsewhere = long.copy(id = InstrumentId("elsewhere"), issuerId = "lsb")
        val n = Names(f.catalog, listOf(long, twin, either, elsewhere))
        assertEquals(listOf("991301", "881301", "1301", "1301"), listOf(long, twin, either, elsewhere).map(n::ending))
    }

    @Test fun aCardThatIsGoneIsNeverCalledUnknown() {
        val names = Names(f.catalog, f.instruments)
        val gone = InstrumentId("nope")
        for (text in listOf(names.of(gone), names.full(gone), names.short(gone), names.shortWithDigits(gone), names.tight(gone), names.withEnding(gone))) {
            assertTrue(text, text.isNotBlank())
            assertFalse(text, text.contains("unknown", ignoreCase = true))
        }
    }

    /**
     * Every instrument that can exist, by construction: each kind, under a listed bank, a bank the list has dropped, a
     * sender, a typed bank and no issuer; with and without a product (also one the list dropped), nickname, typed
     * bank and typed card name; against the full list, an empty one and none. No name is blank, says "Unknown", shows
     * an issuer key, or guesses a bank from the sender.
     */
    @Test fun noGeneratedInstrumentIsEverUnknown() {
        val catalogs = listOf(f.catalog, f.catalog.copy(issuers = emptyList(), products = emptyList(), benefitRules = emptyList(), cardProgrammes = emptyList(), senders = emptyList()), null)
        val issuers = listOf("nwb", "zzz-dropped", sender, IssuerKeys.forSender("ZZTEST"), typed, null)
        val products = listOf(null, "nwb-aurora-credit", "zzz-dropped-card")
        val nicknames = listOf(null, "", "  ", "Travel card")
        val bankNames = listOf(null, "", "Tidewater")
        val cardNames = listOf(null, "", "Summit", "Tidewater Summit")
        var seen = 0
        for (kind in InstrumentKind.entries) for (issuer in issuers) for (product in products) for (nick in nicknames) for (bank in bankNames) for (name in cardNames) {
            val account = kind == InstrumentKind.BANK_ACCOUNT
            if (account && (product != null || name != null)) continue
            val i = base.copy(
                id = InstrumentId("g$seen"), kind = kind, issuerId = issuer, last4 = if (account) "778" else "7001",
                productId = product, nickname = nick, bankName = bank, cardName = name,
            )
            for (catalog in catalogs) {
                val n = Names(catalog, listOf(i))
                val texts = listOf(n.full(i), n.of(i), n.withEnding(i), n.short(i), n.shortWithDigits(i.id), n.tightName(i), n.tight(i.id)) +
                    listOfNotNull(n.issuerLine(i), n.bankName(i))
                for (text in texts) {
                    val where = "$kind issuer=$issuer product=$product nick=$nick bank=$bank name=$name catalog=${catalog != null}: '$text'"
                    assertTrue(where, text.isNotBlank())
                    assertFalse(where, text.contains("unknown", ignoreCase = true))
                    assertFalse(where, text.contains("sender:") || text.contains("user:"))
                }
                // The sender shows only in its own caption, never as a bank or in a name.
                (texts - listOfNotNull(n.senderCaption(i)).toSet()).forEach { assertFalse(it, it.contains("TDWTRB") || it.contains("ZZTEST")) }
                assertTrue(n.of(i).endsWith(if (account) "ending 778" else "ending 7001"))
            }
            seen++
        }
        assertTrue("generated $seen", seen > 1000)
    }
}
