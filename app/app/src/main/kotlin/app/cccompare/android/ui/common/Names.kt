package app.cccompare.android.ui.common

import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.Issuer
import app.cccompare.core.model.catalog.Product

/** Catalog lookups the screens need for display. Tolerates a missing catalog (first launch before sync). */
class Names(private val catalog: CatalogSnapshot?, instruments: List<Instrument>) {
    private val products: Map<String, Product> = catalog?.products?.associateBy { it.id }.orEmpty()
    private val issuers: Map<String, Issuer> = catalog?.issuers?.associateBy { it.id }.orEmpty()
    private val byId: Map<InstrumentId, Instrument> = instruments.associateBy { it.id }

    fun product(id: String?): Product? = id?.let { products[it] }
    fun issuer(id: String?): Issuer? = id?.let { issuers[it] }
    fun instrument(id: InstrumentId): Instrument? = byId[id]

    fun of(i: Instrument): String = Format.instrumentName(i, product(i.productId)?.shortName, issuer(i.issuerId)?.shortName)

    fun of(id: InstrumentId): String = byId[id]?.let { of(it) } ?: "Unknown"

    fun issuerName(i: Instrument): String? = issuer(i.issuerId)?.shortName
}
