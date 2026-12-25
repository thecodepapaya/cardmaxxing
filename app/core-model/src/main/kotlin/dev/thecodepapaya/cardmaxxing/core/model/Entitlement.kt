@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** Which primitives drive a rule (catalog-schema.md 3, Shapes). */
@Serializable
enum class RuleShape {
    @SerialName("earn") EARN,
    @SerialName("quota") QUOTA,
    @SerialName("threshold") THRESHOLD,
    @SerialName("info") INFO,
}

@Serializable
enum class EntitlementStatus {
    @SerialName("unlocked") UNLOCKED,
    @SerialName("locked") LOCKED,
    @SerialName("exhausted") EXHAUSTED,
    @SerialName("achieved") ACHIEVED,
    @SerialName("in_progress") IN_PROGRESS,
    @SerialName("missed") MISSED,
    @SerialName("earning") EARNING,
    @SerialName("capped") CAPPED,
    @SerialName("info") INFO,
    @SerialName("needs_setup") NEEDS_SETUP,
}

@Serializable
data class BenefitPeriod(
    val type: PeriodType,
    val start: LocalDate,
    val end: LocalDate,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GateProgress(
    @SerialName("threshold_paise") val thresholdPaise: Paise,
    @SerialName("measured_over") val measuredOver: GateMeasuredOver,
    val window: DateWindow,
    @SerialName("eligible_spend_paise") val eligibleSpendPaise: Paise,
    @SerialName("remaining_paise") val remainingPaise: Paise,
    val met: Boolean,
    /** The part of [eligibleSpendPaise] the phone estimated from other currencies (8.8): it can still change. */
    @SerialName("estimated_paise") @EncodeDefault(EncodeDefault.Mode.NEVER) val estimatedPaise: Paise = Paise.ZERO,
)

@Serializable
data class EarnProgress(
    val unit: EarnUnit,
    @SerialName("eligible_spend_paise") val eligibleSpendPaise: Paise,
    /** In the earn unit: paise for cashback, points for points. */
    val earned: Long,
    val uncapped: Long,
    val cap: Long?,
)

/** One rule on one instrument, as of a date. Field presence by shape is in catalog-schema.md 4.8. */
@Serializable
data class Entitlement(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    @SerialName("product_id") val productId: String,
    @SerialName("rule_id") val ruleId: String,
    @SerialName("rule_series") val ruleSeries: String,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val shape: RuleShape,
    val status: EntitlementStatus,
    /** Null only when status is NEEDS_SETUP. */
    val period: BenefitPeriod?,
    val quota: Int?,
    val used: Int?,
    val available: Int?,
    val gate: GateProgress?,
    val earn: EarnProgress?,
    val delivery: Delivery,
    /** Built exactly from the templates in catalog-schema.md 4.9. */
    val explanation: String,
)

@Serializable
data class EntitlementContribution(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    @SerialName("rule_id") val ruleId: String,
    val available: Int,
    @SerialName("period_end") val periodEnd: LocalDate,
)

/** Quota benefits of one type added up across cards. */
@Serializable
data class EntitlementTotal(
    @SerialName("benefit_type") val benefitType: BenefitType,
    val available: Int,
    val contributions: List<EntitlementContribution>,
    val explanation: String,
)

/** The benefits engine's whole output. */
@Serializable
data class EntitlementState(
    @SerialName("as_of") val asOf: LocalDate,
    val entitlements: List<Entitlement>,
    val totals: List<EntitlementTotal>,
)
