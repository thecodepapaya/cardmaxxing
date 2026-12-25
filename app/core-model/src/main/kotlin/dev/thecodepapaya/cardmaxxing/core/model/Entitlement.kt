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
    /** Spends that would count but have no rupee value yet (8.8), so they are not in [eligibleSpendPaise]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unconverted: Int = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class EarnProgress(
    val unit: EarnUnit,
    @SerialName("eligible_spend_paise") val eligibleSpendPaise: Paise,
    /** In the earn unit: paise for cashback, points for points. */
    val earned: Long,
    val uncapped: Long,
    val cap: Long?,
    /** As [GateProgress.unconverted]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unconverted: Int = 0,
)

/** The second limit of a quota, over its own [period]. [binds]: it leaves fewer uses than the quota itself does. */
@Serializable
data class QuotaLimitProgress(val quota: Int, val used: Int, val period: BenefitPeriod, val binds: Boolean)

/** One rule on one instrument, as of a date. Field presence by shape is in catalog-schema.md 4.8. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Entitlement(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    @SerialName("product_id") val productId: String,
    @SerialName("rule_id") val ruleId: String,
    @SerialName("rule_series") val ruleSeries: String,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val shape: RuleShape,
    val status: EntitlementStatus,
    /** Null when the rule has none, or when status is NEEDS_SETUP. */
    val period: BenefitPeriod?,
    val quota: Int?,
    val used: Int?,
    val available: Int?,
    val gate: GateProgress?,
    val earn: EarnProgress?,
    val delivery: Delivery,
    /** Built exactly from the templates in catalog-schema.md 4.9. */
    val explanation: String,
    /** Uses are not counted: [quota] and [used] are null, and so is [available] once it is unlocked. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unlimited: Boolean = false,
    @SerialName("quota_limit") @EncodeDefault(EncodeDefault.Mode.NEVER) val quotaLimit: QuotaLimitProgress? = null,
) {
    /** The period [available] is for: the second limit's when that one binds. */
    val availablePeriod: BenefitPeriod? get() = quotaLimit?.takeIf { it.binds }?.period ?: period

    /** What [available] is left of, in [availablePeriod]. */
    val availableOf: Int? get() = quotaLimit?.takeIf { it.binds }?.quota ?: quota
}

@Serializable
data class EntitlementContribution(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    @SerialName("rule_id") val ruleId: String,
    val available: Int,
    @SerialName("period_end") val periodEnd: LocalDate,
)

/** Quota benefits of one type added up across cards. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class EntitlementTotal(
    @SerialName("benefit_type") val benefitType: BenefitType,
    val available: Int,
    val contributions: List<EntitlementContribution>,
    val explanation: String,
    /** Cards with no limit on this type now; they add nothing to [available]. */
    @SerialName("unlimited_cards") @EncodeDefault(EncodeDefault.Mode.NEVER) val unlimitedCards: Int = 0,
)

/** The benefits engine's whole output. */
@Serializable
data class EntitlementState(
    @SerialName("as_of") val asOf: LocalDate,
    val entitlements: List<Entitlement>,
    val totals: List<EntitlementTotal>,
)
