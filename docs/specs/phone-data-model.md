# Phone data model

Last updated: 2026-12-23

Binding contract for the Android app: the core model types, the interfaces between phone modules, and the Room tables. The Kotlin below is exact. It was compiled with Kotlin 2.5.0 and kotlinx-serialization-json 1.13.0, and every fixture in [fixtures/benefits/](fixtures/benefits/), the sample snapshot in [fixtures/catalog/](fixtures/catalog/) and every template object in [fixtures/templates/](fixtures/templates/) decodes into these types and re-encodes to the same JSON. Copy the declarations as they are, one file per block under the file name shown; change them here first if they must change.

Related specs:

- [catalog-schema.md](catalog-schema.md): the catalog snapshot, the benefits engine semantics and the explanation templates.
- [template-format.md](template-format.md): the template object, sender normalisation, canonical text, matching, field conversion, the literal-presence rule, placeholders and template lifetime. This file does not redefine any of it; `SmsTemplate` below is a plain mirror of [template.schema.json](template.schema.json).

## 1. Modules and packages

| Gradle module | Path | Kind | Holds |
|---|---|---|---|
| `:core-model` | `app/core-model` | Kotlin/JVM library, no Android dependency | Everything in sections 2 to 9 |
| `:app` | `app/app` | Android application | Room entities (section 10), DAOs, WorkManager jobs, UI, and implementations of the interfaces that need Android (`OnDeviceLlm`, `TemplateBackend`) |

Implementations of the pure interfaces (`TemplateEngine`, `Scrubber`, `EventDetector`, `ExtractionGuard`, `SpendAggregator`, `BalanceTracker`, `BillingCycleEstimator`, `UpiDeduplicator`, `BenefitsEngine`, `SnapshotVerifier`) live in JVM modules too, so they run in plain unit tests. Which module holds which implementation is the app scaffold's choice; the interfaces live in `:core-model`.

| Package | Contents |
|---|---|
| `dev.thecodepapaya.cardmaxxing.core.model` | Ids, money, instruments, events, raw SMS, template state, review queue, balances, billing cycle, entitlements |
| `dev.thecodepapaya.cardmaxxing.core.model.catalog` | Catalog snapshot types, signature envelope |
| `dev.thecodepapaya.cardmaxxing.core.model.template` | `SmsTemplate`, mirror of template.schema.json |
| `dev.thecodepapaya.cardmaxxing.core.model.serialization` | Date and instant serializers, `CoreJson`, India time zone |
| `dev.thecodepapaya.cardmaxxing.core.ports` | Interfaces between modules |
| `dev.thecodepapaya.cardmaxxing.data` | Room entities (in `:app`) |

`:core-model` dependencies: Kotlin 2.5.0 with the `plugin.serialization` compiler plugin, `org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0`. Dates use `java.time` (Android API 26 and up). Coroutines appear only as `suspend` in signatures; `:core-model` needs no coroutines dependency.

Conventions:

- Money is `Paise` (Long). No `Double` or `BigDecimal` anywhere for money.
- A "date" is an India date (Asia/Kolkata). `Instant.indiaDate()` converts.
- JSON is always `CoreJson`. Property names are snake_case through `@SerialName`; enum values are the `@SerialName` strings, identical to catalog.schema.json and template.schema.json.
- A nullable property without a default is required in JSON (written as `null` when empty). A property with a default is optional and left out when absent.

## 2. Primitives and serialization

`Primitives.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** Money in paise (1 rupee = 100 paise). Never a floating-point type. Serialised as a JSON integer. */
@Serializable
@JvmInline
value class Paise(val value: Long) : Comparable<Paise> {
    operator fun plus(other: Paise): Paise = Paise(value + other.value)
    operator fun minus(other: Paise): Paise = Paise(value - other.value)
    operator fun unaryMinus(): Paise = Paise(-value)
    override fun compareTo(other: Paise): Int = value.compareTo(other.value)

    companion object {
        val ZERO = Paise(0)
    }
}

@Serializable
@JvmInline
value class InstrumentId(val value: String)

/** "sms:<rawSmsId>:<index>" for events derived from an SMS, "manual:<uuid>" for manual entries. */
@Serializable
@JvmInline
value class EventId(val value: String)

/** Lower-case hex SHA-256 of "<senderKey>\n<receivedAt epoch millis>\n<body>". Stable across re-imports. */
@Serializable
@JvmInline
value class RawSmsId(val value: String)

/** Which parser produced a result, so history can be re-parsed when either part moves on (D21). */
@Serializable
data class ParserVersion(
    /** Version of the app's parsing code. Bumped when ParsePipeline or TemplateEngine behaviour changes. */
    val pipeline: Int,
    /** Template dataset version the phone held when it parsed (D52). */
    @SerialName("template_set") val templateSet: Long,
)

/** An inclusive range of India dates. */
@Serializable
data class DateWindow(val start: LocalDate, val end: LocalDate) {
    init {
        require(!end.isBefore(start)) { "end before start" }
    }

    operator fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)
}

/** Shared by catalog rules, events and entitlements. Declaration order is the order of totals. */
@Serializable
enum class BenefitType {
    @SerialName("domestic_airport_lounge") DOMESTIC_AIRPORT_LOUNGE,
    @SerialName("international_airport_lounge") INTERNATIONAL_AIRPORT_LOUNGE,
    @SerialName("railway_lounge") RAILWAY_LOUNGE,
    @SerialName("milestone_reward") MILESTONE_REWARD,
    @SerialName("fee_waiver") FEE_WAIVER,
    @SerialName("reward_rate") REWARD_RATE,
    @SerialName("cashback") CASHBACK,
    @SerialName("fuel_surcharge_waiver") FUEL_SURCHARGE_WAIVER,
    @SerialName("welcome_benefit") WELCOME_BENEFIT,
    @SerialName("other") OTHER,
}
```

`Serializers.kt`:

```kotlin
package dev.thecodepapaya.cardmaxxing.core.model.serialization

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/** India time. Every "date" in the model is a date in this zone. */
val INDIA: ZoneId = ZoneId.of("Asia/Kolkata")

/** Encodes as UTC with a Z suffix; decodes any RFC 3339 offset. */
object InstantIso : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.thecodepapaya.cardmaxxing.Instant", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = OffsetDateTime.parse(decoder.decodeString()).toInstant()
}

/** ISO YYYY-MM-DD. */
object LocalDateIso : KSerializer<LocalDate> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.thecodepapaya.cardmaxxing.LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

/**
 * The one Json configuration for the catalog snapshot, fixtures and the events table's payload column.
 * Unknown keys are an error: the catalog schema allows none (catalog-schema.md section 5).
 */
@OptIn(ExperimentalSerializationApi::class)
val CoreJson: Json = Json {
    ignoreUnknownKeys = false
    explicitNulls = true
    encodeDefaults = true
    classDiscriminator = "type"
}

/** India date of an instant. */
fun Instant.indiaDate(): LocalDate = atZone(INDIA).toLocalDate()
```

## 3. Instruments

Cards and bank accounts discovered from SMS (D37) and mapped by the user to catalog products. A bank SMS gives the bank and the last digits, never the card variant, so `productId` starts null and a newly seen card prompts the user to map it.

`Instrument.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
enum class InstrumentKind {
    @SerialName("credit_card") CREDIT_CARD,
    @SerialName("debit_card") DEBIT_CARD,
    @SerialName("bank_account") BANK_ACCOUNT,
}

/**
 * A card or bank account the phone discovered from SMS (D37) or the user added.
 * User data: it survives a rebuild of the derived tables.
 * Identity is (issuerId, kind, last4). From a template match (template-format.md section 4):
 * funding credit_card + card_last4 -> CREDIT_CARD; funding bank_account + card_last4 -> DEBIT_CARD;
 * funding bank_account + account_suffix only -> BANK_ACCOUNT.
 */
@Serializable
data class Instrument(
    val id: InstrumentId,
    val kind: InstrumentKind,
    /** Catalog issuer id, from the sender registry. Null only for manually added instruments with an unknown issuer. */
    @SerialName("issuer_id") val issuerId: String?,
    /** Cards: the 4 digits of card_last4. Bank accounts: the 3 to 6 digits of account_suffix. */
    val last4: String,
    /** Catalog product the user mapped this card to. Always null for bank accounts. */
    @SerialName("product_id") val productId: String?,
    val nickname: String?,
    @SerialName("discovered_at") val discoveredAt: Instant,
    /** The SMS that first revealed it, or null when added by hand. */
    @SerialName("discovered_from") val discoveredFrom: RawSmsId?,
    /** Anchors the card anniversary year. Set by the user, or inferred from the annual-fee SMS. */
    @SerialName("card_since") val cardSince: LocalDate?,
    /** User override of the statement day, 1..31. Wins over the estimate (architecture: manual override). */
    @SerialName("statement_day_override") val statementDayOverride: Int?,
    val archived: Boolean,
) {
    init {
        require(last4.all { it in '0'..'9' }) { "last4 must be ASCII digits" }
        require(if (kind == InstrumentKind.BANK_ACCOUNT) last4.length in 3..6 else last4.length == 4) { "bad last4 length" }
        require(statementDayOverride == null || statementDayOverride in 1..31)
        require(kind != InstrumentKind.BANK_ACCOUNT || productId == null) { "bank accounts map to no product" }
    }

    val isCard: Boolean get() = kind != InstrumentKind.BANK_ACCOUNT
}
```

## 4. Events, rail and funding source

Events are a sealed hierarchy. The rail (how money moved) is a property of the event; the funding source is the event's instrument (D35). Rail values and the funding-source rules come from template-format.md section 4; `instrumentKindOf` in section 8 maps a template's funding source and captured fields to an instrument kind.

| SMS describes | Event | `rail` | Instrument kind |
|---|---|---|---|
| Credit card purchase | `Spend` | `CARD` | `CREDIT_CARD` |
| UPI from a RuPay credit card | `Spend` | `UPI` | `CREDIT_CARD` |
| UPI from a bank account | `Spend` | `UPI` | `BANK_ACCOUNT` |
| Debit card purchase | `Spend` | `CARD` | `DEBIT_CARD` |
| ATM withdrawal | `Spend` | `ATM` | `BANK_ACCOUNT` or `DEBIT_CARD` |
| Card bill paid | `PaymentReceived` | as the SMS says, else `OTHER` | `CREDIT_CARD` |
| Salary or transfer in | `PaymentReceived` | `BANK_TRANSFER` or `UPI` | `BANK_ACCOUNT` |

Template field to event property, for the `EventFactory`: `amount` → `amount`; `merchant` → `merchantRaw` (and `merchantKey`, `category` through `MerchantNormaliser`); `upi_ref` → `upiRef`; `available_balance` → `balanceAfter` of kind `AVAILABLE_BALANCE`, `available_limit` → `AVAILABLE_CREDIT_LIMIT`, `total_outstanding` → `OUTSTANDING` (on a `balance_update` message, the first present of those three, in that order, becomes `BalanceUpdate.reading`); `total_due`, `minimum_due`, `due_date`, `statement_date` → the same-named properties; `emi_tenure_months` → `tenureMonths`; `points`, `points_balance` → `points`, `balanceAfter`; `voucher_count` → `count`; `effective_date` → `effectiveFrom`. `fee_description` maps to `FeeKind` by case-insensitive keyword: `annual` or `renewal` → `ANNUAL`, `joining` → `JOINING`, `late` → `LATE_PAYMENT`, `interest` or `finance charge` → `INTEREST`, `markup` or `cross currency` → `FOREX_MARKUP`, `gst` or `tax` → `TAX`, else `OTHER`. When `currency` is not INR the amount is in that currency, which an INR ledger cannot use: the factory produces no event, the message stays `PARSED`, and statement reconciliation shows the gap. `voucher_code` is never copied out of the raw SMS.

`Event.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * How money moved (D35). Values and meaning: template-format.md section 4.
 * Separate from the funding source, which is the event's instrument: UPI on a RuPay credit card is rail UPI on a
 * CREDIT_CARD instrument, and it is credit card spend.
 */
@Serializable
enum class Rail {
    @SerialName("card") CARD,
    @SerialName("upi") UPI,

    /** NEFT, IMPS, RTGS. */
    @SerialName("bank_transfer") BANK_TRANSFER,
    @SerialName("atm") ATM,
    @SerialName("other") OTHER,
}

/** Template funding_source (template-format.md section 4). A debit card is BANK_ACCOUNT with card_last4 set. */
@Serializable
enum class FundingSource {
    @SerialName("credit_card") CREDIT_CARD,
    @SerialName("bank_account") BANK_ACCOUNT,
}

@Serializable
enum class BalanceKind {
    /** Bank account: money available. */
    @SerialName("available_balance") AVAILABLE_BALANCE,

    /** Credit card: credit limit still available. */
    @SerialName("available_credit_limit") AVAILABLE_CREDIT_LIMIT,

    /** Credit card: amount owed. */
    @SerialName("outstanding") OUTSTANDING,
}

/** A balance figure read from an SMS. */
@Serializable
data class BalanceReading(val kind: BalanceKind, val amount: Paise)

@Serializable
enum class FeeKind {
    @SerialName("annual") ANNUAL,
    @SerialName("joining") JOINING,
    @SerialName("late_payment") LATE_PAYMENT,
    @SerialName("interest") INTEREST,
    @SerialName("forex_markup") FOREX_MARKUP,
    @SerialName("tax") TAX,
    @SerialName("other") OTHER,
}

/** Event types; values identical to template-format.md section 3. */
@Serializable
enum class EventType {
    @SerialName("spend") SPEND,
    @SerialName("refund") REFUND,
    @SerialName("payment_received") PAYMENT_RECEIVED,
    @SerialName("statement_generated") STATEMENT_GENERATED,
    @SerialName("due_reminder") DUE_REMINDER,
    @SerialName("balance_update") BALANCE_UPDATE,
    @SerialName("fee_charged") FEE_CHARGED,
    @SerialName("emi_conversion") EMI_CONVERSION,
    @SerialName("reward_points_credited") REWARD_POINTS_CREDITED,
    @SerialName("lounge_voucher_issued") LOUNGE_VOUCHER_ISSUED,
    @SerialName("terms_change") TERMS_CHANGE,
}

@Serializable
sealed interface EventSource {
    @Serializable
    @SerialName("sms")
    data class Sms(
        @SerialName("raw_sms_id") val rawSmsId: RawSmsId,
        @SerialName("parser_version") val parserVersion: ParserVersion,
    ) : EventSource

    /** Entered by the user. Stored in manual_entries, never derived, so it survives a rebuild. */
    @Serializable
    @SerialName("manual")
    data object Manual : EventSource
}

/**
 * Everything the ledger knows happened. Derived from raw SMS (rebuildable) or entered by hand.
 * JSON form: CoreJson, discriminator "type" = the @SerialName of the subclass.
 */
@Serializable
sealed interface Event {
    val id: EventId

    /** The funding source or account the event is about. */
    val instrumentId: InstrumentId

    /** When it happened, or when the SMS arrived if the text gives no time. */
    val occurredAt: Instant
    val source: EventSource
}

/** Money out of the instrument for a purchase or transfer. */
@Serializable
@SerialName("spend")
data class Spend(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    /** As written in the SMS. Stays on the phone. */
    @SerialName("merchant_raw") val merchantRaw: String?,
    /** Normalised: lower case, single spaces, matched against catalog eligible_merchants. */
    @SerialName("merchant_key") val merchantKey: String?,
    /** Catalog spend category key inferred from the merchant, or null if unknown. */
    val category: String?,
    @SerialName("upi_ref") val upiRef: String?,
    /** Balance the same SMS reported after the spend, if any. */
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
) : Event

/** Money back: a refund, or a reversal of a failed transaction. */
@Serializable
@SerialName("refund")
data class Refund(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    @SerialName("merchant_raw") val merchantRaw: String?,
    @SerialName("merchant_key") val merchantKey: String?,
    val category: String?,
    @SerialName("upi_ref") val upiRef: String?,
    /** The spend it undoes, when it can be matched. */
    @SerialName("original_event_id") val originalEventId: EventId?,
    @SerialName("is_reversal") val isReversal: Boolean,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
) : Event

/** A card bill payment received, or money credited to a bank account. */
@Serializable
@SerialName("payment_received")
data class PaymentReceived(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
) : Event

@Serializable
@SerialName("statement_generated")
data class StatementGenerated(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    /** Stated in the SMS, else null and the arrival date stands in for it. */
    @SerialName("statement_date") val statementDate: LocalDate?,
    @SerialName("total_due") val totalDue: Paise?,
    @SerialName("minimum_due") val minimumDue: Paise?,
    @SerialName("due_date") val dueDate: LocalDate?,
) : Event

@Serializable
@SerialName("due_reminder")
data class DueReminder(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("due_date") val dueDate: LocalDate?,
    @SerialName("total_due") val totalDue: Paise?,
    @SerialName("minimum_due") val minimumDue: Paise?,
) : Event

/** An SMS whose point is a balance figure. */
@Serializable
@SerialName("balance_update")
data class BalanceUpdate(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val reading: BalanceReading,
) : Event

@Serializable
@SerialName("fee_charged")
data class FeeCharged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    @SerialName("fee_kind") val feeKind: FeeKind,
) : Event

@Serializable
@SerialName("emi_conversion")
data class EmiConversion(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    @SerialName("tenure_months") val tenureMonths: Int?,
    @SerialName("original_event_id") val originalEventId: EventId?,
) : Event

@Serializable
@SerialName("reward_points_credited")
data class RewardPointsCredited(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val points: Long,
    @SerialName("balance_after") val balanceAfter: Long?,
) : Event

/** A lounge voucher arrived by SMS. Counts as one use of the matching quota (D24). */
@Serializable
@SerialName("lounge_voucher_issued")
data class LoungeVoucherIssued(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val count: Int,
) : Event

@Serializable
@SerialName("terms_change")
data class TermsChange(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("effective_from") val effectiveFrom: LocalDate?,
) : Event

/** The one-tap manual log of a benefit use (D24). Source is always Manual. */
@Serializable
@SerialName("benefit_usage_logged")
data class BenefitUsageLogged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val count: Int,
) : Event
```

## 5. Raw SMS, template state, review queue, balances, billing cycle

`RawSms` is the source of truth (D21): every SMS-derived event can be rebuilt from it. `ManualEntry` is the source of truth for manual events. Everything else in this section is derived.

`Sms.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
enum class ParseStatus {
    /** Stored, not yet through the pipeline (for example backfill in progress). */
    @SerialName("pending") PENDING,
    @SerialName("parsed") PARSED,
    @SerialName("in_review") IN_REVIEW,

    /** The user dismissed it from the review queue. Kept, never re-parsed automatically. */
    @SerialName("dismissed") DISMISSED,
}

@Serializable
enum class ParsedBy {
    @SerialName("template") TEMPLATE,
    @SerialName("on_device_llm") ON_DEVICE_LLM,

    /** A template the backend wrote for this message, tested locally first (D43). */
    @SerialName("backend_template") BACKEND_TEMPLATE,
    @SerialName("manual") MANUAL,
}

/**
 * One SMS from a registered sender that the detector judged a likely event (D21).
 * Stored in the SQLCipher database. The source of truth: every event with an Sms source is rebuilt from these.
 * Messages from unregistered senders and messages detected as not-an-event are never stored.
 */
@Serializable
data class RawSms(
    val id: RawSmsId,
    /** Header exactly as received, for example "AD-NWBANK-S". */
    @SerialName("sender_header") val senderHeader: String,
    /** Normalised registry key, for example "NWBANK" (catalog-schema.md, Sender). */
    @SerialName("sender_key") val senderKey: String,
    @SerialName("received_at") val receivedAt: Instant,
    val body: String,
    val status: ParseStatus,
    @SerialName("parsed_by") val parsedBy: ParsedBy?,
    /** Template that parsed it, when parsedBy is TEMPLATE or BACKEND_TEMPLATE. */
    @SerialName("template_id") val templateId: String?,
    /** Parser that produced the current derived events. Null until parsed. */
    @SerialName("parser_version") val parserVersion: ParserVersion?,
    @SerialName("last_parsed_at") val lastParsedAt: Instant?,
)

/**
 * Local state the server never sees, per template id (template-format.md section 10).
 * Template content is the SmsTemplate record; the two are stored side by side.
 */
@Serializable
data class TemplateLocalState(
    @SerialName("template_id") val templateId: String,
    /** When the phone first stored any version of this id. Set once. */
    @SerialName("first_seen_at") val firstSeenAt: Instant,
    /** Latest received_at of any message this template matched; never moves backwards. */
    @SerialName("last_matched_at") val lastMatchedAt: Instant?,
) {
    /** Retired as of t when t - reference > 183 days exactly (template-format.md section 10). */
    fun isRetiredAsOf(t: Instant): Boolean =
        Duration.between(lastMatchedAt ?: firstSeenAt, t) > RETIREMENT

    /** After a matched outcome in either mode. */
    fun matched(receivedAt: Instant): TemplateLocalState =
        copy(lastMatchedAt = if (lastMatchedAt == null || receivedAt.isAfter(lastMatchedAt)) receivedAt else lastMatchedAt)

    companion object {
        val RETIREMENT: Duration = Duration.ofDays(183)
    }
}

@Serializable
enum class ReviewReason {
    /** Backend template failed the local test against the original SMS (D43). */
    @SerialName("template_test_failed") TEMPLATE_TEST_FAILED,

    /** On-device LLM output failed the literal guard (D20) and the backend was not tried or failed. */
    @SerialName("llm_guard_rejected") LLM_GUARD_REJECTED,

    /**
     * The phone's own model has not tried it yet: put off, still downloading, or no answer (phone-data-model.md 8.1, P30).
     * Never offered for sending and never sent. Here `attempts` counts only runs in which the model was there and gave
     * no answer.
     */
    @SerialName("waiting_for_phone_model") WAITING_FOR_PHONE_MODEL,

    /** The user has not yet approved sending the scrubbed text (D42). */
    @SerialName("awaiting_upload_consent") AWAITING_UPLOAD_CONSENT,

    /** The user declined to send it. */
    @SerialName("upload_declined") UPLOAD_DECLINED,

    /** Network error, rate limit or server refusal. Retried by the daily job. */
    @SerialName("backend_unavailable") BACKEND_UNAVAILABLE,

    /** Parsed, but no instrument could be identified from it. */
    @SerialName("instrument_unknown") INSTRUMENT_UNKNOWN,
}

@Serializable
enum class ReviewResolution {
    @SerialName("parsed_by_new_template") PARSED_BY_NEW_TEMPLATE,
    @SerialName("entered_manually") ENTERED_MANUALLY,
    @SerialName("dismissed") DISMISSED,
}

/** The manual review queue, the last step of the parse order (D19). */
@Serializable
data class ReviewItem(
    @SerialName("raw_sms_id") val rawSmsId: RawSmsId,
    val reason: ReviewReason,
    /** What the detector thought it was, if anything. */
    @SerialName("detected_type") val detectedType: EventType?,
    @SerialName("created_at") val createdAt: Instant,
    val attempts: Int,
    @SerialName("resolved_at") val resolvedAt: Instant?,
    val resolution: ReviewResolution?,
)

/** A manual entry; the source of truth for every Event with source Manual. */
@Serializable
data class ManualEntry(
    val id: EventId,
    @SerialName("created_at") val createdAt: Instant,
    val event: Event,
)

@Serializable
enum class BalanceBasis {
    /** The figure is exactly what the last SMS said; no events since. */
    @SerialName("observed") OBSERVED,

    /** Anchor adjusted by ledger events since it was observed. */
    @SerialName("estimated") ESTIMATED,
}

/** The last balance an SMS stated (D46). */
@Serializable
data class BalanceAnchor(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    val kind: BalanceKind,
    val amount: Paise,
    @SerialName("observed_at") val observedAt: Instant,
    @SerialName("source_event_id") val sourceEventId: EventId,
)

/** What the UI shows: a figure, whether it was observed or estimated, and when it was last observed. */
@Serializable
data class BalanceEstimate(
    val anchor: BalanceAnchor,
    val amount: Paise,
    val basis: BalanceBasis,
    /** Events applied on top of the anchor. 0 exactly when basis is OBSERVED. */
    @SerialName("events_applied") val eventsApplied: Int,
)

@Serializable
enum class BillingCycleMethod {
    @SerialName("user_override") USER_OVERRIDE,
    @SerialName("statement_history") STATEMENT_HISTORY,
    @SerialName("due_date_minus_grace") DUE_DATE_MINUS_GRACE,

    /** No statement day can be estimated (debit cards, bank accounts, or no evidence yet). */
    @SerialName("none") NONE,
}

@Serializable
data class BillingCycleEstimate(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    /** 1..31; months shorter than this use their last day. */
    @SerialName("statement_day") val statementDay: Int?,
    val method: BillingCycleMethod,
    /** 0.0..1.0. Internal; shown only in advanced settings (D23). */
    val confidence: Double,
    /** Observations that agreed with statementDay, and all observations used. */
    @SerialName("supporting_observations") val supportingObservations: Int,
    @SerialName("total_observations") val totalObservations: Int,
    /** Most common (statement date to due date) gap seen, else the issuer's typical grace days. */
    @SerialName("grace_days") val graceDays: Int?,
    @SerialName("next_statement_date") val nextStatementDate: LocalDate?,
    @SerialName("next_due_date") val nextDueDate: LocalDate?,
)
```

## 6. Entitlement state

The benefits engine's output. The JSON form of `EntitlementState` is exactly the `expected` object of every file in [fixtures/benefits/](fixtures/benefits/); semantics and explanation strings are in [catalog-schema.md](catalog-schema.md) section 4.

`Entitlement.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.LocalDate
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

@Serializable
data class GateProgress(
    @SerialName("threshold_paise") val thresholdPaise: Paise,
    @SerialName("measured_over") val measuredOver: GateMeasuredOver,
    val window: DateWindow,
    @SerialName("eligible_spend_paise") val eligibleSpendPaise: Paise,
    @SerialName("remaining_paise") val remainingPaise: Paise,
    val met: Boolean,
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
```

## 7. Catalog types

One-to-one with [catalog.schema.json](catalog.schema.json). The app decodes a snapshot only after `SnapshotVerifier` has checked its bytes.

`Catalog.kt`:

```kotlin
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
    val status: ProductStatus,
    val aliases: List<String>,
    val citations: List<Citation>,
)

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

/** Detached signature envelope served next to the snapshot bytes (catalog-schema.md 6). */
@Serializable
data class SignatureEnvelope(
    val format: Int,
    val algorithm: String,
    @SerialName("key_id") val keyId: String,
    @SerialName("snapshot_version") val snapshotVersion: Long,
    @SerialName("size_bytes") val sizeBytes: Long,
    val sha256: String,
    val signature: String,
)
```

### SmsTemplate

`Template.kt`:

```kotlin
@file:OptIn(ExperimentalSerializationApi::class)

package dev.thecodepapaya.cardmaxxing.core.model.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Kotlin mirror of template.schema.json, format version 1. template-format.md is authoritative for every property's
 * meaning; this class adds nothing. Decode with CoreJson; an unknown property fails decoding (rule T01).
 */
@Serializable
data class SmsTemplate(
    @SerialName("format_version") val formatVersion: Int,
    val id: String,
    val version: Long,
    val senders: List<String>,
    @SerialName("event_type") val eventType: EventType,
    val rail: Rail?,
    @SerialName("funding_source") val fundingSource: FundingSource,
    val pattern: String,
    /** Canonical field name (template-format.md section 7) to capture group. */
    val fields: Map<String, FieldSpec>,
    val priority: Int,
    val status: TemplateStatus,
    val origin: TemplateOriginKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val description: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("scrubbed_sample") val scrubbedSample: String? = null,
)

@Serializable
data class FieldSpec(
    val group: String,
    /** Required for date and time fields, absent otherwise. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val format: String? = null,
)

@Serializable
enum class TemplateStatus {
    @SerialName("candidate") CANDIDATE,
    @SerialName("active") ACTIVE,
    @SerialName("withdrawn") WITHDRAWN,
}

@Serializable
enum class TemplateOriginKind {
    @SerialName("curated") CURATED,
    @SerialName("generated") GENERATED,
}
```

## 8. Interfaces between modules

`Ports.kt`:

```kotlin
package dev.thecodepapaya.cardmaxxing.core.ports

import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

// ---------------------------------------------------------------- sender filter

/** Sender registry lookup (D18). Normalisation rules: catalog-schema.md, Sender. */
interface SenderFilter {
    /** Registry key for a raw header, or null if it does not normalise. */
    fun normalise(header: String): String?

    /** The registry entry if the sender is registered and not promotional; null means ignore and never store. */
    fun accept(header: String): Sender?
}

// ---------------------------------------------------------------- parsed fields

/**
 * Typed field values, named and converted exactly as template-format.md section 7 says
 * (amounts in hundredths of the currency unit, dates "YYYY-MM-DD" parsed to LocalDate, times "HH:MM:SS").
 * Absent fields are null. Produced by a template match or by the on-device LLM.
 */
data class ParsedFields(
    val amount: Paise? = null,
    /** "INR" when absent from the SMS. */
    val currency: String? = null,
    val cardLast4: String? = null,
    val accountSuffix: String? = null,
    val upiRef: String? = null,
    val txnRef: String? = null,
    val vpa: String? = null,
    val merchant: String? = null,
    val txnDate: LocalDate? = null,
    val txnTime: LocalTime? = null,
    val availableBalance: Paise? = null,
    val availableLimit: Paise? = null,
    val totalOutstanding: Paise? = null,
    val totalDue: Paise? = null,
    val minimumDue: Paise? = null,
    val dueDate: LocalDate? = null,
    val statementDate: LocalDate? = null,
    val feeDescription: String? = null,
    val emiTenureMonths: Long? = null,
    val emiAmount: Paise? = null,
    val points: Long? = null,
    val pointsBalance: Long? = null,
    val voucherCode: String? = null,
    val voucherCount: Long? = null,
    val validUntil: LocalDate? = null,
    val effectiveDate: LocalDate? = null,
    val productName: String? = null,
)

/** template-format.md 8.3, typed. Also what the on-device LLM path produces (templateId null then). */
data class FieldExtraction(
    val templateId: String?,
    val templateVersion: Long?,
    val eventType: EventType,
    val rail: Rail?,
    val fundingSource: FundingSource,
    val fields: ParsedFields,
)

// ---------------------------------------------------------------- scrubbing and detection

/** The placeholder vocabulary of template-format.md 9.1. token() gives the text written into the scrubbed message. */
enum class Placeholder(val token: String) {
    AMT("AMT"), BAL("BAL"), CARD4("CARD4"), ACCT("ACCT"), REF("REF"), DATE("DATE"), TIME("TIME"),
    NAME("NAME"), VPA("VPA"), MERCHANT("MERCHANT"), NUM("NUM"), PHONE("PHONE"), EMAIL("EMAIL"), URL("URL"),
}

/**
 * One replaced span. start and end (exclusive) index the canonical text of the ORIGINAL message;
 * text is what was written in its place, "{AMT}" or "{DATE:dd-MMM-yy}".
 */
data class ScrubSpan(val placeholder: Placeholder, val start: Int, val end: Int, val text: String)

/** scrubbedText is the only thing that may leave the phone. spans never leave it. */
data class ScrubResult(val scrubbedText: String, val spans: List<ScrubSpan>)

/**
 * Replaces amounts, card and account digits, reference numbers, dates, balances, names, UPI ids and merchant names
 * with placeholders (D41), working on the canonical text (template-format.md 5.2).
 * Rule-based now; a small on-device model may replace or assist it later (D51). Pure, on-device, never throws.
 * Postcondition the pipeline checks before upload: the text passes the shared scrubbed-text check (scrub-check.md), the
 * same rules the API applies.
 */
fun interface Scrubber {
    fun scrub(canonicalText: String): ScrubResult
}

data class Detection(
    /** True when the message should go to the LLM or backend steps (D22). */
    val likelyEvent: Boolean,
    val type: EventType?,
    /** 0.0..1.0. Rules return 1.0 or 0.0. */
    val score: Float,
)

/** Likely-event detection. Sender and keyword rules now; a bundled classifier may replace it later (D34, D51). Pure. */
fun interface EventDetector {
    fun detect(senderKey: String, canonicalText: String): Detection
}

// ---------------------------------------------------------------- templates

/** template-format.md 8.1 modes. ParseMode ON_ARRIVAL and BACKFILL map to NEW; REPARSE to REPARSE. */
enum class TemplateMode { NEW, REPARSE }

data class StoredTemplate(val template: SmsTemplate, val state: TemplateLocalState)

/** Per-template outcome names of template-format.md 8.2, for diagnostics and the conformance fixtures. */
enum class TrialOutcome { SKIPPED_WITHDRAWN, SKIPPED_RETIRED, NO_PATTERN_MATCH, CONVERSION_FAILED, REQUIRED_MISSING, MATCHED }

/** Runs templates exactly as template-format.md sections 5 to 8 say. Pure, no I/O, no clock. */
interface TemplateEngine {
    /** Order of trial and retirement per template-format.md 8.2 and 10. Null when nothing matched. */
    fun match(senderHeader: String, body: String, receivedAt: Instant, mode: TemplateMode, templates: List<StoredTemplate>): FieldExtraction?

    /** Runs one template in mode NEW, ignoring retirement: the D43 test of a backend-written template. */
    fun test(template: SmsTemplate, senderHeader: String, body: String, receivedAt: Instant): FieldExtraction?

    /** Canonical text of template-format.md 5.2. */
    fun canonicalText(body: String): String
}

// ---------------------------------------------------------------- on-device LLM

enum class LlmAvailability { AVAILABLE, DOWNLOADABLE, UNAVAILABLE }

/** One value the LLM claims, with the raw substring it read it from (template-format.md 8.4). */
data class LlmField(val name: String, val raw: String, val value: String)

data class LlmExtraction(
    val eventType: EventType,
    val rail: Rail?,
    val fundingSource: FundingSource,
    /** Field names from template-format.md section 7; value is the converted value as a string. */
    val fields: List<LlmField>,
)

/**
 * The phone's own model (Gemini Nano on the reference Pixel), behind an interface so phones without one work (D17).
 * Implementations must not send anything off the device. Output is untrusted until ExtractionGuard accepts it.
 */
interface OnDeviceLlm {
    suspend fun availability(): LlmAvailability

    suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction?
}

/**
 * In the coroutine context while the model is asked about one message. The model sets [missed] when it has not tried the
 * message but may later: put off, not downloaded yet, no answer in time, or a failed call. It stays false when the model
 * answered, also when it found nothing, and when the phone has no model.
 */
class ModelRun : AbstractCoroutineContextElement(ModelRun) {
    @Volatile
    var missed = false

    companion object Key : CoroutineContext.Key<ModelRun>
}

sealed interface GuardVerdict {
    data class Accepted(val extraction: FieldExtraction, val droppedFields: List<String>) : GuardVerdict

    /** amount or card_last4 failed, so the whole extraction fails. */
    data class Rejected(val field: String) : GuardVerdict
}

/**
 * D20 and template-format.md 8.4: each value must come from a raw substring present in the canonical text
 * (digit-isolated for numeric types) that converts to exactly the claimed value, using the template engine's
 * conversion functions. A failing amount or card_last4 rejects everything; other failing fields are dropped.
 */
fun interface ExtractionGuard {
    fun check(canonicalText: String, receivedAt: Instant, extraction: LlmExtraction): GuardVerdict
}

// ---------------------------------------------------------------- backend templating

data class TemplateRequest(
    val senderKey: String,
    /** ScrubResult.text, after the user's preview where required (D42). Nothing else about the message is sent. */
    val scrubbedText: String,
    val detectedType: EventType?,
)

sealed interface TemplateBackendResult {
    data class Success(val template: SmsTemplate) : TemplateBackendResult
    data class RateLimited(val retryAfter: Duration?) : TemplateBackendResult
    data class Refused(val reason: String) : TemplateBackendResult
    data class Unavailable(val cause: Throwable?) : TemplateBackendResult
}

data class TemplateSync(val templateSetVersion: Long, val templates: List<SmsTemplate>)

/** The Go API's template endpoints. Wire format: the API spec and template-format.md. */
interface TemplateBackend {
    /** D32: get a template for a scrubbed, unmatched message. */
    suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult

    /** D49, D52: templates newer than sinceVersion (0 on first launch). */
    suspend fun fetchTemplates(sinceVersion: Long): TemplateSync
}

// ---------------------------------------------------------------- parse pipeline

data class IncomingSms(val senderHeader: String, val body: String, val receivedAt: Instant)

enum class ParseMode {
    /** A new SMS; the user may be prompted. */
    ON_ARRIVAL,

    /** Inbox import or background batch; never prompts. */
    BACKFILL,

    /** Re-running stored messages after new templates arrive (D54); never prompts, never calls the backend. */
    REPARSE,
}

enum class ConsentDecision { ALLOW, DENY, ASK_LATER }

/**
 * D42: decides whether the scrubbed preview of message [id] may be sent. ASK_LATER queues the message with
 * AWAITING_UPLOAD_CONSENT. An approval is for one message and one exact text, never for another message that happens
 * to scrub to the same text.
 */
fun interface UploadConsent {
    suspend fun decide(id: RawSmsId, preview: ScrubResult, senderKey: String, mode: ParseMode): ConsentDecision
}

/**
 * Finds or creates the instrument a parsed message is about (D37), by the rules in the Instrument KDoc.
 * Returns null when the message names no instrument and the issuer has no single obvious one; the message then goes to
 * review (INSTRUMENT_UNKNOWN).
 */
interface InstrumentResolver {
    suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument?

    /** The parse that [resolve] gave [instrument] for was saved: a newly created card now prompts the user to map it. */
    fun onSaved(instrument: Instrument) = Unit

    /** The parse that [resolve] gave [instrument] for was refused at the save: a card created for it alone goes again. */
    suspend fun onRefused(instrument: Instrument) = Unit
}

/**
 * FieldExtraction plus instrument to Events. Deterministic, so a rebuild gives the same ids:
 * EventId = "sms:<rawSmsId>:0". occurredAt = txn_date + txn_time in India time when both are present, txn_date at
 * 12:00 India time when only the date is, else receivedAt. Merchant key and category come from MerchantNormaliser.
 * A lounge voucher's benefit type: "international" in the text -> INTERNATIONAL_AIRPORT_LOUNGE, else "rail" ->
 * RAILWAY_LOUNGE, else DOMESTIC_AIRPORT_LOUNGE (case-insensitive); count = voucher_count or 1.
 */
fun interface EventFactory {
    fun build(sms: RawSms, extraction: FieldExtraction, instrument: Instrument, parserVersion: ParserVersion): List<Event>
}

/** Merchant name to merchant key and catalog category (product-scope: categories are inferred from the merchant). */
interface MerchantNormaliser {
    /** Lower case, runs of non-alphanumerics to one space, trimmed. Null for a blank name. */
    fun key(merchant: String?): String?

    /** A key from the catalog's spend_categories, or null when unknown. */
    fun category(merchantKey: String?, vpa: String?): String?
}

enum class IgnoreReason { UNREGISTERED_SENDER, PROMOTIONAL_SENDER, NOT_AN_EVENT, ALREADY_STORED }

sealed interface ParseOutcome {
    /** Nothing stored. */
    data class Ignored(val reason: IgnoreReason) : ParseOutcome

    data class Parsed(
        val rawSmsId: RawSmsId,
        val by: ParsedBy,
        val templateId: String?,
        val events: List<Event>,
    ) : ParseOutcome

    data class Queued(val rawSmsId: RawSmsId, val item: ReviewItem) : ParseOutcome
}

/**
 * D19 order, local first:
 * 1. SenderFilter: unregistered or promotional key -> Ignored, nothing stored.
 * 2. TemplateEngine.match (mode per ParseMode) -> Parsed(TEMPLATE).
 * 3. EventDetector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored.
 * 4. Store RawSms (status PENDING).
 * 5. OnDeviceLlm when AVAILABLE, then ExtractionGuard -> Parsed(ON_DEVICE_LLM). A model that has not tried the message
 *    yet -> Queued(WAITING_FOR_PHONE_MODEL), and step 6 is not reached.
 * 6. Not in REPARSE mode: Scrubber, UploadConsent, TemplateBackend.requestTemplate, then TemplateEngine.test on the
 *    original -> Parsed(BACKEND_TEMPLATE), and the template is stored as returned, normally status candidate (D55).
 *    A failed test -> Queued(TEMPLATE_TEST_FAILED).
 * 7. Otherwise Queued with the matching ReviewReason.
 * Then InstrumentResolver and EventFactory. Every Parsed outcome stores ParserVersion on the RawSms and, for template
 * matches, updates TemplateLocalState.lastMatchedAt.
 */
interface ParsePipeline {
    suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome

    /** D54: re-run stored messages in mode REPARSE (retired templates tried too, backend never called). */
    suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome>
}

// ---------------------------------------------------------------- derived views

data class SpendFilter(
    val excludedCategories: Set<String> = emptySet(),
    val eligibleCategories: Set<String> = emptySet(),
    val eligibleMerchants: Set<String> = emptySet(),
    val upiSpendCounts: Boolean = true,
) {
    companion object {
        val ALL = SpendFilter()
    }
}

data class SpendSummary(
    val instrumentId: InstrumentId,
    val window: DateWindow,
    val gross: Paise,
    val refunds: Paise,
    /** max(0, gross - refunds). */
    val net: Paise,
    val spendCount: Int,
    val byRail: Map<Rail, Paise>,
    /** Key null = uncategorised. */
    val byCategory: Map<String?, Paise>,
)

/** Pure. Eligibility rules: catalog-schema.md 4.4. The benefits engine uses netEligibleSpend for gates. */
interface SpendAggregator {
    fun netEligibleSpend(
        events: List<Event>,
        instrumentId: InstrumentId,
        window: DateWindow,
        filter: SpendFilter,
        asOf: LocalDate,
    ): Paise

    fun summarize(events: List<Event>, instrumentId: InstrumentId, window: DateWindow, asOf: LocalDate): SpendSummary
}

/**
 * D46, D47. Pure. Anchor = the latest reading of that kind for the instrument (BalanceUpdate.reading or a
 * balanceAfter on Spend, Refund, PaymentReceived), ordered by (occurredAt, id). Running total = anchor plus the
 * deltas of later events on the same instrument. A later reading simply becomes the new anchor: disagreement is
 * never surfaced to the user.
 */
interface BalanceTracker {
    /** Null when no reading of that kind was ever seen. */
    fun estimate(instrumentId: InstrumentId, kind: BalanceKind, events: List<Event>): BalanceEstimate?

    /** One estimate per (instrument, kind) that has an anchor. */
    fun estimateAll(instruments: List<Instrument>, events: List<Event>): List<BalanceEstimate>
}

/** Statement day as the most common day of month, tolerating drift and month-end clamping; fallback due date minus grace. Pure. */
interface BillingCycleEstimator {
    fun estimate(instrument: Instrument, events: List<Event>, issuer: Issuer?, today: LocalDate): BillingCycleEstimate
}

data class DedupResult(
    /** Input order preserved, duplicates removed. */
    val kept: List<Event>,
    /** Removed event id to the kept event id it duplicates. */
    val duplicateOf: Map<EventId, EventId>,
    /** Balance readings carried by removed events, re-emitted so BalanceTracker still sees them. */
    val readingsFromRemoved: List<Event>,
)

/**
 * D35: one UPI payment can produce several SMS. Pure. Groups Spend, Refund and PaymentReceived events that share
 * (upiRef, event type, amount), upiRef non-null. Keeps one per group: an event on a CREDIT_CARD instrument if there is
 * one (UPI on a RuPay credit card is card spend), else the earliest by (occurredAt, id). Events on archived (hidden)
 * instruments are kept only when the whole group is on archived ones: hidden instruments are left out of every total,
 * so keeping the hidden copy would lose a payment that a visible account also reported.
 * Each removed event that carried balanceAfter is re-emitted as a BalanceUpdate with id "<removed id>#balance".
 */
fun interface UpiDeduplicator {
    fun dedupe(events: List<Event>, instruments: List<Instrument>): DedupResult
}

/** D24: deterministic, no LLM, no clock, no I/O. Semantics and explanation templates: catalog-schema.md section 4. */
fun interface BenefitsEngine {
    fun evaluate(
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        /** Statement day per instrument, from BillingCycleEstimator or the user's override. */
        statementDays: Map<InstrumentId, Int>,
        /** Already deduplicated. */
        events: List<Event>,
        asOf: LocalDate,
    ): EntitlementState
}

// ---------------------------------------------------------------- catalog verification

sealed interface SnapshotVerification {
    data class Valid(val snapshot: CatalogSnapshot) : SnapshotVerification
    data class Invalid(val reason: String) : SnapshotVerification
}

/** catalog-schema.md section 6, steps 1 to 7, in order. Holds the app's public keys by key id. */
fun interface SnapshotVerifier {
    fun verify(bytes: ByteArray, envelope: SignatureEnvelope, installedVersion: Long?): SnapshotVerification
}

/** Instrument kind for a template's funding source and captured fields (template-format.md section 4). Null: no instrument field. */
fun instrumentKindOf(fundingSource: FundingSource, fields: ParsedFields): InstrumentKind? = when {
    fundingSource == FundingSource.CREDIT_CARD && fields.cardLast4 != null -> InstrumentKind.CREDIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.cardLast4 != null -> InstrumentKind.DEBIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.accountSuffix != null -> InstrumentKind.BANK_ACCOUNT
    else -> null
}
```

### 8.1 Parse order

`ParsePipeline` follows D19 and the diagram in system-design.md:

1. **Sender filter.** Unregistered or promotional keys: ignored, nothing stored.
2. **Templates.** `TemplateEngine.match`, mode `NEW` for `ON_ARRIVAL` and `BACKFILL`, `REPARSE` for `REPARSE`.
3. **Likely event?** `EventDetector`. Not an event (OTPs, offers): ignored, nothing stored.
4. **Store** the `RawSms` (status `PENDING`).
5. **On-device LLM** if `availability()` is `AVAILABLE`. Output passes `ExtractionGuard` or is discarded. The message queues with `WAITING_FOR_PHONE_MODEL`, and step 6 is not reached, when the model has not tried it yet: the slow stages were put off (inbox backfill), the model is `DOWNLOADABLE`, its status took over 5 seconds, or its answer took over 30 seconds or failed.
6. **Backend templating** (not in `REPARSE`): `Scrubber` on the canonical text; the pipeline refuses to upload if the scrubbed text fails the shared scrubbed-text check ([scrub-check.md](scrub-check.md)); `UploadConsent`, asked with the message id and the exact text that would be sent (`ASK_LATER` queues with `AWAITING_UPLOAD_CONSENT`); `TemplateBackend.requestTemplate`; `TemplateEngine.test` against the original. A pass stores the template as returned (normally status `candidate`, D55) with fresh local state and parses; a fail queues with `TEMPLATE_TEST_FAILED`.
7. **Review queue** otherwise, with the matching `ReviewReason`.

One message is worked on by one run at a time (arrival, inbox backfill, consent retry, re-parse or batch retry): a run that finds the message taken leaves it alone, and a consent retry then tells the user to try again in a moment. An arrival that finds it taken also schedules a batch run, because the other run may fail before it stores the message. So does an arrival that the on-device model has yet to try (step 5). The backfill waits for the message instead of moving its cursor past it.

**A message the phone's model has not tried is never sent (P30).** An item with `WAITING_FOR_PHONE_MODEL`:

- is not offered for sending, and a run that finds this reason never asks `UploadConsent` or calls the backend, whatever was approved.
- is tried again by every batch. A batch asks for the model's availability once. While that is not `AVAILABLE` the model stage is skipped and nothing about the item changes.
- becomes `AWAITING_UPLOAD_CONSENT` when the model answered without a usable result, or when the phone has no model (`UNAVAILABLE`). Without a model a new message gets that reason at once, in the backfill too.
- also becomes `AWAITING_UPLOAD_CONSENT` at the third run in which the model was `AVAILABLE` and gave no answer (`attempts`; re-parses do not count), or 7 days after it was queued, so a stuck model cannot hide the choice for ever.

The reason is only ever a first one: a message that has moved on does not go back to it. The batch retries `AWAITING_UPLOAD_CONSENT` items while `attempts` is at most 3, and only when the model is `AVAILABLE`, because nothing else in that run could change them. `BACKEND_UNAVAILABLE` items have no limit. Enums are stored as text, so the new reason needed no migration and older rows read as before.

**A message that fails during the inbox backfill is tried again.** Raw SMS is what everything is rebuilt from, so an error before step 4 must not drop one:

- The run goes on with the next message and saves the failed inbox row in a list of waiting rows: row id, counted attempts and when the last one was counted (nothing from the message, in the `sms_backfill` preferences, section 10a). The next run, from the import's own retry, "Try again" or the daily batch, first reads new rows and then tries each waiting row again, the least recently tried first.
- A failed try counts as an attempt only if storing works, and at most once per row in 24 hours (a last attempt in the future, after the clock was set back, does not count as recent). After 3 counted attempts the row is given up.
- Storing works if the run stored something (`Parsed` or `Queued`; `Ignored` proves nothing about writing) or the **storage check** passes: a row (`storage_check`) is written to `sync_state` in the encrypted database and deleted again. The check runs after 10 failures with nothing stored in between, when a failing row no longer fits on the list, and at the end of a run that had failures and stored nothing. The last check in a run decides.
- So an outage gives up nothing, because the check fails too, and bad messages cannot hold up the import for good, however many there are: the check passes, the run goes on past them, and they are given up after three days with a run.
- Given-up messages are counted. The setup screen and Settings say how many there were.
- A run stops when the storage check fails. The rest of the inbox is left for the next run.
- At most 1,000 rows wait. When the list is full, reading new rows stops before the next one that fails, so the cursor never passes a row that is not on the list. The waiting rows are still tried, and those given up make room for the next run.
- An inbox that cannot be read (the provider gives no cursor) is a failed run, tried again later. A waiting row is dropped as deleted only when the inbox was read and the row is not in it.
- The import's worker retries 3 times with growing delays (from 1 minute), then leaves the rest to the daily batch. Runs that only waited for the card list or for the database to open are not counted. It starts a charging batch only when something was stored or nothing is waiting.
- While a failed message waits, the backfill is not finished and setup does not show it as done.
- A catalog that adds a sender rescans the whole inbox, given-up messages included.
- One backfill runs at a time.

As a second guard, both saves are a compare-and-set in one transaction. A refused save writes nothing and the outcome is `Ignored(ALREADY_STORED)`:

- **Queueing** is refused when, after this run read the message, it was parsed or dismissed, or the user declined to send it (`UPLOAD_DECLINED`). So a slow run never replaces a parsed payment with a review item, and never asks again after "Not now". The daily retry also skips a message declined since the batch listed it. A run reads the review item once, at its start, and the save compares with that copy.
- **Saving a parse** is refused when, after this run read the message, the user dismissed it or entered it by hand. A newer parse may replace an older one. A saved parse resolves whatever review item is open for the message, also one this run never saw.

Dismissing a message ("Skip") resolves its review item, sets `DISMISSED` and deletes the events derived from it, in one transaction, so a parse that landed just before the tap is not counted. The `RawSms` stays stored.

After a parse: `InstrumentResolver` (null result queues with `INSTRUMENT_UNKNOWN`), then `EventFactory`. A new card is stored before the parse, because its events refer to it, but only if the user has not settled the message by then; it is announced (`onSaved`) only once the parse is saved. If the save is refused (`onRefused`), a card created for that message is removed again, unless another message is using it, it has events, or the user has changed it. Every parsed `RawSms` records the `ParserVersion` (`pipeline` = the app's parser code version, `templateSet` = the template dataset version held at the time) and `parsedBy`, and template matches update `TemplateLocalState.matched(receivedAt)`.

When a template sync adds or changes templates (D54), the daily job calls `reparse` on every `RawSms` that is `PENDING` or `IN_REVIEW`, and on messages parsed by a template that became `withdrawn`.

### 8.2 BalanceTracker rules

For each (instrument, kind):

- **Readings:** `BalanceUpdate.reading`, and `balanceAfter` on `Spend`, `Refund` and `PaymentReceived`, plus the re-emitted readings in `DedupResult.readingsFromRemoved`.
- **Anchor:** the reading of that kind with the greatest (`occurredAt`, `id`).
- **Running total:** anchor amount plus the deltas of events on the same instrument that sort after the anchor event by (`occurredAt`, `id`). An event that carries a reading is the anchor itself, so its own delta is never applied on top of its reading.

| Event | `AVAILABLE_BALANCE` | `AVAILABLE_CREDIT_LIMIT` | `OUTSTANDING` |
|---|---|---|---|
| `Spend` | − amount | − amount | + amount |
| `Refund` | + amount | + amount | − amount |
| `PaymentReceived` | + amount | + amount | − amount |
| `FeeCharged` | − amount | − amount | + amount |
| anything else | 0 | 0 | 0 |

- `basis` is `OBSERVED` when no delta was applied, else `ESTIMATED`. The UI shows `anchor.observedAt` either way (D46).
- A new reading that disagrees with the running total just becomes the anchor. Nothing is surfaced to the user (D47).
- No floor at zero: an estimate can go negative if SMS were missed; the next reading corrects it.
- A debit card SMS that states the account balance gives an `AVAILABLE_BALANCE` reading on the debit card instrument. The app does not guess which account a debit card is linked to.

### 8.3 BillingCycleEstimator rules

Only `CREDIT_CARD` instruments have a cycle; every other kind returns `method = NONE`, `statementDay = null`, `confidence = 0.0`.

1. **Override.** `statementDayOverride` set: `USER_OVERRIDE`, confidence 1.0.
2. **Observations.** For each `StatementGenerated` on the instrument: `statementDate`, or if null the India date of `occurredAt`. Observations within 3 days of an earlier one are the same statement sent twice; keep the earliest. Use the 12 most recent.
3. **Vote.** For each candidate day D from 1 to 31, an observation o supports D when `|o.dayOfMonth − clamp(D, length of o's month)| ≤ 2`. Choose the D with the most support; ties go to the smaller total distance, then the smaller D. Clamping makes 28 Feb, 30 Apr and 31 May all support D = 31 exactly; the tolerance absorbs SMS that arrive a day or two late. `STATEMENT_HISTORY`, confidence `support / n × min(1, n / 3)`.
4. **Fallback.** No statement observations: take every stated `dueDate` (from `DueReminder` and `StatementGenerated`), subtract the issuer's `typicalGraceDays`, and vote the same way. `DUE_DATE_MINUS_GRACE`, confidence `0.5 × support / n × min(1, n / 3)`. No issuer grace days, or no due dates: `NONE`.
5. **graceDays:** the most common (`dueDate − statementDate`) in days over statements that state both; ties go to the smaller; else the issuer's `typicalGraceDays`.
6. **nextStatementDate:** `clamp(D, this month)` if today is on or before it, else `clamp(D, next month)`.
7. **nextDueDate:** the earliest stated due date on or after today, if any; else the earliest of (last statement date on or before today + graceDays) and (nextStatementDate + graceDays) that is on or after today; null without graceDays.

Confidence is internal: it is shown only in settings or advanced settings (D23). The benefits engine receives `statementDay` from any method other than `NONE`.

### 8.4 BenefitsEngine

`BenefitsEngine.evaluate` must reproduce every `expected` in [fixtures/benefits/](fixtures/benefits/) exactly, explanations included. The rules are catalog-schema.md section 4. The engine reads no clock: the caller passes `asOf` (normally today's India date).

## 9. Fixture JSON encoding

[fixtures/benefits/](fixtures/benefits/) files decode with `CoreJson` into this test-side class (declare it in the test source set, not in `:core-model`):

```kotlin
@Serializable
data class BenefitsFixture(
    val name: String,
    val description: String,
    @SerialName("as_of") @Serializable(with = LocalDateIso::class) val asOf: LocalDate,
    val catalog: CatalogSnapshot,
    val instruments: List<Instrument>,
    @SerialName("statement_days") val statementDays: Map<InstrumentId, Int>,
    val events: List<Event>,
    val expected: EntitlementState,
)
```

The test is: `engine.evaluate(f.catalog, f.instruments, f.statementDays, f.events, f.asOf) == f.expected`.

## 10. Room entities

Room 3 (`androidx.room3`, 3.0.3) with KSP, on SQLCipher for Android (`net.zetetic:sqlcipher-android` 4.22.0) through its `SQLCipherDriver` passed to `setDriver`, per D33. Room 3 has no SupportSQLite API, so the SQLCipher driver is the integration point. The passphrase is random, generated on first run, wrapped by an Android Keystore key, and Android auto-backup is off for the app (`android:allowBackup="false"`). If SQLCipher's Room 3 driver turns out unusable, fall back to Room 2.8.5 (`androidx.room`) with SQLCipher's `SupportOpenHelperFactory`; the entities stay the same apart from the import package.

Storage conventions: instants as epoch milliseconds, dates as `YYYY-MM-DD` text, money as paise in INTEGER columns, enums as their `@SerialName` strings, JSON columns as `CoreJson` text.

| Table | Holds | Lifetime |
|---|---|---|
| `instruments` | `Instrument` | User data. Never rebuilt. |
| `raw_sms` | `RawSms` | Source of truth. Never rebuilt. |
| `manual_entries` | `ManualEntry` | User data. Never rebuilt. |
| `events` | Every `Event`, SMS-derived and manual | Derived. Rebuild: delete rows with `source = 'sms'`, re-parse `raw_sms`, re-insert manual entries. |
| `templates`, `template_senders` | `SmsTemplate` records as synced | Synced. Upserted by id. |
| `template_state` | `TemplateLocalState` | Phone-only. Kept across template upserts. |
| `review_queue` | `ReviewItem` | Derived from parsing; resolution is user data. |
| `balance_anchors` | `BalanceAnchor` | Cache; recomputable from `events`. |
| `billing_cycle_estimates` | `BillingCycleEstimate` | Cache; recomputable from `events`. |
| `catalog_snapshots` | Verified snapshot bytes and envelope | The active snapshot and the one before it. |
| `sync_state` | Template dataset version, catalog version, last sync time; for a moment, the storage check's row (8.1) | Phone state. |
| `category_overrides` | The user's spend-category corrections (core-merchant `CategoryOverride`), by merchant key | User data. Never rebuilt. Added in database version 2 (migration 1 to 2 creates the table). |

Entitlement state is not stored: it is cheap to compute and depends on today's date.

`RoomEntities.kt`:

```kotlin
package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

// Instants are epoch milliseconds (UTC). Dates are ISO "YYYY-MM-DD" strings. Money is paise (Long).
// Enums are stored as their @SerialName strings. JSON columns use CoreJson.

/** USER DATA. Instrument. Survives a rebuild. */
@Entity(
    tableName = "instruments",
    indices = [Index(value = ["issuer_id", "kind", "last4"], unique = true)],
)
data class InstrumentEntity(
    @PrimaryKey val id: String,
    val kind: String,
    @ColumnInfo(name = "issuer_id") val issuerId: String?,
    val last4: String,
    @ColumnInfo(name = "product_id") val productId: String?,
    val nickname: String?,
    @ColumnInfo(name = "discovered_at") val discoveredAt: Long,
    @ColumnInfo(name = "discovered_from") val discoveredFrom: String?,
    @ColumnInfo(name = "card_since") val cardSince: String?,
    @ColumnInfo(name = "statement_day_override") val statementDayOverride: Int?,
    val archived: Boolean,
)

/** SOURCE OF TRUTH. RawSms (D21). */
@Entity(
    tableName = "raw_sms",
    indices = [Index("status"), Index("sender_key"), Index("received_at")],
)
data class RawSmsEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sender_header") val senderHeader: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
    val body: String,
    val status: String,
    @ColumnInfo(name = "parsed_by") val parsedBy: String?,
    @ColumnInfo(name = "template_id") val templateId: String?,
    @ColumnInfo(name = "parser_pipeline") val parserPipeline: Int?,
    @ColumnInfo(name = "parser_template_set") val parserTemplateSet: Long?,
    @ColumnInfo(name = "last_parsed_at") val lastParsedAt: Long?,
)

/** USER DATA. ManualEntry; payload is the Event as CoreJson. */
@Entity(tableName = "manual_entries")
data class ManualEntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
)

/**
 * DERIVED. Every Event, SMS-derived and manual, in one table. payload_json is the full Event (CoreJson, with "type");
 * the other columns are copies for querying. Rebuilt by deleting rows with source 'sms' and re-parsing raw_sms.
 */
@Entity(
    tableName = "events",
    indices = [
        Index(value = ["instrument_id", "local_date"]),
        Index("type"),
        Index("upi_ref"),
        Index("raw_sms_id"),
    ],
    foreignKeys = [
        ForeignKey(entity = InstrumentEntity::class, parentColumns = ["id"], childColumns = ["instrument_id"]),
    ],
)
data class EventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "instrument_id") val instrumentId: String,
    val type: String,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    /** India date of occurred_at. */
    @ColumnInfo(name = "local_date") val localDate: String,
    /** 'sms' or 'manual'. */
    val source: String,
    @ColumnInfo(name = "raw_sms_id") val rawSmsId: String?,
    val amount: Long?,
    val rail: String?,
    @ColumnInfo(name = "upi_ref") val upiRef: String?,
    /** Set when UpiDeduplicator removed this event in favour of another. */
    @ColumnInfo(name = "duplicate_of") val duplicateOf: String?,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
)

/** Template record as received (template.schema.json, stored verbatim) plus indexed copies. */
@Entity(tableName = "templates", indices = [Index("status")])
data class TemplateEntity(
    @PrimaryKey val id: String,
    val version: Long,
    val status: String,
    val priority: Int,
    @ColumnInfo(name = "event_type") val eventType: String,
    @ColumnInfo(name = "template_json") val templateJson: String,
)

/** Senders a template applies to; one row per (template, sender key). Lets the engine load candidates by sender. */
@Entity(
    tableName = "template_senders",
    primaryKeys = ["template_id", "sender_key"],
    indices = [Index("sender_key")],
    foreignKeys = [
        ForeignKey(
            entity = TemplateEntity::class,
            parentColumns = ["id"],
            childColumns = ["template_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TemplateSenderEntity(
    @ColumnInfo(name = "template_id") val templateId: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
)

/** TemplateLocalState (template-format.md section 10). Kept across upserts of the template record. */
@Entity(tableName = "template_state")
data class TemplateStateEntity(
    @PrimaryKey @ColumnInfo(name = "template_id") val templateId: String,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_matched_at") val lastMatchedAt: Long?,
)

/** ReviewItem. One open item per raw SMS. */
@Entity(
    tableName = "review_queue",
    indices = [Index("resolved_at")],
    foreignKeys = [
        ForeignKey(entity = RawSmsEntity::class, parentColumns = ["id"], childColumns = ["raw_sms_id"], onDelete = ForeignKey.CASCADE),
    ],
)
data class ReviewItemEntity(
    @PrimaryKey @ColumnInfo(name = "raw_sms_id") val rawSmsId: String,
    val reason: String,
    @ColumnInfo(name = "detected_type") val detectedType: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val attempts: Int,
    @ColumnInfo(name = "resolved_at") val resolvedAt: Long?,
    val resolution: String?,
)

/** DERIVED CACHE. BalanceAnchor per (instrument, kind). */
@Entity(tableName = "balance_anchors", primaryKeys = ["instrument_id", "kind"])
data class BalanceAnchorEntity(
    @ColumnInfo(name = "instrument_id") val instrumentId: String,
    val kind: String,
    val amount: Long,
    @ColumnInfo(name = "observed_at") val observedAt: Long,
    @ColumnInfo(name = "source_event_id") val sourceEventId: String,
)

/** DERIVED CACHE. BillingCycleEstimate per instrument. */
@Entity(tableName = "billing_cycle_estimates")
data class BillingCycleEstimateEntity(
    @PrimaryKey @ColumnInfo(name = "instrument_id") val instrumentId: String,
    @ColumnInfo(name = "statement_day") val statementDay: Int?,
    val method: String,
    val confidence: Double,
    @ColumnInfo(name = "supporting_observations") val supportingObservations: Int,
    @ColumnInfo(name = "total_observations") val totalObservations: Int,
    @ColumnInfo(name = "grace_days") val graceDays: Int?,
    @ColumnInfo(name = "next_statement_date") val nextStatementDate: String?,
    @ColumnInfo(name = "next_due_date") val nextDueDate: String?,
    @ColumnInfo(name = "computed_at") val computedAt: Long,
)

/** Verified catalog snapshots: the active one and the one before it (catalog-schema.md section 6, step 8). */
@Entity(tableName = "catalog_snapshots", indices = [Index("active")])
data class CatalogSnapshotEntity(
    @PrimaryKey val version: Long,
    /** The exact downloaded bytes; re-verified against the envelope on every load. */
    val content: ByteArray,
    @ColumnInfo(name = "envelope_json") val envelopeJson: String,
    @ColumnInfo(name = "installed_at") val installedAt: Long,
    val active: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is CatalogSnapshotEntity && other.version == version
    override fun hashCode(): Int = version.hashCode()
}

/** Small key/value state: "template_set_version", "catalog_version", "last_daily_sync_at", "storage_check" (8.1). */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val key: String,
    val value: String,
)

/**
 * USER DATA. A user's spend-category correction for one merchant key (core-merchant CategoryOverride). A null
 * [category] means the user marked the merchant as uncategorised. Survives a rebuild and catalog updates.
 */
@Entity(tableName = "category_overrides")
data class CategoryOverrideEntity(
    @PrimaryKey @ColumnInfo(name = "merchant_key") val merchantKey: String,
    val category: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
```

A correction applies to the merchant from then on: the categoriser consults it for every later event, and saving it
rewrites the `category` of that merchant's stored SMS-derived `Spend` and `Refund` events (their UPI duplicate mark
kept). Manual entries are not changed.

## 10a. Preferences (outside the database)

UI preferences live in the app-private SharedPreferences file `ui`, not in the encrypted database: they hold no
personal data and are not rebuilt from raw SMS. Not backed up (D33 turns backup off).

| Key | Type | Values | Written by |
|---|---|---|---|
| `onboarding_done` | boolean | `true` once onboarding is completed | `AndroidUiHooks.completeOnboarding` |
| `theme_mode` | string | `Dark` (default when missing or unknown), `Light`, `System` (a `ThemeMode` name) | `ThemePreference.set`, from Settings → Appearance; read by `MainActivity` before the first frame (ui-design.md 2.1) |

The inbox backfill keeps its place in a second file, `sms_backfill`: the last inbox row id handled, the failed rows that
wait for another try (row id, counted attempts, time of the last counted one; at most 1,000), the sender keys it ran under
(public catalog data), running counts and how many worker runs only waited. Nothing from any message.

## 11. Deviations and open points

- **Template types not redefined.** `SmsTemplate` mirrors template.schema.json; `ParsedFields` uses the field names and conversions of template-format.md section 7; `TemplateLocalState` uses its section 10 (183-day retirement, `first_seen_at`). If template-format.md changes, these follow.
- **Q1** (where the six-month clock lives) is still open in decisions.md. This model follows the working assumption and template-format.md: on the phone, in `template_state`.
- **Lounge voucher benefit type** is inferred from the SMS text (section 8, `EventFactory`), because templates capture no benefit type.
