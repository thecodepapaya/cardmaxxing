package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter

/** Registry lookup by normalised key, so callers can tell a promotional sender from an unknown one. */
interface SenderLookup {
    fun lookup(key: String): Sender?
}

/**
 * The sender filter (D18) over the catalog's sender registry. Only `transactional` and `service` keys are accepted;
 * a `promotional` key or a key not in the registry means ignore and never store (catalog-schema.md, Sender).
 */
class RegistrySenderFilter(senders: Collection<Sender>) : SenderFilter, SenderLookup {
    private val byKey: Map<String, Sender> = senders.associateBy { it.key }

    override fun normalise(header: String): String? = SenderKeys.normalise(header)

    override fun accept(header: String): Sender? {
        val key = normalise(header) ?: return null
        val sender = byKey[key] ?: return null
        return if (sender.kind == SenderKind.PROMOTIONAL) null else sender
    }

    override fun lookup(key: String): Sender? = byKey[key]
}
