package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind

/** The bank a card is from, as far as its sender says, and which of that bank's cards it can be. */
data class CardSuggestion(
    val issuerId: String,
    val bankName: String,
    /** The bank is the sender's, not one the user named for this card. */
    val fromSender: Boolean,
    /** The bank's cards of this card's kind, on the network its messages state when they state one. */
    val fits: List<Product>,
    /** The bank's other cards of this kind: on another network than the messages state. */
    val others: List<Product>,
    /** The one card that fits, to pick beforehand. The user still confirms it. */
    val only: Product?,
)

/**
 * "Which card is this?": the bank to suggest for a card and that bank's cards, best first (phone-data-model.md 8.7,
 * ui-design.md "Which card is this?", P76). Pure rules over the installed list and the bank-sender list; no model.
 */
object CardBankSuggester {
    /**
     * Null when the bank is not known: a card of an unknown sender, or one whose bank the user typed. [network] is what
     * the card's messages state ([PrintedNetwork]). [banks] is asked only when the catalog does not name the bank.
     */
    fun of(card: Instrument, catalog: CatalogSnapshot?, banks: () -> BankSenderList, network: Network? = null): CardSuggestion? {
        if (!card.isCard) return null
        val issuerId = issuerOf(card.issuerId ?: return null, catalog, banks) ?: return null
        val name = catalog?.issuers?.firstOrNull { it.id == issuerId }?.shortName ?: banks().names[issuerId] ?: return null
        val kind = if (card.kind == InstrumentKind.CREDIT_CARD) ProductKind.CREDIT else ProductKind.DEBIT
        val (fits, others) = catalog?.products.orEmpty().filter { it.issuerId == issuerId && it.kind == kind }
            .sortedWith(compareBy({ it.status != ProductStatus.ACTIVE }, { it.name }, { it.id }))
            .partition { network == null || it.network == network }
        return CardSuggestion(
            issuerId = issuerId,
            bankName = name,
            // Found from a sender that is not this bank's: then the bank is the user's word, not the messages'.
            fromSender = card.discoveredFrom != null && card.movedFrom.isEmpty() &&
                card.countedSenders.all { issuerOf(IssuerKeys.forSender(it), catalog, banks) == issuerId },
            fits = fits,
            others = others,
            only = fits.singleOrNull()?.takeIf { it.id !in card.declinedProductIds },
        )
    }

    private fun issuerOf(key: String, catalog: CatalogSnapshot?, banks: () -> BankSenderList): String? {
        if (!IssuerKeys.isLocal(key)) return key
        val sender = IssuerKeys.senderOf(key) ?: return null
        val listed = catalog?.senders.orEmpty()
        // A key the catalog lists is the catalog's to name, also when it is only its offers.
        listed.firstOrNull { it.key == sender }?.let { return if (it.kind == SenderKind.PROMOTIONAL) null else it.issuerId }
        return banks().under(listed)[sender]
    }
}
