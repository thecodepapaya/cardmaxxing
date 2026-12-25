package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus

/** A bank the user can pick, with the cards the catalog has for it: none for a bank known by name only. [fullName] is also searched. */
data class KnownBank(val issuerId: String, val name: String, val fullName: String, val cards: List<Product>)

/**
 * Every bank the app knows, for "Which bank is it from?" and "Show all banks" (ui-design.md, D114): the catalog's
 * issuers and the banks of the bank-sender list (D104).
 */
object KnownBanks {
    /**
     * Each bank once, A to Z. The catalog's name wins; a bank of [banks] with a catalog issuer's id, or its name, is that
     * issuer. A bank's cards: credit before debit, then active before discontinued, then by name.
     */
    fun of(catalog: CatalogSnapshot, banks: BankSenderList): List<KnownBank> {
        val cards = catalog.products
            .sortedWith(compareBy({ it.kind != ProductKind.CREDIT }, { it.status != ProductStatus.ACTIVE }, { it.name }, { it.id }))
            .groupBy { it.issuerId }
        val listed = catalog.issuers.map { KnownBank(it.id, it.shortName, it.name, cards[it.id].orEmpty()) }
        val ids = listed.mapTo(HashSet()) { it.issuerId }
        val names = listed.flatMapTo(HashSet()) { listOf(it.name.lowercase(), it.fullName.lowercase()) }
        val others = banks.names.filter { (id, name) -> id !in ids && name.lowercase() !in names }.map { (id, name) -> KnownBank(id, name, name, emptyList()) }
        return (listed + others).sortedWith(compareBy({ it.name.lowercase() }, { it.issuerId }))
    }

    /** True for the issuer id of a bank [of] lists, or could: one the catalog or [banks] names. */
    fun knows(issuerId: String, catalog: CatalogSnapshot, banks: BankSenderList): Boolean =
        catalog.issuers.any { it.id == issuerId } || issuerId in banks.names
}
