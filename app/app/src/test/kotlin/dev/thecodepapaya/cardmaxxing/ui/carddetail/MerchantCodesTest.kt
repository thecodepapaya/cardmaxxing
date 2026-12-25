package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Merchant category codes on Card detail (data-pack.md section 9), with the golden pack's small table. */
class MerchantCodesTest {
    private val table = TestPacks.pack().mcc

    private fun list(categories: List<String>, codes: List<String>, worded: Boolean = false, counted: List<String> = emptyList()) =
        MerchantCodes.list(categories, codes, table, worded, counted) { it.replaceFirstChar(Char::uppercase) }

    @Test fun codesGoWithTheirCategoryAndTheRestAreNamed() {
        assertEquals(listOf("Fuel (5541)", "Rent"), list(listOf("rent", "fuel"), listOf("5541")))
        assertEquals(listOf("Fuel (code 5541)"), list(listOf("fuel"), listOf("5541"), worded = true))
        val name = table.lookup("8999")!!.name
        assertEquals("a code of no category, and one no table knows", listOf("$name (8999)", "code 9999").sorted(), list(emptyList(), listOf("8999", "9999")))
        assertEquals("a printed range is one item", listOf("codes 9000\u20139005"), list(emptyList(), listOf("9000-9005")))
    }

    @Test fun aCodeAnotherBenefitCountsIsNotSaidToEarnNothing() {
        assertEquals(emptyList<String>(), list(emptyList(), listOf("9999"), counted = listOf("9990-9999")))
        assertEquals(listOf("code 9999"), list(emptyList(), listOf("9999"), counted = listOf("5541")))
    }

    @Test fun longListsAreCutWithACount() {
        val codes = (9001..9008).map { "$it" }
        assertEquals((9001..9005).map { "code $it" } + "and 3 more", list(emptyList(), codes))
    }

    @Test fun theCardSaysWhatTheBankSaysItEarnsNothingOn() {
        val line = "Doesn't earn on: Fuel (5541, 5542) · Money added to wallets · Rent (6513) · Money transfer (4829)"
        for (s in listOf(CardDetailSamples.notEarned, CardDetailSamples.notEarnedNoBenefits)) assertEquals(line, s.notEarnedOn?.replace('\u00A0', ' '))
        assertTrue(CardDetailSamples.notEarnedNoBenefits.benefits.isEmpty())
        assertEquals(null, CardDetailSamples.estimated.notEarnedOn)
    }

    @Test fun aBenefitSaysWhichCodesCountAndWhichDoNot() {
        val rules = FakeData.catalog.benefitRules.map { r: BenefitRule ->
            if (r.productId == "lsb-harbor-credit") r.copy(eligibleCategories = listOf("dining"), mccInclude = listOf("5812"), excludedCategories = listOf("fuel"), mccExclude = listOf("5541", "5542"), upiSpendCounts = true) else r
        }
        val s = CardDetailSamples.build(FakeData.HARBOR, catalog = FakeData.catalog.copy(benefitRules = rules))
        val howTo = s.benefits.mapNotNull { it.howTo }.first()
        assertTrue(howTo, "Counts: dining (code 5812). Doesn't count: fuel (codes 5541, 5542)." in howTo)
    }
}
