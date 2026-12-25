package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind

/**
 * Which other card an answer to "Which card is this?" would make one with the card asked about (phone-data-model.md
 * 8.7, "Merge", D114). A card is its bank, its kind and its last 4 digits, so saying the bank or the kind can give it
 * the identity of a card that is already there. The two then become one for good, so the app asks first.
 */
object SameCard {
    /** The cards [card] could become one with, hidden ones too: other cards with the same digits. */
    fun candidates(card: Instrument, all: List<Instrument>): List<Instrument> =
        if (!card.isCard) emptyList() else all.filter { it.isCard && it.id != card.id && it.last4 == card.last4 }

    /** The one of [candidates] that [card] becomes one with as a [kind] card of bank [issuerId]; null when it stays a card of its own. */
    fun of(candidates: List<Instrument>, issuerId: String, kind: InstrumentKind): Instrument? =
        candidates.firstOrNull { it.issuerId == issuerId && it.kind == kind }
}
