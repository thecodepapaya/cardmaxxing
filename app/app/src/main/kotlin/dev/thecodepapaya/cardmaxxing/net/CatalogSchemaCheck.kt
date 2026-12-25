package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Citation
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The parts of catalog.schema.json that a strict decode into the core-model classes does not already enforce
 * (catalog-schema.md section 5). The decode covers required properties, no unknown properties,
 * types and enums; this covers patterns, minimum/maximum, minLength/maxLength, minItems, uniqueItems and the
 * if/then rules on benefit rules. The cross-reference rules of section 3 are [CatalogCrossCheck].
 *
 * Returns the first problem found, or null when the snapshot conforms.
 */
object CatalogSchemaCheck {

    private val ID = Regex("^[a-z0-9][a-z0-9._-]{0,79}$")
    private val KEY = Regex("^[a-z][a-z0-9_]{0,63}$")
    private val MERCHANT = Regex("^[a-z0-9][a-z0-9 _.&-]{0,63}$")
    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val SENDER_KEY = Regex("^[A-Z0-9]{2,20}$")
    private val DATE = Regex("^(?!0000)[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$")
    private val INSTANT = Regex("^(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?Z$")

    /** Visits, rounds and lessons: counted, or unlimited. */
    private val COUNTED_TYPES = setOf(
        BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE,
        BenefitType.RAILWAY_LOUNGE, BenefitType.LOUNGE_GUEST_VISIT, BenefitType.GOLF_ROUND, BenefitType.GOLF_LESSON,
        BenefitType.MEET_AND_GREET, BenefitType.AIRPORT_TRANSFER, BenefitType.SPA_VISIT,
    )

    /** Counted, or saying what they give. */
    private val OFFER_TYPES = setOf(BenefitType.MOVIE_OFFER, BenefitType.DINING_OFFER)

    /** Never counted: they say what they give. */
    private val DESCRIBED_TYPES = setOf(BenefitType.CONCIERGE, BenefitType.MEMBERSHIP, BenefitType.INSURANCE_COVER)
    private val EARN_TYPES = setOf(BenefitType.REWARD_RATE, BenefitType.CASHBACK, BenefitType.FUEL_SURCHARGE_WAIVER)
    private val GATE_TYPES = setOf(BenefitType.MILESTONE_REWARD, BenefitType.FEE_WAIVER)

    private val MCC = Regex("[0-9]{4}(-[0-9]{4})?")

    /** Optional properties: left out when absent, never null. */
    private val OPTIONAL_KEYS = setOf(
        "previous_version", "rollback_of", "website", "fees", "forex_markup_bp", "not_earned", "mcc_include", "mcc_exclude",
        "unlimited", "quota_limit", "months", "spend_region", "note", "zones", "except", "page", "fields", "citation",
    )

    /** Optional lists: left out when empty. */
    private val NON_EMPTY_KEYS = setOf("mcc_include", "mcc_exclude", "zones", "except")

    /** Property names whose values are `$defs/instant` or `$defs/date` in the schema. */
    private val INSTANT_KEYS = setOf("generated_at", "retrieved_at")
    private val DATE_KEYS = setOf("effective_from", "effective_to")

    /**
     * Checks on the raw JSON tree what the typed model no longer shows: date and instant formats, a null or an empty
     * list where the property must be left out, and `unlimited` that says false. The typed model has already parsed them
     * into java.time values, which would also accept forms the schema forbids (an offset instead of Z, a five-digit
     * year). Changelog `before`/`after` values are free-form and are not walked.
     */
    fun rawProblem(root: JsonElement): String? = walk(root, null)

    private fun walk(e: JsonElement, key: String?): String? = when (e) {
        is JsonObject -> e.entries.firstNotNullOfOrNull { (k, v) ->
            when {
                k == "before" || k == "after" -> null
                k in OPTIONAL_KEYS && v is JsonNull -> "$k is null"
                k == "unlimited" && v != JsonPrimitive(true) -> "unlimited is not true"
                k in NON_EMPTY_KEYS && v is JsonArray && v.isEmpty() -> "$k is empty"
                else -> walk(v, k)
            }
        }
        is JsonArray -> e.firstNotNullOfOrNull { walk(it, key) }
        is JsonNull -> null
        is JsonPrimitive -> when {
            key in INSTANT_KEYS && !(e.isString && INSTANT.matches(e.content)) -> "$key is not a UTC instant"
            key in DATE_KEYS && !(e.isString && DATE.matches(e.content)) -> "$key is not a YYYY-MM-DD date"
            else -> null
        }
    }

    fun firstProblem(s: CatalogSnapshot): String? {
        if (s.schemaVersion != 1) return "schema_version must be 1"
        if (s.snapshotVersion < 1) return "snapshot_version below 1"
        s.previousVersion?.let { if (it < 1) return "previous_version below 1" }
        s.rollbackOf?.let { if (it < 1) return "rollback_of below 1" }

        for (i in s.issuers) {
            id(i.id, "issuer id")?.let { return it }
            if (i.name.isEmpty()) return "issuer ${i.id} has an empty name"
            if (cp(i.shortName) !in 1..24) return "issuer ${i.id} short_name length out of range"
            i.typicalGraceDays?.let { if (it !in 0..60) return "issuer ${i.id} typical_grace_days out of range" }
            citations(i.citations, "issuer ${i.id}")?.let { return it }
        }
        for (p in s.products) {
            id(p.id, "product id")?.let { return it }
            id(p.issuerId, "product ${p.id} issuer_id")?.let { return it }
            if (p.name.isEmpty()) return "product ${p.id} has an empty name"
            if (cp(p.shortName) !in 1..40) return "product ${p.id} short_name length out of range"
            p.fees?.let {
                if (it.joiningPaise.value < 0 || it.annualPaise.value < 0) return "product ${p.id} has a negative fee"
            }
            p.forexMarkupBp?.let { if (it !in 0..1000) return "product ${p.id} forex_markup_bp out of range" }
            p.notEarned?.let { n ->
                if (n.categories.isEmpty() && n.mcc.isEmpty()) return "product ${p.id} not_earned is empty"
                if (n.categories.any { !KEY.matches(it) }) return "product ${p.id} not_earned category breaks the key pattern"
                ascending(n.categories, "product ${p.id} not_earned categories")?.let { return it }
                codes(n.mcc, "product ${p.id} not_earned mcc")?.let { return it }
                citations(n.citations, "product ${p.id} not_earned")?.let { return it }
            }
            if (p.aliases.any { it.isEmpty() }) return "product ${p.id} has an empty alias"
            citations(p.citations, "product ${p.id}")?.let { return it }
        }
        for (c in s.spendCategories) {
            if (!KEY.matches(c.id)) return "spend category id ${c.id} breaks the key pattern"
            if (c.name.isEmpty()) return "spend category ${c.id} has an empty name"
        }
        for (r in s.benefitRules) rule(r)?.let { return it }
        for (cp in s.cardProgrammes) {
            val label = "card programme ${cp.productId}/${cp.programmeId}"
            id(cp.productId, "$label product_id")?.let { return it }
            id(cp.programmeId, "$label programme_id")?.let { return it }
            id(cp.ruleSeries, "$label rule_series")?.let { return it }
            cp.zones?.let { z -> if (z.zipWithNext().any { (a, b) -> a >= b }) return "$label zones are not ascending and unique" }
            cp.except.firstNotNullOfOrNull { id(it, "$label except") }?.let { return it }
            ascending(cp.except, "$label except")?.let { return it }
            date(cp.effectiveFrom, "$label effective_from")?.let { return it }
            cp.effectiveTo?.let { d -> date(d, "$label effective_to")?.let { return it } }
            citations(cp.citations, label)?.let { return it }
        }
        for (sd in s.senders) {
            if (!SENDER_KEY.matches(sd.key)) return "sender key ${sd.key} breaks its pattern"
            id(sd.issuerId, "sender ${sd.key} issuer_id")?.let { return it }
        }
        for (e in s.changelog) {
            if (e.id.isEmpty()) return "changelog entry has an empty id"
            if (cp(e.summary) !in 1..280) return "changelog entry ${e.id} summary length out of range"
            if (e.fields.any { it.path.isEmpty() }) return "changelog entry ${e.id} has an empty field path"
            e.citation?.let { c -> citation(c, "changelog entry ${e.id}")?.let { return it } }
        }
        return null
    }

    private fun rule(r: BenefitRule): String? {
        val label = "rule ${r.id}"
        id(r.id, "benefit rule id")?.let { return it }
        id(r.series, "$label series")?.let { return it }
        id(r.productId, "$label product_id")?.let { return it }
        if (cp(r.title) !in 1..80) return "$label title length out of range"
        r.quota?.let { if (it < 1) return "$label quota below 1" }
        r.quotaLimit?.let {
            if (it.quota < 1) return "$label quota_limit below 1"
            if (it.period != PeriodType.CALENDAR_MONTH && it.period != PeriodType.CALENDAR_QUARTER) return "$label quota_limit has another period"
        }
        r.spendGate?.let {
            if (it.thresholdPaise.value < 1) return "$label spend_gate threshold below 1 paisa"
            if ((it.measuredOver == GateMeasuredOver.PREVIOUS_MONTHS) != (it.months != null)) return "$label spend_gate months do not fit"
            if (it.months != null && it.months !in 1..12) return "$label spend_gate months out of range"
        }
        when (val e = r.earn) {
            is Earn.Cashback -> if (e.rateBp !in 1..10000) return "$label rate_bp out of range"
            is Earn.Points -> if (e.points < 1 || e.perSpendPaise < 1) return "$label points earn below 1"
            null -> Unit
        }
        r.cap?.let { if (it.amount < 1) return "$label cap below 1" }
        if (r.eligibleCategories.any { !KEY.matches(it) }) return "$label eligible category breaks the key pattern"
        if (r.excludedCategories.any { !KEY.matches(it) }) return "$label excluded category breaks the key pattern"
        if (r.eligibleMerchants.any { !MERCHANT.matches(it) }) return "$label eligible merchant breaks its pattern"
        if (r.eligibleCategories.toSet().size != r.eligibleCategories.size) return "$label repeats an eligible category"
        if (r.excludedCategories.toSet().size != r.excludedCategories.size) return "$label repeats an excluded category"
        if (r.eligibleMerchants.toSet().size != r.eligibleMerchants.size) return "$label repeats an eligible merchant"
        (codes(r.mccInclude, "$label mcc_include") ?: codes(r.mccExclude, "$label mcc_exclude"))?.let { return it }
        r.rewardDescription?.let { if (cp(it) > 200) return "$label reward_description longer than 200" }
        r.note?.let { if (it.isBlank() || cp(it) > 200) return "$label note is blank or longer than 200" }
        date(r.effectiveFrom, "$label effective_from")?.let { return it }
        r.effectiveTo?.let { d -> date(d, "$label effective_to")?.let { return it } }
        citations(r.citations, label)?.let { return it }

        // The schema's allOf if/then rules, in order.
        val counted = r.quota != null || r.unlimited
        val described = !r.rewardDescription.isNullOrBlank()
        if (r.benefitType in COUNTED_TYPES && (!counted || r.earn != null)) return "$label is a visit benefit without a count or with an earn rate"
        if (r.benefitType in OFFER_TYPES && (!(counted || described) || r.earn != null)) return "$label is an offer that says nothing or has an earn rate"
        if (r.benefitType in DESCRIBED_TYPES && (counted || !described || r.earn != null)) return "$label is a described benefit with a count or no description"
        if (r.benefitType in EARN_TYPES) {
            if (r.earn == null) return "$label is an earn benefit without an earn rate"
            if (counted) return "$label is an earn benefit with a quota"
            if (r.spendGate != null) return "$label is an earn benefit with a spend gate"
        }
        if (r.benefitType in GATE_TYPES) {
            if (r.spendGate == null) return "$label is a ${r.benefitType.name.lowercase()} without a spend gate"
            if (counted) return "$label is a spend-threshold benefit with a quota"
            if (r.earn != null) return "$label is a spend-threshold benefit with an earn rate"
        }
        if (r.earn == null && r.cap != null) return "$label has a cap without an earn rate"
        if (r.earn != null && (counted || r.spendGate != null)) return "$label has an earn rate with a quota or gate"
        if (r.unlimited && (r.quota != null || r.quotaLimit != null)) return "$label is unlimited and has a quota"
        r.quotaLimit?.let {
            if (r.quota == null) return "$label has a quota_limit without a quota"
            val longer = r.period == PeriodType.CALENDAR_YEAR || r.period == PeriodType.CARD_ANNIVERSARY_YEAR ||
                (r.period == PeriodType.CALENDAR_QUARTER && it.period == PeriodType.CALENDAR_MONTH)
            if (!longer) return "$label has a quota_limit over a period that is not shorter than its own"
        }
        val gateNeedsPeriod = r.spendGate?.let { it.measuredOver != GateMeasuredOver.PREVIOUS_MONTHS } == true
        if (r.period == null && (r.quota != null || r.earn != null || gateNeedsPeriod)) return "$label needs a period"
        return null
    }

    /** `$defs/mcc_list`: codes and ranges, the lower end first, ascending as text. */
    private fun codes(list: List<String>, what: String): String? = when {
        list.any { !MCC.matches(it) || it.substringBefore('-') > it.substringAfter('-') } -> "$what has a bad code or range"
        else -> ascending(list, what)
    }

    private fun ascending(list: List<String>, what: String): String? =
        if (list.zipWithNext().all { (a, b) -> a < b }) null else "$what is not ascending and unique"

    private fun citations(list: List<Citation>, owner: String): String? {
        if (list.isEmpty()) return "$owner has no citations"
        return list.firstNotNullOfOrNull { citation(it, owner) }
    }

    private fun citation(c: Citation, owner: String): String? {
        id(c.sourceId, "$owner citation source_id")?.let { return it }
        if (c.tier !in 1..3) return "$owner cites a tier ${c.tier} source"
        if (c.url.isEmpty()) return "$owner citation has an empty url"
        if (!SHA256.matches(c.documentSha256)) return "$owner citation document_sha256 is not lower-case hex sha256"
        c.page?.let { if (it < 1) return "$owner citation page below 1" }
        if (cp(c.quote) !in 1..1000) return "$owner citation quote length out of range"
        return null
    }

    /** JSON Schema string lengths count code points, not UTF-16 units. */
    private fun cp(s: String): Int = s.codePointCount(0, s.length)

    private fun id(value: String, what: String): String? =
        if (ID.matches(value)) null else "$what '$value' breaks the id pattern"

    /** The date pattern allows four-digit years only. */
    private fun date(d: LocalDate, what: String): String? =
        if (d.year in 1..9999) null else "$what is outside four-digit years"
}
