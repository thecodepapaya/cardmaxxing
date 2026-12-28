package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.ForeignEstimator
import dev.thecodepapaya.cardmaxxing.core.domain.OwnReports
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import dev.thecodepapaya.cardmaxxing.core.ports.CrossSenderDeduplicator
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

    /** Keeps the estimated rupees [events] carry; [allEvents] gives them from then on. */
    suspend fun keepEstimates(events: List<MoneyEvent>) = Unit

    /** Replaces the duplicate marks (removed id to kept id). */
    suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>)

    /** Replaces the balance_anchors cache. */
    suspend fun replaceAnchors(anchors: List<BalanceAnchor>)
}

/**
 * After the ledger changes: an estimate for each payment in another currency that has no rupee value and whose rate is
 * known ([ForeignEstimator]; kept, not a cache), which events count ([CountedEvents]: the card's own bank only, D35's UPI duplicates, then
 * the payments a second sender also reported), and the balance anchors (D46, D47). The last two are caches, recomputable from
 * events at any time, so this simply recomputes them in full. The screens apply the same steps to the same events
 * (RepositoryUiSource), so what is stored and what is shown agree. An event that is nobody's own report has no mark:
 * it is not a duplicate of anything. What the user said is a spend and no transfer (P98) is not asked for here: it changes neither
 * a duplicate mark nor a balance.
 *
 * [listedSenders] are the sender keys a catalog lists or once listed (EventOrigin.listed). With [crossSender] null
 * payments reported by two senders are both kept.
 */
class DerivedViewsRefresher(
    private val store: DerivedStore,
    dedup: UpiDeduplicator,
    private val balances: BalanceTracker,
    crossSender: CrossSenderDeduplicator? = null,
    private val estimator: ForeignEstimator? = null,
    private val listedSenders: suspend () -> Set<String> = { emptySet() },
) {
    private val mutex = Mutex()
    private val counted = CountedEvents(dedup, crossSender)

    suspend fun refresh() = mutex.withLock {
        val instruments = store.instruments()
        val stored = store.allEvents()
        val estimated = estimator?.estimate(stored, instruments).orEmpty()
        if (estimated.isNotEmpty()) store.keepEstimates(estimated)
        val byId = estimated.associateBy { it.id }
        val events = stored.map { byId[it.id] ?: it }
        val result = counted.of(events, instruments, originOf = origins(events))
        store.markDuplicates(result.duplicateOf)
        // Readings carried by removed duplicates still count for balances (phone-data-model.md 8.2).
        store.replaceAnchors(balances.estimateAll(instruments, result.kept + result.readingsFromRemoved).map { it.anchor })
    }

    /** LearnedSenders.isRefused: the senders whose cards the user has hidden (8.5). Reads no event while no card is hidden. */
    suspend fun refusedSenders(): Set<String> {
        val instruments = store.instruments()
        if (instruments.none { it.archived }) return emptySet()
        val events = store.allEvents()
        return OwnReports.refused(events, instruments, origins(events))
    }

    /** InstrumentResolver.reportsNoCard: nothing [senderKey] wrote counts on a card (8.7, "Own reports"). */
    suspend fun reportsNoCard(senderKey: String): Boolean {
        val events = store.allEvents()
        return OwnReports.countsNowhere(senderKey, events, store.instruments(), origins(events))
    }

    private suspend fun origins(events: List<Event>): (EventId) -> EventOrigin? {
        val messages = events.mapNotNull { e -> (e.source as? EventSource.Sms)?.let { e.id to it.rawSmsId } }.toMap()
        val arrivals = if (messages.isEmpty()) emptyMap() else store.arrivals(messages.values.distinct())
        val listed = listedSenders()
        return { id -> messages[id]?.let(arrivals::get)?.let { EventOrigin(it.senderKey, it.senderKey in listed, it.receivedAt) } }
    }
}
