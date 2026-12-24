package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product

/**
 * Catalog lookups the screens need for display. Tolerates a missing catalog (first launch before sync).
 *
 * The one naming rule for cards and accounts (ui-design.md section 8, "Card names"):
 * - [full]: nickname, else the catalog product name ("Northwind Aurora Credit"), else issuer and kind ("Northwind
 *   credit card"). Card detail, the Cards list, sheets, Settings.
 * - [short]: [full] without the issuer prefix ("Aurora Credit"), for rows that share their width with an amount (Home,
 *   Spend, Benefits). Nicknames and generic names are already short.
 * - Next to a `CardGlyph` (which shows the last four) a name never repeats the digits. Text with no glyph beside it
 *   appends them as "ending 4401" ([of], [shortWithDigits]). The engine's own explanation strings keep `x4401`; no screen shows them.
 * - [tight]: "Aurora ··4401", only where a longer name would push the amount or the digits out of place: bill rows,
 *   the payments list and Spend's filter chip. TalkBack hears the "ending 4401" form there too.
 */
class Names(private val catalog: CatalogSnapshot?, instruments: List<Instrument>) {
    private val products: Map<String, Product> = catalog?.products?.associateBy { it.id }.orEmpty()
    private val issuers: Map<String, Issuer> = catalog?.issuers?.associateBy { it.id }.orEmpty()
    private val byId: Map<InstrumentId, Instrument> = instruments.associateBy { it.id }

    fun product(id: String?): Product? = id?.let { products[it] }
    fun issuer(id: String?): Issuer? = id?.let { issuers[it] }
    fun instrument(id: InstrumentId): Instrument? = byId[id]

    /** Full name with the digits: `Northwind Aurora Credit ending 4401`. */
    fun of(i: Instrument): String = Format.instrumentName(i, product(i.productId)?.shortName, issuer(i.issuerId)?.shortName)

    fun of(id: InstrumentId): String = byId[id]?.let { of(it) } ?: "Unknown"

    /** Full name without digits: `Northwind Aurora Credit`. */
    fun full(i: Instrument): String = of(i).removeSuffix(" " + Format.last4(i.last4))

    /** Short name without digits: `Aurora Credit`. */
    fun short(i: Instrument): String {
        val full = full(i)
        if (!i.nickname.isNullOrBlank()) return full
        val product = product(i.productId)?.shortName ?: return full
        val issuer = issuerName(i) ?: return full
        return if (full == product && product.startsWith("$issuer ")) product.removePrefix("$issuer ") else full
    }

    fun short(id: InstrumentId): String = byId[id]?.let { short(it) } ?: "Unknown"

    /** Short name with the digits, for text with no glyph beside it: `Aurora Credit ending 4401`. */
    fun shortWithDigits(id: InstrumentId): String = byId[id]?.let { short(it) + " " + Format.last4(it.last4) } ?: "Unknown"

    /** The shortest name that still tells cards apart beside their digits: `Aurora`, `Meridian` for a card without a product. */
    fun tightName(i: Instrument): String {
        if (!i.nickname.isNullOrBlank() || product(i.productId) == null) {
            return i.nickname?.takeIf { it.isNotBlank() } ?: issuerName(i) ?: if (i.isCard) "Card" else "Account"
        }
        val short = short(i)
        return short.replace(KIND_WORDS, "").ifBlank { short }
    }

    /** `Aurora ··4401`, kept on one line. */
    fun tight(id: InstrumentId): String =
        byId[id]?.let { listOf(tightName(it), Format.tightLast4(it.last4)).filter(String::isNotEmpty).joinToString("\u00A0") } ?: "Unknown"

    fun issuerName(i: Instrument): String? = issuer(i.issuerId)?.shortName

    private companion object {
        /** What a product name ends in that the row already says: "Aurora Credit", "Compass Debit Card". */
        val KIND_WORDS = Regex("(\\s+(credit|debit|prepaid))?\\s+card$|\\s+(credit|debit|prepaid)$", RegexOption.IGNORE_CASE)
    }
}
