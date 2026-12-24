package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import dev.thecodepapaya.cardmaxxing.core.ports.CrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The sender key and arrival time of a stored message. Neither is message content. */
data class Arrival(val senderKey: String, val receivedAt: Instant)

/** What the refresher reads and writes; implemented over the data package. */
interface DerivedStore {
    suspend fun instruments(): List<Instrument>

    /** Every event, SMS-derived and manual, duplicates included. */
    suspend fun allEvents(): List<Event>

    /** Sender key and arrival time of the stored messages [ids]; unknown ids are left out. The text is not read. */
    suspend fun arrivals(ids: List<RawSmsId>): Map<RawSmsId, Arrival> = emptyMap()

    /** Replaces the duplicate marks (removed id to kept id). */
    suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>)

    /** Replaces the balance_anchors cache. */
    suspend fun replaceAnchors(anchors: List<BalanceAnchor>)
}

/**
 * After the ledger changes: UPI de-duplication (D35), then the payments a second sender also reported (P34,
 * [CrossSenderDeduplicator], on what the UPI step kept), and the balance anchors (D46, D47). All are caches,
 * recomputable from events at any time, so this simply recomputes them in full. The screens apply the same two
 * steps themselves (RepositoryUiSource), so what is stored and what is shown agree.
 *
 * [isListed] says whether the installed catalog lists a sender key (EventOrigin.listed). With [crossSender] null
 * only the UPI step runs.
 */
class DerivedViewsRefresher(
    private val store: DerivedStore,
    private val dedup: UpiDeduplicator,
    private val balances: BalanceTracker,
    private val crossSender: CrossSenderDeduplicator? = null,
    private val isListed: (senderKey: String) -> Boolean = { true },
) {
    private val mutex = Mutex()

    suspend fun refresh() = mutex.withLock {
        val instruments = store.instruments()
        val upi = dedup.dedupe(store.allEvents(), instruments)
        val cross = acrossSenders(upi.kept)
        // A removed event points at the event that is still counted, also when that one was kept by the second step only.
        val duplicateOf = upi.duplicateOf.mapValues { (_, kept) -> cross.duplicateOf[kept] ?: kept } + cross.duplicateOf
        store.markDuplicates(duplicateOf)
        // Readings carried by removed duplicates still count for balances (phone-data-model.md 8.2).
        val anchors = balances.estimateAll(instruments, cross.kept + upi.readingsFromRemoved + cross.readingsFromRemoved).map { it.anchor }
        store.replaceAnchors(anchors)
    }

    /**
     * Only events that share card, type and amount with another can be duplicates, so only their messages are looked
     * up, and only for sender key and arrival time.
     */
    private suspend fun acrossSenders(events: List<Event>): DedupResult {
        val unchanged = DedupResult(events, emptyMap(), emptyList())
        val dedup = crossSender ?: return unchanged
        val candidates = events
            .mapNotNull { e -> (e.source as? EventSource.Sms)?.let { sms -> amountKey(e)?.let { key -> key to (e.id to sms.rawSmsId) } } }
            .groupBy({ it.first }, { it.second })
            .values.filter { it.size > 1 }.flatten().toMap()
        if (candidates.isEmpty()) return unchanged
        val arrivals = store.arrivals(candidates.values.distinct())
        val origins = candidates.mapNotNull { (event, sms) ->
            arrivals[sms]?.let { event to EventOrigin(it.senderKey, isListed(it.senderKey), it.receivedAt) }
        }.toMap()
        if (origins.values.distinctBy { it.senderKey }.size < 2) return unchanged
        return dedup.dedupe(events, origins::get)
    }

    private fun amountKey(e: Event): Triple<InstrumentId, String, Paise>? = when (e) {
        is Spend -> Triple(e.instrumentId, "spend", e.amount)
        is Refund -> Triple(e.instrumentId, "refund", e.amount)
        is PaymentReceived -> Triple(e.instrumentId, "payment_received", e.amount)
        else -> null
    }
}
