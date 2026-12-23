package app.cccompare.android.sms

import app.cccompare.core.model.catalog.Sender
import app.cccompare.core.model.catalog.SenderKind
import app.cccompare.core.parsing.template.Normalization
import app.cccompare.core.ports.IgnoreReason
import app.cccompare.core.ports.SenderFilter

/**
 * The sender filter (D18) over the catalog's sender registry. Normalisation is template-format.md 5.1, shared with
 * the template engine so a registry key and a template sender compare directly. Only `transactional` and `service`
 * keys are accepted (catalog-schema.md, Sender). Pure; build a new one when the catalog changes.
 */
class RegistrySenderFilter(senders: Collection<Sender>) : SenderFilter {
    private val byKey: Map<String, Sender> = senders.associateBy { it.key }

    override fun normalise(header: String): String? = Normalization.senderId(header)

    override fun accept(header: String): Sender? = when (val d = classify(header)) {
        is SenderDecision.Accepted -> d.sender
        is SenderDecision.Rejected -> null
    }

    fun classify(header: String): SenderDecision {
        val key = normalise(header) ?: return SenderDecision.Rejected(IgnoreReason.UNREGISTERED_SENDER)
        val sender = byKey[key] ?: return SenderDecision.Rejected(IgnoreReason.UNREGISTERED_SENDER)
        return if (sender.kind == SenderKind.PROMOTIONAL) {
            SenderDecision.Rejected(IgnoreReason.PROMOTIONAL_SENDER)
        } else {
            SenderDecision.Accepted(sender)
        }
    }

    val isEmpty: Boolean get() = byKey.isEmpty()

    companion object {
        /** Before any catalog is installed nothing is accepted, so nothing is stored. */
        val EMPTY = RegistrySenderFilter(emptyList())
    }
}

sealed interface SenderDecision {
    data class Accepted(val sender: Sender) : SenderDecision
    data class Rejected(val reason: IgnoreReason) : SenderDecision
}

/** Classifies with any [SenderFilter]; only [RegistrySenderFilter] can tell a promotional key from an unknown one. */
fun SenderFilter.decide(header: String): SenderDecision =
    if (this is RegistrySenderFilter) {
        classify(header)
    } else {
        accept(header)?.let { SenderDecision.Accepted(it) } ?: SenderDecision.Rejected(IgnoreReason.UNREGISTERED_SENDER)
    }
