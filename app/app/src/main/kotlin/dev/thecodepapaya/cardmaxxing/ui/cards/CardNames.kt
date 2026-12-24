package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.common.Names

/** A card or account in running text: "Northwind Aurora Credit ending 4401". */
internal fun Names.withEnding(i: Instrument): String = if (i.last4.isEmpty()) full(i) else "${full(i)} ending ${i.last4}"

internal fun Names.withEnding(id: InstrumentId): String = instrument(id)?.let { withEnding(it) } ?: "This card"

/** Keeps "ending 4401" on one line when the name wraps. */
internal fun keepEnding(name: String): String {
    val at = name.lastIndexOf(" ending ")
    if (at < 0) return name
    return name.substring(0, at) + " ending\u00A0" + name.substring(at + " ending ".length)
}
