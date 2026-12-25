@file:UseSerializers(InstantIso::class, LocalDateIso::class)
@file:OptIn(ExperimentalSerializationApi::class)

package dev.thecodepapaya.cardmaxxing.core.model.catalog

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement

/**
 * Mirrors catalog.schema.json one to one. Decode with CoreJson after signature verification.
 * Optional properties (schema: not required) have defaults and are never encoded when absent; nullable properties
 * without defaults are required and always present, possibly as null.
 */
@Serializable
data class CatalogSnapshot(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("snapshot_version") val snapshotVersion: Long,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("previous_version") val previousVersion: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("rollback_of") val rollbackOf: Long? = null,
    @SerialName("generated_at") val generatedAt: Instant,
    val datasets: Datasets,
    val issuers: List<Issuer>,
    val products: List<Product>,
    @SerialName("spend_categories") val spendCategories: List<SpendCategory>,
    @SerialName("benefit_rules") val benefitRules: List<BenefitRule>,
    @SerialName("lounge_programmes") val loungeProgrammes: List<LoungeProgramme>,
    val lounges: List<Lounge>,
    @SerialName("card_programmes") val cardProgrammes: List<CardProgramme>,
    val senders: List<Sender>,
    val changelog: List<ChangelogEntry>,
)

@Serializable
data class Datasets(
    @SerialName("card_rules") val cardRules: DatasetVersion,
    val lounges: DatasetVersion,
)

@Serializable
data class DatasetVersion(
    val version: Long,
    @SerialName("updated_at") val updatedAt: Instant,
)

@Serializable
data class Citation(
    @SerialName("source_id") val sourceId: String,
    val tier: Int,
    val url: String,
    @SerialName("document_sha256") val documentSha256: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val page: Int? = null,
    val quote: String,
    @SerialName("retrieved_at") val retrievedAt: Instant,
)

@Serializable
data class Issuer(
    val id: String,
    val name: String,
    @SerialName("short_name") val shortName: String,
    @SerialName("typical_grace_days") val typicalGraceDays: Int?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val website: String? = null,
    val citations: List<Citation>,
)

@Serializable
enum class ProductKind { @SerialName("credit") CREDIT, @SerialName("debit") DEBIT }

@Serializable
enum class Network {
    @SerialName("visa") VISA,
    @SerialName("mastercard") MASTERCARD,
    @SerialName("rupay") RUPAY,
    @SerialName("amex") AMEX,
    @SerialName("diners") DINERS,
}

@Serializable
enum class ProductStatus { @SerialName("active") ACTIVE, @SerialName("discontinued") DISCONTINUED }

@Serializable
data class Fees(
    @SerialName("joining_paise") val joiningPaise: Paise,
    @SerialName("annual_paise") val annualPaise: Paise,
)

@Serializable
data class Product(
    val id: String,
    @SerialName("issuer_id") val issuerId: String,
    val name: String,
    @SerialName("short_name") val shortName: String,
    val kind: ProductKind,
    val network: Network,
    @SerialName("digital_only") val digitalOnly: Boolean,
    @SerialName("upi_capable") val upiCapable: Boolean,
    @SerialName("co_brand") val coBrand: String?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val fees: Fees? = null,
    /** What the bank says the whole card earns nothing on (D107). For display. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("not_earned") val notEarned: NotEarned? = null,
    val status: ProductStatus,
    val aliases: List<String>,
    val citations: List<Citation>,
    /** What the card adds to a payment in another currency, in basis points without tax; null when no document states it. */
    @SerialName("forex_markup_bp") @EncodeDefault(EncodeDefault.Mode.NEVER) val forexMarkupBp: Int? = null,
)

/** [mcc] holds codes and ranges as on [BenefitRule.mccInclude]. At least one of the two lists has an item. */
@Serializable
data class NotEarned(val categories: List<String>, val mcc: List<String>, val citations: List<Citation>)

@Serializable
data class SpendCategory(val id: String, val name: String)

@Serializable
enum class PeriodType {
    @SerialName("calendar_month") CALENDAR_MONTH,
    @SerialName("calendar_quarter") CALENDAR_QUARTER,
    @SerialName("calendar_year") CALENDAR_YEAR,
    @SerialName("statement_cycle") STATEMENT_CYCLE,
    @SerialName("card_anniversary_year") CARD_ANNIVERSARY_YEAR,
}

@Serializable
enum class GateMeasuredOver {
    @SerialName("previous_period") PREVIOUS_PERIOD,
    @SerialName("current_period") CURRENT_PERIOD,
}

@Serializable
data class SpendGate(
    @SerialName("threshold_paise") val thresholdPaise: Paise,
    @SerialName("measured_over") val measuredOver: GateMeasuredOver,
)

@Serializable
enum class EarnUnit { @SerialName("paise") PAISE, @SerialName("points") POINTS }

/** JSON discriminator is the "unit" field. */
@Serializable
@JsonClassDiscriminator("unit")
sealed interface Earn {
    val unit: EarnUnit

    /** Cashback: floor(amount * rateBp / 10000) paise per transaction. */
    @Serializable
    @SerialName("paise")
    data class Cashback(@SerialName("rate_bp") val rateBp: Int) : Earn {
        override val unit: EarnUnit get() = EarnUnit.PAISE
    }

    /** floor(amount / perSpendPaise) * points per transaction. */
    @Serializable
    @SerialName("points")
    data class Points(
        val points: Int,
        @SerialName("per_spend_paise") val perSpendPaise: Long,
    ) : Earn {
        override val unit: EarnUnit get() = EarnUnit.POINTS
    }
}

/** Per period, in the earn unit. */
@Serializable
data class Cap(val amount: Long)

@Serializable
enum class Delivery {
    @SerialName("swipe") SWIPE,
    @SerialName("voucher") VOUCHER,
    @SerialName("app") APP,
    @SerialName("statement_credit") STATEMENT_CREDIT,
    @SerialName("reward_points") REWARD_POINTS,
    @SerialName("on_request") ON_REQUEST,
}

@Serializable
data class BenefitRule(
    val id: String,
    val series: String,
    @SerialName("product_id") val productId: String,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val title: String,
    val period: PeriodType,
    val quota: Int?,
    @SerialName("spend_gate") val spendGate: SpendGate?,
    val earn: Earn?,
    val cap: Cap?,
    @SerialName("eligible_categories") val eligibleCategories: List<String>,
    @SerialName("eligible_merchants") val eligibleMerchants: List<String>,
    @SerialName("excluded_categories") val excludedCategories: List<String>,
    /** Merchant category codes the cited document names as counting: `"6513"`, or a range `"3000-3299"` (D106). For display. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("mcc_include") val mccInclude: List<String> = emptyList(),
    /** The codes it names as not counting. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("mcc_exclude") val mccExclude: List<String> = emptyList(),
    @SerialName("upi_spend_counts") val upiSpendCounts: Boolean,
    val delivery: Delivery,
    @SerialName("reward_description") val rewardDescription: String?,
    @SerialName("effective_from") val effectiveFrom: LocalDate,
    @SerialName("effective_to") val effectiveTo: LocalDate?,
    val citations: List<Citation>,
) {
    fun isEffectiveOn(date: LocalDate): Boolean =
        !date.isBefore(effectiveFrom) && (effectiveTo == null || !date.isAfter(effectiveTo))
}

@Serializable
enum class ProgrammeOperator {
    @SerialName("visa") VISA,
    @SerialName("mastercard") MASTERCARD,
    @SerialName("rupay") RUPAY,
    @SerialName("amex") AMEX,
    @SerialName("diners") DINERS,
    @SerialName("aggregator") AGGREGATOR,
    @SerialName("issuer") ISSUER,
}

@Serializable
data class LoungeProgramme(
    val id: String,
    val name: String,
    val operator: ProgrammeOperator,
    val citations: List<Citation>,
)

@Serializable
enum class LoungeKind { @SerialName("airport") AIRPORT, @SerialName("railway") RAILWAY }

@Serializable
enum class LoungeZone { @SerialName("domestic") DOMESTIC, @SerialName("international") INTERNATIONAL }

@Serializable
data class Lounge(
    val id: String,
    val kind: LoungeKind,
    val name: String,
    @SerialName("normalised_name") val normalisedName: String,
    @SerialName("location_code") val locationCode: String,
    val city: String,
    val terminal: String?,
    val zone: LoungeZone?,
    @SerialName("programme_ids") val programmeIds: List<String>,
    val citations: List<Citation>,
)

@Serializable
data class CardProgramme(
    @SerialName("product_id") val productId: String,
    @SerialName("programme_id") val programmeId: String,
    @SerialName("rule_series") val ruleSeries: String,
    @SerialName("effective_from") val effectiveFrom: LocalDate,
    @SerialName("effective_to") val effectiveTo: LocalDate?,
    val citations: List<Citation>,
)

@Serializable
enum class SenderKind {
    @SerialName("transactional") TRANSACTIONAL,
    @SerialName("service") SERVICE,
    @SerialName("promotional") PROMOTIONAL,
}

@Serializable
data class Sender(
    val key: String,
    @SerialName("issuer_id") val issuerId: String,
    val kind: SenderKind,
)

@Serializable
enum class ChangeOp { @SerialName("add") ADD, @SerialName("update") UPDATE, @SerialName("remove") REMOVE }

@Serializable
enum class ChangeEntity {
    @SerialName("issuer") ISSUER,
    @SerialName("product") PRODUCT,
    @SerialName("spend_category") SPEND_CATEGORY,
    @SerialName("benefit_rule") BENEFIT_RULE,
    @SerialName("lounge_programme") LOUNGE_PROGRAMME,
    @SerialName("lounge") LOUNGE,
    @SerialName("card_programme") CARD_PROGRAMME,
    @SerialName("sender") SENDER,
}

@Serializable
enum class ChangeReason {
    @SerialName("source_changed") SOURCE_CHANGED,
    @SerialName("new_source") NEW_SOURCE,
    @SerialName("review_approved") REVIEW_APPROVED,
    @SerialName("correction") CORRECTION,
    @SerialName("rollback") ROLLBACK,
    @SerialName("expired") EXPIRED,
}

@Serializable
data class FieldChange(val path: String, val before: JsonElement, val after: JsonElement)

@Serializable
data class ChangelogEntry(
    val op: ChangeOp,
    val entity: ChangeEntity,
    val id: String,
    val summary: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val fields: List<FieldChange> = emptyList(),
    val reason: ChangeReason,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val citation: Citation? = null,
)
