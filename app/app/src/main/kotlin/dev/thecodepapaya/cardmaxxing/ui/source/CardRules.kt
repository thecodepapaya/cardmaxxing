package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.sms.StoreInstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind

// The rules of adding and identifying a card that need no storage (P36), shared by RepositoryUiSource and the
// in-memory source the previews and ViewModel tests use. Nothing here names a bank or a card: every answer comes
// from the installed list of cards, when there is one, and from what the user typed.

/** Longest bank or card name the user can type, in code points (Instrument KDoc). */
const val MAX_TYPED_NAME = 60

/** A card name shorter than this is not searched for in the list's names: it would be found in most of them. */
internal const val MIN_NAME_MATCH = 3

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

/** [typedName] for a bank name, which is required. */
internal fun typedBankName(bank: BankRef.Typed): String = requireNotNull(typedName(bank.name)) { "the bank name is required" }

/**
 * True when the user's [typed] bank name is one of [names], spelled their way: case, punctuation and the words "bank",
 * "ltd", "limited" and "the" make no difference.
 */
internal fun namesBank(typed: String, names: Collection<String>): Boolean {
    val said = bankWords(typed)
    return names.any { it.equals(typed.trim(), ignoreCase = true) || (said.isNotEmpty() && bankWords(it) == said) }
}

private fun bankWords(name: String): List<String> =
    name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filterNot { it.isEmpty() || it in setOf("bank", "ltd", "limited", "the") }

/** Every issuer of the list, A to Z by short name, with how many cards the list has for it. */
fun bankChoices(catalog: CatalogSnapshot?): List<BankChoice> {
    if (catalog == null) return emptyList()
    val cards = catalog.products.groupingBy { it.issuerId }.eachCount()
    return catalog.issuers
        .map { BankChoice(it.id, it.shortName, it.name, cards[it.id] ?: 0) }
        .sortedWith(compareBy<BankChoice>({ it.name.lowercase() }, { it.issuerId }))
}

/**
 * "Now listed" (ui-design.md): for each unlisted card that is not hidden, the products of the list that could be it
 * and that the user has not declined. Of its bank and kind first (the card's issuer when the list has it, and any
 * listed bank whose name or short name is the bank name the user typed), then those of its kind whose name, short
 * name or other names contain the card name the user typed. The card found most recently comes first.
 */
fun nowListedOffers(instruments: List<Instrument>, catalog: CatalogSnapshot?): List<NowListedOffer> {
    if (catalog == null || catalog.products.isEmpty()) return emptyList()
    val issuers = catalog.issuers.associateBy { it.id }
    return instruments
        .filter { it.isCard && it.unlisted && it.productId == null && !it.archived }
        .sortedWith(compareByDescending<Instrument> { it.discoveredAt }.thenBy { it.id.value })
        .mapNotNull { card ->
            val ofKind = catalog.products.filter { it.instrumentKind() == card.kind }
            val typedBank = card.bankName?.let(IssuerKeys::forTypedBank)
            val banks = issuers.values.filterTo(HashSet()) { issuer ->
                issuer.id == card.issuerId ||
                    (typedBank != null && (IssuerKeys.forTypedBank(issuer.name) == typedBank || IssuerKeys.forTypedBank(issuer.shortName) == typedBank))
            }.mapTo(HashSet()) { it.id }
            val typedCard = card.cardName?.takeIf { it.length >= MIN_NAME_MATCH }
            val byBank = ofKind.filter { it.issuerId in banks }
            val byName = if (typedCard == null) emptyList() else ofKind.filter { p ->
                (listOf(p.name, p.shortName) + p.aliases).any { it.contains(typedCard, ignoreCase = true) }
            }
            val offered = (byBank + byName).distinctBy { it.id }.filterNot { it.id in card.declinedProductIds }
            if (offered.isEmpty()) return@mapNotNull null
            val bank = offered.map { it.issuerId }.distinct().singleOrNull()?.let(issuers::get)
            NowListedOffer(card, bank, offered)
        }
}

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
    val bankName: String?,
    val cardName: String?,
    val unlisted: AddCardSpec.Unlisted?,
)

/** Checks [spec] ([UiSource.addCard] lists what throws) and works out the issuer key, kind and typed names. */
internal fun checkCard(spec: AddCardSpec, catalog: CatalogSnapshot?): CheckedCard {
    requireLast4(spec.last4)
    return when (spec) {
        is AddCardSpec.Listed -> {
            val product = requireNotNull(catalog?.products?.firstOrNull { it.id == spec.productId }) { "unknown product" }
            CheckedCard(product.issuerId, product.instrumentKind(), spec.last4, product.id, null, null, null)
        }
        is AddCardSpec.Unlisted -> {
            require(spec.kind in CARD_KINDS) { "only cards are added by hand" }
            require(spec.statementDay == null || spec.statementDay in 1..31) { "the bill date is a day from 1 to 31" }
            requireCreditLimit(spec.creditLimit, spec.kind)
            val bankName = (spec.bank as? BankRef.Typed)?.let(::typedBankName)
            val issuerKey = when (val bank = spec.bank) {
                is BankRef.Listed -> requireListedBank(bank, catalog)
                is BankRef.Typed -> IssuerKeys.forTypedBank(bankName!!)
            }
            CheckedCard(issuerKey, spec.kind, spec.last4, null, bankName, typedName(spec.cardName), spec)
        }
    }
}

internal fun requireListedBank(bank: BankRef.Listed, catalog: CatalogSnapshot?): String {
    require(catalog?.issuers?.any { it.id == bank.issuerId } == true) { "unknown bank" }
    return bank.issuerId
}

internal fun requireCreditLimit(limit: Paise?, kind: InstrumentKind) =
    require(limit == null || (kind == InstrumentKind.CREDIT_CARD && limit.value > 0)) { "a credit limit is more than zero and for credit cards" }

/** This new card, which carries the id, identity and time, with what the user said in [checked]. */
internal fun Instrument.describedBy(checked: CheckedCard): Instrument = copy(
    productId = checked.productId,
    bankName = checked.bankName,
    cardName = checked.cardName,
    network = checked.unlisted?.network,
    unlisted = checked.productId == null,
    statementDayOverride = checked.unlisted?.statementDay,
    creditLimit = checked.unlisted?.creditLimit,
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
        bankName = bankName ?: checked.bankName,
        cardName = cardName ?: checked.cardName,
        network = network ?: said?.network,
        statementDayOverride = statementDayOverride ?: said?.statementDay,
        creditLimit = creditLimit ?: said?.creditLimit?.takeIf { kind == InstrumentKind.CREDIT_CARD },
    )
}

/** True when adding by hand turned [before], a card the phone had, into [after] in a way the user sees as "added". */
internal fun countsAsAdded(before: Instrument, after: Instrument): Boolean =
    before.archived || (before.productId == null && after.productId != null)
