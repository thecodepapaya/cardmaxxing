package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import java.time.Duration
import java.time.Instant

/**
 * The order in which the events of one instrument changed its balance (phone-data-model.md 8.2). It is [EVENT_ORDER], but
 * messages of one burst arrive in any order, and then their own figures say more: each prints the balance after it, so the one
 * whose balance before it is what another printed comes right after that one. The last of the chain has the newest balance.
 *
 * A burst is a run of events whose messages arrived at most [TOGETHER] after its first. It is put in order only when every event
 * in it that touches the balance prints one, and all of them join, to the paisa, in exactly one chain. Else it stays as it was. Pure.
 */
internal object BalanceOrder {
    /** As long as one message may take to be delivered twice ([RepeatedReports.DELIVERY]). */
    private val TOGETHER: Duration = RepeatedReports.DELIVERY

    /** [events] are of one instrument, in any order. */
    fun of(events: List<Event>, kind: BalanceKind): List<Event> {
        val sorted = events.sortedWith(EVENT_ORDER)
        val out = ArrayList<Event>(sorted.size)
        var from = 0
        while (from < sorted.size) {
            val start = arrival(sorted[from])
            var to = from + 1
            while (start != null && to < sorted.size && arrival(sorted[to])?.let { Duration.between(start, it).abs() <= TOGETHER } == true) to++
            val burst = sorted.subList(from, to)
            out += chained(burst, kind) ?: burst
            from = to
        }
        return out
    }

    private fun arrival(e: Event): Instant? = (e.source as? EventSource.Sms)?.receivedAt

    private class Link(val event: Event, val before: Long, val after: Long)

    private fun chained(burst: List<Event>, kind: BalanceKind): List<Event>? {
        if (burst.size < 2) return null
        val (moving, still) = burst.partition { DefaultBalanceTracker.delta(it, kind) != null || it.reading?.kind == kind }
        if (moving.size < 2) return null
        val links = moving.map { e ->
            val after = e.reading?.takeIf { it.kind == kind }?.amount?.value ?: return null
            val delta = DefaultBalanceTracker.delta(e, kind)?.takeIf { it != 0L } ?: return null
            Link(e, after - delta, after)
        }
        val printed = links.mapTo(HashSet()) { it.after }
        val byBefore = links.groupBy { it.before }
        var next: Link? = links.singleOrNull { it.before !in printed } ?: return null
        val chain = ArrayList<Event>(links.size)
        while (next != null && chain.size < links.size) {
            chain += next.event
            val followers = byBefore[next.after].orEmpty()
            if (followers.size > 1) return null
            next = followers.singleOrNull()
        }
        return if (chain.distinct().size == links.size) still + chain else null
    }
}
