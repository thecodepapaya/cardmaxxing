package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Finds or creates the instrument a parsed message is about (D37; phone-data-model.md 8.7, P34 and P36). The kind
 * comes from the Instrument KDoc rules: credit_card + card_last4 -> CREDIT_CARD, bank_account + card_last4 ->
 * DEBIT_CARD, bank_account + account_suffix -> BANK_ACCOUNT. For a message with issuer key K, kind k and digits d:
 *
 * 1. the instrument (K, k, d), hidden or not;
 * 2. for a parse with no template and a card kind, the card (K, other card kind, d): a rule-based or model parse can
 *    take credit for debit, a template cannot;
 * 3. the one visible instrument with those digits under another issuer key (kind k; either card kind for a parse with
 *    no template), when K is a local key or that instrument is soft: a card added by hand, or found under a sender
 *    nobody had listed, is the same card. When K is a catalog issuer the joined card takes it as its issuer key;
 * 4. otherwise a new instrument (K, k, d), unmapped (productId null).
 *
 * Instruments are looked up by identity, never by a recomputed id: an id never changes once made, so after a card's
 * issuer key was rewritten its id no longer says what its identity is.
 *
 * A new instrument is stored before the parse, whose events refer to it; [notifier] prompts the user to say which
 * card it is only once a parse about it is saved ([onSaved]), so a message the user skipped meanwhile announces
 * nothing, and its card is removed again ([onRefused]).
 *
 * A message that names no card or account (many statement and reward SMS) resolves to the issuer's only visible
 * instrument of a matching kind, if there is exactly one; otherwise null, and the message goes to review. Under a
 * `sender:` key that one instrument must have been seen in two messages first: a shop that words one message like a
 * bank has not shown that the card is its own.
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
        val noTemplate = extraction.templateId == null
        val otherCardKind = when (kind) {
            InstrumentKind.CREDIT_CARD -> InstrumentKind.DEBIT_CARD
            InstrumentKind.DEBIT_CARD -> InstrumentKind.CREDIT_CARD
            InstrumentKind.BANK_ACCOUNT -> null
        }?.takeIf { noTemplate }

        // 1. Exact, and 2. the same issuer's card of the other kind.
        val existing = store.find(issuerId, kind, digits) ?: otherCardKind?.let { store.find(issuerId, it, digits) }
        if (existing != null) return sighted(existing, seenAt, from)

        // 3. Join.
        val local = IssuerKeys.isLocal(issuerId)
        val joinable = store.findByDigits(setOfNotNull(kind, otherCardKind), digits)
            .filter { !it.archived && it.issuerId != issuerId && (local || store.isSoft(it)) }
        joinable.singleOrNull()?.let { card ->
            // The bank that sends a card's messages is its issuer; a catalog issuer is never replaced by a local key.
            val joined = if (local) card else store.rekey(card.id, issuerId) ?: card
            return sighted(joined, seenAt, from)
        }

        // 4. Create.
        val created = Instrument(
            id = freeId(issuerId, kind, digits),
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Another writer (for example the receiver while a backfill runs) inserted it first.
            return store.find(issuerId, kind, digits) ?: throw e
        }
        unannounced[created.id] = 0
        return created
    }

    /** Backfill can meet older messages after newer ones: a card found in messages keeps its earliest sighting. */
    private suspend fun sighted(existing: Instrument, seenAt: Instant, from: RawSmsId): Instrument {
        if (existing.discoveredFrom == null || !seenAt.isBefore(existing.discoveredAt)) return existing
        return store.update(existing.id) { it.copy(discoveredAt = seenAt, discoveredFrom = from) } ?: existing
    }

    /** The id the identity gives, or the next free one when a card that has since moved to another issuer still has it. */
    private suspend fun freeId(issuerId: String, kind: InstrumentKind, digits: String): InstrumentId {
        val base = idFor(issuerId, kind, digits)
        var id = base
        var n = 2
        while (store.get(id) != null) id = InstrumentId("${base.value}#${n++}")
        return id
    }

    private suspend fun soleInstrument(issuerId: String, funding: FundingSource): Instrument? {
        val kinds = when (funding) {
            FundingSource.CREDIT_CARD -> setOf(InstrumentKind.CREDIT_CARD)
            FundingSource.BANK_ACCOUNT -> setOf(InstrumentKind.BANK_ACCOUNT, InstrumentKind.DEBIT_CARD)
        }
        val only = store.all().filter { it.issuerId == issuerId && !it.archived && it.kind in kinds }.singleOrNull() ?: return null
        // A sender nobody listed: one message naming a card does not make it "the sender's only card" yet.
        if (IssuerKeys.senderOf(issuerId) != null && store.smsMessageCount(only.id) < 2) return null
        return only
    }

    companion object {
        /**
         * The id a new instrument with this identity gets. Deterministic, so a rebuild or a second phone install gives
         * the same card the same id. Only for making one: never a way to find a card, whose issuer key may have changed
         * since ([InstrumentStore.find]).
         */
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
