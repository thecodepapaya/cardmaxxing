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
    /** The user wants the spending of this card or account from another country in the rupee totals. Says nothing on any other. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("counts_in_spend") val countsInSpend: Boolean = false,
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

    /** In no rupee total: hidden by the user, or of another country and not counted in by them. */
    val leftOut: Boolean get() = archived || (isAbroad && !countsInSpend)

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
