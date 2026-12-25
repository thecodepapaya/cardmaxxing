package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KnownBanks
import dev.thecodepapaya.cardmaxxing.sms.StoreInstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind

// The rules of adding and identifying a card that need no storage (P36), shared by RepositoryUiSource and the
// in-memory source the previews and ViewModel tests use. Nothing here names a bank or a card: every answer comes
// from the installed list of cards, when there is one, the banks the app ships, and what the user said.

/** Longest card name the user can type, in code points (Instrument KDoc). */
const val MAX_TYPED_NAME = 60

internal val CARD_KINDS = setOf(InstrumentKind.CREDIT_CARD, InstrumentKind.DEBIT_CARD)

/** The instrument kind a product of the list is. */
fun Product.instrumentKind(): InstrumentKind =
    if (kind == ProductKind.CREDIT) InstrumentKind.CREDIT_CARD else InstrumentKind.DEBIT_CARD

/**
 * A name the user typed, trimmed; null when nothing is left. Throws [IllegalArgumentException] past
 * [MAX_TYPED_NAME] code points.
 */
internal fun typedName(raw: String?): String? {
    val name = raw?.trim().orEmpty()
    if (name.isEmpty()) return null
    require(name.codePointCount(0, name.length) <= MAX_TYPED_NAME) { "a name is at most $MAX_TYPED_NAME characters" }
    return name
}

/**
 * "Now listed" (ui-design.md): for each unlisted card that is not hidden, the products of its bank and kind that the
 * user has not said no to. The card found most recently comes first.
 */
fun nowListedOffers(instruments: List<Instrument>, catalog: CatalogSnapshot): List<NowListedOffer> {
    if (catalog.products.isEmpty()) return emptyList()
    val issuers = catalog.issuers.associateBy { it.id }
    return instruments
        .filter { it.isCard && it.unlisted && it.productId == null && !it.archived }
        .sortedWith(compareByDescending<Instrument> { it.discoveredAt }.thenBy { it.id.value })
        .mapNotNull { card ->
            val bank = issuers[card.issuerId] ?: return@mapNotNull null
            val offered = catalog.products.filter { it.issuerId == bank.id && it.instrumentKind() == card.kind && it.id !in card.declinedProductIds }
            if (offered.isEmpty()) null else NowListedOffer(card, bank, offered)
        }
}

/**
 * The products the user said no to by calling a card another [kind] card of bank [issuerId]: all that the list has of
 * them now. "Now listed" asks again only when the list gains one more.
 */
internal fun passedOver(catalog: CatalogSnapshot, issuerId: String, kind: InstrumentKind): List<String> =
    catalog.products.filter { it.issuerId == issuerId && it.instrumentKind() == kind }.map { it.id }

/** How [findExistingCard] found a card (the steps of phone-data-model.md 8.7). */
internal enum class CardMatch { EXACT, OTHER_KIND, JOINED }

internal data class ExistingCard(val card: Instrument, val how: CardMatch)

/**
 * The card the phone already has that a card added by hand under issuer key [issuerKey], with [kind] and [last4],
 * could be, in the resolver's order (8.7): the same identity; the same bank's
 * card of the other card kind; else the card it joins (step 3, [StoreInstrumentResolver.joined]), which for a listed
 * bank is never another listed bank's card: two banks may use the same last four digits. Null when a new card is to be made.
 */
internal fun findExistingCard(instruments: List<Instrument>, issuerKey: String, kind: InstrumentKind, last4: String): ExistingCard? {
    val sameDigits = instruments.filter { it.kind in CARD_KINDS && it.last4 == last4 }
    sameDigits.firstOrNull { it.issuerId == issuerKey && it.kind == kind }?.let { return ExistingCard(it, CardMatch.EXACT) }
    sameDigits.singleOrNull { it.issuerId == issuerKey && it.kind != kind }?.let { return ExistingCard(it, CardMatch.OTHER_KIND) }
    return StoreInstrumentResolver.joined(sameDigits, issuerKey)?.let { ExistingCard(it, CardMatch.JOINED) }
}

/** What an [AddCardSpec] comes to once checked against the installed list. */
internal data class CheckedCard(
    val issuerKey: String,
    val kind: InstrumentKind,
    val last4: String,
    val productId: String?,
    val cardName: String?,
    val unlisted: AddCardSpec.Unlisted?,
    /** [passedOver] for a card of a kind the list does not have: of the kind the card is, which may not be [kind] when the phone had it. */
    val declined: (InstrumentKind) -> List<String> = { emptyList() },
)

/** Checks [spec] ([UiSource.addCard] lists what throws) and works out the issuer key, kind and typed name. */
internal fun checkCard(spec: AddCardSpec, catalog: CatalogSnapshot, banks: () -> BankSenderList): CheckedCard {
    requireLast4(spec.last4)
    return when (spec) {
        is AddCardSpec.Listed -> {
            val product = requireNotNull(catalog.products.firstOrNull { it.id == spec.productId }) { "unknown product" }
            CheckedCard(product.issuerId, product.instrumentKind(), spec.last4, product.id, null, null)
        }
        is AddCardSpec.Unlisted -> {
            require(spec.kind in CARD_KINDS) { "only cards are added by hand" }
            require(spec.statementDay == null || spec.statementDay in 1..31) { "the bill date is a day from 1 to 31" }
            requireCreditLimit(spec.creditLimit, spec.kind)
            requireKnownBank(spec.issuerId, catalog, banks)
            CheckedCard(spec.issuerId, spec.kind, spec.last4, null, typedName(spec.cardName), spec) { passedOver(catalog, spec.issuerId, it) }
        }
    }
}

internal fun requireKnownBank(issuerId: String, catalog: CatalogSnapshot, banks: () -> BankSenderList) =
    require(KnownBanks.knows(issuerId, catalog, banks())) { "unknown bank" }

internal fun requireCreditLimit(limit: Paise?, kind: InstrumentKind) =
    require(limit == null || (kind == InstrumentKind.CREDIT_CARD && limit.value > 0)) { "a credit limit is more than zero and for credit cards" }

/** This new card, which carries the id, identity and time, with what the user said in [checked]. */
internal fun Instrument.describedBy(checked: CheckedCard): Instrument = copy(
    productId = checked.productId,
    cardName = checked.cardName,
    network = checked.unlisted?.network,
    unlisted = checked.productId == null,
    statementDayOverride = checked.unlisted?.statementDay,
    creditLimit = checked.unlisted?.creditLimit,
    declinedProductIds = checked.declined(checked.kind),
)

/**
 * [card], which the phone already had, after taking what the user just said in [checked] that it had no value for.
 * A hidden card is shown again. A product is taken only by a card of that product's bank and kind that has none; a
 * card with a product takes nothing else.
 */
internal fun Instrument.filledFrom(checked: CheckedCard): Instrument {
    val shown = copy(archived = false)
    if (productId != null) return shown
    if (checked.productId != null) {
        return if (issuerId == checked.issuerKey && kind == checked.kind) shown.copy(productId = checked.productId, unlisted = false) else shown
    }
    val said = checked.unlisted
    return shown.copy(
        unlisted = true,
        cardName = cardName ?: checked.cardName,
        network = network ?: said?.network,
        statementDayOverride = statementDayOverride ?: said?.statementDay,
        creditLimit = creditLimit ?: said?.creditLimit?.takeIf { kind == InstrumentKind.CREDIT_CARD },
        declinedProductIds = (declinedProductIds + checked.declined(kind)).distinct(),
    )
}

/** True when adding by hand turned [before], a card the phone had, into [after] in a way the user sees as "added". */
internal fun countsAsAdded(before: Instrument, after: Instrument): Boolean =
    before.archived || (before.productId == null && after.productId != null)
