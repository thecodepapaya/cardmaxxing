# Phone data model

Last updated: 2027-01-02

Binding contract for the Android app: the core model types, the interfaces between phone modules, and the Room tables. The Kotlin below is exact. It was compiled with Kotlin 2.5.0 and kotlinx-serialization-json 1.13.0, and every fixture in [fixtures/benefits/](fixtures/benefits/), the sample snapshot in [fixtures/catalog/](fixtures/catalog/) and every template object in [fixtures/templates/](fixtures/templates/) decodes into these types and re-encodes to the same JSON. Copy the declarations as they are, one file per block under the file name shown; change them here first if they must change.

Related specs:

- [catalog-schema.md](catalog-schema.md): the catalog snapshot, the benefits engine semantics and the explanation templates.
- [template-format.md](template-format.md): the template object, sender normalisation, canonical text, matching, field conversion, the literal-presence rule, placeholders and template lifetime. This file does not redefine any of it; `SmsTemplate` below is a plain mirror of [template.schema.json](template.schema.json).

## 1. Modules and packages

| Gradle module | Path | Kind | Holds |
|---|---|---|---|
| `:core-model` | `app/core-model` | Kotlin/JVM library, no Android dependency | Everything in sections 2 to 9 |
| `:app` | `app/app` | Android application | Room entities (section 10), DAOs, WorkManager jobs, UI, and implementations of the interfaces that need Android (`OnDeviceLlm`, `TemplateBackend`) |

Implementations of the pure interfaces (`TemplateEngine`, `Scrubber`, `EventDetector`, `ExtractionGuard`, `SpendAggregator`, `BalanceTracker`, `BillingCycleEstimator`, `UpiDeduplicator`, `BenefitsEngine`) live in JVM modules too, so they run in plain unit tests. Which module holds which implementation is the app scaffold's choice; the interfaces live in `:core-model`.

| Package | Contents |
|---|---|
| `dev.thecodepapaya.cardmaxxing.core.model` | Ids, money, instruments, events, raw SMS, template state, review queue, balances, billing cycle, entitlements |
| `dev.thecodepapaya.cardmaxxing.core.model.catalog` | Catalog snapshot types, the merchant code table |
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
    /** One count for domestic and international visits. */
    @SerialName("airport_lounge") AIRPORT_LOUNGE,
    @SerialName("railway_lounge") RAILWAY_LOUNGE,
    @SerialName("lounge_guest_visit") LOUNGE_GUEST_VISIT,
    @SerialName("golf_round") GOLF_ROUND,
    @SerialName("golf_lesson") GOLF_LESSON,
    @SerialName("meet_and_greet") MEET_AND_GREET,
    @SerialName("airport_transfer") AIRPORT_TRANSFER,
    @SerialName("spa_visit") SPA_VISIT,
    @SerialName("movie_offer") MOVIE_OFFER,
    @SerialName("dining_offer") DINING_OFFER,
    @SerialName("concierge") CONCIERGE,
    @SerialName("membership") MEMBERSHIP,
    @SerialName("insurance_cover") INSURANCE_COVER,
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

**Any bank, any card (P34, P36).** Nothing here needs the catalog to know the bank or the card:

- **Issuer key.** `issuerId` is a catalog issuer id, or a *local key* while the catalog does not know the bank: `sender:<KEY>` for a card found in messages from a sender with no catalog issuer (`KEY` is the normalised sender id, template-format.md 5.1). A bank only the bank-sender list names (8.5) has that list's issuer id, which is the id the catalog would give it. A bank's id cannot contain `:`, so the two never collide. `IssuerKeys` below builds and tells them apart. New rows always have a key; null remains readable for rows written before this.
- **A card the catalog does not list** is a full card: the user can pick its bank from all the app knows (`KnownBanks` in `core-parsing`: the catalog's issuers and the bank-sender list's, each once, A to Z; D114), type the name on the card, say it is credit or debit, and optionally give its network, credit limit, bill date (`statementDayOverride`) and pay-by day. `unlisted = true` records the user's answer "It's a different Northwind credit card", which ends the "Which card is this?" prompts (ui-design.md, "Cards layout"). It is cleared when the card is mapped to a product.
- **What the user said is user data**: `cardName`, `network`, `creditLimit`, `dueDayOverride`, `unlisted`, `declinedProductIds`, `movedFrom`, and what they chose in `countedSenders` (8.7). Never derived, never rebuilt, never sent anywhere.
- **Bank accounts are never added by hand** (they have nothing to show without messages); they appear from SMS only.
- **`accountKind` is derived** (P101): what the account's own bank calls it, worked out again from the stored messages (8.7, "Kind of account"). The user never types it.
- **`abroad` is derived too** (P104): that a card or account is of a bank in another country, with its currency, its name and its last stated balance (8.7, "Other countries").

`Instrument.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** Issuer keys (P34): a bank's issuer id (the catalog's, or the bank-sender list's), or a local key while the bank is not known. */
object IssuerKeys {
    /** Issuer of a card found in messages from a sender that has no catalog issuer. */
    fun forSender(senderKey: String): String = "sender:$senderKey"

    /** True for "sender:..." keys. An issuer id never contains ':'. */
    fun isLocal(issuerId: String?): Boolean = issuerId != null && ':' in issuerId

    /** The sender key of a "sender:<KEY>" issuer, else null. */
    fun senderOf(issuerId: String?): String? = issuerId?.takeIf { it.startsWith("sender:") }?.removePrefix("sender:")
}

@Serializable
enum class InstrumentKind {
    @SerialName("credit_card") CREDIT_CARD,
    @SerialName("debit_card") DEBIT_CARD,
    @SerialName("bank_account") BANK_ACCOUNT,

    /** A prepaid wallet of a provider on the wallet list (P95). No template or [FundingSource] names one: `InstrumentResolver.wallet` makes it. */
    @SerialName("wallet") WALLET,
}

/** What a bank account is, when its own bank's messages say so (8.7, "Kind of account", P101). Display only: nothing computes with it. */
@Serializable
enum class AccountKind {
    @SerialName("ppf") PPF,
    @SerialName("ssy") SUKANYA_SAMRIDDHI,
    @SerialName("recurring_deposit") RECURRING_DEPOSIT,
    @SerialName("fixed_deposit") FIXED_DEPOSIT,
}

/**
 * What the phone knows of a card or account of a bank in another country (8.7, "Other countries", P104). [name] is made from the
 * sender and the words its own messages print; [balance] is the newest one they state, in [currency] and never in rupees.
 */
@Serializable
data class Abroad(
    /** ISO code of the money kept there. Never INR. */
    val currency: String,
    val name: String,
    val balance: AbroadBalance? = null,
) {
    init {
        require(currency != "INR" && name.isNotBlank())
    }
}

/** A balance in another currency, as the bank stated it at [observedAt]. Nothing is worked out from it. */
@Serializable
data class AbroadBalance(
    val kind: BalanceKind,
    val hundredths: Long,
    @SerialName("observed_at") val observedAt: Instant,
)

/**
 * A card, bank account or wallet the phone discovered from SMS (D37), or a card the user added.
 * User data: it survives a rebuild of the derived tables.
 * Identity is (issuerId, kind, last4). From a template match (template-format.md section 4):
 * funding credit_card + card_last4 -> CREDIT_CARD; funding bank_account + card_last4 -> DEBIT_CARD;
 * funding bank_account + account_suffix only -> BANK_ACCOUNT.
 * A wallet has no ending: it is (provider id, WALLET, ""), so there is one per provider (P95).
 * The properties after [archived] (P36) have defaults and are left out of the JSON when default, so JSON written
 * before them, and every fixture, decodes and re-encodes unchanged.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Instrument(
    val id: InstrumentId,
    val kind: InstrumentKind,
    /** Issuer key: a catalog issuer id or a local key ([IssuerKeys]); a wallet's is its provider's id. Null only in rows written before local keys existed. */
    @SerialName("issuer_id") val issuerId: String?,
    /** Cards: the 4 digits of card_last4. Bank accounts: the longest ending seen, 3 to 6 digits of account_suffix (8.7, "One account, several endings"). Wallets: empty. */
    val last4: String,
    /** Catalog product the user mapped this card to. Always null for bank accounts and wallets. */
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
    /** Name printed on the card, as the user typed it, 1 to 60 code points, trimmed. Cards only. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("card_name") val cardName: String? = null,
    /** Network the user chose. Display only; a mapped product's network wins. Cards only. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val network: Network? = null,
    /** The user said it is another card of its bank than the ones listed. Ends the "Which card is this?" prompts. False whenever productId is set. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unlisted: Boolean = false,
    /** Total credit limit the user typed. Credit cards only. Display only: no rule or estimate computes with it. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("credit_limit") val creditLimit: Paise? = null,
    /** Day of month the bill is to be paid by, 1..31, set by the user. Used only when nothing better is known (8.3). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("due_day_override") val dueDayOverride: Int? = null,
    /** Catalog products the user was offered for this card and said no to; they are not offered again (ui-design.md, "Now listed"). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("declined_product_ids") val declinedProductIds: List<String> = emptyList(),
    /**
     * Sender keys whose messages count on this card while no listed sender reports on it (8.7, "Own reports"): what the user
     * chose, or the sender the card was found from once its issuer key no longer says so. Empty: the issuer key decides.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("counted_senders") val countedSenders: List<String> = emptyList(),
    /**
     * Catalog issuer ids this card had before the user said it is another bank's (8.7, "The user names another bank").
     * Messages filed under them that print this card's digits still belong to it.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("moved_from") val movedFrom: List<String> = emptyList(),
    /** The wallet provider's name, as the wallet list wrote it when the last message was read. Set for wallets, and only for them. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("provider_name") val providerName: String? = null,
    /** Derived from the stored messages (8.7, "Kind of account") and written by `DerivedViewsRefresher` alone. Bank accounts only. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("account_kind") val accountKind: AccountKind? = null,
    /** Derived from the stored messages (8.7, "Other countries") and written by `DerivedViewsRefresher` alone. Read it through [away]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val abroad: Abroad? = null,
) {
    init {
        require(last4.all { it in '0'..'9' }) { "last4 must be ASCII digits" }
        require(
            when (kind) {
                InstrumentKind.CREDIT_CARD, InstrumentKind.DEBIT_CARD -> last4.length == 4
                InstrumentKind.BANK_ACCOUNT -> last4.length in 3..6
                InstrumentKind.WALLET -> last4.isEmpty()
            },
        ) { "bad last4 length" }
        require(statementDayOverride == null || statementDayOverride in 1..31)
        require(isCard || productId == null) { "only a card maps to a product" }
        require(dueDayOverride == null || dueDayOverride in 1..31)
        require(creditLimit == null || (kind == InstrumentKind.CREDIT_CARD && creditLimit.value > 0)) { "credit limit is for credit cards" }
        require(!unlisted || (productId == null && isCard)) { "unlisted is for cards with no product" }
        require(isCard || (cardName == null && network == null)) { "card details are for cards" }
        require(isWallet == !providerName.isNullOrBlank()) { "a wallet, and nothing else, has a provider's name" }
        require(!isWallet || !issuerId.isNullOrBlank()) { "a wallet is known by its provider" }
        require(isAccount || accountKind == null) { "only a bank account has a kind of account" }
        require(!isWallet || abroad == null) { "a wallet holds rupees" }
    }

    /** No product and no answer yet: the one predicate behind every "Which card is this?" prompt. */
    val needsAnswer: Boolean get() = isCard && productId == null && !unlisted && !archived && !isAbroad

    /** [abroad] while the bank is known by its sender alone: naming the bank settles what this is, whatever the messages say. */
    val away: Abroad? get() = abroad.takeIf { IssuerKeys.senderOf(issuerId) != null }

    /** Of a bank in another country (P104): listed apart, its money shown in its own currency. */
    val isAbroad: Boolean get() = away != null

    /** In no rupee total: hidden by the user, or of another country, whose money is never turned into rupees. */
    val leftOut: Boolean get() = archived || isAbroad

    /** A credit or debit card. Not the opposite of [isAccount]: a wallet is neither. */
    val isCard: Boolean get() = kind == InstrumentKind.CREDIT_CARD || kind == InstrumentKind.DEBIT_CARD

    val isAccount: Boolean get() = kind == InstrumentKind.BANK_ACCOUNT

    /** Money held by a wallet provider (P95): no bill, limit, benefit or catalog product, and never one with a card or account. */
    val isWallet: Boolean get() = kind == InstrumentKind.WALLET

    /**
     * Messages filed under [issuerId] can be about this one: it is its issuer, or was until the user named another bank,
     * or it is the key of a sender that reports on it, whose bank the user has said.
     */
    fun answersTo(issuerId: String): Boolean =
        this.issuerId == issuerId || issuerId in movedFrom || IssuerKeys.senderOf(issuerId)?.let { it in countedSenders } == true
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
| Paid from a wallet, whatever the money in it came from | `Spend` | as the SMS says, else `OTHER` | `WALLET` |
| Money the user added to a wallet | `PaymentReceived` | as the SMS says, else `OTHER` | `WALLET` |
| Cashback or a promotional credit in a wallet | `PaymentReceived` with `promotional`, and `expiresOn` when printed | `OTHER` | `WALLET` |
| Refund to a wallet | `Refund` | `OTHER` | `WALLET` |

Money moved to a card or account of the user's own is told by two messages, a `Spend` on the account and a `PaymentReceived` on the other side. Which debits those are is worked out from the ledger, never stored: `CountedEvents` gives such a debit as an `OwnTransfer` (8.2). A card payment that puts money in the user's own wallet stays a `Spend` and gets `loadedTo`, also worked out and never stored (P95).

On a wallet only (P95), a `PaymentReceived` takes `valid_until` as `expiresOn`, and is `promotional` when the wallet reader found that the provider gave the money (`FieldExtraction.promotional`; 8.5, "Wallets"). A gift card is money somebody paid.

Template field to event property, for the `EventFactory`: `amount` → `amount`; `merchant` → `merchantRaw` (and `merchantKey`, `category` through `MerchantNormaliser`); `upi_ref` → `upiRef`; the same `upi_ref`, else `txn_ref`, else the 12 digits printed right after "UPI" when they are one number, and no mobile number (91 and 6 to 9) or UPI address → `reference` on `Spend` and `PaymentReceived`; `available_balance` → `balanceAfter` of kind `AVAILABLE_BALANCE`, `available_limit` → `AVAILABLE_CREDIT_LIMIT`, `total_outstanding` → `OUTSTANDING` (on a `balance_update` message, the first present of those three, in that order, becomes `BalanceUpdate.reading`); `total_due`, `minimum_due`, `due_date`, `statement_date` → the same-named properties; `emi_tenure_months` → `tenureMonths`; `points`, `points_balance` → `points`, `balanceAfter`; `voucher_count` → `count`; `effective_date` → `effectiveFrom`. `fee_description` maps to `FeeKind` by case-insensitive keyword: `annual` or `renewal` → `ANNUAL`, `joining` → `JOINING`, `late` → `LATE_PAYMENT`, `interest` or `finance charge` → `INTEREST`, `markup`, `cross currency`, `forex` or `foreign currency` → `FOREX_MARKUP`, `gst` or `tax` → `TAX`, else `OTHER`. `occurredAt` is `txn_date` at `txn_time`, or at the end of that day (23:59:59) when no time is given, in India time, and never later than the message's arrival; without a date it is the arrival (P92). So a message that gives only today's date stands where it arrived, one that arrives a day late stands at the end of the day it names, and a misread date in the future cannot make a reading the newest for years. What an amount in another currency becomes is section 8.8: the event keeps its own currency in `foreign`, and `amount` holds rupees or zero. `voucher_code` is never copied out of the raw SMS.

`Event.kt`:

```kotlin
@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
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

/** Where the rupee value of a [ForeignAmount] came from (8.8). */
@Serializable
enum class RupeeSource {
    /** The same message states it. */
    @SerialName("stated") STATED,
    /** A later message of the bank posted the payment in rupees; the two are linked. */
    @SerialName("posted") POSTED,
    /** The user typed it. */
    @SerialName("user") USER,
    /** Nobody has said: the phone's own [RupeeEstimate]. */
    @SerialName("estimated") ESTIMATED,
}

/**
 * How the phone estimated the rupees of a [ForeignAmount]: everything the figure follows from, so it can be explained and
 * is the same whenever it is worked out again (8.8). Made once and kept; a later rate or fee does not change it.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RupeeEstimate(
    /** Millionths of a rupee for one unit of the currency. */
    @SerialName("rate_micros") val rateMicros: Long,
    /** The day the rate is of: the payment's, or the last one before it that has a rate. */
    @SerialName("rate_on") val rateOn: LocalDate,
    /** The foreign currency fee, in basis points, without the GST that [rupeesFor] adds on it. */
    @SerialName("markup_bp") val markupBp: Int,
    /** The catalog states no fee for the card, so [markupBp] is [DEFAULT_MARKUP_BP]. */
    @SerialName("markup_assumed") @EncodeDefault(EncodeDefault.Mode.NEVER) val markupAssumed: Boolean = false,
    /** The bank reported the fee in a message of its own, so neither it nor its GST is in the rupees. Never stored: ForeignSettlement works it out. */
    @SerialName("fee_apart") @EncodeDefault(EncodeDefault.Mode.NEVER) val feeApart: Boolean = false,
) {
    init {
        require(rateMicros > 0) { "a rate is above zero" }
        require(markupBp >= 0) { "a markup is not negative" }
    }

    /** [hundredths] of the currency in paise, with the fee and the GST on it, half up. Exact until that one rounding. */
    fun rupeesFor(hundredths: Long): Paise {
        val fee = if (feeApart) 0L else markupBp * (100L + GST_PERCENT)
        val exact = BigDecimal(hundredths) * BigDecimal(rateMicros) * BigDecimal(WHOLE_BP * 100L + fee)
        return Paise(exact.divide(PER_UNIT, 0, RoundingMode.HALF_UP).longValueExact())
    }

    companion object {
        /** The fee taken for a card whose own is not known: 3.5%, the owner's choice (D113). A fee the catalog states always wins. */
        const val DEFAULT_MARKUP_BP = 350

        /** GST, in percent of the fee itself, on a stated fee and the default alike. Owner, 2026-12-25 (D113): "leave at 3.5% + GST". */
        const val GST_PERCENT = 18
        private const val WHOLE_BP = 10_000
        private val PER_UNIT = BigDecimal(1_000_000L * WHOLE_BP * 100)
    }
}

/**
 * An amount in a currency other than the rupee (8.8). [hundredths] counts hundredths of the unit for every currency,
 * also for those that print no decimals (JPY 500 is 50000). [currency] is ISO 4217 and never INR. [rupees] says where
 * the event's rupee `amount` came from; null while it is unknown, and then `amount` is zero.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ForeignAmount(
    @SerialName("amount") val hundredths: Long,
    val currency: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val rupees: RupeeSource? = null,
    /** Kept beside a value the user typed too: it counts again when that is removed. Null when no rate was known. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val estimate: RupeeEstimate? = null,
) {
    init {
        require(currency.length == 3 && currency.all { it in 'A'..'Z' } && currency != "INR") { "foreign currency expected" }
        require(hundredths >= 0) { "amount must not be negative" }
    }

    /** The bank has said what this is in rupees: in the same message or in a later one. */
    val fromBank: Boolean get() = rupees == RupeeSource.STATED || rupees == RupeeSource.POSTED

    /** The figure alone, for comparing two copies of one payment. */
    val figure: Pair<Long, String> get() = hundredths to currency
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
sealed interface EventSource {
    @Serializable
    @SerialName("sms")
    data class Sms(
        @SerialName("raw_sms_id") val rawSmsId: RawSmsId,
        @SerialName("parser_version") val parserVersion: ParserVersion,
        /** When the message arrived: orders events of one [Event.occurredAt] (8.2). Null only in hand-written fixtures. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("received_at") val receivedAt: Instant? = null,
        /** The hash of the message's text: tells one message delivered twice from two that read alike (8.2). Null as above. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("text_hash") val textHash: Int? = null,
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

    /** When it happened, as far as the SMS says, and never later than it arrived (section 4). */
    val occurredAt: Instant
    val source: EventSource
}

/** An event that moves money. [amount] is always rupees: what it adds to a rupee total, zero while that is unknown (8.8). */
sealed interface MoneyEvent : Event {
    val amount: Paise
    val foreign: ForeignAmount?
}

/** In another currency and no rupee value, not even an estimate: in no rupee total, shown apart (8.8). */
val Event.isUnconverted: Boolean get() = (this as? MoneyEvent)?.foreign?.let { it.rupees == null } == true

/** In another currency, and [MoneyEvent.amount] is the phone's own estimate (8.8). */
val Event.isEstimated: Boolean get() = (this as? MoneyEvent)?.foreign?.rupees == RupeeSource.ESTIMATED

/** In another currency, and the bank has not said the rupees: an estimate, a typed value or nothing stands in for them (8.8). */
val Event.awaitsPosting: Boolean get() = (this as? MoneyEvent)?.foreign?.fromBank == false

/** This event with [amount] as the rupee value of its foreign amount; unchanged when it has none. */
fun MoneyEvent.withRupees(amount: Paise, from: RupeeSource): MoneyEvent {
    val known = foreign?.copy(rupees = from) ?: return this
    return when (this) {
        is Spend -> copy(amount = amount, foreign = known)
        is Refund -> copy(amount = amount, foreign = known)
        is PaymentReceived -> copy(amount = amount, foreign = known)
        is FeeCharged -> copy(amount = amount, foreign = known)
    }
}

/** This event with [estimate] as the rupee value of its foreign amount; unchanged when it has none. */
fun MoneyEvent.estimated(estimate: RupeeEstimate): MoneyEvent {
    val known = foreign?.copy(estimate = estimate) ?: return this
    val open = when (this) {
        is Spend -> copy(foreign = known)
        is Refund -> copy(foreign = known)
        is PaymentReceived -> copy(foreign = known)
        is FeeCharged -> copy(foreign = known)
    }
    return open.withRupees(estimate.rupeesFor(known.hundredths), RupeeSource.ESTIMATED)
}

/** This event in its own currency alone, whoever said what it is in rupees; unchanged when it is in rupees. */
fun MoneyEvent.withoutRupees(): MoneyEvent {
    val alone = foreign?.copy(rupees = null, estimate = null) ?: return this
    return when (this) {
        is Spend -> copy(amount = Paise.ZERO, foreign = alone)
        is Refund -> copy(amount = Paise.ZERO, foreign = alone)
        is PaymentReceived -> copy(amount = Paise.ZERO, foreign = alone)
        is FeeCharged -> copy(amount = Paise.ZERO, foreign = alone)
    }
}

/** Money out of the instrument for a purchase or transfer. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("spend")
data class Spend(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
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
    /** Set when the message states the amount in another currency; [amount] is then its rupee value, or zero (8.8). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
    /** The amount is foreign, or the message says the transaction is international (8.8). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val international: Boolean = false,
    /** The reference the message prints, of any kind (UPI, NEFT, a bank's own); tells an own transfer (8.2). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reference: String? = null,
    /**
     * The user's own wallet this card payment put money in (8.2, P95): it stays a spend of the card, and is in no total over
     * all cards, because what the wallet pays is counted there. OwnTransfers works it out whenever the ledger is read; never in JSON.
     */
    @Transient val loadedTo: InstrumentId? = null,
    /**
     * The own card, account or wallet this would have gone to, had the user not said that it was a spend (8.2, P98). It counts like
     * any spend; the screens offer the way back by it. Worked out like [loadedTo]; never in JSON.
     */
    @Transient val saidNotTo: InstrumentId? = null,
    /**
     * The message tells again of money that left: a bank says that the user's transfer reached somebody, or a wallet's shop that
     * the order paid with it is confirmed. Most say it after the payment's own message (8.2).
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val confirmsDebit: Boolean = false,
) : MoneyEvent

/** Money back: a refund, or a reversal of a failed transaction. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("refund")
data class Refund(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
    val rail: Rail,
    @SerialName("merchant_raw") val merchantRaw: String?,
    @SerialName("merchant_key") val merchantKey: String?,
    val category: String?,
    @SerialName("upi_ref") val upiRef: String?,
    /** The spend it undoes, when it can be matched. */
    @SerialName("original_event_id") val originalEventId: EventId?,
    @SerialName("is_reversal") val isReversal: Boolean,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val international: Boolean = false,
) : MoneyEvent

/** Which of the two messages some banks send about one card payment this is, by its wording (8.2). Null: neither, or unclear. */
@Serializable
enum class PaymentStep {
    @SerialName("received") RECEIVED,
    @SerialName("credited") CREDITED,
}

/** A card bill payment received, or money credited to a bank account or a wallet. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("payment_received")
data class PaymentReceived(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
    val rail: Rail,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val step: PaymentStep? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reference: String? = null,
    /** Wallets: the last day this money can be spent, when the message prints one (8.2, "Money that runs out"). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("expires_on") val expiresOn: LocalDate? = null,
    /** Wallets: the provider gave it (cashback, a promotional credit); the user did not add it, so it is never one side of a transfer. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val promotional: Boolean = false,
) : MoneyEvent

/**
 * Money the user moved from a bank account to a card, a wallet or another account of their own (8.2, P94, P95): out of the account like a
 * [Spend], but in no spend total. OwnTransfers makes it from a [Spend], with its id, whenever the ledger is read; it is never stored.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("own_transfer")
data class OwnTransfer(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
    /** The card, account or wallet the money went to. */
    @SerialName("to_instrument_id") val to: InstrumentId,
    /** The debit's, when it is in another currency: [amount] is then its rupee value (8.8). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val foreign: ForeignAmount? = null,
    /** Who the debit's message says was paid ([Spend.merchantRaw]), so a wrong join can be seen (P98). Taken from the debit; never stored, never in JSON. */
    @Transient val paidTo: String? = null,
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("fee_charged")
data class FeeCharged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
    @SerialName("fee_kind") val feeKind: FeeKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
) : MoneyEvent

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
    /** The benefit it was used on, by the series of its rule; null in what names a type alone. */
    @SerialName("rule_series") @EncodeDefault(EncodeDefault.Mode.NEVER) val ruleSeries: String? = null,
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

    /** The deterministic structural extractor (8.6, P35): rules only, no bank names, no model. */
    @SerialName("structural") STRUCTURAL,
    @SerialName("on_device_llm") ON_DEVICE_LLM,

    /** A template the backend wrote for this message, tested locally first (D43). */
    @SerialName("backend_template") BACKEND_TEMPLATE,
    @SerialName("manual") MANUAL,
}

/**
 * One SMS from an admitted sender that the detector judged a likely event (D21).
 * Stored in the SQLCipher database. The source of truth: every event with an Sms source is rebuilt from these.
 * Admitted (8.5, P34): a sender in the phone's directory, or a business header whose message passed the admission
 * gate. Messages from personal numbers, promotional messages, messages that fail admission and messages detected as
 * not-an-event are never stored.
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
    /** With INSTRUMENT_UNKNOWN only: the account Review asks about (8.7, P105). Null when there is nothing the user can be asked. */
    val account: UnprovenAccount? = null,
)

/** A bank account that waiting messages print and none has proven to be the user's (8.7, P105). The ending is as printed, 3 to 6 digits. */
@Serializable
data class UnprovenAccount(
    @SerialName("issuer_id") val issuerId: String,
    val ending: String,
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
    /** The part of [eligibleSpendPaise] the phone estimated from other currencies (8.8): it can still change. */
    @SerialName("estimated_paise") @EncodeDefault(EncodeDefault.Mode.NEVER) val estimatedPaise: Paise = Paise.ZERO,
    /** Spends that would count but have no rupee value yet (8.8), so they are not in [eligibleSpendPaise]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unconverted: Int = 0,
)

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
```

## 7. Catalog types

One-to-one with [catalog.schema.json](catalog.schema.json). It is the `catalog` part of the data pack: the app decodes it only after the pack's signature and hashes hold, and then checks the schema and the cross-reference rules ([data-pack.md](data-pack.md) sections 2 and 8).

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
    val issuers: List<Issuer>,
    val products: List<Product>,
    @SerialName("spend_categories") val spendCategories: List<SpendCategory>,
    @SerialName("benefit_rules") val benefitRules: List<BenefitRule>,
    @SerialName("card_programmes") val cardProgrammes: List<CardProgramme>,
    val senders: List<Sender>,
    val changelog: List<ChangelogEntry>,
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
    /** The [SpendGate.months] full calendar months before the month of the day asked about. */
    @SerialName("previous_months") PREVIOUS_MONTHS,
}

@Serializable
data class SpendGate(
    @SerialName("threshold_paise") val thresholdPaise: Paise,
    @SerialName("measured_over") val measuredOver: GateMeasuredOver,
    /** With [GateMeasuredOver.PREVIOUS_MONTHS] and only with it: how many, 1 to 12. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val months: Int? = null,
)

/** A second limit over a shorter period than the rule's: 8 a year, at most 2 a quarter. */
@Serializable
data class QuotaLimit(val quota: Int, val period: PeriodType)

/** Which spending counts toward a gate or an earn rate. */
@Serializable
enum class SpendRegion { @SerialName("foreign") FOREIGN, @SerialName("india") INDIA }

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
    /** A separate card, such as Priority Pass, that the cardholder asks for. */
    @SerialName("membership_card") MEMBERSHIP_CARD,
}

@Serializable
data class BenefitRule(
    val id: String,
    val series: String,
    @SerialName("product_id") val productId: String,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val title: String,
    /** Null only when nothing needs one: no quota, no earn, and no gate or one over the previous months. */
    val period: PeriodType?,
    val quota: Int?,
    /** Uses are not counted; [quota] is null. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unlimited: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("quota_limit") val quotaLimit: QuotaLimit? = null,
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
    /** Null when spending anywhere counts. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("spend_region") val spendRegion: SpendRegion? = null,
    /** A condition the engine does not compute. For display. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val note: String? = null,
    @SerialName("effective_from") val effectiveFrom: LocalDate,
    @SerialName("effective_to") val effectiveTo: LocalDate?,
    val citations: List<Citation>,
) {
    fun isEffectiveOn(date: LocalDate): Boolean =
        !date.isBefore(effectiveFrom) && (effectiveTo == null || !date.isAfter(effectiveTo))
}

/** Where a card's visits work: outside India, or in rooms of one kind in India. In the order the catalog lists them. */
@Serializable
enum class LinkZone { @SerialName("abroad") ABROAD, @SerialName("domestic") DOMESTIC, @SerialName("international") INTERNATIONAL }

/** The visits of the rule [ruleSeries] are spent at the lounges of the list [programmeId] of the part `lounges` ([LoungeDirectory]). */
@Serializable
data class CardProgramme(
    @SerialName("product_id") val productId: String,
    @SerialName("programme_id") val programmeId: String,
    @SerialName("rule_series") val ruleSeries: String,
    /** Null: every room of the rule's kind. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val zones: List<LinkZone>? = null,
    /** Lounges on the list that this card does not open. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val except: List<String> = emptyList(),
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
```

`LoungeDirectory.kt` in the same package is the part `lounges`, one to one with [data-pack/lounges.schema.json](data-pack/lounges.schema.json): `LoungeDirectory(documents, format, lounges, places, programmes)` with `LoungeDocument`, `Lounge`, `LoungeAccessEntry`, `LoungePlace`, `LoungeProgramme`, and the enums `LoungeKind`, `LoungeZone` and `ProgrammeOperator`. `LoungeDirectory.parse` refuses what [lounges-and-benefits.md](lounges-and-benefits.md) section 3 says a reader refuses.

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
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

// ---------------------------------------------------------------- sender filter

/**
 * A raw header split by template-format.md 5.1. [key] is the normalised sender id. [category] is the DLT suffix
 * letter the operator added ('S', 'T', 'P', 'G' or any other single letter), upper case, or null when there was none.
 */
data class SenderHeader(val key: String, val category: Char?)

/** How the phone knows a sender (8.5). */
enum class SenderStanding {
    /** In the installed catalog's sender registry, kind transactional or service. */
    LISTED,

    /** Not in the catalog, but named by a template the phone holds that is not withdrawn. */
    TEMPLATE,

    /** Admitted earlier by the admission gate and remembered on this phone. */
    LEARNED,

    /** In none of these, but the operators' header list registers the header to a bank (the bank-sender list, D104), or the catalog lists it as promotional (P89). Read from its first message; each is tested as a learned sender's is. */
    BANK_LIST,

    /** In neither the catalog, a template nor the bank-sender list, but the pack's wallet list has it (P95). Only a message that names the wallet is read; every other one is dropped in memory. */
    WALLET,
}

sealed interface SenderVerdict {
    /**
     * In the phone's directory. [issuerKey] is the catalog issuer id for LISTED; for any other standing the issuer id the
     * bank-sender list gives the header, else IssuerKeys.forSender(key).
     */
    data class Known(val key: String, val standing: SenderStanding, val issuerKey: String) : SenderVerdict

    /** A business header in no directory. The body decides (AdmissionGate); nothing is stored unless it passes. */
    data class Unknown(val key: String, val category: Char?) : SenderVerdict

    /** Never read further and never stored. */
    data class Rejected(val reason: IgnoreReason) : SenderVerdict
}

/**
 * The phone's sender directory (D18 as revised by P34): catalog registry, template senders, learned senders and the bank-sender list.
 * Decides from the header alone; it never sees a message body. Rules: 8.5.
 */
interface SenderFilter {
    /** template-format.md 5.1 with the suffix letter kept, or null when the header does not normalise. */
    fun parse(header: String): SenderHeader?

    /** Normalised key for a raw header, or null if it does not normalise. */
    fun normalise(header: String): String? = parse(header)?.key

    fun classify(header: String): SenderVerdict
}

/**
 * The body test for a sender in no directory (8.5): a money figure, a completed-transaction verb and a masked
 * instrument tail, and none of the OTP, promotional, failed or not-yet-happened shapes. Pure, in memory, no I/O.
 */
fun interface AdmissionGate {
    fun admits(canonicalText: String): Boolean

    /** The test every message of a LEARNED or BANK_LIST sender passes, or it is not kept: what admits asks for, or a bill or balance (8.5). */
    fun admitsFromLearned(canonicalText: String): Boolean = admits(canonicalText)
}

/** Remembers senders two admitted messages have confirmed (table learned_senders). Phone-only; never synced or sent. */
interface LearnedSenders {
    /** The senders the phone reads. One that is refused ([isRefused]) is not among them. */
    suspend fun keys(): Set<String>

    /**
     * True for a sender whose card the user has hidden (8.5, "Refused senders"): nothing new it sends is read or kept, for
     * as long as the card is hidden.
     */
    suspend fun isRefused(key: String): Boolean = false

    /** Adds [key] or counts one more message for it. Returns true when the key is new. */
    suspend fun learn(key: String, seenAt: Instant): Boolean
}

// ---------------------------------------------------------------- parsed fields

/**
 * Typed field values, named and converted exactly as template-format.md section 7 says
 * (amounts in hundredths of the currency unit, dates "YYYY-MM-DD" parsed to LocalDate, times "HH:MM:SS").
 * Absent fields are null. Produced by a template match, the structural extractor or the on-device LLM.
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
    /** Wallets only: the message says that the provider gave this money ([PaymentReceived.promotional]). */
    val promotional: Boolean = false,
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

/**
 * Deterministic field extraction with no bank names and no model (8.6, P35). Returns claims in the on-device LLM's
 * shape, each with the raw substring it was read from, so the same ExtractionGuard enforces literal presence (D20).
 * Null when the message is not one of its types or is not unambiguous; the pipeline then goes on to the model.
 * Pure, no I/O, no clock other than [receivedAt].
 */
fun interface StructuralExtractor {
    fun extract(canonicalText: String, receivedAt: Instant, hint: EventType?): LlmExtraction?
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

/** The Go API's template endpoint. Wire format: the API spec and template-format.md. */
fun interface TemplateBackend {
    /** D32: get a template for a scrubbed, unmatched message. */
    suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult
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

/** What a message proves about the card or account it prints, for the bank of its sender (8.7, "Founding an account", P103). Strongest first. */
enum class EndingProof {
    /** It is the user's there: the message may found it. */
    OWN,

    /** It may be the user's or whoever was paid: filed on one that is known, never founding one. */
    UNPROVEN,

    /** It is the other party's, or at another bank: nothing is filed on it. */
    OTHERS,
}

/** What the user answered to "Is this your account?" (8.7, P105). True makes an UNPROVEN message about that account count as OWN. */
fun interface AccountAnswers {
    suspend fun isMine(senderKey: String, issuerId: String, ending: String): Boolean
}

/**
 * Finds or creates the instrument a parsed message is about (D37), by the rules in the Instrument KDoc.
 * Returns null when the message names no instrument and the issuer has no single obvious one; the message then goes to
 * review (INSTRUMENT_UNKNOWN). [issuerId] is the issuer key of SenderVerdict.Known: a catalog id or "sender:<KEY>".
 * Which existing card a message joins, and when a new one is made: 8.7. [EndingProof] says whether the message may make one;
 * null too when it may not and the ending is not known.
 */
interface InstrumentResolver {
    suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId, proof: EndingProof): Instrument?

    /**
     * Finds or creates the one wallet of a provider on the wallet list (P95), hidden or not, for a message that is about it.
     * It takes [providerName] when the list has renamed the provider. [onSaved] and [onRefused] follow it as they follow [resolve].
     */
    suspend fun wallet(providerId: String, providerName: String, seenAt: Instant, from: RawSmsId): Instrument

    /**
     * The parse that [resolve] gave [instrument] for was saved: a newly created card now prompts the user to map it. True when it is
     * new, or known by a longer ending since: messages that were refused for want of it can be read again.
     */
    fun onSaved(instrument: Instrument): Boolean = false

    /** The parse that [resolve] gave [instrument] for was refused at the save: a card created for it alone goes again. */
    suspend fun onRefused(instrument: Instrument) = Unit

    /**
     * True when nothing [senderKey] wrote counts on a card here (8.7, "Own reports"): it is not the bank of any of them, as
     * far as the phone can tell. True for a sender with no event, unless a card is known by it.
     */
    suspend fun reportsNoCard(senderKey: String): Boolean = false
}

/**
 * FieldExtraction plus instrument to Events. Deterministic, so a rebuild gives the same ids:
 * EventId = "sms:<rawSmsId>:0". occurredAt = txn_date + txn_time in India time, the end of txn_date
 * when there is no time, and never later than receivedAt, which it is when there is no date. Merchant key and category come from MerchantNormaliser.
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

/**
 * UNREGISTERED_SENDER: a header that does not normalise or has no letter (a personal number), or a business header in
 * no directory whose message failed the admission gate. PROMOTIONAL_SENDER: suffix P.
 * SENDER_NOT_CONFIRMED: the first message of a new sender to pass the gate; the message is stored and
 * nothing is read from it until a second, different one passes too; after 45 days without one it is deleted (8.5).
 */
enum class IgnoreReason { UNREGISTERED_SENDER, PROMOTIONAL_SENDER, NOT_AN_EVENT, ALREADY_STORED, SENDER_NOT_CONFIRMED }

sealed interface ParseOutcome {
    /** Nothing stored, except for SENDER_NOT_CONFIRMED. */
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
 * 1. SenderFilter.classify: Rejected -> Ignored, nothing stored. Known(LEARNED or BANK_LIST) -> AdmissionGate.admitsFromLearned:
 *    fail -> Ignored(NOT_AN_EVENT), nothing stored. Unknown -> AdmissionGate.admits on the canonical text: fail ->
 *    Ignored(UNREGISTERED_SENDER), nothing stored; the first message to pass -> stored PENDING and held,
 *    Ignored(SENDER_NOT_CONFIRMED); a second, different one -> LearnedSenders.learn, and it and the held ones go on.
 * 2. TemplateEngine.match (mode per ParseMode) -> Parsed(TEMPLATE).
 * 3. EventDetector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored.
 * 4. Store RawSms (status PENDING).
 * 5. StructuralExtractor, then ExtractionGuard -> Parsed(STRUCTURAL). Null or rejected: go on.
 * 6. OnDeviceLlm when AVAILABLE, then ExtractionGuard -> Parsed(ON_DEVICE_LLM). A model that has not tried the message
 *    yet -> Queued(WAITING_FOR_PHONE_MODEL), and step 7 is not reached.
 *    From here on, a message of a LEARNED or BANK_LIST sender whose word counts on no card (InstrumentResolver.reportsNoCard) is
 *    deleted again -> Ignored(NOT_AN_EVENT): it is not queued and never offered for sending. One of a sender nothing was
 *    ever read of, which the model has yet to try, waits PENDING -> Ignored(SENDER_NOT_CONFIRMED) (8.5, "Third parties").
 * 7. Not in REPARSE mode: Scrubber, UploadConsent, TemplateBackend.requestTemplate, then TemplateEngine.test on the
 *    original -> Parsed(BACKEND_TEMPLATE), and the template is stored as returned, normally status candidate (D55).
 *    A failed test -> Queued(TEMPLATE_TEST_FAILED).
 * 8. Otherwise Queued with the matching ReviewReason.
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
 * balanceAfter on Spend, Refund, PaymentReceived), ordered by (occurredAt, the message's arrival, id). Running total = anchor plus the
 * deltas of later events on the same instrument. A later reading simply becomes the new anchor: disagreement is
 * never surfaced to the user.
 */
interface BalanceTracker {
    /**
     * Null when no reading of that kind was ever seen. Credits that ran out before [today] are taken off (8.2, "Money that
     * runs out"); with none given nothing has run out, which is enough for a caller that wants the anchor or a limit.
     */
    fun estimate(instrumentId: InstrumentId, kind: BalanceKind, events: List<Event>, today: LocalDate? = null): BalanceEstimate?

    /** One estimate per (instrument, kind) that has an anchor. */
    fun estimateAll(instruments: List<Instrument>, events: List<Event>, today: LocalDate? = null): List<BalanceEstimate>
}

/** Statement day as the most common day of month, tolerating drift and month-end clamping; fallback due date minus grace. Pure. */
interface BillingCycleEstimator {
    fun estimate(instrument: Instrument, events: List<Event>, issuer: Issuer?, today: LocalDate): BillingCycleEstimate
}

data class DedupResult(
    /** Input order preserved, duplicates removed. From CountedEvents, a debit that is an own transfer is an OwnTransfer, and a card payment into the user's own wallet has Spend.loadedTo (8.2). */
    val kept: List<Event>,
    /** Removed event id to the kept event id it duplicates. */
    val duplicateOf: Map<EventId, EventId>,
    /** Balance readings carried by removed events, re-emitted so BalanceTracker still sees them. */
    val readingsFromRemoved: List<Event>,
)

/**
 * D35: one UPI payment can produce several SMS. Pure. Groups Spend, Refund and PaymentReceived events that share
 * (upiRef, event type, amount and foreign amount), upiRef non-null. Keeps one per group: an event on a CREDIT_CARD instrument if there is
 * one (UPI on a RuPay credit card is card spend), else the earliest by (occurredAt, arrival, id). Events on
 * instruments that are in no rupee total (`Instrument.leftOut`: hidden, or of another country) are kept only when the whole
 * group is on such ones: keeping that copy would lose a payment that a counted account also reported.
 * Each removed event that carried balanceAfter is re-emitted as a BalanceUpdate with id "<removed id>#balance".
 */
fun interface UpiDeduplicator {
    fun dedupe(events: List<Event>, instruments: List<Instrument>): DedupResult
}

/** Where an SMS-derived event came from. [listed]: the installed catalog names the sender, or an earlier one did (8.7). */
data class EventOrigin(val senderKey: String, val listed: Boolean, val receivedAt: Instant)

/**
 * P34: two senders may report one payment. Pure. Runs after OwnReports (8.7), which leaves only the bank's own
 * reports, and after UpiDeduplicator, on what it kept. Groups Spend, Refund and PaymentReceived events with an origin
 * that share (instrumentId, event type, and the amount: rupees when the bank has said them for both, else the same foreign amount), come from different sender keys of which at least one is not listed,
 * and whose messages arrived within 10 minutes of each other (chained: each within 10 minutes of the one before, by
 * receivedAt). Keeps one per group: an event from a listed sender if there is one, else the earliest by
 * (receivedAt, id). Two listed senders are never grouped, so curated banks behave as before. Two events that both
 * carry a upiRef and disagree are never grouped. Removed events' balanceAfter is re-emitted as in UpiDeduplicator.
 */
fun interface CrossSenderDeduplicator {
    fun dedupe(events: List<Event>, originOf: (EventId) -> EventOrigin?): DedupResult
}

/** A reference rate: [micros] millionths of a rupee for one unit, of the day [on]. */
data class FxRate(val micros: Long, val on: LocalDate)

/** Daily reference rates to the rupee, from a public table held on the phone (data-pack.md section 15). */
interface FxRates {
    /** The rate of [currency] (ISO 4217) on that day or the last one shortly before it, or null when there is none. */
    fun latest(currency: String, onOrBefore: LocalDate): FxRate?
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

/** Instrument kind for a template's funding source and captured fields (template-format.md section 4). Null: no instrument field. */
fun instrumentKindOf(fundingSource: FundingSource, fields: ParsedFields): InstrumentKind? = when {
    fundingSource == FundingSource.CREDIT_CARD && fields.cardLast4 != null -> InstrumentKind.CREDIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.cardLast4 != null -> InstrumentKind.DEBIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.accountSuffix != null -> InstrumentKind.BANK_ACCOUNT
    else -> null
}
```

**One data pack** (D105). Templates, bank senders, header classes, merchant rules, merchant codes, scrub rules, prepaid wallets and the catalog are parts of one `Pack`, held by `CurrentPack`. Code that needs several parts for one message or one screen takes the pack once and uses it to the end. [data-pack.md](data-pack.md) section 8 says how a pack is stored, synced and chosen, and what a changed part sets off.

### 8.1 Parse order

`ParsePipeline` follows D19 and the diagram in system-design.md:

1. **Sender admission** (8.5). A personal number or a promotional message: ignored, nothing stored, body never read. A sender in the phone's directory goes on. A message of a learned sender, or of one only the bank-sender list names or the catalog lists as `promotional`, goes on only if it passes the body test for learned senders. A business header in no directory goes on only if its message passes the admission gate and another message of the sender did too; the first to pass is stored (`PENDING`) and held. A new message of a sender the user refused by hiding its card, and anything else: ignored, nothing stored.
2. **Templates.** `TemplateEngine.match`, mode `NEW` for `ON_ARRIVAL` and `BACKFILL`, `REPARSE` for `REPARSE`. A refund or payment received that the message only promises is no match (8.5, "Whoever reads it"); the same holds for what steps 6 and 7 read.
3. **Likely event?** `EventDetector`. Not an event (OTPs, offers, payments that failed or have not happened yet, 8.5): ignored, nothing stored.
4. **Store** the `RawSms` (status `PENDING`).
5. **Structural extractor** (8.6). Fast and deterministic, so it runs in every mode, the inbox backfill included. Its claims pass `ExtractionGuard` or are discarded.
6. **On-device LLM** if `availability()` is `AVAILABLE`. Output passes `ExtractionGuard` or is discarded. The message queues with `WAITING_FOR_PHONE_MODEL`, and step 7 is not reached, when the model has not tried it yet: the slow stages were put off (inbox backfill), the model is `DOWNLOADABLE`, its status took over 5 seconds, or its answer took over 30 seconds or failed.
7. **Backend templating** (not in `REPARSE`): `Scrubber` on the canonical text; the pipeline refuses to upload if the scrubbed text fails the shared scrubbed-text check ([scrub-check.md](scrub-check.md)); `UploadConsent`, asked with the message id and the exact text that would be sent (`ASK_LATER` queues with `AWAITING_UPLOAD_CONSENT`); `TemplateBackend.requestTemplate`; `TemplateEngine.test` against the original. A pass stores the template as returned (normally status `candidate`, D55) with fresh local state and parses; a fail queues with `TEMPLATE_TEST_FAILED`.
8. **Review queue** otherwise, with the matching `ReviewReason`.

**A wallet's message** (P95; 8.5, "Wallets") leaves this order at step 1: it is read there and then, and is either stored with its event or dropped. Steps 2 to 8 are never reached, so it is never queued, offered or sent.

A learned sender's message that passed step 1 is treated like any other from step 2 on: the backend accepts a sender it has not verified (server-interfaces.md 3.4), so step 7 is the same for every bank. What leaves the phone does not change: only the scrubbed text, the sender key and a type hint, only after consent.

One message is worked on by one run at a time (arrival, inbox backfill, consent retry, re-parse or batch retry): a run that finds the message taken leaves it alone, and a consent retry then tells the user to try again in a moment. An arrival that finds it taken also schedules a batch run, because the other run may fail before it stores the message. So does an arrival that the on-device model has yet to try (step 6). The backfill waits for the message instead of moving its cursor past it.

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
- The import's worker retries 3 times with growing delays (1, 2 and 3 minutes), then leaves the rest to the daily batch. Runs that only waited for the database to open, or that the system stopped, are not counted. It starts a charging batch only when something was stored or nothing is waiting.
- While a failed message waits, the backfill is not finished and setup does not show it as done.
- The inbox is read again whenever the set of keys the directory knows has grown since the last complete read: a pack that adds a sender, or a newly learned sender (its earlier bills and reminders have no transaction verb, so they were passed over before it was learned). That read starts at the first row one of the new keys sent, found from the headers alone; there is none when all their messages are newer than the last read. When rows were given up it starts at the first row, so they are tried again.
- Keys the phone only learned share a read (P41): once the import is done, at most one read in 6 hours is for learned keys alone. Learning a sender on arrival schedules one charging batch 6 hours later (`sms.batch.read_again`, `KEEP`), which reads for every key learned until then. A catalog or template key does not wait. A message already stored is skipped (`ALREADY_STORED`). Several additions while a read runs cause one more read, not one each: a read in progress goes on to the end of the inbox first and is never started over. Rows are not counted as read a second time.
- One backfill runs at a time.

**A sender the server has not verified stays with its template (N6).** `POST /v1/templates/generate` answers with a template whose `senders` include the sender that asked, also an unverified one; the data pack names verified senders only. So the phone remembers, per directly fetched template, the keys it was fetched for (`sync_state`, `template_asked_by:<template id>`), and a synced version that does not name such a key does not take it off. Once a synced version names it, the mark is dropped, and from then on the server alone decides, removal included.

**The catch-up when the app opens (P93).** Whenever the app comes on screen, inbox rows after the last one read go through the import's path at once, with no constraint: `SmsReceiver` may have missed them (process killed, battery restrictions). It is no job and shows nothing.

- With no new row it is one query for ids. It runs only once an import has begun, and not while the inbox is being read again from the start (that read gets to the new rows).
- A message the receiver did get is skipped: the same sender key, `date_sent` and text give the same `RawSmsId`, and a message being read at that moment is waited for. An inbox row with no `date_sent` has only its arrival time, so another id: in every read of the inbox it is skipped when the same sender's same text is stored with a time up to 5 minutes before it (`InboxBackfill.SAME_MESSAGE`).
- The slow stages stay in the charging batch, which is scheduled when a message needs them. New rows alone never start a read again for a learned sender.

**New rules read everything again, once (P93, replaces the review-only pass of P41).** One value says how messages are read: `ParserVersion.pipeline` with a hash over the active pack's `templates`, `parse_rules` and `wallets` and the catalog's senders. `bank_senders` and `sender_headers` are left out: they change about weekly, a new bank header gets its own read of the inbox (above), and a header that changed class counts from its next message. When it differs from the value everything was last read by (`sync_state`, `read_by`), the import job `sms.backfill` is queued, at app start, after a new pack and before any message. It does, in this order:

1. The inbox cursor goes back to the start, once per value (`rules` in `sms_backfill`).
2. **Stored messages.** Each `PARSED` message is read as if it had just come, in mode `REPARSE`, slow stages put off. Its events are replaced in one write, so the screens are never empty meanwhile. No event by the new rules, or no longer admitted (8.5): the row stays, `PARSED`, without events, so that later rules can read it again; nothing shows or sends it. Not readable any more: review.
3. **Cards and accounts.** One that was found in messages, that has no event any more and that the user said nothing about (`deleteIfUnused`, and not moved to another bank) is deleted. Messages that name no card wait in review until then, so "the bank's only card" is never one that old rules made up. So do messages that prove nothing of the account they print (8.7, P103): they must not keep alive an account that only they speak of. `pipeline` 15 removes such accounts this way.
4. **Review.** Every open item is re-parsed once, whatever its reason or attempts. One still not understood keeps its reason ("Not now" stands), but for a wallet's message (8.5, "Wallets", 7 and 10), which is deleted.
5. **The inbox, from its first row.** A message dropped before gets another chance; one that fails admission is again stored nowhere.

- `read_by` is written when all of it is done. Inbox rows that failed do not hold it up: they wait for another try as after any read. A run that was stopped is queued again at the next start; it skips messages already read by the current `ParserVersion` and goes on from the inbox cursor.
- Not touched: manual entries, messages the user entered or skipped, messages of a sender the phone does not know now (the user hid its card, or a list dropped it, 8.7), and what the phone's model read, unless the rules now read it or say it is no event.
- Nothing is sent and nobody is asked: `REPARSE` never reaches step 7.

**How the import runs (D99, P33).** The import is WorkManager job `sms.backfill` (`InboxBackfillWorker`), never app-scope work:

| Trigger | Constraints | Unique-work policy |
|---|---|---|
| SMS access allowed, onboarding reopened | none, expedited | `KEEP`: a running or waiting import is left alone |
| "Try again" after a failure | none, expedited | `REPLACE`: starts at once, from the saved place |
| Messages are read by other rules than before (P93) | none, expedited | `KEEP` |
| Daily batch, batch after an import, re-parse (`SmsBatchWorker`) | charging | unchanged |

- The import runs as a foreground service of type `dataSync` with a notification (ui-design.md, "Reading past messages"). Android ends an ordinary job's process when the app is swiped away; it leaves a foreground service running. The slow stages stay in the charging batch.
- Foreground is asked for only while the app is on screen: Android 12+ refuses it otherwise, and a refused request would leave WorkManager holding a wake lock and ignoring stops. In the background, or if Android still refuses, the import runs as an ordinary job, and moves to the foreground when the app is next on screen.
- When Android stops it (6 hours of `dataSync` in 24 hours on Android 15+, a job time limit, memory) the job is queued again and goes on from the cursor. A stop does not count as one of the 3 retries.
- Progress is inbox rows up to the cursor out of all inbox rows. The total is counted once, when a run starts. It is published at most twice a second, as WorkManager progress and in the notification, and saved with the cursor so a reopened app or restarted job shows the right place at once. A batch that was cut short is read again, so the count may go back by up to one batch (200). It never goes back further: while the inbox is read once more for new senders or new rules, and while only failed rows are left to try, there is no count (the moving bar), and a finished import ends on the full count. Whichever job reads the inbox publishes its place (`ImportLive`), so the screen and an import waiting for the charging batch keep moving.

As a second guard, both saves are a compare-and-set in one transaction. A refused save writes nothing and the outcome is `Ignored(ALREADY_STORED)`:

- **Queueing** is refused when, after this run read the message, it was parsed or dismissed, or the user declined to send it (`UPLOAD_DECLINED`). So a slow run never replaces a parsed payment with a review item, and never asks again after "Not now". The daily retry also skips a message declined since the batch listed it. A run reads the review item once, at its start, and the save compares with that copy.
- **Saving a parse** is refused when, after this run read the message, the user dismissed it or entered it by hand. A newer parse may replace an older one. A saved parse resolves whatever review item is open for the message, also one this run never saw.

Dismissing a message ("Skip") resolves its review item, sets `DISMISSED` and deletes the events derived from it, in one transaction, so a parse that landed just before the tap is not counted. The `RawSms` stays stored.

After a parse: `InstrumentResolver` (null result queues with `INSTRUMENT_UNKNOWN`), then `EventFactory`. A new card is stored before the parse, because its events refer to it, but only if the user has not settled the message by then; it is announced (`onSaved`) only once the parse is saved. If the save is refused (`onRefused`), a card created for that message is removed again, unless another message is using it, it has events, or the user has changed it. Every parsed `RawSms` records the `ParserVersion` (`pipeline` = the app's parser code version, `templateSet` = the template dataset version held at the time) and `parsedBy`, and template matches update `TemplateLocalState.matched(receivedAt)`.

When a new pack's `templates` part differs (D54), a charging batch calls `reparse` on every `RawSms` that is `PENDING` or `IN_REVIEW`, on messages parsed by a template that became `withdrawn`, and on messages with `parsedBy = STRUCTURAL` from a sender one of its templates names: a template, where one matches, replaces the structural parse. A re-parse of a `STRUCTURAL` message that matches no template keeps its parse and its events.

The app's parser code version (`ParserVersion.pipeline`) goes up by one whenever the rules here change: 2 with the structural extractor and the negative rules, 3 with confirming, the side of a payment and footers (P41), 4 with greetings, dispute lines and run-together sentences (P41), 5 with names, offers, payments told without a plain verb and amounts due (P41), 6 with accounts known by several endings (P42; a message that names no account can now find the issuer's only one), 7 with the bank-sender list (D104; a message that names no card can now find the bank's only one), 8 with other currencies (P62, 8.8), 9 with more wordings of payments, balances and bills (P91), 10 with the reference a payment prints (P94), 11 with cents that have no digit before the point, book lines in any currency, more wordings of bills, refunds and card payments, and the mark on a transfer's confirmation (P96), 12 with wallet messages (P95), 13 with figures that have no currency mark (D118), 14 with credits told under a condition, which are none (P99). A higher version reads every stored message and the inbox again ("New rules read everything again", above).

### 8.2 BalanceTracker rules

For each (instrument, kind):

- **Readings:** `BalanceUpdate.reading`, and `balanceAfter` on `Spend`, `Refund` and `PaymentReceived`, plus the re-emitted readings in `DedupResult.readingsFromRemoved`.
- **Order of events** (`EVENT_ORDER`, P92), here and wherever events are ordered or the newest one wins: `occurredAt`, then the message's arrival (`EventSource.Sms.receivedAt`), then `id`. The arrival is a copy of what the raw message holds, so a rebuild gives the same order. `id` is a hash: it only makes the order total and never says which is newer.
- **A burst** (`BalanceOrder`, D118): messages that arrive within 10 seconds of the first of them come in any order, so for the balance their own figures decide where they can. When every event of the burst that touches this balance prints one, and all of them join in exactly one chain (the balance before one, worked out from its amount, is to the paisa what another printed), that is their order and the end of the chain is the newest reading. Otherwise the order stays as above.
- **Anchor:** the latest reading of that kind, in that order.
- **Running total:** anchor amount plus the deltas of events on the same instrument that sort after the anchor event. An event that carries a reading is the anchor itself, so its own delta is never applied on top of its reading.

| Event | `AVAILABLE_BALANCE` | `AVAILABLE_CREDIT_LIMIT` | `OUTSTANDING` |
|---|---|---|---|
| `Spend` | − amount | − amount | + amount |
| `OwnTransfer` (only on a bank account) | − amount | − amount | + amount |
| `Refund` | + amount | + amount | − amount |
| `PaymentReceived` | + amount | + amount | − amount |
| what is left of a credit whose last day is over ("Money that runs out") | − what is left | 0 | 0 |
| `FeeCharged` | − amount | − amount | + amount |
| any of them, its rupees estimated (8.8) | as above, with the estimate | the same | the same |
| any of them, not in rupees yet (8.8) | unknown: 0, and the total is an estimate | the same | the same |
| anything else | 0 | 0 | 0 |

- `basis` is `OBSERVED` when no delta was applied, else `ESTIMATED`. An event with no rupee value yet makes it `ESTIMATED` too. The UI shows `anchor.observedAt` either way (D46).
- A new reading that disagrees with the running total just becomes the anchor. Nothing is surfaced to the user (D47).
- No floor at zero: an estimate can go negative if SMS were missed; the next reading corrects it.
- A debit card SMS that states the account balance gives an `AVAILABLE_BALANCE` reading on the debit card instrument. The app does not guess which account a debit card is linked to.

**Money that runs out** (P95). A wallet's credit can have a last day (`PaymentReceived.expiresOn`). Only `AVAILABLE_BALANCE` knows it. Deterministic, over the events in `EVENT_ORDER` and the India date `today`:

- Money is spent from the credit that ends soonest first, and from money with no last day only when no such credit is left.
- A credit can be spent through its last day. Once that day is over, what is left of it leaves the balance. That counts as one applied event, so the basis is `ESTIMATED`; when nothing was left, nothing changes.
- A printed balance corrects everything. It does not say which credit it is made of, so credits from before it go on, but never more of them than the balance: the ones that end soonest are taken as spent.
- A last day before the credit's own date was misread and is not used. A refund comes back without a last day.
- `today` null (the stored anchors): only what ran out before a later event is taken off.

**What one sender says twice** (`RepeatedReports`, the step of `CountedEvents` right after `OwnReports`; P96).

- *One message delivered twice.* Operators sometimes deliver a message again within seconds, also under another prefix (`JD-NWBKIN`, `VD-NWBKIN`). Two events of one sender key are one when their messages arrived at most 10 seconds apart have the same text (`EventSource.Sms.textHash`), and everything read from them is the same: type, card, amount, shop, references, balance, and the time they print, or neither prints one. The first is kept. The text counts because not all of it is read: two transfers within seconds may differ only in a balance in dollars. Two payments a minute apart stay two. Known and left so: two real payments within 10 seconds whose messages are word for word the same count once.
- *A transfer confirmed.* A bank tells of a debit, and later that "your NEFT transaction from A/c XX5566 … has been credited to the A/c XX1234" (8.6, "Whose ending"). When the second names the user's own account it is a `Spend` too, with `confirmsDebit`. It is the debit the same sender told of on the same account, of the same amount, whose message arrived at most 1 day before it or 10 minutes after it. The rail of both is `bank_transfer` or `other`, and the debit has no category. A debit that prints the same reference comes first, but references may differ: banks print their own number in one message and the network's in the other. Each joins at most one other, the earliest first, so two equal transfers with two confirmations stay two. A confirmation with no debit to join is itself the payment.
- *An order confirmed.* A shop says that a wallet was charged, and that the order paid with it is confirmed or placed. The second is a `Spend` with `confirmsDebit` too, and is the first when both are on the same wallet, of the same amount, and their messages arrived at most 10 minutes apart, whichever came first and under whichever of the wallet's headers. Each joins at most one other. With no other message it is itself the payment.
- *Why here and not where a message is stored:* every raw message stays and nothing is stored about the pair, so the receiver, the import, the catch-up and a reading by new rules (8.1) all give the same answer. A reading on the event left out is re-emitted as in `UpiDeduplicator`.

**One card payment told twice** (`CreditedPayments`, a step of `CountedEvents` after `CrossSenderDeduplicator`; P92). Some banks write "payment of … received" and, a day or two later, "payment of … credited to your card". Counted twice, the card shows too much available limit.

- `PaymentReceived.step` is `RECEIVED` or `CREDITED` when the message speaks of a payment and has exactly one of the two words, and no "refund", "cashback" or "reversal"; else it is null, and the payment is never joined. "Your payment of … for Card XX4321 has been processed" says `RECEIVED`, unless it also says credited.
- A `CREDITED` payment is the same as a `RECEIVED` one on the same `CREDIT_CARD` instrument, of the same rupee amount, that arrived before it and at most 4 days earlier (a weekend and a bank holiday). Each joins at most one other, the earliest first, so two equal payments told in two messages each stay two.
- Two payments with the same word, or with none, always stay two: equal instalments are common, and leaving one out hides money the user paid. Bank accounts are left alone: there both words are used for separate credits.
- The `RECEIVED` one is kept, because the money moved then; a reading on the other is re-emitted as in `UpiDeduplicator`.

**Money moved between the user's own cards and accounts** (`OwnTransfers`, the last step of `CountedEvents`; P94). A card bill paid from an account, or money sent to one's other account, is no spending. The debit is given as an `OwnTransfer` with the id, time, amount and reading of its `Spend`, and `to`, where the money went.

- *Sides.* The debit is a `Spend` on a `BANK_ACCOUNT`, never on a card. The credit is a `PaymentReceived` on another `BANK_ACCOUNT` or on a `CREDIT_CARD`. Both are of the same amount, in rupees or as the same figure in the same other currency (a foreign bank's account pays that bank's card, P96; the debit then needs a rupee value, 8.8, unless its account is of another country, 8.7, and `OwnTransfer.foreign` keeps the figure), and from a message.
- *Hidden ones* (P104; owner, 2027-01-02: "count both as spend unless we know from the sms that the transfer was within our known accounts"). One rule: money paid to a hidden card, account or wallet is a spend, unless the messages themselves show that it went to one the phone knows, by the evidence below and nothing looser. A hidden one is still known, so hiding or showing changes no match: it is either side like any other, and can leave a match uncertain like any other.
  - When hiding it refused its sender (8.5), and for every hidden wallet, later messages are not read: there is no evidence, and the payment is a spend. What was stored before stays evidence, so older loads and bills stay transfers.
  - A hidden account's own debits are in no total either way, but they are looked at: a bill it paid is joined to that debit, not to an equal one of another account on the same day.
- *Money back is never a side.* A `Refund` is not looked at, and on a card only a payment with a `step` counts: banks tell a shop's refund and cashback as "credited to your card" too.
- *A payment to someone else has no credit side.* Their bank writes to them, and the sender's own confirmation ("your NEFT … has been credited to the A/c XX4321 of TEST USER") is no money received (8.6, P90), so its reference, the same as the debit's, joins nothing.
- *The same `reference`* on both (case and spaces aside) joins them, however far apart they arrived. This is looked at first.
- *Without one, a card's payment* is joined when its message arrived from 10 minutes before the debit's to 1 day after it, at most one of the two messages prints a reference, and the debit is neither a cash withdrawal nor a payment to a shop with a known category. Two references that differ are two payments.
- *Without one, two accounts are never joined.* Friends send each other equal amounts on one day, and nothing in the messages tells that from a transfer of one's own. Such a transfer stays a spend.
- *Each is the other's only match*, else none is joined: a friend paid the same amount on the day of the bill leaves both debits as spends.
- *What it cannot tell:* a friend is paid from the account, and within a day the card gets the same amount from somewhere the phone does not see. No payee's name settles this, because bills are paid through apps under many names. A real spend is then left out.
- *Effect.* The debit stays in the account's balance and list. It is in no spend total, category, spend gate, cap or milestone, because those read `Spend` only. The credit is unchanged. Nothing is stored, so after the messages are read again (8.1, P93) the same debits are transfers.
- *Money put in the user's own wallet* (P95) is looked at after the references above and before the bills, because here the debit itself says where the money went. The debit is a `Spend` in rupees on an account or card; the credit a `PaymentReceived` in rupees on a `WALLET` that is not `promotional`. They are joined when all of this holds:
  1. the same rupees, the wallet's message from 10 minutes before the debit's to 1 day after it, and each the other's only match among accounts and cards together, looked for first by reference, then by what is left;
  2. the debit's payee names the provider (its name in whole words, run together or not, with or without "wallet": "HARBOURPAY", "Harbour Pay Wallet"; "Harbour Paylater" and "Harbour Pay Later" do not), or it names none of the user's wallets and its category is `wallet_load`, or both messages print the same reference. Two references that differ rule nothing out: a wallet prints its own order number;
  3. the wallet has told of at least one payment (`Spend`). Without that nothing it pays would ever be counted, and the money would vanish from every total.
- *From an account* the debit becomes an `OwnTransfer` to the wallet. *From a credit or debit card* it stays the card's `Spend`, because the bill, the limit, milestones and the card's own `wallet_load` exclusions count it, and gets `loadedTo`. Totals over all cards leave such a spend out (`Ledger.counted`: Home, Spend, first launch); one card's own figures keep it.
- *What the wallet rule gets wrong,* known and left so:
  - a load the wallet never tells stays a spend, and what the wallet pays with it is a spend again: counted twice;
  - so does a load whose credit is another amount (a bonus in the same credit, a discount, a fee), and two loads of the same rupees within a day when no reference tells them apart;
  - the first payment a wallet tells turns its earlier loads into transfers, so a past month's total can go down;
  - money sent from a wallet to the user's own account, or a card bill paid from it, is still a spend of the wallet;
  - when a card takes a marked load back, the refund still lowers the totals the load was never in.
- *The user has the last word* (P98). "This was a spend" on such a row keeps the debit's event id in `said_spends` (section 10), and `CountedEvents` takes those ids:
  - the debit is left out of every join above, by reference, for a wallet or by amount within a day. It stays a plain `Spend`, in every total, milestone, category and cap, and its credit is free for the debit it does belong to. A credit that prints the same reference as such a debit is free only for
    another debit with that reference: by payee, or by amount within a day, it joins nothing, so an answer about one payment never takes another one out of the totals;
  - `Spend.saidNotTo` names where the money would have gone were only that answer taken back. It is worked out, never stored, and null when nothing would be joined; the screens offer the way back only when it is set;
  - an answer given on an event that has since become a duplicate holds for the one that is counted, and taking it back forgets both;
  - a card payment into a wallet that is said to be a spend is in the totals over all cards, and so is what the wallet pays: the user has said that they are two things. The sheet says before the tap that the wallet's payments count instead;
  - `OwnTransfer.paidTo` is the debit's `merchantRaw`, for the screens only, so that a wrong join is easy to see. It is worked out with the transfer, never stored and never sent;
  - no balance and no duplicate mark depends on it, and it is never sent. Event ids follow from the message, so it holds after everything is read again (8.1).
- *Place.* After `OwnReports`, so each side is its own bank's word; after the four steps that leave each payment once, because a payment told twice would look like two candidates; after `ForeignSettlement`, so the rupee posting of a purchase abroad is known as one.

### 8.3 BillingCycleEstimator rules

Only `CREDIT_CARD` instruments have a cycle; every other kind returns `method = NONE`, `statementDay = null`, `confidence = 0.0`.

1. **Override.** `statementDayOverride` set: `USER_OVERRIDE`, confidence 1.0.
2. **Observations.** For each `StatementGenerated` on the instrument: `statementDate`, or if null the India date of `occurredAt`. Observations within 3 days of an earlier one are the same statement sent twice; keep the earliest. Use the 12 most recent.
3. **Vote.** For each candidate day D from 1 to 31, an observation o supports D when `|o.dayOfMonth − clamp(D, length of o's month)| ≤ 2`. Choose the D with the most support; ties go to the smaller total distance, then the smaller D. Clamping makes 28 Feb, 30 Apr and 31 May all support D = 31 exactly; the tolerance absorbs SMS that arrive a day or two late. `STATEMENT_HISTORY`, confidence `support / n × min(1, n / 3)`.
4. **Fallback.** No statement observations: take every stated `dueDate` (from `DueReminder` and `StatementGenerated`), subtract the issuer's `typicalGraceDays`, and vote the same way. `DUE_DATE_MINUS_GRACE`, confidence `0.5 × support / n × min(1, n / 3)`. No issuer grace days, or no due dates: `NONE`.
5. **graceDays:** the most common (`dueDate − statementDate`) in days over statements that state both; ties go to the smaller; else the issuer's `typicalGraceDays`.
6. **nextStatementDate:** `clamp(D, this month)` if today is on or before it, else `clamp(D, next month)`.
7. **nextDueDate:** the earliest stated due date on or after today, if any; else the earliest of (last statement date on or before today + graceDays) and (nextStatementDate + graceDays) that is on or after today; null without graceDays.
8. **The user's pay-by day (P36).** `issuer` is null for every card whose issuer key is local or absent from the catalog, so such a card has no typical grace days. Grace days are taken in this order: the card's own statements (step 5, first half), the user's pay-by day, the issuer's `typicalGraceDays`. `dueDayOverride = P` gives them as the days from the statement day D to the first date after the statement date whose day of month is P, clamped to that date's own month (a statement on 30 January with P = 30 is due on 28 February). A pay-by day one to three days after the bill day (28 and 31) is a month later in February than in other months; no bank gives so short a time to pay, so this is left as it is. No pay-by day: `graceDays` stays null and no due date is guessed. Nothing is ever assumed for a bank the catalog does not know.

Confidence is internal: it is shown only in settings or advanced settings (D23). The benefits engine receives `statementDay` from any method other than `NONE`.

### 8.4 BenefitsEngine

`BenefitsEngine.evaluate` must reproduce every `expected` in [fixtures/benefits/](fixtures/benefits/) exactly, explanations included. The rules are catalog-schema.md section 4. The engine reads no clock: the caller passes `asOf` (normally today's India date).

A card with no product, with a product id the catalog does not hold, or with a product that has no benefit in the catalog (no rule, or none that is a benefit by catalog-schema.md 4.2) contributes nothing and is never an error. The last case is a card the catalog knows by name only (catalog-schema.md, Product): the phone derives "no benefits listed yet" from the absence of rules, because the snapshot has no field for it (P39).

**Which lounges a card opens** (`CardLounges` in `core-benefits`, pure, the only place that joins; D108). The card's links in force today, their list, then the rooms with that list in `access`, of the rule's kind (an airport rule opens airport rooms only, a railway rule railway rooms only), minus `except`, that match `zones`. A room with zone `both` matches `domestic` and `international`. The count beside a room is the entitlement of the link's `rule_series`, never one chosen by the room's zone; with several, unlimited first, then the most left, then the lower series. A link of a `lounge_guest_visit` rule opens no room by itself. A link whose list is missing or has no rooms is a card with visits and no list: the screen says so (ui-design.md) and the visits never disappear.

| Room | Link's rule and zones | Opens, with the count of |
|---|---|---|
| On a domestic list, in the international terminal | domestic, none | yes, the domestic rule |
| Zone `both` | international, `[international]` | yes, the international rule |
| Any room in India | international, `[abroad]` | no |
| Railway room on a list with both kinds | domestic, none | no |

**Marking a use.** The user marks a use of any benefit with a `quota`; an unlimited one has nothing to count down. The mark is a `BenefitUsageLogged` with the rule's series and the time of the tap. "Undo" and "Remove" delete it. A benefit lists exactly the marks that count for it (`CardBenefits.usedOn`, the one rule, for the engine and the screens). Marks are the user's own data, not derived: they are in `manual_entries`, encrypted on the phone, never sent, and a rebuild from the messages puts them back. A voucher message counts as one use (D24).

### 8.5 Sender admission (P34)

**Words and engine (P97).** The words named in this section and in 8.6 are the ones the app ships. The phone takes them from the active pack's `parse_rules` part (data-pack.md section 17, with what each list decides), so a newer pack may know more. Shapes, order and every rule about who may be read are code.

Revises D18. The aim: a card from any bank shows up, whether or not anyone has listed that bank, and nothing about anyone's personal messages is read or kept.

**Sender id.** A business message arrives from `XY-ABCDEF-Z` (TRAI, header portal smsheader.trai.gov.in, "Query Header", read 2026-12-25; a print is in `tools/sender-headers/source/`):

- `X`, the access provider that carried it: `A` Airtel, `B` BSNL, `C` Satzilio Telecom, `D` Aircel, `E` Reliance Telecom, `J` Jio, `M` MTNL, `Q` Quadrant, `R` Reliance Communications, `T` Tata, `V` Vodafone Idea.
- `Y`, its service area: `A` Andhra Pradesh, `B` Bihar, `D` Delhi, `E` UP-East, `G` Gujarat, `H` Haryana, `I` Himachal Pradesh, `J` Jammu & Kashmir, `K` Kolkata, `L` Kerala, `M` Mumbai, `N` North East, `O` Orissa, `P` Punjab, `R` Rajasthan, `S` Assam, `T` Tamil Nadu, `V` West Bengal, `W` UP-West, `X` Karnataka, `Y` Madhya Pradesh, `Z` Maharashtra.
- `ABCDEF`, the header assigned to the business (the sender key). Six characters as a rule; the regulations allow up to 11.
- `Z`, the type of message, appended by the provider since May 2025: `P` promotional, `S` service, `T` transactional, `G` government.

`SenderFilter.parse` applies template-format.md 5.1 and keeps the type letter. The prefix says which network carried a message, never who sent it, so nothing depends on it: `SenderPrefixes` reads it by the two tables, and a prefix they do not have (a provider licensed later, a digit) is dropped like one they have. Only two types decide anything. `P` (D116) is the provider's own word that the message is promotional, so whoever sent it, the message is refused from its header alone: never read, stored, held, learned from or offered for sending. `G`, a government notice, is refused unread when the sender is in no directory (P88): subsidy, tax-refund and pension notices are worded like a bank's credit, and some print the ending of an ID number. `S`, `T`, any other letter and no letter are treated alike: banks send completed payments as `S` as well as `T`, and a message from before May 2025 has no letter. `AD-NWBANK-S`, `VM-NWBANK-T` and `NWBANK` are one sender, `NWBANK`, everywhere: in the directory, the bank-sender list, the header-class file, templates' `senders`, learned senders, the two-message rule and own reports.

**Header.**

| Header | Verdict |
|---|---|
| Does not normalise, or the key has no letter (a phone number, a numeric short code) or a run of 7 or more digits (a phone or account number; the server refuses the same) | `Rejected(UNREGISTERED_SENDER)`. The body is never read. |
| Suffix `P` | `Rejected(PROMOTIONAL_SENDER)`. The body is never read. |
| Key in the catalog registry (`transactional` or `service`) | `Known(LISTED, issuer id from the catalog)` |
| Else, key named in `senders` of a stored template whose status is not `withdrawn`, and not `promotional` in the catalog | `Known(TEMPLATE, …)`: the bank-sender list's issuer id for the key, else `"sender:<KEY>"` |
| Else, key in the pack's `wallets` and not in the bank-sender list or the catalog (P95) | `Known(WALLET, "sender:<KEY>")`: only a message that names the wallet is read ("Wallets", below) |
| Else, key in `learned_senders` | `Known(LEARNED, …)`: the same |
| Else, the catalog lists the key as `promotional` (P89) | `Known(BANK_LIST, issuer id from the catalog)`: every message is tested, below |
| Else, key in the bank-sender list (below, D104) | `Known(BANK_LIST, issuer id from the list)` |
| Else, suffix `G` (P88) | `Rejected(UNREGISTERED_SENDER)`: a government notice is not a bank alert. The body is never read. |
| Else, key in the header-class file (the header list, below) | `Rejected(UNREGISTERED_SENDER)`. The body is never read. |
| Else | `Unknown(key, category)` |

The set of letters operators use is not fixed, so only the two that mean "not a transaction" are named. The directory is held in memory and rebuilt when a new data pack changes the catalog, the templates, the wallets or the bank-sender list, when a template is stored directly, and when a sender is learned. The catalog may lack a bank: its senders are then `TEMPLATE`, `LEARNED`, `BANK_LIST` or `Unknown`. Cards found that way carry their bank's issuer id when the bank-sender list has the header, else a `sender:` key until a catalog names their bank (8.7).

**Wallets** (P95; `Wallets`, `WalletMessageReader`, `UnlistedWallet` in `core-parsing`). A wallet's messages print no ending, so they pass by a test of their own. It runs before the sender's standing decides anything, on every header the wallet list names. No company is named in the code: the names are the provider's `phrases`.

1. **Whose message.** `WalletDirectory.match` must name exactly one provider for the header and the text. The name does not count when another product follows it ("Harbour Pay Later", "… UPI", "… gift card").
2. **What is read.** One sentence, and no other, has all three:
   - exactly one amount in rupees apart from a labelled balance;
   - a completed verb: paid, debited, spent, deducted, or "payment … successful" (out); added, credited, loaded, received, deposited (in); refunded, reversed, credited or added back, or a verb of the second kind beside "refund" (back);
   - the wallet's name tied to that verb: "from, using, via, with, through, by <name>" for money out, "to, into, in <name>" for money in or back, or "<name> has been debited". Three plain words at most stand between. "Credited to your A/c XX1234 from <name>" is tied to the account, not the wallet.
3. **What is refused.** Codes; offers; failed, pending and future payments; "refund initiated"; a condition ("if", "when", "every"; for money in or back also after a word that is a footer beside a payment, "in case of cancellation", "if not delivered", by the test of "Negative rules" below); a question; news of an order on its way beside money out (delivered, shipped, picked up: the payment had its own message); a reminder of an earlier credit ("Rs 150 added to <name> expires tomorrow") and money taken because it expired; a figure that is a bound, a discount or a limit ("orders above Rs 499", "Rs 100 off", "Rs 5,000 limit"); a second card, account, UPI or cash beside money out; an amount whose decimal mark is unclear ("Rs 1,00"), or that has no currency mark and no certain place (8.8). A credit in a message that also carries an offer needs proof: a balance, a reference, a last day, "has been credited", or what it was paid with.
4. **A balance alone** is a `balance_update` when every figure in the message is that one balance and nothing is offered or asked.
5. **What it gives.** Out is `spend`, in is `payment_received`, back is `refund`. `amount`, `available_balance`, `merchant` (after "at" or "to"; a general word such as "merchant" is none), `txn_date` and `txn_time`, `upi_ref` or `txn_ref`, and for money in `valid_until`, right after "expires on" or "valid till". Each is converted from its place in the message, so it is there literally.
6. **Whose money.** A credit is `promotional` when its own clause says cashback, promotional, reward, bonus or the like, when the sentence before it does ("Cashback received! Rs 50 added to …"), or when it runs out and the message names nothing it was paid with, no gift card and no "you added". What an advert elsewhere says does not count.
7. **What happens to it.** The event goes on the provider's one wallet (8.7), the message is stored like any parsed one, at once: there is no two-message rule. A message that names the wallet and is not read, and anything else from a header that is only a wallet's, is dropped: not stored, held, learned, queued or offered for sending.
8. **A header that is also a bank's** (listed, named by a template, or in the bank-sender list) keeps its standing. What names a wallet and is read is the wallet's. What names one and is not read goes on as the bank's only when it prints a card's or an account's ending; everything else goes on as today.
9. **A hidden wallet.** New messages about it are not read or stored. "Show again" has the inbox read once more for them (8.1): its headers count as unknown keys while it is hidden. What was stored before stays on it through every rebuild.
10. **Money in a wallet no list has** ("Rs 500 deposited in your … wallet *****1234@handle"), whoever tells it: no card or account is named, so nothing could file it. It is no event (`EventDetector`), and one an older version put in review is deleted when it is read again. When the message names a card or an account besides, with its ending or without, nothing changes.

Known and left so: one wallet per provider, so a phone that gets the messages of several accounts of one provider mixes them; a wording none of the above has is dropped with no trace; a payment told only by "used" or "redeemed" is not read; credits a provider never tells show only in the next printed balance.

**The header list** (D102; `HeaderClasses`, `PackedHeaderClasses`, the pack's `sender_headers`). Every business header is registered with an access provider to a named business (the "principal entity") for a purpose. The providers publish the whole register as one list, "List of Headers associated with Principal Entities Registered in DLT", linked from each provider's header site; TRAI's header portal lists those sites (`tools/sender-headers/source/README.md`). The list as on 25 December 2026 has 968,169 rows: header, entity name, purpose. The list itself is in neither the repository nor the app, because it names every registered business, sole traders under their own names among them. The data pack has one file `tools/sender-headers/gen.py` derives from it: the headers of businesses whose name says that they are no bank, card issuer or payment-account provider, and nothing else. No name, no purpose.

The class of a business comes from its name alone, by reviewed lists of words that name no company, with a table for corrections of single names, empty at present (`scraper/scraper/headers/entity_rules.json`). A refusal by this file cannot be seen or undone on the phone, so a header is in it only when the name says what the business is, never because the name says nothing:

- `financial`: the name says bank, card, credit, finance, payment, wallet, prepaid, remittance, loan, co-operative society (in its many spellings), chit fund, investment and the like. Wide on purpose, because this class changes nothing: such a header is not in the file, so it is treated exactly like one the list does not have.
- `unclear`, also not in the file: every name none of the lists knows, because a bank, a lender or a wallet may be registered under any plain words; and a name that does not say whose messages the header carries. A software, telecom, messaging or marketing company registers headers for banks among its clients; a name of one word may be a bank's brand; a name of fewer than four letters, or one the list cut short, says nothing.
- `other`: neither of these, and the name has a word that says so: a school, a hospital, a jeweller, a shop, a hotel, a travel company, a car dealer, a builder, an insurer, a municipality. Its header is in the file when every business the list gives that header to is `other`, the header fits the file (12 characters), and the server's own seeds do not give the header to an issuer or to a business the alias table names as one. Such a header is never an unknown sender, so it never passes the gate, is never held or learned, and founds no card. Its messages are not read or kept.

*Purpose.* A header registered only as `Promotional` must never found a card or make an event, the same standing as suffix `P`. In the list every such header is a number (93,181 rows), which the first row of the table already refuses, so no business key needs a rule of its own. The generator fails if a list ever registers a header with a letter as promotional only; that is the day this paragraph needs a rule.

The file is asked only about a key that is in no directory. A key the catalog lists, a template names or this phone has already learned keeps its standing whatever the file says: that is how a wrong or outdated entry is put right, by the server listing the sender. A pack whose file cannot be read is refused whole.

**The header-class file** (`data/pack/sender_headers.bin`, format 1). It describes itself:

| Bytes | Content |
|---|---|
| 0 to 3 | `CMSH` |
| 4 | Format version, `1`. A reader refuses any other. |
| 5 to 8 | The date the list is "as on", as the number `YYYYMMDD`, big-endian |
| 9 to 12 | The number of keys, big-endian |
| 13 on | The keys, ascending, each as the difference from the one before (the first from 0), written as an unsigned LEB128 number: 7 bits a byte, low bits first, the top bit set on every byte but the last |

A key (2 to 12 characters of `0-9A-Z`, normalised as in template-format.md 5.1) is one number: start at 0 and, for each character, multiply by 37 and add 1 to 10 for `0` to `9` or 11 to 36 for `A` to `Z`. No character is 0, so keys of different lengths never share a number, and the largest fits in 63 bits. A reader refuses a file with another magic or version, no date, a difference of 0 (a key twice, or out of order), a count that does not match, or bytes left over. Example: the keys `0` and `A` as on 25 December 2026 are `43 4D 53 48 01 01 35 29 69 00 00 00 02 01 0A`.

The bundled file has 168,439 keys in 287,573 bytes (about 260 KB compressed in the APK). It is read on the first message of a sender in no directory, or when a downloaded pack is checked, never at start-up of a phone on the bundled pack; the bytes are kept as they are with one index entry for every 64 keys (about 32 KB more), and a lookup is a binary search and at most 64 small reads. A newer pack's copy counts from the next message.

**The bank-sender list** (D104; `BankSenderList`, the pack's `bank_senders`). The data pack also has the headers the operators' list registers to card-issuing banks, each under the issuer id the catalog and the seeds use, with the bank's name: what `db/seeds/senders/issuer_headers.json` holds (`db/seeds/senders/README.md` says how it is matched and checked), less the headers the seeds call promotional, which only a catalog names. So a bank is known from its first message on a phone whose catalog does not have that bank yet. It is the floor of the directory:

- **The catalog decides first.** A key the catalog lists, under any issuer and of any kind, is the catalog's. One it lists as `promotional` is treated as the headers of this list are, under the catalog's issuer: the bank sends offers from it, and may send payments too, so each message is judged by itself, also when a template names the key (P89). Hiding a card does not refuse it. A bank the catalog gives any `transactional` or `service` sender for is the catalog's alone: the list adds no header to it, so a header the owner retired is not brought back by the list. Such a header is `Unknown` again, as before D104.
- **Any other template or learned sender keeps its standing** and the rules that go with it, the body test of a learned sender included. Neither says which bank it is, so there the list gives the issuer id.
- **`BANK_LIST` is read from its first message, and every message is tested.** No second message is needed: the header is the bank's. But a registration says who sends, not what: from the same headers a bank writes about loans, deposits, policies, funds, lockers and KYC, and the detector alone takes many of those for a due reminder, a statement or a change of terms. So each message has to pass the body test of a learned sender (`admitsFromLearned`, below), and one that fails is not stored, queued or offered for sending. The structural extractor loses nothing by it. A message only a template or the phone's model could read (points without an amount, a spend in another currency, a statement notice that names no card) is passed over until the catalog or a template names the sender. "Third parties" (below) holds too: while the sender counts on no card, what nothing could read is deleted, not queued. After that it is queued and offered as a listed sender's is, only with the user's consent. A `-P` message is refused as ever, and a personal number is no business key.
- **It counts as listed in "Own reports"** (8.7).
- **A refused sender stays refused.** A learned sender the user refused by hiding its card is left out of the list while the card is hidden. A sender never learned is not refused by hiding, like a listed one.

**The bank-sender part** (`data/pack/bank_senders.json`, format 1, written by `tools/sender-headers/gen.py`): its shape and what a reader refuses are in [data-pack.md](data-pack.md) section 2. The bundled one has 1,413 headers of 56 issuers. The generator fails when a header is in this part and in the header-class file, or when the seeds give a header to another issuer.

**When the list changes what is stored** (a newer pack, or an app update that brought one). Whenever the `catalog`, `bank_senders` or `templates` part changes, the same step runs as for a new catalog (8.7, "Merge"): cards under `sender:<KEY>`, and other cards with a local key that its senders reached, take the bank's issuer id and keep their id, history and everything typed. The directory has grown, so the inbox is read once more at the next charging batch (8.1), which finds the banks that had written only once and the bills passed over; held messages of those senders are read in the same batch, and what waits in review is offered to the new rules once (`pipeline` 7). Where a catalog gives a header to another issuer than the list did, a card found under the list's issuer moves to the catalog's, if all its messages came from such headers and the user chose no product for it.

**Admission gate** (`AdmissionGate`, for `Unknown` only). The canonical text is tested in memory, lower-cased. It passes when all of these hold:

1. a money figure (a currency mark `rs`, `rs.`, `inr` or `₹` next to a number, either order), or a figure in another currency (8.8). A figure with no mark (8.8, D118) never opens an unknown sender, because "books received 2 on …" from a library reads the same; for a learned or bank-list sender it counts. Cents may stand without a digit before the point, after a mark and a space ("Rs .50", "USD .99"; not ".50 lakh"; P96);
2. a completed-transaction verb: spent, debited, credited, withdrawn, paid, sent, received, deposited, refunded, reversed, credited back, charged, purchase, "txn of", "transaction of"; or one of the forms without such a verb ("Payments without a plain verb", below);
3. a masked instrument tail: digits that follow a mask (`x`, `X`, `*`, `•` or `.` repeated, as in `XX4401`, `*4401`, `A/c ...4401`) or the words "ending", "ending with" or "ending in", with a card or account word (card, cc, a/c, ac, acct, account) in the message; the digit run is digit-isolated and 3 to 18 digits long. The mask may be in the middle of the number, parted from the ending by a dash (`A/c 011-223***-566`, only right after a card or account word), or stand apart from an ending of 4 to 6 digits (`card ** 54321`). Digits inside a payment or email address are never an ending (`*1234@bank`);
4. none of the detector's OTP-delivery shapes and none of its promotional wording (for an unknown sender promotional wording always fails, even beside a strong money event);
5. the negative rules below do not apply;
6. the masked tail is a card's or a bank account's: not the number of a wallet, policy, loan, folio, trading or provident-fund account, membership, order and so on;
7. it is not told from the other side of the payment (below).

Offer wording does not fail a message in which another sentence, free of it, says that money left the masked card or account ("… debited from A/c XX1234. Click here to dispute"), or that says so before the comma or dash the offer follows ("…, get up to 10% off next time"). What a footer says decides nothing: a phone number to call, a link, "SMS BLOCK 4321 to …" are in real alerts as often as in made-up ones. What holds a made-up alert back is that one message never opens a sender (below).

**Names** (`OwnWording`, in the gate, the detector and the extractor). A shop may be called ACME POINTS, FEE BAZAAR, DECLINED CAFE or APPLY NOW STORE. The words that decide (points, fee, emi, interest, voucher, win, apply, statement; declined, failed, paid …) decide only in the message's own wording, so the other party's phrase is found first and such words in it are set aside. The phrase follows "at", "to" or "from", "towards" or "for", or the time in an alert written as a list; it counts as a name when it is written as one (capitals) and has another name word. An outcome word is part of a name only as its first word after "at" or "to" with a name word after it: "at ACME STORE DECLINED" is a payment that failed. In a message all in capitals, or all in small letters, only that first word can be a name's. A phrase that names a card or account, or says "your", is no name.

**Payments without a plain verb** (`Lexicon`). Six forms state a payment too: "txn" or "transaction" with its figure right after it and then on, using, via, from or with a card or account ("Txn Rs 500 on Card XX4321"; not "approve txn …", "OTP for txn …", "max txn …", "per txn …"); "has a debit" or "has a credit" by, for or from something, of a figure ("Your A/c XX1234 has a debit by NACH of Rs 500"); neither of these two in a sentence that says it is to come, was only tried, is held or came back (due, reminder, upcoming, pending, scheduled, awaiting, initiated, on hold, blocked, approval, disputed, attempted, "did you", denied, timed out, not permitted, returned, bounced, unpaid, pre-authorised …), read without a footer that runs on from it ("…, if disputed call …"); the card or account "has been used" or "was used" or swiped for a figure (not "can be used", and only after a card or account word); "Thank you for using your … Card" with a figure; "withdrawal of" a figure (not a request, a limit, a fee or one that is pending); "(auto-)debit of" a figure, only with "was successful", "completed" or "processed".

**More forms** (P96):

- *Processed.* "Your payment of Rs 500 for Card XX4321 has been processed" is money received on the card: "payment of" a figure, then for, to or towards a card with its ending, then "processed". Not a purchase ("to ACME CARDS on card XX4321"), a debit card, or one processed "from A/c XX5566", which is what the paying bank writes. Not "will be processed", "is being processed" or "not processed", and not "payment instructions … processed", which names neither a card nor the account that paid.
- *Book lines.* Some banks print an entry of their books: "payment from 011-223***-566 USD 25.00-". It is read only when from or to, a masked account and a signed figure stand together. From and `-` is money out, to and `+` is money in, and from and `+` is a refund in a line that says reversal. Any other pair of word and sign is not read. The account in it is the user's, unless "by card" follows.
- *`Acc`* is an account word only right before a masked ending ("Acc XXXX5566").
- *Four bare digits of an account* are its ending only in "Sent Rs 500 from Northwind Bank A/c 5566": sent, a figure, from, at most a bank's name, the account word.

**Offers** (`Lexicon.isOffer`, in the gate, the detector and the extractor). "Get a loan of Rs 5,00,000 credited to your A/c XX1234 instantly" has a payment's verb and states no payment. A sentence is an offer when it opens by telling the reader to do something (get, avail, win, claim, convert, apply …), when it promises ("you are eligible", "pre-approved", "to get"), or when it says money came in with an offer's word (instantly, up to, in 10 minutes, on approval) and nothing shows that it happened: "has been", a date, a reference, UPI, NEFT or IMPS. Only the part up to the payment counts, so a line after it takes nothing from it. When every sentence with a completed verb is an offer, the message is no event for any sender.

**The side of a payment** (`PaymentSide`, in the gate and in the structural extractor). A bank tells a payment from the card's or account's side: spent on, debited from, credited to. Whoever was paid tells it from the other side, and read as a bank's alert that books the money the wrong way round. In the sentence with the verb, the nearest cue before the card or account word says what it is: from, via, using, by, through, with → where the money came from; to, into → where it went; towards, for, against → what it was paid for. A comma, semicolon or colon ends what a cue is about, and in "credit card bill" or "a/c payment" the word names what was paid. The message is the other party's when:

- money was received or credited and the card or account is where it came from ("received via Credit Card XX4321", "received from your A/c XX8842 towards SIP");
- money was received for, towards or against an account ("received to your a/c" and "received for a/c XX1234 by NEFT" are the bank's own);
- money was paid or sent and the card or account is where it went ("Rs 5,000 paid towards your Credit Card XX4321");
- money was credited and the sentence names a holding that is no bank's card or account (wallet, policy, folio and so on), unless it stands only after the credit to the user's account, as its reason ("credited to your a/c XX1234 by NEFT from EPFO PF claim").

A masked number or an account is a holding's only when the word that touches it says so ("wallet a/c", "policy no. XX1234", "gift card"). **Who is greeted says nothing:** "Dear Customer, A/c XX1234", "Dear Cardmember", "Hello Member" open nearly every bank's alert; customer, member, consumer, subscriber and user count only with a number of their own ("consumer no. XX1234"). These are wordings, not senders: nothing here names a company or a kind of company.

**Confirming a new sender** (P41, was: one message was enough). The first message of an unknown sender to pass is stored `PENDING` and held: no card, no event, no model, no upload, no prompt (`SENDER_NOT_CONFIRMED`). When a second message with another text passes, the key becomes a learned sender (`LearnedSenders.learn`) and both are read. The same text repeated confirms nothing. So one made-up or stray message never creates a card or a payment, and a bank shows up with its second payment. The first inbox import reads old messages the same way, so a bank with two payments in the inbox is there at once.

**What is held is not kept (privacy rule).** A held message is deleted 45 days after it was received if its sender has not been confirmed (`HeldMessages`, after each finished import and in every charging batch, also when the batch failed). A repeat of a held text is not stored again, and the batches do not try held messages again: only another message of the sender can change anything. If the sender is confirmed later, the inbox is read once more (8.1) and brings back what is still in it.

**Learned senders** (`admitsFromLearned`). Being learned opens nothing by itself: every message is tested, and one that fails is not stored. It passes when it passes the gate, or when it is a bill or a balance: a statement, a due date or a labelled balance or limit, with the masked tail (a bill that names no number may say "credit card" instead), no money moved in any sentence, no holding named, no code and no offer. So nothing else a learned shop or payment app writes is kept, queued for review or offered for sending.

**Third parties.** When nothing a learned sender, or one only the bank-sender list names, wrote counts on a card (8.7), a message of its that no rule and no phone model could read is deleted again at once: nobody is asked about it, and it is never offered for sending. A sender of which nothing was ever read counts on no card either, unless a card is known by it (found from it, or the user counts it). One exception, because such a sender may be a bank only the phone's model can read: while nothing of it was ever read and the model has yet to try, its message waits unread (`PENDING`), is in no queue and is offered to nobody, and it is deleted after the same 45 days as a held one. So does one that prints an account nobody knows and proves nothing of it (8.7, "Founding an account").

**Refused senders.** Hiding a card refuses the learned sender it came from. While the card is hidden nothing new that sender writes is read or kept, about this card or another, however many messages come: so its next alert cannot make a new card. A learned sender that wrote only about hidden cards is refused with it. One whose word still counts on a card that is shown is not (a bank with two cards here), and a sender of the catalog or a template never is. Nothing is stored for this and nothing leaves the phone: who is refused follows from what is hidden now (`OwnReports.refused`). **Undo: "Show again" on the card.** The sender is read again from then on, and the inbox is read once more for what it wrote meanwhile. What was stored before stays, readable for a rebuild; its messages waiting in review are asked about no more.

A message that fails is dropped: not stored, not logged, not counted per sender. When a sender is learned the inbox is read once more for its earlier bills (8.1). Learned senders stay on the phone: they are never uploaded, and a sender key leaves the phone only with a scrubbed message the user agreed to send.

**Negative rules** (in `EventDetector`, for every sender, and in the gate). A payment that failed or has not happened is not an event:

- *Failed:* declined, failed, unsuccessful, not successful, not processed, could not be, couldn't be, unable to, was blocked, is blocked, cancelled, canceled, rejected, not completed, insufficient.
- *Not yet:* "will be", "to be" or "can", "may", "could", "would", "might", "should be" (or "get") before debited, credited, charged, deducted, processed or auto-debited; "will be", "to be" or "shall be" before received, deposited, or sent, paid, withdrawn or transferred from (P96), unless the sentence has told a payment by then ("Rs 500 debited from A/c XX5566, to be received in 2 hours"); "is scheduled", "scheduled for"; "mandate" with created, registered, set up or approved; "request" with received or raised; "initiated" without a completed verb.
- *Under a condition* (P99; the pack's `conditions`): money in or back that comes only if something else does is not yet, and gives no event. The condition may stand before it ("In case of cancellation, Rs 300 is refunded …") or after it ("Rs 500 credited back to Card XX4321 if the order is cancelled"), and is looked for before a footer is cut off. It does not count when:
  - it leads to advice or speaks of the message itself: "if not received contact us", "in case of queries call", "if you did not request this" (`FixedWords.ADVICE`);
  - it follows the credit and names nothing the money can hang on (`FixedWords.CONTINGENT`: cancelled, returned, not delivered, approved, "you spend" and the like): "when you next log in", "if not credited in 5 days raise a ticket"; or it belongs to a clause between ("…, update your PAN if not linked"), or has a result of its own ("once confirmed your card will be unblocked");
  - it is "on cancellation of" or "upon cancellation of" after or before a completed verb, which gives the reason: "Rs 500 refunded to Card XX4082 on cancellation of your order" is a refund. With "is", "gets" or "will be refunded" it is a condition, unless the account is the subject ("Your A/c XX5566 is credited …") or the sentence has a day or a reference;
  - it tells of the past: "when the order was cancelled", "when you cancelled the order";
  - the sentence says that the money came: "has been", "has", "was" before the verb (not "would have been"), or, for a condition after it, a day ("on 05-11-26") or a reference before the condition;
  - the sentence also states a payment out: "Rs 500 debited from A/c XX5566, if txn fails amount will be refunded in 3 days" is a spend, and the promise after it is passed over.
- *Whoever reads it* (P99): when every credit a message speaks of is still to come or under a condition, a `refund` or `payment_received` that a template or the model reads from it is discarded, as if the template had not matched. The detector does not offer these two types for it either, so "Rs 500 spent on Card XX4321. The amount is credited back if …" stays a spend.

A marker counts only in the sentence that holds the money figure the verb refers to, and there only before a footer that runs on from it ("…, if not done by you", "in case", "not you"), so a footer ("Not you? Call us to block your card", "never share your OTP") changes nothing. Sentences end at `.`, `!` or `?` followed by a space or the end, or at a dot between a digit and a letter ("on 24-12-26.Not you?"); a dot inside a number or after `rs`, `inr`, `usd`, `eur`, `gbp`, `aed`, `sgd`, `no`, `a/c`, `ac`, `acct`, `ref`, `txn`, `avl`, `bal` or a single letter does not end one. A failed-marker is overridden when the same message has a completed credit in the past tense (credited, refunded, reversed, not after "will be" and not under a condition): "Refund for your failed payment has been credited" is a refund. A not-yet message that states a due date and an amount may still be a `due_reminder` by the existing rule; it is never a spend, refund or payment received. Notice of one debit to come ("Rs 500 for ACME PLUS to be debited from your Credit Card 4321 is due by …") is not even that and is not stored: it says will, shall or to be debited, deducted or charged from, on or to a card, and has no statement, bill, dues, total due, minimum due or outstanding (P91). One that names an account is kept: it may be a card's bill that the account pays.

A message dropped by these rules is never stored, so they lean towards keeping: when in doubt about which sentence a marker belongs to, the message is kept.

**Limits, stated plainly.**

- English only. The tests of 8.5 are wordings; one nobody thought of can still pass. What then limits the damage is 8.7: a sender that is not the card's bank adds nothing to a card whose bank is known.
- Real alerts it still refuses: an amount with no currency mark (from a sender the phone knows: in any place but those of 8.8), "Dr" and "Cr" for the verb, a number with no mask (also `Card 4321`, which the extractor reads from a listed bank, 8.6, but not the account after "Sent … from", above), "transferred" as the only verb, a payment told as a noun with another verb ("Payment of Rs 750 made at …", "You have made a payment of …", "Standing instruction … executed", "successfully processed the payment of … as per the Standing Instruction": the bank mostly sends its spend alert too, and reading both would count the payment twice), a credit in a message that also carries an offer. From a listed bank these go on to the templates and the model as before; from an unlisted one they are not kept.
- A shop, a cab app or a subscription that words a card payment as a bank does ("Rs 640 paid using Credit Card XX4321") passes, and after its second message is learned. Its messages are stored and its events are on the card, but they do not count beside the bank's (8.7). Where the bank sends nothing at all, the shop's reports are all there is, and they count.
- A made-up alert that comes twice, in two wordings, from a business header is read like a bank's. Nothing in its text tells it apart.
- The header list says who registered a header, and the class is read from that name alone. A bank, lender or wallet whose registered name has a shop's or a school's word and no financial one would land in the file; its messages are then not read on a phone until the server lists the sender, a template names it, or a rule is corrected and a new file ships, and nothing on the phone says so. None was found in 500 headers of the file drawn at random or by searching it for financial words and known payment companies (25 December 2026).
- The packaged file is as old as the app's build. A header registered after it is simply not in it and is treated as before; a header that moved from a shop to a bank since stays refused until the server lists it or a newer file arrives.
- A shop whose header the list does not have, or whose name does not say that it is one ("Acme India Private Limited"), still passes as described above. That is most of the list, on purpose: what the two-message rule and own reports (8.7) already limit is a smaller harm than a bank that is never read.
- A shop in the file is no longer read at all, so a card that only such a shop reports is not found, and its copy of a payment is no longer on the card's page as a report that is left out.
- The bank-sender list is evidence, not proof: it says who registered a header, not what is sent from it. A header a bank registered for a subsidiary names the bank (a card of the subsidiary shows the bank's name). While the catalog does not have that bank, only a corrected list puts it right.
- A bank in no list that has sent one payment message so far is not shown yet, and no screen says that a message is waiting. A bank that sends less than one in 45 days is confirmed only by an import that finds two in the inbox.
- An offer that uses none of the words above, or that gives a date or a reference, still reads as money received. As one message it creates nothing.
- A shop whose name is one deciding word alone ("at DECLINED"), or stands in small letters among other small letters, is not known to be a name: such a payment is left unread.
- Hiding a card refuses every new message of the sender it came from, also about a card the user does hold. "Show again" undoes it.

### 8.6 Structural extractor (P35)

Its words are those of the active pack (`parse_rules`, 8.5 "Words and engine").

Between templates and the phone's model: rules that read the parts every bank's alert has, so a bank nobody has written a template for still gets its spending, credits, balances and bills on any phone, with nothing sent anywhere. No bank, card or merchant name appears in it. It handles six event types and declines the rest (fee, EMI, reward points, lounge voucher, terms change go on to the model).

It returns claims with their raw substrings (`LlmExtraction`); `ExtractionGuard` then applies template-format.md 8.4 exactly as for the model, so literal presence is enforced by the same code. It returns null unless the message is unambiguous:

| Part | Rule |
|---|---|
| Type and direction | From the verb of the main clause (the sentence holding the transaction amount), never from rule order. Out: spent, debited, paid, sent, withdrawn, purchase, "txn of", "transaction of", charged, and the forms without a plain verb of 8.5 → `spend`. In: credited, received, deposited → `payment_received`; refunded, reversed, credited back, refund, reversal → `refund`; so is a credit followed by a sentence that begins "Refund adjusted". "statement" or "stmt" with a total or amount due and no out or in verb → `statement_generated`. A due date with "due" and no out or in verb → `due_reminder`. A balance, limit or outstanding figure and no other amount → `balance_update`. A payment named only as a noun ("txn of", "transaction of", "purchase of") beside refunded or reversed is the payment being undone → `refund` ("Txn of Rs 500 on card XX4321 reversed"); so is any payment that the same sentence then says "is", "was" or "has been" refunded, reversed or credited back ("Rs 500 spent on Card XX4321 is credited back to your card"), unless the sentence is a rule or a promise ("if failed, … is credited back in 3 days"). Any other verbs of two directions in the main clause → null, except that a semicolon parts the two sides of one payment ("Acct XX123 debited for Rs 500; ACME STORE credited"): the part with the amount and the masked ending decides. A main clause told from the other side of the payment (8.5) → null. A main clause that is an offer (8.5) → null. Fee, EMI, points and voucher words count only in the main clause, outside a name (8.5), and "interest" that was credited is money received: the detector's type for the whole message rules out a bill, not a payment with such a line after it. |
| `amount` | Exactly one money figure tied to the verb, after balance, limit, outstanding, due and minimum figures are set aside by their labels (bal, balance, avl, available, limit, outstanding, total due, amount due, min, minimum). A figure in another sentence that only offers or promises something ("Convert into EMIs of Rs 750", "Rs 20 cashback will be credited") is a footer's and set aside: that sentence is an offer (8.5), has an offer word and no completed verb, or says it has not happened yet. Two candidates left → null: two payments are never told apart by guessing. The figure may be in another currency: then `currency` is claimed with it, and when the message states both, the rupee figure is the amount (8.8). A figure with no mark is rupees in the places 8.8 lists ("debited by 500.0"). Balances, limits and dues are read in rupees only. "INR Dr. 500" on a bill is a figure (owed); "INR Cr. 500" is none. A bill's total, minimum or due date beside a payment → null, with two exceptions: a line that some banks print under the payment without a full stop ("Your January statement payment due date is …", "0% instalments up to 12 months", "Pay school fees in 12 instalments …") is set aside when it is a line of its own (not "is eligible for 0% instalments"), the payment before it was made (not "to be paid", "not yet paid", "converted") and no figure follows it; and a complete refund or card payment may have the dues in later sentences (P96). |
| Instrument | A masked tail (8.5, item 3), or exactly 4 bare digits right after a card word ("Card 4321") in a sentence with a money figure, not the first of several groups ("card 1800 123 4567") and not a count ("credit card 5000 limit"). The other party's ending is never the user's ("Whose ending", below); what is left has to be one. A card word before it → `card_last4`; an account word → `account_suffix`; the run converts by template-format.md 7.1 (a longer run gives its last 4 digits). Two different tails and neither is the other party's → the one the message calls "your", read with the verb that is about it ("Your a/c XX5566 is debited for Rs 500 and credited to a/c XX778" is a spend from 5566). When neither or both are called so → null: which end is the user's is never guessed. Three different tails → null. A tail that is a wallet's, a policy's, a loan's and so on (8.5) → null. None → allowed only for `statement_generated` and `due_reminder`. |
| `funding_source` | "credit card" wording, or a limit, outstanding, statement or due figure → `credit_card`. An account word, "debit card", "savings", "current", or an available balance → `bank_account`. Both → null, except that a balance label alone does not outweigh "credit card" before the masked ending: some banks call what is left of the limit a balance, and it is not read. A credit card that a payment went to ("towards credit card XX1234", "for credit card bill") does not count so: there the balance is an account's, and the answer is null. Neither, with a bare card tail ("card XX4321") → `credit_card`, or `bank_account` when the main clause is a cash withdrawal at an ATM; the resolver files it under the same bank's card of the other kind when there is one (8.7, step 2). A bare card tail with nothing but a balance → null. |
| `rail` | For spend, refund and payment received: "upi", a VPA or a UPI reference → `upi`; neft, imps or rtgs → `bank_transfer`; atm, "cash withdrawal" → `atm` (spend from a bank account only); a card tail → `card`; else `other`. Null for the other types. |
| `merchant` | Spend and refund: the text after "at", "@", "to", "towards" or "for" (payment received: after "from" or "by") up to an offer after the payment, or the next of " on ", " ref", " upi", " avl", " bal", " not you", a sentence end, or the end; trimmed; left out when empty, over 120 code points or all digits. Optional. |
| `vpa`, `upi_ref`, `txn_ref` | A VPA by the 7.1 shape. A reference after "ref", "ref no", "rrn", "utr" or "txn id", or a payment's number right after "UPI" (after "UPI/" or "UPI:", or 12 digits after a space), which is never a mobile number (91, then 6 to 9: "BLOCK UPI 919800000001") or the start of a UPI address: `upi_ref` when the rail is `upi`, else `txn_ref`. Optional. |
| `txn_date`, `txn_time` | The one date and time in the main clause, tried against the formats of template-format.md 7.2 and 7.3 in a fixed list (`dd-MM-yy`, `dd-MM-yyyy`, `dd/MM/yy`, `dd/MM/yyyy`, `dd-MMM-yy`, `dd-MMM-yyyy`, `dd MMM yyyy`, `dd MMM yy`, `ddMMMyy`, `ddMMMyyyy`, `yyyy-MM-dd`, `dd.MM.yy`, `dd.MM.yyyy`, `dd MMM`, `dd-MMM`; `HH:mm:ss`, `HH:mm`, `hh:mm a`, `hh:mm:ss a`, `HH.mm.ss`). Three pairs of digits with dots after a date and "at" are a time, not a date. More than one candidate date → both left out. Optional. |
| Balances | `available_balance`, `available_limit`, `total_outstanding` by their labels, each at most once; the first two also with no currency mark (8.8); the card or account and an "as on" date may stand between label and figure ("Avl Bal in A/c XX5566 as on 05-Nov-26 is Rs 2,400", "as on yesterday:04-NOV-26"). In a `balance_update` that date is `txn_date`, and the reading counts from the end of that day. Beside a payment, a balance as on a day before it is not read, and nor is an account's balance with "Dr" (overdrawn). None is read when the message names a holding ("Wallet bal Rs 200"). Optional; a `balance_update` needs one. |
| Bills | `total_due`, `minimum_due` by their labels ("total amt" is one when a minimum stands beside it). What follows "to avoid" or "to view" in a sentence is advice and decides nothing. A figure with no label is `total_due` when its sentence gives the due date and says it is what is due on the credit card ("Rs 2,400 is due on … for your Credit Card XX4321", "payment of", "bill of"); not when it is due for something else (a subscription, a premium), when the card is what to pay it with, or beside a labelled total. `due_date` after "due", "payable" or "pay" with "on", "by" or "before", or after "due date" or "last date"; `statement_date` after "statement dated" or "statement date". `statement_generated` needs `total_due`; `due_reminder` needs `due_date`. |

**Bills and money back, more wordings** (P96):

- *The total of a statement* may also be the figure in "Statement for your … Credit Card XX4321 of Rs 500 has been generated with due date …", or follow "Total due amt:". With a total it is a `statement_generated`, no longer a `due_reminder`.
- *A bill with nothing to pay.* A negative total, or one with "Cr", is the bank owing the user. `total_due` and `minimum_due` are never negative, so `total_due` is the minimum the message prints when that is 0; with another minimum, or none, the answer is null. A dash that only parts label and figure ("Total due - Rs 500", "Total due:-Rs 500") is no sign, and "Cr Limit" after the figure is no credit.
- *A shop's credit.* "Rs 500 received on your Credit Card XX4321 … from ACME STORE" is a `refund` with that merchant, when the message does not speak of a payment and the payer's name does not say that it is a payment app (a word that begins or ends with "pay", or begins with "bill"). "Payment of Rs 500 received on your Credit Card" stays a `payment_received`.
- *"Refund for your transaction of Rs 500 … credited to your Card XX4321"* is a `refund` of that figure, unless it is "not credited" or went to a wallet.
- *What is due now, after a refund or a payment.* A complete refund or payment to a card may be followed by the card's total, minimum or due date in later sentences; those are set aside. Beside a spend they still make the answer null.

**Whose ending** (`PaymentSide.isCounterparty`, P90). A bank's transfer alert prints the other party's account too, sometimes as the only ending the rules can read. No amount and no balance is ever filed on it. In the main clause an ending is the other party's when:

- the message calls it so, here in any sentence: "beneficiary", "payee", "recipient", "receiver", "remitter", "sender" or "payer" stands before the account word ("beneficiary A/c XX1234");
- the message says whose account it is ("A/c XX1234 of TEST USER"), unless it calls it "your"; "of Northwind Bank" names no owner;
- money came in, and from there ("A/c XX5566 is credited with … from TDWT A/c XX1234", "… from TEST USER, A/c XX1234"), or it came in there from what the message calls the user's own ("credited to TEST USER A/c XX1234 … from your account");
- money went out, and to there, and the message names the account or card it left ("A/c XX5566 is debited … to TDWT A/c XX1234", "sent from A/c XX5566 to A/c XX1234", "Txn Rs 500 on your account to A/c XX1234"), or towards there from an account ("sent from your account towards Card XX1234"). "Charged to card XX4321" and "debited to A/c XX5566" name what paid;
- money went out by a transfer to there, whether or not the account it left is named ("debited for NEFT to A/c XX1234");
- it stands inside an entry of an account or card named before it ("Your account has a debit by NEFT of Rs 500 for A/c XX1234"); only a debit's "from A/c XX5566" is still the account it is of;
- the payment came back (reversed, refunded, credited back), and it had gone there ("Rs 500 sent to A/c XX1234 is credited back") or came back from there ("credited back to your account from A/c XX1234"). It is a `refund` on the account it had left, when the message names that one;
- the money was sent to the user, and from there ("TEST USER sent you Rs 500 from A/c XX1234");
- the user's own payment arrived in that account ("your payment … has been credited to A/c XX1234");
- the user's own transfer arrived there: "your NEFT transaction … has been credited to the A/c XX1234". That is money out, although the verb is "credited": a `spend` when the message names the account it came from ("your NEFT transaction from A/c XX5566 …"), else null. "Refund for your transaction … credited to Card XX4321" is no such transfer.

With the other party's ending set aside, one ending left is the user's; none left → null, and the message goes on to the model and to review. Null too when the message calls the one set aside "your" and not the one left ("sent from A/c XX1234 to your A/c XX5566"). The other party's account word is no sign of the user's `funding_source`: a payment to "Card XX4321 from A/c XX1234" is a credit card's.

What stays open: "sent from A/c XX1234 to A/c XX5566", with no "your" and no "you", is read as told by the payer's bank.

The result must also satisfy template-format.md sections 3 and 4 for its type (required fields, rail and funding rules), or it is null. The negative rules of 8.5 run first: a failed or not-yet message gives null. The extractor never guesses a value, never fills a field from another message, and uses no clock but `receivedAt` (for year inference, 7.2).

**No event is dated after its message** (`DefaultEventFactory`, for every parser, P92). An alert tells what has happened, so when the date and time read give a moment later than `receivedAt`, `occurredAt` is `receivedAt`. There is no margin: a misread date years ahead would otherwise stay the newest balance for ever, and the end of a day with no time is hours ahead of a message of that day.

A structural parse is `parsedBy = STRUCTURAL` with no template id. A template that later matches the message replaces it (8.1).

**Conformance.** [fixtures/generic/](fixtures/generic/) holds a generated matrix of synthetic messages with invented bank and shop names (`tools/sms-fixture-gen`, fixed seed, checked in): header variants, amounts, tails, verbs, rails, word orders, footers, and the negatives. Each case states the expected header verdict, admission, detector outcome and, where the extractor must answer, the exact fields. The Kotlin tests run every case; `tools/spec-check` checks the files are current, well-formed and free of real-looking data. The Kotlin conformance test gives no directory the header list: the matrix is about header forms and wordings, its headers are invented, and a register of half a million real headers has some of them (`NWB` is one). What the file does is tested apart (`HeaderClassesTest`, `DirectorySenderFilterTest`, `AnySenderPipelineTest`, `AnyBankWiringTest`). Properties every case must hold: every extracted amount and tail is a literal, digit-isolated substring; a `P` message is never stored; a negative never yields an event; the same text under any header variant of one key gives the same result. Where this text and a fixture disagree, that is a bug in this spec.

### 8.7 Which card a message belongs to (P34, P36)

Identity is still (issuer key, kind, last digits), where an account's last digits may be printed at several lengths ("One account, several endings" below), and an instrument's id never changes once made. Three things can now differ between a card and the message about it: the card was added by hand under another issuer key, the sender has no catalog issuer, or a rule-based or model parse guessed credit for debit.

`InstrumentResolver.resolve`, for a message with issuer key K, kind k and digits d. Looking and creating are one transaction, shared with `addCard`, so the two can never make two cards of one identity:

1. **Same:** the instrument of (K, k) that d names by the rule below, hidden or not. For a card that is the one with exactly these 4 digits.
2. **Other card kind, same issuer:** when the parse has no template (`templateId == null`) and k is a card kind, the one card (K, other card kind, d), if there is exactly one. Templates fix the funding source, so they never take this step.
   Between the two, and after them: the card of kind k, then (no template) of the other kind, with these digits that the user moved away from K (`movedFrom`, "The user names another bank" below), or, when K is a `sender:` key, that this sender reports on (`countedSenders`): once the user says which bank such a card is from, its key is that bank's, and the sender's messages, those with no digits too, go on finding it.
   A message that proves nothing (P103, "Founding an account" below) is filed here only when d is no longer than the ending known, and never makes it longer.
3. **Join:** the one instrument of kind k that d names (by the same rule, within each issuer) under another issuer key that this can only be (for a parse with no template, either card kind). When K is local, that is a card under any issuer key: a local key says nothing about the bank. When K is a catalog issuer, only a card whose bank is not known yet (issuer key local or absent): never another listed bank's, whether or not a message has reached it, so its product stays its own. Visible cards come first; when none of them qualifies, a hidden one is joined and stays hidden, so a card the user hid does not come back when its bank writes from another sender. More than one candidate: no join. Joining never changes a catalog issuer to a local one; when K is a catalog issuer the card joined takes K as its issuer key. At least 4 digits must agree: one account in a thousand shares 3. The exception is a listed bank's older, shorter header ("Own reports", rule 1). A message that proves nothing joins only when K is local and d is no longer than the ending known.
4. **Create** (K, k, d) otherwise, if the message proves that it is the user's (P103), with `productId` null and `unlisted` false. For an account, messages whose ending the new account makes ambiguous are then moved (below).
5. **No digits in the message:** the issuer's only card of that kind, as before, except that a `sender:` issuer with one card seen in fewer than two messages is not "the only card" yet: the message queues with `INSTRUMENT_UNKNOWN`.

**Founding an account** (`EndingOwner`, `BankNames` in `core-parsing`, P103). A bank's message may print somebody else's account, or the user's account at another bank. So one test is asked of every reading, whoever made it (a template, the rules, the phone's model, the server's template), and its answer (`EndingProof`) goes to `resolve`. How often an ending was seen is no proof.

- **`OWN`: may found an account.** One of these holds at the ending:
  - it is called the user's: "your A/c X", "credited to your account X";
  - money left it: "debited from", "sent from", "paid via A/c X", "spent on A/c X", "debited A/c X", "debited to A/c X", "charged to A/c X", "TEST USER has received Rs 500 from your A/c X";
  - the sentence is about it: "A/c X is credited", "A/c X debited by", "credited A/c X". Not when the message told before of money the user sent ("…debited; A/c X credited" is the payee, and so is it after "transfer of Rs 500 is successful"), and not after a name ("to TEST USER, A/c X");
  - the message states its balance, in any currency: X is the only ending printed besides the payer's ("Sender A/c Y") and money came to it, or the balance names it ("Avl Bal in A/c X is");
  - money came in and **the sender names its own bank** beside X: "credited to Tidewater Bank A/c X" from Tidewater Bank, for a card too;
  - money came in and the message prints **the payer's UPI address** after X: "credited to A/c X by a/c linked to VPA test@upi". For this and the line before, nothing in the message may tell of a payment the user made ("debited", "sent", "your transfer", "txn of").
- **`UNPROVEN`: files, never founds.** All else: "credited to A/c X", "received in A/c X", "reversed in A/c X", or something called a bank beside X that the phone does not know. It goes on an ending already known there, else to review.
- **`OTHERS`: files on nothing.** Money went out to it ("txn of Rs 500 to A/c X", "debited for credit to A/c X"), it is where a payment out was credited ("txn of Rs 500 successful. A/c X credited"), it is a counterparty's (8.6), or another known bank's name stands beside it.
- **The name beside the ending beats the header,** in both directions: "to Northwind Bank A/c X", "from Northwind Bank A/c X", "A/c X of Northwind Bank", "A/c X (Northwind Bank)". Names are those of `KnownBanks` (the catalog and the bank-sender list). The sender's own names are no other bank's: its name as listed, its initials ("Punjab National Bank" for PNB), and "Tidewater" for "Tidewater Card". "Indian Bank" is another bank for Indian Overseas Bank. After X a name without "bank" counts only when it stands alone: "(Unity)", not "(Unity Motors)".
- **Cards** had the same hole only where a bank that paid a card's bill writes "credited to Card X": that is `UNPROVEN` unless the message says "your", "received", or knows a limit or dues. Money paid to a card is `OTHERS`, and towards or for one `UNPROVEN`. Everything else a bank writes of a card proves it.
- **No word of a pack can prove anything:** the words above are in the app (`FixedWords`, `EndingOwner`); those of a pack's `parse_rules` can only take proof away. Only the names of banks come from a pack.
- **Refused messages.** They wait in review with `INSTRUMENT_UNKNOWN`, and are never filed on "the bank's only account" of step 5. A sender that counts on no card asks nobody: its `UNPROVEN` message waits `PENDING`, at most 45 days (8.5), and its `OTHERS` one is not kept.
- **"Is this your account?"** (P105). Review asks this about an `UNPROVEN` message that waits, once per issuer key and printed ending for all its messages (`ReviewItem.account`, set by the pipeline). The answer is kept in `account_answers` (section 10) under that key and ending:
  - *Yes.* Every `UNPROVEN` reading with exactly that ending, under that issuer key or the sender's own `sender:` key, counts as `OWN`, so steps 1 to 4 run as for a message that proves it: the account is made, or a known shorter ending grows. The waiting messages are read again at once. A rebuild gives the same, because the answer is asked for at each reading.
  - *No.* Nothing is filed and nothing is asked again. The messages keep their open review item, but no screen shows or counts them. If a message proves the account later, the bank's word wins and they are booked.
  - *Taken back.* The answer is deleted. After a "no" the question is back. After a "yes" the messages on that account are read again (`Rebuild.again`); those that prove nothing wait again, and the account goes if nothing else speaks of it. Endings it had kept apart are settled again. A yes that gave a known account more digits, or that may have joined one whose bank was not known, is not offered for undo: that cannot be taken apart, and the sheet says so before the answer is saved.
  - *The sender gets a bank.* When a pack names the issuer of a sender, the answers and questions under its `sender:` key move to that issuer with its accounts ("Merge"); an answer there already stands.
  - *Not asked:* an `OTHERS` message, ever, and a yes does not change it; a card; an ending the message does not print; an account beside something called a bank that the phone does not know; a message of a sender that counts on no card. A debit that prints only the account it paid (P90) is not read by the rules, and which account paid is not asked.
- **The order of messages does not matter.** When an account is founded, its ending grows, or the first message about a card the user added by hand is read, the waiting messages that print it are read again.
- **Limits.** Another bank is not recognised by a transfer code ("NWBKN…") nor by a name no list has, and the name test is not asked for a sender whose own bank is unknown. An account only ever told of as "credited to A/c X", with no "your", no balance, no bank's name and no payer's UPI address, is not found until a message proves it or the user says so (P105): a payee's alert can read the same, word for word.

**One account, several endings** (`MaskedEndings` in `core-domain`, P42). A bank prints one account as `XXXX4082` in one message and `XX774082` in the next. Mask characters and separators are never part of an ending; only its digits are.

- **Rule.** Two endings under one issuer key and of one kind are the same instrument when one is a suffix of the other, unless the shorter is *ambiguous*: the longer endings known there that end in it are not all endings of one another (4082 beside 774082 and 664082).
- **Which one.** An ending goes with the shortest longer ending that all the other longer ones end in; with none longer, it stands for itself. So the known endings alone decide who is who, never the order of the messages.
- **At least 3 digits.** An ending under 3 digits identifies nothing (template-format.md 7.1 converts none). A run of 7 digits or more is still read as its last 4.
- **Accounts only, in effect.** A card is always known by exactly 4 digits, printed longer or not, added by hand or found, so for cards the rule is equality, as before. A credit card, a debit card and an account never become one by it.
- **The longest ending is kept.** A longer ending found later replaces `last4` in place; the id stays.
- **An ambiguous ending is an account of its own.** Its messages count there: nothing is guessed, nothing is left out of a total and nothing is counted twice. When a new account makes an ending ambiguous that an existing one had taken, the events of the messages that print only that ending move to the account of its own, in the same transaction (it takes the counted senders and the hidden state of the one they leave). What a message printed is read again from its raw text (`PrintedEnding`: the message's masked tails, else its digit runs); one that cannot be told stays. Manual entries stay where the user put them.
- **Joining (step 3)** takes no account whose ending would then fit both d and another account of K.
- **Shown** as the last 4 digits (3 when only 3 are known). Accounts of one bank with the same last 4 are shown with their whole ending (`Names.ending`).

**Accounts stored apart before P42** are settled by `InstrumentMerger.settleEndings`, once per process start and before any message is read: it applies the two rules above to every issuer's accounts, moves what is ambiguous and merges what is one ("Merge" below). It is a step over the stored rows, not a re-parse and not a schema migration: `instruments` is user data that no rebuild clears, so re-reading the messages would leave the second row standing. Running it again changes nothing. A rebuild from raw SMS sends every message to the same account, because the same rule decides.

**Known limit.** Two accounts of one bank, one only ever printed short and the other only ever printed longer, whose digits agree, are taken for one (about one pair in a thousand at 3 digits, one in ten thousand at 4). The user cannot split them. The same chance holds for joining (step 3): an unlisted sender's account can be taken for a listed bank's whose digits agree, and what that sender reports then counts nowhere ("Own reports").

**Own reports** (`OwnReports`, P41). Any business can write about the user's card; only its bank knows what moved on it. Per card, every event from a message (spend, refund, payment received, fee, balance, bill, reminder) counts only when its sender is one of:

1. where a listed sender has reported on the card: the listed senders, and nobody else. Listed means named by the active pack's catalog, or by an earlier one used here (`sync_state`, `listed_senders`), of any `kind`; or named by the bank-sender list where the catalog leaves the bank to it (8.5, D104), kept in the same set. A sender in no list counts with them when its key is how one of them begins, has at least 4 characters, and wrote about this card before that one did (`NWBK`, then a listed `NWBKIN` on the same card, P96): many banks wrote from the shorter header before they had the longer one. One that turns up later is somebody else: the short headers in the operators' list that begin like a bank's belong to brokers, lenders and shops. That alone never makes a card listed, opens no sender (8.5) and is worked out per card. It has to count so: the card is under the bank's issuer id, so no `sender:` key says whose report is the bank's, and rule 3 would let a shop that wrote first stand in for it. And nothing changes when a catalog later lists the same headers;
2. where none has: the senders in the card's `countedSenders`; when that is empty, the sender the card was found from (`sender:<KEY>`);
3. else, on a card added by hand, the sender of the earliest message about it.

A sender with no event counts nowhere, unless a card is known by it (rule 2). How many messages a sender sends, and whether they state a balance or a limit, changes nothing. So a total never moves from one sender to another because a message arrived, with one exception: the first message of a listed sender, which decides for good.

**A second sender of the same bank** counts when the user says so: Card detail lists who reports on the card as soon as somebody is left out (ui-design.md, "Card detail"), with "Count" and "Stop counting". That sets `countedSenders` to the senders that count from then on; at least one stays. Each choice starts from what is stored, read in the same transaction that writes it, never from what a screen last showed, so two quick choices are both kept. Where a listed sender reports there is nothing to choose.

Everything else stays stored and on the card, is in no total, balance, bill or list, and has no duplicate mark: leaving a payment out, and saying so on the card's page, is preferred to counting one twice. Manual entries and events of unknown origin always count. It is recomputed from the events every time. Then `UpiDeduplicator` and `CrossSenderDeduplicator` run on what is left. One implementation (`CountedEvents`) serves the stored marks and the screens.

**Wallets** (P95). A wallet is (provider id, `WALLET`, ""), with no ending, so there is one per provider; its id is `wallet:<provider id>`. Providers come from a list of theirs; no unknown sender ever makes a wallet.

- `InstrumentResolver.wallet(providerId, providerName, …)` finds or creates it. None of the steps above applies: nothing is joined, and the list's newest name is kept in `providerName`. A hidden wallet is found and stays hidden.
- It is never one with a card, an account or another wallet, whatever their endings: an empty ending matches nothing (`MaskedEndings`), `SameCard` and `InstrumentMerger` leave it out, and a rekey of one is refused.
- It is no card: no product, bill, limit, benefit, "Which card is this?", "Add a card" or notification.
- **Own reports:** every sender whose message reached a wallet counts. Only headers the list names for the provider may be read as its messages, so whoever calls `wallet` must have checked that (8.5, "Wallets"). For the same reason hiding a wallet refuses no sender (8.5).
- Its balance is shown apart, with its day, and is never added to a bank balance.

**Kind of account** (`AccountKindWords` in `core-parsing`, `AccountKinds` and `DerivedViewsRefresher` in the app, P101). An account whose bank calls it a PPF is labelled so wherever it is shown. Display only: no total, balance, direction, join or sender rule asks for it.

- **Kinds:** PPF, Sukanya Samriddhi, recurring deposit, fixed deposit (`AccountKind`). The words are the pack's `ppf_accounts`, `ssy_accounts`, `rd_accounts` and `fd_accounts` (data-pack.md section 17).
- **Where the words must stand:** right before the account word of a masked ending ("PPF A/c XX1234", "Public Provident Fund (PPF) account no. XX1234") or in brackets right after it ("A/c XX1234 (PPF)"). Nothing else counts: "FD opened from A/c XX1234", "debited from A/c XX1234 for PPF" and "PPF or FD A/c XX1234" say nothing of 1234.
- **Or in a deposit told with no ending** ("Rs 500.00 received in your PPF A/c"): some banks name the kind in one message and the ending in another. It labels an account when all of this holds:
  - The message prints no ending, one kind (right before an account word), no other account or card, one amount, in rupees, and only completed verbs of money in; nothing in it failed, is to come or hangs on a condition (`NegativeRules`).
  - It says that the money went **into** that account: "credited to your PPF A/c", "received in your PPF A/c", "Your PPF A/c has been credited". An account the money came from or was paid for says nothing: "maturity proceeds of your FD A/c credited", "received from your RD A/c", "credited to your savings on closure of your PPF A/c" are about the account that was credited, and that one is no FD, RD or PPF.
  - Its sender is of the account's bank: one that counts on the account, or one the active pack lists for the same issuer. The second is needed because a header that never prints an ending has no event to count by; a listed one would count with its first ("Own reports", rule 1).
  - Within **5 minutes** of its arrival, before or after (`AccountKinds.WINDOW`), the bank reported that amount as money received on this account, by a sender that counts on it.
  - In those 5 minutes the bank reported that amount on no other account or card of the user's, a debit included. So a transfer between two accounts of one bank, both reported, gives no label: which of the two the message is about, nobody can tell.
- **Whose word at an ending:** only the senders that count on the account ("Own reports"). The ending finds the account as any other does ("One account, several endings").
- **Which messages:** every stored one of those senders, also one in review: "PPF A/c XX1234" is a holding's ending (8.5), so the rules read no money from it, and this changes nothing about that. Held and unread messages are left out.
- **Two kinds for one account:** no label, whether both stand at the ending, both come from deposits, or one from each.
- **Known limit:** a deposit message from a header that only the bank-sender list names, and that counts on no card, is deleted like any other unreadable one of it (8.5), so it can label nothing at a later refresh.
- **When:** with every refresh of the derived views, from all messages each time. So a re-read, a merge, a changed ending or a pack with other words leaves no old label. No parser version goes with it: no event changes.
- **Left out on purpose:** NPS (a PRAN is no account of the bank, and its number follows no account word), loans (no savings, and a balance owed is another matter than a label), savings, current and salary accounts (what every account is), and the short "RD" (a road, in branch names).

**Other countries** (`AccountsAbroad` and `DerivedViewsRefresher` in the app, `Instrument.abroad`, P104). A card or account of a bank in another country is kept, listed apart, and in no rupee total. Nothing about its messages is read differently.

- **Who can be one:** a card or account whose issuer key is a live `sender:<KEY>`. A bank of the catalog or the bank-sender list never is, and naming a card's bank ends it at once (`Instrument.away`).
- **What decides is what its money is kept in, never what it paid in.** From the messages behind its own events, by senders that count on it:
  1. *Balances and limits they state.* Any in rupees, marked or not (8.8): not abroad. Else any in another currency: abroad, in the currency of the newest.
  2. *None stated, an account:* abroad when every amount on it is in one other currency. An Indian bank books an account in rupees wherever its card was used. An amount whose message says the rupees too ("Rs 2,100 (USD 25) debited") is one in rupees, here and in 3.
  3. *None stated, a card, or an account 2 does not settle:* abroad when no amount on it is in rupees and its sender states balances in other messages, all in another currency.
- **Mixed cases.** A payment in rupees, or in a third currency, changes nothing on a card whose balances are in dirhams. Dirham and rupee balances on one card: it stays in the normal lists. A card with payments in dollars and no balance anywhere: it stays, because an unknown Indian bank's card looks the same. When nobody can tell, it is counted.
- **Name** (`Abroad.name`): words its messages print that spell the sender, written as they are there ("Harbour Bank" for `HARBOURBANK`). Two endings may be left over: a word for what it sends ("ALERT", "SMS", "INFO" and the like), which is dropped, and the country of its currency, the code's first two letters or its usual short name (UAE, UK, USA, KSA), which is kept apart (`CORALISAE` in AED whose messages say "Coralis" is "Coralis AE"). With any other letters left over, or no such words, it is the key as it is: where the name ends would be a guess.
- **Balance** (`Abroad.balance`): the newest one stated in that currency, with its day; never converted, no payment is worked into it, and it is in no `balance_anchors` row. Not from a message that prints two endings, and a bare "credit limit" is the whole limit, not what is left. A message that only states a balance gives no event (8.8), so it is not seen here.
- **No rupees** (owner, 2027-01-02: "leave all non indian counts in their respective currency"). Every payment on it is shown in the currency its message printed, also in one that is not its own (USD on a card kept in AED), and balances in theirs. `ForeignEstimator` makes no estimate for it, the user is never asked what a payment was in rupees, and a payment in rupees on it is never taken for the posting of another one (8.8). `CountedEvents` first takes the rupees off every payment in another currency on it (`withoutRupees`): an estimate or a typed value from before it was known to be of another country, or what the message said beside. That is worked out on every read and what is stored stays, so naming its bank brings them back.
- **Totals:** money in other currencies cannot be in a rupee total, so it is in none, and there is no choice to add it. `Instrument.leftOut` (hidden, or abroad) decides everywhere: `Ledger.counted`, and which copy of a UPI payment is kept. Own transfers (8.2) are marked by the same evidence as on any other. It has no product, so no benefit, gate or cap sees it, and no bill is worked out for it.
- **When:** with every refresh of the derived views, before payments are estimated and duplicates are marked, from all messages each time.
- **The notice of a new card** (`AnnounceWhenKnown`) waits for that refresh, which follows each arrival and each batch of the import, and is not shown for a card that is abroad by then: it has no benefits to look at.

**Suggesting the bank and the card** (`CardBankSuggester` in `core-parsing`, P76; ui-design.md, "Which card is this?"). For a card whose issuer key is a catalog issuer id, or a `sender:` key the catalog or the bank-sender list now names a bank for: the bank (the catalog's short name, else the list's) and the catalog's products of that issuer and the card's kind. When the messages about the card state one network (`PrintedNetwork`: a network's name that runs straight into the card's own digits, "RuPay Credit Card XX4321"; two different ones, or a shop ("at VISA, card XX4321"), state none), its products on that network fit and come first. Exactly one that fits is the one to pick beforehand, unless the user declined it. No model, and nothing is stored: the network is read again from the messages of cards with no product (`UiSource.cardEvidence`), which also says whether any template read one of them. If none did, credit or debit is only the rules' or the model's reading, and the sheet offers the other kind too.

**The user names another bank** (P76). The bank of a card found in messages is the phone's reading of the sender, from the catalog or the bank-sender list; the user may know better. When they pick another bank for it, or a card of another bank, the user's word stands from then on:

- The card takes the issuer key of the bank they named: always a bank's issuer id, the catalog's or the bank-sender list's. A local key never replaces an issuer id. It takes the card kind they named too; a credit card that becomes a debit card loses its limit, bill day and pay-by day.
- The issuer it had goes into `movedFrom` when a sender of that issuer wrote about the card. A bank picked by mistake, or for a card added by hand, never did and is not remembered: its messages are about other cards. A message under that issuer that prints this card's digits still lands on it, whichever of that bank's headers sent it, so no second card appears. A card that really has that issuer and those digits comes first. The choice is about this card only: other cards of the same sender keep the sender's bank.
- **Own reports are unchanged by it:** the senders that reported the card still do. They are listed senders, so rule 1 counts them under the bank the user named, beside that bank's own listed senders when those write too. Listed senders are otherwise never taken for copies of one another; on a card with a `movedFrom` they are (`CountedEvents`), so a payment both banks tell within 10 minutes is counted once. The price: two equal payments that two senders report within 10 minutes are one there too.
- Neither a catalog nor a newer bank-sender list moves the card back to an issuer in `movedFrom`. When a catalog gives the header to another issuer than the list did, that issuer joins `movedFrom` too: the card stays where the user put it, and its messages stay with it.
- Naming the first bank again moves the card back, and nothing of the detour stays.

**Known limits of own reports.**

- A second sender of an unlisted bank is left out until the user counts it. The card's page says so; no other screen does.
- A shop that is confirmed before the bank, or whose messages alone name the card, is the one that counts until the user counts the bank and stops counting the shop, or a list names the bank.
- A listed bank's other sender that no list names cannot be counted at all.
- What a left-out sender wrote that nothing could read is deleted (8.5); counting the sender later does not bring it back.
- A sender the user counts that is not the bank can add payments twice when its copy differs in amount or comes more than 10 minutes apart.

`addCard` by hand uses the same steps 1 to 4 with the user's bank as K, so a card the phone already found from messages is offered back (`AlreadyAdded`) instead of made twice, and a listed bank's card is never refused because another listed bank's card ends in the same four digits.

**Merge** (`InstrumentMerger`, in `:app`). Two instruments become one when a change makes their identities equal:

| Trigger | What changes |
|---|---|
| A new pack's catalog or bank-sender list (8.5) maps sender `KEY` to issuer Y | every `sender:KEY` instrument takes issuer Y, and so does every other card with a local issuer key (another sender) that messages from listed senders of exactly one issuer, Y, have reached |
| The user picks a product of another bank or card kind than the card's | the card takes the product's issuer and kind; an issuer it had goes into `movedFrom` when its senders wrote about the card |
| The user says it is a different card of a bank ("It's a different Northwind credit card") | the same, with that bank and kind |
| Two accounts of one issuer have endings that are one (P42) | nothing but the ending: the longer one is kept |

If no instrument has the new identity, the issuer key is rewritten in place. If one has, the two merge in one transaction: the survivor is the one with a product, else the older; it keeps its id; every user-typed field, the nickname, the bill and pay-by days, `cardSince`, `unlisted` and `declinedProductIds` are taken from the survivor where set and from the other where not; `last4` is the longer ending; `countedSenders` is what counted on either (a card's `sender:` key included, also when the key is rewritten in place; still empty when both were and the key stays); `movedFrom` is both cards' without the issuer the card now has; the other's events, manual entries, balance anchors and estimates are re-pointed or recomputed; `archived` is true only if both were; the other row is deleted. Nothing the user entered and no message is lost, and a rebuild from raw SMS reaches the same result because the resolver now finds the survivor.

**The user is asked before their answer merges two cards** (D114). A merge cannot be undone, so before an answer to "Which card is this?" is saved, `SameCard` (`core-domain`) says whether another card, hidden or not, has the bank, the kind and the 4 digits this one would get; the sheet then shows both and asks ("Make these one card?", ui-design.md). It finds a card exactly when `InstrumentMerger.rekey` would merge. The answer carries the card the user agreed to (`mergeWith`), and the save checks it inside its own transaction: when the card would become one with any other, or with one that turned up since, nothing is stored (`MergeNotAgreed`) and the sheet asks again. Merges nobody's answer causes (a catalog or a newer sender list names the bank, endings of one account) are not asked about: they only join what is one card. Adding by hand never merges two cards: it finds the one that is there.

A screen that shows a card merged away in the background moves to the card that was kept (`UiSource.movedCards`: ids merged away since the app started, to the id that holds the card now).

**When a catalog arrives**, spend categories follow it too: until then payments get the categories of the bundled merchant rules, and once per catalog version every stored SMS-derived spend and refund whose category that catalog does not define (or that has none) is categorised again by its merchant key. User corrections come first; duplicate marks and manual entries stay.

**Known limit.** Two different cards with the same kind and last four digits, one of them at a bank the catalog does not know, are taken for one card (about one chance in ten thousand per pair). The user cannot split them.

### 8.8 Other currencies (P62, D113)

A card used abroad or on a foreign site is billed in rupees, but its alert often names only the foreign amount. Until the bank says what it is in rupees, the phone estimates it, once, with a public table of daily rates, and the estimate counts like any amount (D113).

**Money is an amount and a currency.** An event's `amount` is what it adds to rupee totals. A figure in another currency is kept beside it in `foreign`, with where the rupee value came from. While there is none `amount` is zero, so nothing that sums rupees can add dollars to them.

**Reading a figure** (`Lexicon.foreignMoney`, `ForeignCurrency`).

- *Mark:* an ISO 4217 code of a fixed list, before or after the number; `$`, `€`, `£`, `¥` before it, and `US$`, `U.S.$`, `S$`, `A$`, `C$`, `HK$`, `NZ$`, `CN¥`; "US dollars", "euros" after it. A symbol or code may also follow the number ("25.00 US$", "25.00 (USD)"). A bare `$` is read as USD and `¥` as JPY, which is what Indian banks mean by them. "Dollars", "dirhams", "Dhs", "riyals", "ringgit", "baht" and "RM" alone say that a sum is not rupees but not which currency for certain: such a figure has no value and is never an amount. Codes that are also words (`TRY`, `MAD`, `PEN`, …) and "RM" count only with two decimals. A number between two marks belongs to the one before it, unless a number stands before that mark too ("25.00 USD 2,104.55 INR"): then it is unclear.
- *Number:* a mark of one kind followed by one or two digits is the decimal mark (`14.50`, `14,50`); groups of three with commas are thousands (`1,234`), and with both marks the last one is the decimal mark (`1,234.56`, `1.234,56`). `1.234` could be either and is not read. KWD, BHD, OMR, JOD and TND print three decimals: `12.340` is read, `12.345` has no hundredths and is not, nor is `1,234`. **A figure that is not read is never guessed at:** the extractor answers null and the message goes on.
- *Cents alone:* "USD .99" is 0.99, only after the mark and a space and with two digits (P96).
- *A bill or a balance in another currency* gives no rupees: a statement is kept without its total and minimum, and a balance is not read.
- The rupee reader reads "Rs .50" in the same way, for claims only (template-format.md 8.4).
- *No mark at all* (`UnmarkedRupees`, D118): below.
- A figure that gives a rate ("1 USD = INR 84.18", "@ 84.18", "rate Rs 84.18") is not an amount.

**A figure with no currency mark is rupees where its place is certain** (`UnmarkedRupees`, D118). The structural extractor, the detector, the body test of learned and bank-list senders, the wallet reader and the guard of the model's claims share the rule. Templates do not: template-format.md 7.1, which the server shares, is unchanged. A marked figure is read exactly as before. The verbs, whom they may be about, and what counts something else are the pack's (data-pack.md section 17, "Amounts with no currency mark"); what may stand around the number is code.

- *The amount:* right after "debited", "credited" or "deducted" with "by", "for" or "with" (not a year after "for"); right after "txn of" or "transaction of"; right after spent, paid, withdrawn, sent, received, deposited, refunded, added or loaded, when the verb begins the sentence or follows "you", "you have", cash, money, payment, amount or refund (not "complaint received 1234", "cheque paid 1234"); or at the start of a sentence (also after "Alert:" or a greeting) right before such a verb and its preposition ("500 debited from"). What follows must go on with the payment (on, from, to, at, for, trf, ref, a stop), so "3 EMIs", "500 points", "7%", "12 Dec", "12-12-26" and "2 in 24 hours" are none. Points, units, a code or a password named earlier in the sentence rule it out. When a marked figure that is no labelled balance stands in the message, that is the amount and no unmarked one is.
- *A balance or a limit:* right after its label, with "is", "now" or "of" between at most, and with nothing after it that counts something ("Bal 5 days", "9.99 GB"). A points, fund or data balance is none.
- *The number:* digits with proper grouping, and at most two decimals. `1.234`, `1,23` and `12.3456` are not read, nor is a whole number of more than 7 digits without commas, which may be a reference or a phone number.
- *Never* in a message that has another currency's code, symbol or name anywhere, beside a number or not; marks that are also words or short ("TRY", "RM", "Tk") only beside a number. Dues, outstanding totals and bills need a mark.
- *A foreign bank.* From a sender that neither the catalog nor the bank-sender list has, unmarked figures are dropped once any stored message of that sender states a balance or limit in another currency. When the first such message comes, the sender's earlier ones that have an unmarked figure are read again at once, so the order of arrival decides nothing. What is left: a foreign bank that opened with marked figures, then prints none, and never states such a balance on this phone, is read as rupees.

**One sum in two currencies.** A rupee figure and a foreign one are the same sum when nothing but punctuation and joining words stands between them ("INR 2,104.55 (USD 25.00)"), or when a word of conversion stands right before the second ("GBP 9.99 at ACME converted to INR 1,065.20"; also equivalent, approx, i.e., billed as, amounting to, equals). Then `amount` is the rupee figure and `foreign.rupees = stated`. Two figures without that are two amounts, and null as before. A merchant name ends before such a word.

**Literal presence.** The digits and the currency mark must both stand in the message, beside each other; with no mark, the digits must stand in one of the places above. For claims of the rules or the model, a currency that is not literally at the amount, or an amount claimed as rupees that has only a foreign mark, makes the extraction fail. So does an amount claimed as rupees with no mark beside it, in a message that has another currency's figure, and an amount with no mark in any other place; a balance or limit there is dropped.

**One place decides** (`StatedMoney.amount`, called by `EventFactory` for every parser). The message says what the amount is, by the mark at it; a template or the model never does. A currency they name only chooses between two figures with the same digits. An amount with no mark is rupees unless the message has a figure in another currency (which places a claim may take it from is settled before, above). When it cannot be told, there is no event. Balances on such an event are kept only when the figure stands in rupees.

**International** is a fact about a spend or refund: its amount is foreign, or its message calls the transaction international, intl or overseas. It names no category and no benefit uses it: the catalog has no such term, and none is invented.

**Where the rupee value comes from**, first match wins:

1. *The same message* states the rupees (`stated`).
2. *A later message of the bank* posts it within 10 days (`posted`), below.
3. *The user* types it (`user`), from the bill for example. Stored on the phone only, in `rupee_amounts`; it can be changed or removed, and then the estimate counts again. An event whose rupees the bank stated cannot be edited.
4. *The phone's estimate* (`estimated`). It is there from the day the message is read. When no posting comes nothing happens: the estimate simply stays.

**The estimate** (`ForeignEstimator`, `RupeeEstimate`):

`rupees = amount × rate × (1 + fee × 1.18)`, to the paisa, half up, exact until then. USD 25.00 at ₹84 with 3.5%: 210,000 paise × 1.0413 = 218,673 paise.

- *Rate:* the reference rate of the payment's date in India (`FxRates`; the part `fx_rates`, [data-pack.md](data-pack.md) section 15). A day without one (a weekend, or today before the table has it) takes the last rate before it, at most 7 days back, never a later one.
- *Fee:* the card's `forex_markup_bp` in the catalog (0 is a fee that is known), **else 350 basis points, 3.5%** (`RupeeEstimate.DEFAULT_MARKUP_BP`, D113): a card with no catalog product, or one whose terms were not read, takes it too, and the estimate says that it was assumed (`markup_assumed`). Nothing on a card or account of another country is estimated at all (8.7, P104).
- *GST:* 18% of the fee itself is added, on a stated fee and on the 3.5% alike, so 3.5% adds 4.13% (`RupeeEstimate.GST_PERCENT`; owner, D113). A refund's estimate is worked out the same way.
- *No rate* for the currency or the days: no estimate. The payment is "not in rupees yet", below, until a rate or the bank's posting arrives.
- *Made once and kept.* Rate, its day, the fee and whether it was assumed are stored by event id in `rupee_estimates`, and the figure is worked out from them on every read. Reading the message again therefore gives the same estimate; a newer table, a corrected rate or a fee learned later does not change it. An estimate whose currency is no longer the event's is not used.
- *When:* `DerivedViewsRefresher`, which runs after every change of events, first estimates the payments that have no rupee value. So one that waited for a rate gets it at the next refresh.
- *Privacy:* the phone holds the whole table and looks the rate up itself. No request ever names a payment, a currency or a day.
- Estimates never go into the stored event: `events` holds what the message said.

**What an estimate does.** It counts as its rupees do in every total, bill cycle, expected bill, balance and limit, spend gate and earn cap, and the UI marks it (ui-design.md "Other currencies"). A gate says how much of its spending is estimated (`GateProgress.estimated_paise`), so that a benefit whose figure moves when the bank posts was announced as one that may. Money compared to find duplicates is the exception: an estimate is never equal to an amount a bank stated.

**The bank's posting** (`ForeignSettlement`, a step of `CountedEvents`, before `OwnTransfers`) replaces an estimate or a typed value, so the payment is counted once, with the bank's rupees. It is on the same card, of the same event type, arrived after the alert and at most 10 days after it (later: below), and either

- (a) states the same foreign figure in rupees and does not name another merchant; or
- (b) is in rupees only, names the same merchant key by the same rail, and at least two of three signs speak for it: its message calls it international; it is of the same India date; its rupees are 94 to 105% of the value the alert has. Rupees outside that range rule it out, whatever else agrees. And the two are each other's only match; or several alerts of one foreign figure and at most as many postings all fit each other, and then it does not matter which is whose.

**A late posting,** more than 10 and at most 25 days after the alert, is taken when more speaks for it, with the same rule about only matches: it names the same merchant key by the same rail and states the same foreign figure, or it passes (b) and its rupees fit. 25 days is less than a month, so a monthly payment never takes the next one's posting. After that the estimate stays for good.

**A foreign currency fee in a message of its own** (`fee_charged`, kind `forex_markup`, in rupees) is taken out of the estimate it belongs to: same card, at most 10 days after the payment, 95% of the card's fee up to 124% of it (18% tax, and 5%), counted from 1% to 3.5% when the card's fee is not known, and the fee and the payment are each other's only match among all payments in other currencies. The estimate then has `fee_apart`, and its rupees are the amount at the rate alone, without the fee and without its GST. GST on the fee in a further message counts as the charge it is. It is worked out on every read; `rupee_estimates` keeps what was estimated.

The range allows for the network's own rate, and for a card that adds no fee where 3.5% and GST were assumed: its posting is 96% of the estimate at equal rates. The posting is kept, with the alert's foreign figure, time and balance reading; the alert is its duplicate; a balance the posting states is read at the posting's own time. A posting of the alert's own date is taken before any other. Anything less certain is not linked.

**A payment with no rupee value at all** ("not in rupees yet") is left with no rate for its currency:

| Figure | Effect |
|---|---|
| Spend totals, the bill cycle, the expected bill | not included; shown beside them in its own currency, summed per currency, refunds taken off |
| Balance, limit left, outstanding | no change is worked out; the figure becomes an estimate until the bank's next reading, which includes it |
| A bill the bank stated | includes it already; nothing is added or taken off |
| Spend gates, earn caps, any benefit | does not count |
| Category, merchant, duplicate marks | as for any payment |

No rupee value is derived from a bill, from two limit readings or from another payment's rate.

**Told twice.** `CrossSenderDeduplicator` compares the foreign amount and currency when the bank has not said the rupees of either copy, so a shop's "USD 25.00" and the bank's are one payment. `UpiDeduplicator` does so too.

**Out of scope as before.** A forex or prepaid card is a holding (8.5): its loads and spends are not tracked. A fee for converting is a `FeeCharged` of kind `forex_markup` in the currency its message states. An EMI in another currency makes no event.

**What leaves the phone.** The scrubber replaces a foreign figure like a rupee one, whatever its mark, and the shared check refuses one that is left ([scrub-check.md](scrub-check.md) 2.3).

**Limits, stated plainly.** A posting is not linked, and the payment then counts twice (the estimate and the rupees), when it arrives after more than 25 days, prints another merchant name, or is in rupees only and either of another date without calling itself international or one of more that fit than there are alerts. A forex fee in a message of its own that could be of two payments is taken off a balance beside the fee in the estimate. A bank that reports the fee by itself but not its GST leaves that GST out of the figures, and one that reports only the GST has it counted beside the estimate's. The card network's rate differs a little from the reference rate. The 3.5% is assumed for a payment from a bank account too. A bare `$` from a bank that means another dollar is read as USD.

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
| `instruments` | `Instrument` | User data. Never rebuilt, except `account_kind` and `abroad`, which are derived (8.7, "Kind of account", "Other countries"). |
| `raw_sms` | `RawSms` | Source of truth. Never rebuilt. |
| `manual_entries` | `ManualEntry` | User data. Never rebuilt. |
| `events` | Every `Event`, SMS-derived and manual | Derived. Rebuild: delete rows with `source = 'sms'`, re-parse `raw_sms`, re-insert manual entries. |
| `templates`, `template_senders` | `SmsTemplate` records as synced | Synced. Upserted by id. |
| `template_state` | `TemplateLocalState` | Phone-only. Kept across template upserts. |
| `review_queue` | `ReviewItem` | Derived from parsing; resolution is user data. |
| `balance_anchors` | `BalanceAnchor` | Cache; recomputable from `events`. |
| `billing_cycle_estimates` | `BillingCycleEstimate` | Cache; recomputable from `events`. |
| `packs`, `pack_parts` | Signed manifests as downloaded, and the parts they name, by SHA-256 ([data-pack.md](data-pack.md) section 8) | The active pack and the one before it; none while the bundled pack is active. |
| `sync_state` | The active pack's version (`pack_version`), the part hashes whose follow-up work is done (`pack_applied`), last sync time; the rules everything was last read by (`read_by`, 8.1), senders a direct template is kept for (`template_asked_by:<id>`), every sender a catalog installed here or the bank-sender list has named (`listed_senders`, 8.7); for a moment, the storage check's row (8.1) | Phone state. |
| `category_overrides` | The user's spend-category corrections (core-merchant `CategoryOverride`), by merchant key | User data. Never rebuilt. |
| `rupee_amounts` | What the user typed as the rupee value of a payment in another currency (8.8), by event id | User data. Never rebuilt, never sent. |
| `rupee_estimates` | What the phone estimated a payment in another currency with (8.8): currency, rate, its day and the fee, by event id | Kept when events are rebuilt, so a message read again gives the same estimate. Never sent. |
| `account_answers` | The answers to "Is this your account?" (8.7, P105), by issuer key and printed ending | User data. Never rebuilt, never sent. |
| `said_spends` | Payments the user said were spends, not money moved to their own card, account or wallet (8.2, P98), by event id | User data. Never rebuilt, never sent. |
| `learned_senders` | Senders two admitted messages confirmed (8.5): key, first and last seen, message count | Phone state. Never rebuilt, never sent. |

The schema is database version 10 (`instruments.account_kind`, P101; `abroad`, P104; `account_answers` and `review_queue.account_*`, P105), made as a whole. `events.amount` holds rupees with `currency` `INR`; an event with no rupee value yet holds its own amount in hundredths with its own code, so a sum over `amount` must filter on `currency`. Both are null for an event that moves no money.

**Another version starts clean (P102).** There are no migrations. Any change to a table raises `AppDatabase.VERSION`. When the file on the phone has another version, older or newer, `DatabaseFactory` deletes it before opening and empties `sms_backfill` (10a) just before that; of an import that was ever started only that fact stays, so `sms.backfill` is queued at that same app start and reads the whole inbox (8.1, P93). A file whose first page the phone's key does not decrypt is treated the same; any other failure to open deletes nothing and is tried again. The bundled pack is active until the next daily sync. Kept: `onboarding_done`, `theme_mode`, the database key, scheduled jobs and the SMS permission. Lost for good: what only the user said (which card an ending is, cards added by hand, hidden cards, manual entries, categories, rupee amounts, "This was a spend", answers in Review) and messages no longer in the inbox. Learned senders and templates written for this phone are found again or fetched again.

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
    @ColumnInfo(name = "card_name") val cardName: String? = null,
    /** Network @SerialName string, or null. */
    val network: String? = null,
    @ColumnInfo(defaultValue = "0") val unlisted: Boolean = false,
    @ColumnInfo(name = "credit_limit") val creditLimit: Long? = null,
    @ColumnInfo(name = "due_day_override") val dueDayOverride: Int? = null,
    /** JSON array of catalog product ids (CoreJson). */
    @ColumnInfo(name = "declined_product_ids", defaultValue = "[]") val declinedProductIds: String = "[]",
    /** JSON array of sender keys (CoreJson). */
    @ColumnInfo(name = "counted_senders", defaultValue = "[]") val countedSenders: String = "[]",
    @ColumnInfo(name = "moved_from", defaultValue = "[]") val movedFrom: String = "[]",
    /** Set exactly on a wallet (P95). */
    @ColumnInfo(name = "provider_name") val providerName: String? = null,
    /** AccountKind @SerialName string, or null. Derived from the messages (P101). */
    @ColumnInfo(name = "account_kind") val accountKind: String? = null,
    /** JSON (CoreJson) of Abroad, or null. Derived from the messages (P104). */
    val abroad: String? = null,
)

/** PHONE STATE. A sender the admission gate let in (8.5). Holds no message text. Survives a rebuild. */
@Entity(tableName = "learned_senders")
data class LearnedSenderEntity(
    /** Normalised sender id (template-format.md 5.1). */
    @PrimaryKey val key: String,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long,
    @ColumnInfo(name = "message_count") val messageCount: Int,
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
    /** Hundredths of [currency]: paise for INR. */
    val amount: Long?,
    /** ISO 4217 code of [amount], null with it; not INR only while no rupee value is known (8.8). */
    val currency: String?,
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
    /** ReviewItem.account, both or neither. */
    @ColumnInfo(name = "account_issuer_id") val accountIssuerId: String?,
    @ColumnInfo(name = "account_ending") val accountEnding: String?,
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

/** The active data pack and the one before it (data-pack.md section 8); none while the bundled pack is active. */
@Entity(tableName = "packs")
data class PackEntity(
    @PrimaryKey val version: Long,
    /** The signed file as downloaded: checked again whenever the pack is loaded. */
    val signed: ByteArray,
    @ColumnInfo(name = "installed_at") val installedAt: Long,
) {
    override fun equals(other: Any?): Boolean = other is PackEntity && other.version == version
    override fun hashCode(): Int = version.hashCode()
}

/** The parts the stored packs name, by hash. Up to 8 MiB each, so they are read in pieces ([PackDao.partPiece]). */
@Entity(tableName = "pack_parts")
data class PackPartEntity(@PrimaryKey val sha256: String, val content: ByteArray) {
    override fun equals(other: Any?): Boolean = other is PackPartEntity && other.sha256 == sha256
    override fun hashCode(): Int = sha256.hashCode()
}

/** Small key/value state: "pack_version", "pack_applied", "last_daily_sync_at", "storage_check" (8.1). */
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

/**
 * What the phone estimated a payment in another currency with (8.8, D113), by event id. Kept when events are rebuilt, so
 * that a message read again gives the same estimate: a newer table of rates would not.
 */
@Entity(tableName = "rupee_estimates")
data class RupeeEstimateEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    /** ISO 4217 code the rate is of. An estimate for another currency than the event's does not count. */
    val currency: String,
    /** Millionths of a rupee for one unit. */
    @ColumnInfo(name = "rate_micros") val rateMicros: Long,
    /** ISO date the rate is of. */
    @ColumnInfo(name = "rate_on") val rateOn: String,
    /** The fee that was added, in basis points. */
    @ColumnInfo(name = "markup_bp") val markupBp: Int,
    /** The catalog stated no fee for the card, so the default was taken. */
    @ColumnInfo(name = "markup_assumed") val markupAssumed: Boolean,
)

/** USER DATA. The rupee value the user typed for a payment in another currency (8.8). Survives a rebuild: event ids follow from the message. */
@Entity(tableName = "rupee_amounts")
data class RupeeAmountEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    /** Paise, above zero. */
    val amount: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * USER DATA. A payment that looked like money moved to the user's own card, account or wallet, and that the user said was a
 * spend (8.2, P98). Survives a rebuild: event ids follow from the message.
 */
@Entity(tableName = "said_spends")
data class SaidSpendEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** USER DATA. The answer to "Is this your account?" (8.7, P105): [mine] makes a message that proves nothing count as proof. */
@Entity(tableName = "account_answers", primaryKeys = ["issuer_id", "ending"])
data class AccountAnswerEntity(
    @ColumnInfo(name = "issuer_id") val issuerId: String,
    val ending: String,
    val mine: Boolean,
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
wait for another try (row id, counted attempts, time of the last counted one; at most 1,000), the sender keys the directory
knew when the current read began (`directory_keys`: catalog and template keys are public, learned keys stay on the phone like this file), whether the inbox is being read again (`rereading`) and when that was last started (`reread_at`), the rules that read began under (`rules`, 8.1), running counts, how many inbox rows are read out of how many, and how many worker runs only waited or were stopped. Nothing from any message. It is emptied whenever the database starts clean (section 10).

## 11. Deviations and open points

- **Template types not redefined.** `SmsTemplate` mirrors template.schema.json; `ParsedFields` uses the field names and conversions of template-format.md section 7; `TemplateLocalState` uses its section 10 (183-day retirement, `first_seen_at`). If template-format.md changes, these follow.
- **Q1** (where the six-month clock lives) is still open in decisions.md. This model follows the working assumption and template-format.md: on the phone, in `template_state`.
- **Lounge voucher benefit type** is inferred from the SMS text (section 8, `EventFactory`), because templates capture no benefit type.
- **Any bank, any card (P34 to P36, P39, P41)** is specified here and in ui-design.md, is built (app 0.1.2), and awaits the owner's confirmation (decisions.md). Sections 3, 8.1 step 1 and 5, 8.3 item 8 and 8.5 to 8.7 describe what the code does.
- **Other currencies (8.8):** the estimate in rupees is the owner's decision (D113); how a foreign figure is read and linked (P62) and how the estimate is made (P78) are an agent's choices, built, and await the owner's confirmation.
- **Not covered by it** (decisions.md Q24): a spend whose message names no card, account or listed wallet at all, prepaid cards as their own kind, and messages not in English. Such messages go to the model, the backend or the review queue as before.
