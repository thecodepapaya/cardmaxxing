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
 * templates and the senders this phone learned. It decides from the header alone and never sees a body.
 *
 * In order: a header that does not normalise, or whose key has no letter (a phone number, a numeric short code), is
 * unregistered; suffix `P` or a key the catalog lists as promotional is promotional; then listed, template and
 * learned keys are known; then suffix `G` (a government notice) is unregistered, and so is a key the regulator's
 * header list gives to a business whose name says it is no bank, card issuer or payment-account provider ([HeaderClass.OTHER]):
 * such a header never becomes a learned sender, so it founds no card. Anything else is unknown, and the admission
 * gate reads its message. It works with every set empty, which is a phone with no catalog.
 *
 * Immutable: the sets are copied. Build a new one when a catalog is installed, a template sync changes the template
 * senders, or a sender is learned.
 *
 * @param listed normalised key to catalog issuer id, for registry entries of kind `transactional` or `service`.
 * @param promotionalKeys keys the catalog lists as `promotional`.
 * @param templateKeys keys named in `senders` of a stored template whose status is not `withdrawn`.
 * @param learnedKeys keys in `learned_senders`.
 * @param headerClasses the operators' header list by class, asked only about a key in none of the sets above; null
 *   (the default) is a phone without the list, where every such key is unknown.
 */
class DirectorySenderFilter(
    listed: Map<String, String> = emptyMap(),
    promotionalKeys: Set<String> = emptySet(),
    templateKeys: Set<String> = emptySet(),
    learnedKeys: Set<String> = emptySet(),
    private val headerClasses: HeaderClasses? = null,
) : SenderFilter {
    private val listed: Map<String, String> = listed.toMap()
    private val promotionalKeys: Set<String> = promotionalKeys.toSet()
    private val templateKeys: Set<String> = templateKeys.toSet()
    private val learnedKeys: Set<String> = learnedKeys.toSet()

    /**
     * Every key [classify] can answer `Known` for. When this set grows, earlier messages of the new keys were passed
     * over and the inbox is read once more (8.1).
     */
    val knownKeys: Set<String> = (this.listed.keys + this.templateKeys + this.learnedKeys) - this.promotionalKeys

    override fun parse(header: String): SenderHeader? = SenderKeys.parse(header)

    override fun classify(header: String): SenderVerdict {
        val parsed = parse(header) ?: return UNREGISTERED
        val key = parsed.key
        if (!SenderKeys.isBusinessKey(key)) return UNREGISTERED
        if (parsed.category == 'P' || key in promotionalKeys) return PROMOTIONAL
        listed[key]?.let { return SenderVerdict.Known(key, SenderStanding.LISTED, it) }
        if (key in templateKeys) return SenderVerdict.Known(key, SenderStanding.TEMPLATE, IssuerKeys.forSender(key))
        if (key in learnedKeys) return SenderVerdict.Known(key, SenderStanding.LEARNED, IssuerKeys.forSender(key))
        if (parsed.category == 'G') return UNREGISTERED
        if (headerClasses?.classOf(key) == HeaderClass.OTHER) return UNREGISTERED
        return SenderVerdict.Unknown(key, parsed.category)
    }

    companion object {
        private val UNREGISTERED = SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)
        private val PROMOTIONAL = SenderVerdict.Rejected(IgnoreReason.PROMOTIONAL_SENDER)

        /** From the catalog's sender registry as it is stored: promotional entries are split off by kind. */
        fun of(
            senders: Collection<Sender>,
            templateKeys: Set<String> = emptySet(),
            learnedKeys: Set<String> = emptySet(),
            headerClasses: HeaderClasses? = null,
        ): DirectorySenderFilter = DirectorySenderFilter(
            listed = senders.filter { it.kind != SenderKind.PROMOTIONAL }.associate { it.key to it.issuerId },
            promotionalKeys = senders.filter { it.kind == SenderKind.PROMOTIONAL }.mapTo(HashSet()) { it.key },
            templateKeys = templateKeys,
            learnedKeys = learnedKeys,
            headerClasses = headerClasses,
        )
    }
}
