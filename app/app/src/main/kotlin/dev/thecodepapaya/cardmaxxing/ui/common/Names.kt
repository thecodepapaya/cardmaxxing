package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack

/**
 * Catalog lookups the screens need for display. Tolerates a missing catalog (first launch before sync).
 *
 * The one naming rule for cards and accounts (ui-design.md section 8, "Card names"), for any card of any bank:
 * - [full], the first that exists: the nickname; the product's name on the list ("Northwind Aurora Credit"); the bank
 *   with the card name the user typed ("Tidewater Summit"); the bank and the kind ("Northwind credit card"); the kind
 *   alone ("Credit card"). Card detail, the Cards list, sheets, Settings, Benefits.
 * - The bank ([bankName]) is the list's short name for the card's issuer, else the name the app ships for that bank
 *   (D104), else nothing: it is never
 *   guessed from a sender. Only a card or account of another country is called by its sender ([Instrument.away], P104): there is
 *   no list its bank could be on. A card with no bank yet has one caption where the bank would be,
 *   "Found in your messages" ([senderCaption], [issuerLine]).
 * - A product id the installed list does not hold counts as no product ([product], [needsAnswer]).
 * - [short]: [full] without the bank in front ("Aurora Credit", "Summit"), for rows that share their width with an
 *   amount (Home, Spend). Nicknames and generic names are already short.
 * - The digits are the last four ([ending]), also for an account known by a longer ending.
 * - Next to a `CardGlyph` (which shows the last four) a name never repeats the digits. Text with no glyph beside it
 *   appends them as "ending 4401" ([withEnding], [of], [shortWithDigits]). The engine's own explanation strings keep
 *   `x4401`; no screen shows them.
 * - [tight]: "Aurora ··4401", only where a longer name would push the amount or the digits out of place: bill rows,
 *   the payments list and Spend's filter chip. TalkBack hears the "ending 4401" form there too.
 * - A wallet is called by its provider's name everywhere, and has no digits and no bank (P95).
 * - No name is ever "Unknown": a card that is no longer on the phone is "Card" ([MISSING]).
 */
class Names(
    catalog: CatalogSnapshot,
    instruments: List<Instrument>,
    /** The name of a bank the installed list does not have, by issuer id: the pack's bank-sender list (D104). */
    private val bundledBankName: (issuerId: String) -> String? = { CurrentPack.shared.pack.bankSenders.names[it] },
) {
    private val products: Map<String, Product> = catalog.products.associateBy { it.id }
    private val issuers: Map<String, Issuer> = catalog.issuers.associateBy { it.id }
    private val byId: Map<InstrumentId, Instrument> = instruments.associateBy { it.id }

    /**
     * The digits an instrument is shown by: its last four, whatever its bank printed (phone-data-model.md 8.7, "One
     * account, several endings"). Accounts of one bank with the same last four show the whole ending they are known by.
     */
    fun ending(i: Instrument): String {
        val shown = i.last4.takeLast(SHOWN_DIGITS)
        val shared = byId.values.any { it.id != i.id && it.issuerId == i.issuerId && it.kind == i.kind && it.last4.takeLast(SHOWN_DIGITS) == shown }
        return if (shared) i.last4 else shown
    }

    /** The product on the installed list, or null: for no id, and for an id the list does not hold. */
    fun product(id: String?): Product? = id?.let { products[it] }
    fun issuer(id: String?): Issuer? = id?.let { issuers[it] }
    fun instrument(id: InstrumentId): Instrument? = byId[id]
    fun isWallet(id: InstrumentId): Boolean = byId[id]?.isWallet == true

    /** The card's product on the installed list, if it has one there. */
    fun product(i: Instrument): Product? = product(i.productId)

    /**
     * The one rule behind every "Which card is this?" prompt (ui-design.md "Cards layout"): a card that is not hidden,
     * has no card from the list (a product the installed list no longer holds counts as none), that the user has
     * not said is not listed, and that is not of another country.
     */
    fun needsAnswer(i: Instrument): Boolean =
        i.isCard && !i.archived && !i.unlisted && !i.isAbroad && product(i) == null

    /**
     * The bank's name: the list's short name for the card's issuer, else the name the app ships for that issuer (a
     * bank the list does not have), else for one of another country what its sender spells (P104), else null.
     */
    fun bankName(i: Instrument): String? =
        if (i.isWallet) null else issuer(i.issuerId)?.shortName ?: i.issuerId?.let(bundledBankName) ?: i.away?.name

    /** The same for an issuer key with no card or account yet: null for a sender the app has no bank for. */
    fun bankName(issuerId: String): String? = issuer(issuerId)?.shortName ?: bundledBankName(issuerId)

    /** [bankName], under the name the screens have always asked for it by. */
    fun issuerName(i: Instrument): String? = bankName(i)

    /** True when the list has the card's bank; false for a sender. */
    fun bankListed(i: Instrument): Boolean = issuer(i.issuerId) != null

    /**
     * True for a card whose bank is not on the list: a sender, or an issuer the installed list does not hold.
     */
    fun bankNotListed(i: Instrument): Boolean =
        !bankListed(i)

    /**
     * "Found in your messages" for a card or account whose bank is not known yet (found in messages from a sender the
     * app has no bank for); null for every other.
     */
    fun senderCaption(i: Instrument): String? =
        if (bankName(i) != null) null else IssuerKeys.senderOf(i.issuerId)?.takeIf { it.isNotBlank() }?.let { Format.FOUND_IN_MESSAGES }

    /** What stands where the bank's name goes: [bankName], else [senderCaption], else null. */
    fun issuerLine(i: Instrument): String? = bankName(i) ?: senderCaption(i)

    /** Full name without digits: `Northwind Aurora Credit`, `Tidewater Summit`, `Northwind credit card`, `Credit card`. */
    fun full(i: Instrument): String = Format.cardBaseName(i, product(i.productId)?.shortName, bankName(i))

    fun full(id: InstrumentId): String = byId[id]?.let { full(it) } ?: MISSING

    /** Full name with the digits, for text with no glyph beside it: `Northwind Aurora Credit ending 4401`. */
    fun withEnding(i: Instrument): String = if (i.last4.isEmpty()) full(i) else full(i) + " " + Format.last4(ending(i))

    fun withEnding(id: InstrumentId): String = byId[id]?.let { withEnding(it) } ?: "This card"

    /** [withEnding]: `Northwind Aurora Credit ending 4401`. */
    fun of(i: Instrument): String = withEnding(i)

    fun of(id: InstrumentId): String = byId[id]?.let { of(it) } ?: MISSING

    /** Short name without digits: `Aurora Credit`, `Summit`. */
    fun short(i: Instrument): String {
        val full = full(i)
        if (!i.nickname.isNullOrBlank() || !named(i)) return full
        val bank = bankName(i) ?: return full
        return if (Format.startsWithName(full, bank)) full.substring(bank.length).trim().ifEmpty { full } else full
    }

    fun short(id: InstrumentId): String = byId[id]?.let { short(it) } ?: MISSING

    /** Short name with the digits, for text with no glyph beside it: `Aurora Credit ending 4401`. */
    fun shortWithDigits(id: InstrumentId): String =
        byId[id]?.let { i -> if (i.last4.isEmpty()) short(i) else short(i) + " " + Format.last4(ending(i)) } ?: MISSING

    /** The shortest name that still tells cards apart beside their digits: `Aurora`, `Summit`, `Meridian` for a card with no name of its own. */
    fun tightName(i: Instrument): String {
        i.nickname?.takeIf { it.isNotBlank() }?.let { return it }
        if (i.isWallet) return full(i)
        if (!named(i)) return bankName(i) ?: if (i.isCard) "Card" else "Account"
        val short = short(i)
        return short.replace(KIND_WORDS, "").ifBlank { short }
    }

    /** `Aurora ··4401`, kept on one line. */
    fun tight(id: InstrumentId): String =
        byId[id]?.let { listOf(tightName(it), Format.tightLast4(ending(it))).filter(String::isNotEmpty).joinToString("\u00A0") } ?: MISSING

    /** The card has a name of its own: a product on the list, or a card name the user typed. */
    private fun named(i: Instrument): Boolean = product(i.productId) != null || !i.cardName.isNullOrBlank()

    companion object {
        /** A card or account that is no longer on the phone, wherever a name is still asked for. */
        const val MISSING = "Card"

        private const val SHOWN_DIGITS = 4

        /** Keeps "ending 4401" on one line when the name wraps. */
        fun keepEnding(name: String): String {
            val at = name.lastIndexOf(" ending ")
            if (at < 0) return name
            return name.substring(0, at) + " ending\u00A0" + name.substring(at + " ending ".length)
        }

        /** What a product name ends in that the row already says: "Aurora Credit", "Compass Debit Card". */
        private val KIND_WORDS = Regex("(\\s+(credit|debit|prepaid))?\\s+card$|\\s+(credit|debit|prepaid)$", RegexOption.IGNORE_CASE)
    }
}
