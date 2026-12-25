package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson

/**
 * Reads the pack's `catalog` part (catalog-schema.md): a strict decode, then [CatalogSchemaCheck] (what the decode does not
 * enforce) and [CatalogCrossCheck] (section 3). Throws [IllegalArgumentException] at the first problem.
 */
fun readCatalog(bytes: ByteArray): CatalogSnapshot {
    val tree = StrictJson.parse(bytes)
    CatalogSchemaCheck.rawProblem(tree)?.let { throw IllegalArgumentException(it) }
    val catalog = StrictJson.decode(CatalogSnapshot.serializer(), tree)
    (CatalogSchemaCheck.firstProblem(catalog) ?: CatalogCrossCheck.firstProblem(catalog))?.let { throw IllegalArgumentException(it) }
    return catalog
}
