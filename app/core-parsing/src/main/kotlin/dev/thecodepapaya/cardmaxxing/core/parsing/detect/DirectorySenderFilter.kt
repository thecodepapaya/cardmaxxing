package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding

/**
 * The phone's sender directory (phone-data-model.md 8.5, P34): the catalog's registry, the senders of stored
 * templates, the senders this phone learned and, under them all, the bank-sender list the app ships (D104). It decides from the header alone and never sees a body.
 *
 * A header of the pack's wallet list ([walletKeys], P95) is known too, below the banks' and above the learned ones: its shop
 * may be in the header-class file, and nothing it writes besides wallet messages is read, so it is never learned.
 *
 * In order: a header that does not normalise, or whose key has no letter (a phone number, a numeric short code), is
 * unregistered; suffix `P` is promotional; then listed, template and learned keys are known, then a key of
 * [bankIssuers]; then suffix `G` (a government notice) is unregistered, and so is a key the operators' header list gives
 * to a business whose name says it is no bank, card issuer or payment-account provider ([HeaderClass.OTHER]): it never becomes a learned sender, so it founds no card. Anything else is unknown, and the admission
 * gate reads its message. `S`, `T`, any other letter and none are treated alike (D116). It works with every set empty, which is a phone with no catalog.
 *
 * Immutable: the sets are copied. Build a new one when a catalog is installed, a template sync changes the template
 * senders, or a sender is learned.
 *
 * @param listed normalised key to catalog issuer id, for registry entries of kind `transactional` or `service`.
 * @param templateKeys keys named in `senders` of a stored template whose status is not `withdrawn`.
 * @param learnedKeys keys in `learned_senders`.
 * @param bankIssuers normalised key to issuer id, from the bank-sender list and the catalog's `promotional` entries
 *   ([BankSenderList.under]). It also names the bank of a template or learned key, which itself names none.
 * @param walletKeys the headers of the wallet list. One that is also a bank's (listed, template or [bankIssuers]) keeps that standing.
 * @param headerClasses the operators' header list by class, asked only about a key in none of the sets above; null
 *   (the default) is a phone without the list, where every such key is unknown.
 */
class DirectorySenderFilter(
    listed: Map<String, String> = emptyMap(),
    templateKeys: Set<String> = emptySet(),
    learnedKeys: Set<String> = emptySet(),
    private val headerClasses: HeaderClasses? = null,
    bankIssuers: Map<String, String> = emptyMap(),
    walletKeys: Set<String> = emptySet(),
) : SenderFilter {
    private val listed: Map<String, String> = listed.toMap()
    private val templateKeys: Set<String> = templateKeys.toSet()
    private val learnedKeys: Set<String> = learnedKeys.toSet()
    private val bankIssuers: Map<String, String> = bankIssuers.toMap()
    private val walletKeys: Set<String> = walletKeys.toSet()

    /**
     * Every key [classify] can answer `Known` for. When this set grows, earlier messages of the new keys were passed
     * over and the inbox is read once more (8.1).
     */
    val knownKeys: Set<String> = this.listed.keys + this.templateKeys + this.learnedKeys + this.bankIssuers.keys + this.walletKeys

    override fun parse(header: String): SenderHeader? = SenderKeys.parse(header)

    override fun classify(header: String): SenderVerdict {
        val parsed = parse(header) ?: return UNREGISTERED
        val key = parsed.key
        if (!SenderKeys.isBusinessKey(key)) return UNREGISTERED
        if (parsed.category == 'P') return PROMOTIONAL
        listed[key]?.let { return SenderVerdict.Known(key, SenderStanding.LISTED, it) }
        val bank = bankIssuers[key]
        if (key in templateKeys) return SenderVerdict.Known(key, SenderStanding.TEMPLATE, bank ?: IssuerKeys.forSender(key))
        if (bank == null && key in walletKeys) return SenderVerdict.Known(key, SenderStanding.WALLET, IssuerKeys.forSender(key))
        if (key in learnedKeys) return SenderVerdict.Known(key, SenderStanding.LEARNED, bank ?: IssuerKeys.forSender(key))
        if (bank != null) return SenderVerdict.Known(key, SenderStanding.BANK_LIST, bank)
        if (parsed.category == 'G') return UNREGISTERED
        if (headerClasses?.classOf(key) == HeaderClass.OTHER) return UNREGISTERED
        return SenderVerdict.Unknown(key, parsed.category)
    }

    companion object {
        private val UNREGISTERED = SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)
        private val PROMOTIONAL = SenderVerdict.Rejected(IgnoreReason.PROMOTIONAL_SENDER)

        /**
         * From the catalog's sender registry as it is stored; its promotional entries come in [bankIssuers]. A template that
         * names one of those does not lift the test of its messages (P89).
         */
        fun of(
            senders: Collection<Sender>,
            templateKeys: Set<String> = emptySet(),
            learnedKeys: Set<String> = emptySet(),
            headerClasses: HeaderClasses? = null,
            bankIssuers: Map<String, String> = emptyMap(),
            walletKeys: Set<String> = emptySet(),
        ): DirectorySenderFilter = DirectorySenderFilter(
            listed = senders.filter { it.kind != SenderKind.PROMOTIONAL }.associate { it.key to it.issuerId },
            templateKeys = templateKeys - senders.filter { it.kind == SenderKind.PROMOTIONAL }.mapTo(HashSet()) { it.key },
            learnedKeys = learnedKeys,
            headerClasses = headerClasses,
            bankIssuers = bankIssuers,
            walletKeys = walletKeys,
        )
    }
}
