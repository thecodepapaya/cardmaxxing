package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.MaskedEndings
import dev.thecodepapaya.cardmaxxing.core.domain.newInstrumentId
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
 * 1. the instrument of (K, k) that d names, hidden or not: for a card the one with these digits, for an account also one
 *    known by a shorter or longer ending ([MaskedEndings], P42), which keeps the longest;
 *    Failing that, the card of kind k with these digits that the user moved from K to another bank
 *    ([Instrument.movedFrom], P76), or that sender K reports on and the user has said the bank of: the user's word on
 *    whose card it is stands, and the messages stay with it;
 * 2. for a parse with no template and a card kind, the card (K, other card kind, d): a rule-based or model parse can
 *    take credit for debit, a template cannot; a card moved from K counts here too, last;
 * 3. the instrument that d names under another issuer key (kind k; either card kind for a parse with no
 *    template) that it can only be ([joined]): a card found under a sender nobody had listed is
 *    the same card. When K is a catalog issuer the joined card takes it as its issuer key. A hidden card
 *    is joined too, when no visible one is there, and stays hidden;
 * 4. otherwise a new instrument (K, k, d), unmapped (productId null). A new account can make an ending ambiguous that
 *    another had taken; the messages that print only that move to an account of their own.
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
    /** [DerivedViewsRefresher.reportsNoCard]. */
    private val countsNowhere: suspend (senderKey: String) -> Boolean = { false },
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

    /**
     * After every stored message was read again (P93): an instrument that was found in messages, that none of them is about
     * any more and that the user said nothing about never was one. What the user added, named, moved or hid stays.
     */
    suspend fun removeUnused() = mutex.withLock {
        for (i in store.all()) {
            if (i.discoveredFrom != null && i.movedFrom.isEmpty() && !unannounced.containsKey(i.id)) store.deleteIfUnused(i.id)
        }
    }

    override suspend fun reportsNoCard(senderKey: String): Boolean = countsNowhere(senderKey)

    override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument? =
        mutex.withLock {
            store.transaction { find(issuerId, extraction, seenAt, from) }?.also { found -> unannounced.computeIfPresent(found.id) { _, n -> n + 1 } }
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
            InstrumentKind.BANK_ACCOUNT, InstrumentKind.WALLET -> null
        }?.takeIf { noTemplate }

        // 1. The same, and 2. the same issuer's card of the other kind.
        val all = store.all()
        val here = all.filter { it.issuerId == issuerId && it.kind == kind }
        fun moved(k: InstrumentKind) = all.firstOrNull { it.kind == k && it.last4 == digits && it.answersTo(issuerId) }
        val existing = named(here, digits) ?: moved(kind) ?: otherCardKind?.let { store.find(issuerId, it, digits) ?: moved(it) }
        if (existing != null) return sighted(knownBy(existing, digits), seenAt, from)

        // 3. Join: at most one candidate of each issuer and kind. Not one that could as well be another account here.
        val elsewhere = all.filter { it.issuerId != issuerId && (it.kind == kind || it.kind == otherCardKind) }
            .groupBy { it.issuerId to it.kind }.values.mapNotNull { named(it, digits) }
            .filter { c -> here.none { MaskedEndings.agree(it.last4, c.last4) } }
        joined(elsewhere, issuerId)?.let { card ->
            // The bank that sends a card's messages is its issuer; a catalog issuer is never replaced by a local key.
            val now = if (IssuerKeys.isLocal(issuerId)) card else store.rekey(card.id, issuerId) ?: card
            return sighted(knownBy(now, digits), seenAt, from)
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
        if (created.isAccount) store.separateEndings(issuerId)
        return created
    }

    /**
     * The one wallet of a provider (8.7, "Wallets"), hidden or not. No ending is asked for and nothing is joined: a wallet is
     * found by its provider alone, and [providerName] follows the list.
     */
    override suspend fun wallet(providerId: String, providerName: String, seenAt: Instant, from: RawSmsId): Instrument = mutex.withLock {
        store.transaction {
            val known = store.find(providerId, InstrumentKind.WALLET, "")
            if (known != null) {
                val named = if (known.providerName == providerName) known else store.update(known.id) { it.copy(providerName = providerName) } ?: known
                return@transaction sighted(named, seenAt, from)
            }
            val created = Instrument(
                id = freeId(providerId, InstrumentKind.WALLET, ""),
                kind = InstrumentKind.WALLET,
                issuerId = providerId,
                last4 = "",
                productId = null,
                nickname = null,
                discoveredAt = seenAt,
                discoveredFrom = from,
                cardSince = null,
                statementDayOverride = null,
                archived = false,
                providerName = providerName,
            )
            try {
                store.insert(created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // As in [find]: another writer inserted it first.
                return@transaction store.find(providerId, InstrumentKind.WALLET, "") ?: throw e
            }
            unannounced[created.id] = 0
            created
        }.also { found -> unannounced.computeIfPresent(found.id) { _, n -> n + 1 } }
    }

    /** The one of [known], all of one issuer and kind, that [digits] names (8.7). */
    private fun named(known: List<Instrument>, digits: String): Instrument? = when (val match = MaskedEndings.match(known, digits)) {
        is MaskedEndings.Match.Same -> match.instrument
        is MaskedEndings.Match.Longer -> match.instrument
        MaskedEndings.Match.None -> null
    }

    /** An account keeps the longest ending a message printed. */
    private suspend fun knownBy(found: Instrument, digits: String): Instrument =
        if (digits.length <= found.last4.length) found else store.lengthen(found.id, digits) ?: found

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
        val only = store.all().filter { it.answersTo(issuerId) && !it.archived && it.kind in kinds }.singleOrNull() ?: return null
        // A sender nobody listed: one message naming a card does not make it "the sender's only card" yet.
        if (IssuerKeys.senderOf(issuerId) != null && store.smsMessageCount(only.id) < 2) return null
        return only
    }

    companion object {
        /**
         * 8.7 step 3, for a message and for a card added by hand alike: which of [sameDigits] is the card meant under
         * issuer key [issuerId], when it is under another one. A local key says nothing about the bank, so it may be any
         * of them; a catalog issuer is one bank, so only a card whose bank is not known yet, never another listed
         * bank's. The one visible card, or, when no such card is visible, the one hidden card. Null when there is none, or
         * more than one it could be.
         */
        fun joined(sameDigits: List<Instrument>, issuerId: String): Instrument? {
            val bankKnown = !IssuerKeys.isLocal(issuerId)
            val others = sameDigits.filter { it.issuerId != issuerId && (!bankKnown || it.issuerId == null || IssuerKeys.isLocal(it.issuerId)) }
            val (hidden, visible) = others.partition { it.archived }
            return visible.ifEmpty { hidden }.singleOrNull()
        }

        /**
         * The id a new instrument with this identity gets. Deterministic, so a rebuild or a second phone install gives
         * the same card the same id. Only for making one: never a way to find a card, whose issuer key may have changed
         * since ([InstrumentStore.find]).
         */
        fun idFor(issuerId: String, kind: InstrumentKind, digits: String): InstrumentId = InstrumentId(newInstrumentId(issuerId, kind, digits))

        private fun isValidDigits(kind: InstrumentKind, s: String): Boolean =
            s.all { it in '0'..'9' } && if (kind == InstrumentKind.BANK_ACCOUNT) s.length in 3..6 else s.length == 4
    }
}
