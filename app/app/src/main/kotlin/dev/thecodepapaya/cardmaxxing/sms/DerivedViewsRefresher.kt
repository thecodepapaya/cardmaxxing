package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the refresher reads and writes; implemented over the data package. */
interface DerivedStore {
    suspend fun instruments(): List<Instrument>

    /** Every event, SMS-derived and manual, duplicates included. */
    suspend fun allEvents(): List<Event>

    /** Replaces the duplicate marks (removed id to kept id). */
    suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>)

    /** Replaces the balance_anchors cache. */
    suspend fun replaceAnchors(anchors: List<BalanceAnchor>)
}

/**
 * After the ledger changes: UPI de-duplication (D35) and the balance anchors (D46, D47). Both are caches,
 * recomputable from events at any time, so this simply recomputes them in full.
 */
class DerivedViewsRefresher(
    private val store: DerivedStore,
    private val dedup: UpiDeduplicator,
    private val balances: BalanceTracker,
) {
    private val mutex = Mutex()

    suspend fun refresh() = mutex.withLock {
        val instruments = store.instruments()
        val result = dedup.dedupe(store.allEvents(), instruments)
        store.markDuplicates(result.duplicateOf)
        // Readings carried by removed duplicates still count for balances (phone-data-model.md 8.2).
        val anchors = balances.estimateAll(instruments, result.kept + result.readingsFromRemoved).map { it.anchor }
        store.replaceAnchors(anchors)
    }
}
