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
