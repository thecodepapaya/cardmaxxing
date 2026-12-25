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

/** Issuer keys (P34, P36): a catalog issuer id, or a local key for a bank the catalog does not know. */
object IssuerKeys {
    /** Issuer of a card found in messages from a sender that has no catalog issuer. */
    fun forSender(senderKey: String): String = "sender:$senderKey"

    /**
     * Issuer for a bank name the user typed: lower case, every run of characters other than a-z and 0-9 becomes "-",
     * trimmed of "-", cut to 40; "bank" when nothing is left. The same name always gives the same key.
     */
    fun forTypedBank(name: String): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-')
        return "user:" + slug.ifEmpty { "bank" }
    }

    /** True for "sender:..." and "user:..." keys. A catalog id never contains ':'. */
    fun isLocal(issuerId: String?): Boolean = issuerId != null && ':' in issuerId

    /** The sender key of a "sender:<KEY>" issuer, else null. */
    fun senderOf(issuerId: String?): String? = issuerId?.takeIf { it.startsWith("sender:") }?.removePrefix("sender:")
}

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
 * The properties after [archived] (P36) have defaults and are left out of the JSON when default, so JSON written
 * before them, and every fixture, decodes and re-encodes unchanged.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Instrument(
    val id: InstrumentId,
    val kind: InstrumentKind,
    /** Issuer key: a catalog issuer id or a local key ([IssuerKeys]). Null only in rows written before local keys existed. */
    @SerialName("issuer_id") val issuerId: String?,
    /** Cards: the 4 digits of card_last4. Bank accounts: the longest ending seen, 3 to 6 digits of account_suffix (8.7, "One account, several endings"). */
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
    /** Bank name the user typed, 1 to 60 code points, trimmed. Shown when the catalog has no issuer for [issuerId]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("bank_name") val bankName: String? = null,
    /** Name printed on the card, as the user typed it, 1 to 60 code points, trimmed. Cards only. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("card_name") val cardName: String? = null,
    /** Network the user chose. Display only; a mapped product's network wins. Cards only. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val network: Network? = null,
    /** The user said "my card isn't listed". Ends the "Which card is this?" prompts. False whenever productId is set. */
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
) {
    init {
        require(last4.all { it in '0'..'9' }) { "last4 must be ASCII digits" }
        require(if (kind == InstrumentKind.BANK_ACCOUNT) last4.length in 3..6 else last4.length == 4) { "bad last4 length" }
        require(statementDayOverride == null || statementDayOverride in 1..31)
        require(kind != InstrumentKind.BANK_ACCOUNT || productId == null) { "bank accounts map to no product" }
        require(dueDayOverride == null || dueDayOverride in 1..31)
        require(creditLimit == null || (kind == InstrumentKind.CREDIT_CARD && creditLimit.value > 0)) { "credit limit is for credit cards" }
        require(!unlisted || (productId == null && kind != InstrumentKind.BANK_ACCOUNT)) { "unlisted is for cards with no product" }
        require(kind != InstrumentKind.BANK_ACCOUNT || (cardName == null && network == null)) { "card details are for cards" }
    }

    /** No product and no answer yet: the one predicate behind every "Which card is this?" prompt. */
    val needsAnswer: Boolean get() = isCard && productId == null && !unlisted && !archived

    val isCard: Boolean get() = kind != InstrumentKind.BANK_ACCOUNT

    /** Messages filed under [issuerId] can be about this one: it is its issuer, or was until the user named another bank. */
    fun answersTo(issuerId: String): Boolean = this.issuerId == issuerId || issuerId in movedFrom
}
