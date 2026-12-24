package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Finds or creates the instrument a parsed message is about (D37), by the Instrument KDoc rules:
 * credit_card + card_last4 -> CREDIT_CARD, bank_account + card_last4 -> DEBIT_CARD, bank_account + account_suffix
 * -> BANK_ACCOUNT. Identity is (issuer, kind, digits). A new instrument starts unmapped (productId null). It is stored
 * before the parse, whose events refer to it; [notifier] prompts the user to map it to a catalog product only once a
 * parse about it is saved ([onSaved]), so a message the user skipped meanwhile announces nothing, and its card is
 * removed again ([onRefused]).
 *
 * A message that names no card or account (many statement and reward SMS) resolves to the issuer's only active
 * instrument of a matching kind, if there is exactly one; otherwise null, and the message goes to review.
 */
class StoreInstrumentResolver(
    private val store: InstrumentStore,
    private val notifier: NewInstrumentNotifier,
) : InstrumentResolver {
    private val mutex = Mutex()

    /** Instruments created here that no saved parse has used yet, with how many parses that hold one are not done. */
    private val unannounced = ConcurrentHashMap<InstrumentId, Int>()

    override fun onSaved(instrument: Instrument) {
        if (unannounced.remove(instrument.id) != null) notifier.onDiscovered(instrument)
    }

    override suspend fun onRefused(instrument: Instrument) = mutex.withLock {
        val users = unannounced.computeIfPresent(instrument.id) { _, n -> n - 1 }
        // Another message about the same card may be between resolve and its save, which needs the card.
        if (users != null && users <= 0) {
            store.deleteIfUnused(instrument.id)
            unannounced.remove(instrument.id)
        }
    }

    override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument? =
        mutex.withLock {
            find(issuerId, extraction, seenAt, from)?.also { found -> unannounced.computeIfPresent(found.id) { _, n -> n + 1 } }
        }

    private suspend fun find(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument? {
        val fields = extraction.fields
        val kind = instrumentKindOf(extraction.fundingSource, fields)
            ?: return soleInstrument(issuerId, extraction.fundingSource)
        val digits = (if (kind == InstrumentKind.BANK_ACCOUNT) fields.accountSuffix else fields.cardLast4)
            ?.takeIf { isValidDigits(kind, it) }
            ?: return soleInstrument(issuerId, extraction.fundingSource)

        val existing = store.find(issuerId, kind, digits)
        if (existing != null) {
            // Backfill can meet older messages after newer ones: keep the earliest sighting.
            if (seenAt.isBefore(existing.discoveredAt) && existing.discoveredFrom != null) {
                store.save(existing.copy(discoveredAt = seenAt, discoveredFrom = from))
            }
            return existing
        }

        val created = Instrument(
            id = idFor(issuerId, kind, digits),
            kind = kind,
            issuerId = issuerId,
            last4 = digits,
            productId = null,
            nickname = null,
            discoveredAt = seenAt,
            discoveredFrom = from,
            cardSince = null,
            statementDayOverride = null,
            archived = false,
        )
        try {
            store.insert(created)
        } catch (e: Exception) {
            // Another writer (for example the receiver while a backfill runs) inserted it first.
            return store.find(issuerId, kind, digits) ?: throw e
        }
        unannounced[created.id] = 0
        return created
    }

    private suspend fun soleInstrument(issuerId: String, funding: FundingSource): Instrument? {
        val kinds = when (funding) {
            FundingSource.CREDIT_CARD -> setOf(InstrumentKind.CREDIT_CARD)
            FundingSource.BANK_ACCOUNT -> setOf(InstrumentKind.BANK_ACCOUNT, InstrumentKind.DEBIT_CARD)
        }
        return store.all().filter { it.issuerId == issuerId && !it.archived && it.kind in kinds }.singleOrNull()
    }

    companion object {
        /** Deterministic, so a rebuild or a second phone install finds the same id for the same card. */
        fun idFor(issuerId: String, kind: InstrumentKind, digits: String): InstrumentId {
            val k = when (kind) {
                InstrumentKind.CREDIT_CARD -> "cc"
                InstrumentKind.DEBIT_CARD -> "dc"
                InstrumentKind.BANK_ACCOUNT -> "acct"
            }
            return InstrumentId("$k:$issuerId:$digits")
        }

        private fun isValidDigits(kind: InstrumentKind, s: String): Boolean =
            s.all { it in '0'..'9' } && if (kind == InstrumentKind.BANK_ACCOUNT) s.length in 3..6 else s.length == 4
    }
}
