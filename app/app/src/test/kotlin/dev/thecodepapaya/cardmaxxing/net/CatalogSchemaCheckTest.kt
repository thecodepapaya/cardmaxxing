package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Cap
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Citation
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.NotEarned
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mutated copies of the synthetic sample snapshot, one per schema rule the typed decode cannot enforce. */
class CatalogSchemaCheckTest {

    private val sample: CatalogSnapshot =
        CoreJson.decodeFromString(CatalogSnapshot.serializer(), Fixtures.snapshotBytes.toString(Charsets.UTF_8))

    private fun ruleOf(type: BenefitType): BenefitRule = sample.benefitRules.first { it.benefitType == type }

    private fun withRule(old: BenefitRule, new: BenefitRule) =
        sample.copy(benefitRules = sample.benefitRules.map { if (it.id == old.id) new else it })

    private fun problem(s: CatalogSnapshot): String =
        CatalogSchemaCheck.firstProblem(s).also { assertNotNull("expected a schema problem", it) }!!

    private fun assertProblem(s: CatalogSnapshot, fragment: String) {
        val p = problem(s)
        assertTrue("'$p' should mention '$fragment'", p.contains(fragment))
    }

    @Test
    fun sampleConforms() {
        assertNull(CatalogSchemaCheck.firstProblem(sample))
        assertNull(CatalogSchemaCheck.rawProblem(CoreJson.parseToJsonElement(Fixtures.snapshotBytes.toString(Charsets.UTF_8))))
    }

    @Test
    fun loungeRuleNeedsQuota() {
        val r = ruleOf(BenefitType.DOMESTIC_AIRPORT_LOUNGE)
        assertProblem(withRule(r, r.copy(quota = null)), "lounge benefit without a quota")
    }

    @Test
    fun loungeRuleHasNoEarn() {
        val r = ruleOf(BenefitType.RAILWAY_LOUNGE)
        assertProblem(withRule(r, r.copy(earn = Earn.Cashback(100))), "lounge benefit with an earn rate")
    }

    @Test
    fun earnTypeNeedsEarnAndNoQuotaOrGate() {
        val r = ruleOf(BenefitType.CASHBACK)
        assertProblem(withRule(r, r.copy(earn = null, cap = null)), "without an earn rate")
        assertProblem(withRule(r, r.copy(quota = 3)), "earn benefit with a quota")
        val gate = SpendGate(Paise(100_000), GateMeasuredOver.CURRENT_PERIOD)
        assertProblem(withRule(r, r.copy(spendGate = gate)), "earn benefit with a spend gate")
    }

    @Test
    fun milestoneAndFeeWaiverNeedSpendGate() {
        val m = ruleOf(BenefitType.MILESTONE_REWARD)
        assertProblem(withRule(m, m.copy(spendGate = null)), "without a spend gate")
        val f = ruleOf(BenefitType.FEE_WAIVER)
        assertProblem(withRule(f, f.copy(spendGate = null)), "without a spend gate")
        assertProblem(withRule(f, f.copy(quota = 1)), "spend-threshold benefit with a quota")
    }

    @Test
    fun capOnlyWithEarn() {
        val r = ruleOf(BenefitType.FEE_WAIVER)
        assertProblem(withRule(r, r.copy(cap = Cap(10))), "cap without an earn rate")
    }

    @Test
    fun earnOnWelcomeBenefitForbidsQuota() {
        val r = ruleOf(BenefitType.CASHBACK)
        val welcome = r.copy(benefitType = BenefitType.WELCOME_BENEFIT, quota = 1)
        assertProblem(withRule(r, welcome), "earn rate with a quota or gate")
    }

    @Test
    fun citationsMinItemsAndTier() {
        val r = sample.benefitRules.first()
        assertProblem(withRule(r, r.copy(citations = emptyList())), "no citations")
        val tier4 = r.citations.first().copy(tier = 4)
        assertProblem(withRule(r, r.copy(citations = listOf(tier4))), "tier 4")
        val badSha = r.citations.first().copy(documentSha256 = "ABC")
        assertProblem(withRule(r, r.copy(citations = listOf(badSha))), "document_sha256")
        val issuer = sample.issuers.first()
        assertProblem(sample.copy(issuers = listOf(issuer.copy(citations = emptyList())) + sample.issuers.drop(1)), "no citations")
    }

    @Test
    fun idAndKeyPatterns() {
        val r = sample.benefitRules.first()
        assertProblem(withRule(r, r.copy(id = "Bad Id")), "id pattern")
        assertProblem(withRule(r, r.copy(eligibleCategories = listOf("Dining"))), "key pattern")
        val sender = sample.senders.first()
        assertProblem(sample.copy(senders = listOf(sender.copy(key = "tst-bnk")) + sample.senders.drop(1)), "sender key")
        val lounge = sample.lounges.first()
        assertProblem(sample.copy(lounges = listOf(lounge.copy(locationCode = "x1")) + sample.lounges.drop(1)), "location_code")
    }

    @Test
    fun minimumsAndLengths() {
        val r = ruleOf(BenefitType.DOMESTIC_AIRPORT_LOUNGE)
        assertProblem(withRule(r, r.copy(quota = 0)), "quota below 1")
        val c = ruleOf(BenefitType.CASHBACK)
        assertProblem(withRule(c, c.copy(earn = Earn.Cashback(0))), "rate_bp")
        assertProblem(withRule(c, c.copy(title = "x".repeat(81))), "title length")
        val issuer = sample.issuers.first()
        assertProblem(sample.copy(issuers = listOf(issuer.copy(typicalGraceDays = 61)) + sample.issuers.drop(1)), "grace")
        val lounge = sample.lounges.first()
        assertProblem(sample.copy(lounges = listOf(lounge.copy(programmeIds = emptyList())) + sample.lounges.drop(1)), "no programme_ids")
    }

    private fun notEarned(categories: List<String> = emptyList(), mcc: List<String> = emptyList(), citations: List<Citation> = sample.issuers.first().citations) =
        sample.copy(products = listOf(sample.products.first().copy(notEarned = NotEarned(categories, mcc, citations))) + sample.products.drop(1))

    @Test
    fun merchantCodes() {
        val r = ruleOf(BenefitType.CASHBACK)
        for (good in listOf(listOf("5541"), listOf("3000-3350", "5541"))) assertNull(CatalogSchemaCheck.firstProblem(withRule(r, r.copy(mccInclude = good))))
        for (bad in listOf(listOf("541"), listOf("fuel"), listOf("5542", "5541"), listOf("5541", "5541"), listOf("5542-5541"))) {
            assertProblem(withRule(r, r.copy(mccInclude = bad)), "mcc_include")
            assertProblem(withRule(r, r.copy(mccExclude = bad)), "mcc_exclude")
            assertProblem(notEarned(mcc = bad), "not_earned mcc")
        }
        val text = Fixtures.snapshotBytes.toString(Charsets.UTF_8)
        val empty = CoreJson.parseToJsonElement(text.replaceFirst("\"benefit_type\"", "\"mcc_include\": [], \"benefit_type\""))
        assertTrue(CatalogSchemaCheck.rawProblem(empty)!!.contains("mcc_include"))
    }

    @Test
    fun whatACardEarnsNothingOn() {
        assertNull(CatalogSchemaCheck.firstProblem(notEarned(listOf("fuel"), listOf("5541"))))
        assertProblem(notEarned(), "not_earned is empty")
        assertProblem(notEarned(listOf("Fuel")), "key pattern")
        assertProblem(notEarned(listOf("rent", "fuel")), "not_earned categories")
        assertProblem(notEarned(listOf("fuel"), citations = emptyList()), "no citations")
    }

    @Test
    fun rawInstantAndDateFormats() {
        val text = Fixtures.snapshotBytes.toString(Charsets.UTF_8)
        val offset = text.replaceFirst("\"generated_at\": \"2026-12-22T21:30:00Z\"", "\"generated_at\": \"2026-12-23T03:00:00+05:30\"")
        assertTrue(offset != text)
        assertTrue(CatalogSchemaCheck.rawProblem(CoreJson.parseToJsonElement(offset))!!.contains("generated_at"))
        val date = text.replaceFirst("\"effective_from\": \"2025-04-01\"", "\"effective_from\": \"+12025-04-01\"")
        assertTrue(date != text)
        assertTrue(CatalogSchemaCheck.rawProblem(CoreJson.parseToJsonElement(date))!!.contains("effective_from"))
    }
}
