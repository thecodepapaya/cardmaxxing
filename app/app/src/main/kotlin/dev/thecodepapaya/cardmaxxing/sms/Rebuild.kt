package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsStore
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsePipeline
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf
import java.time.Clock
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reads every stored message again by today's rules (phone-data-model.md 8.1, "New rules", P93), so that what older rules
 * got wrong goes: their events, and the cards and accounts only those events spoke of.
 *
 * 1. Each parsed message is read as if it had just come ([asNew]). Its events are replaced in one write, so the screens
 *    never show an empty ledger. One that is no event by today's rules keeps its row and loses its events; one that cannot
 *    be read any more goes to review. Not touched: what the user entered or skipped, a message of a sender the phone does
 *    not know now (the user hid its card, or a list dropped it), and a model's answer where the rules still have none.
 * 2. Instruments nothing speaks of any more are removed ([StoreInstrumentResolver.removeUnused]).
 * 3. Every message in review is offered once, also the ones no batch would try again. "Not now" stands.
 *
 * Nothing is sent: both run in mode REPARSE. A run that was stopped goes on with the messages not yet read by this [version].
 */
class Rebuild(
    private val asNew: ParsePipeline,
    private val store: AsNewStore,
    private val pipeline: SmsPipeline,
    private val queries: BacklogQueries,
    private val senderFilter: SenderFilter,
    private val derived: DerivedViewsRefresher,
    private val inFlight: InFlightIds,
    private val removeUnused: suspend () -> Unit,
    private val version: suspend () -> ParserVersion,
    private val clock: Clock,
) {
    private val oneRun = Mutex()

    /**
     * False when it was stopped, or every message failed (storage is down): then it has to run again. One run at a time:
     * [store] holds the one message being read, and a job Android stopped may still be ending when the next one starts.
     */
    suspend fun run(shouldStop: () -> Boolean = { false }): Boolean = oneRun.withLock {
        val now = version()
        all(shouldStop, now, queries.rawWithStatus(ParseStatus.PARSED).filter { it.parserVersion != now && it.parsedBy != ParsedBy.MANUAL }) { queries.openReviewItems() }
    }

    /**
     * The same for the parsed [messages] alone, after the user took back what made them readable (8.7, P105). Of what waits in review,
     * only messages that wait for a card or account: the others would go to the phone's model, one by one, for nothing. False as in [run].
     */
    suspend fun again(messages: List<RawSms>): Boolean = oneRun.withLock {
        all({ false }, version(), messages.filter { it.status == ParseStatus.PARSED && it.parsedBy != ParsedBy.MANUAL }) { queries.openReviewItems(ReviewReason.INSTRUMENT_UNKNOWN) }
    }

    private suspend fun all(shouldStop: () -> Boolean, now: ParserVersion, parsed: List<RawSms>, inReview: suspend () -> List<ReviewItem>): Boolean {
        var failed = 0
        /** False when stopped. A message that is taken is waited for: a batch may only be trying it against the templates. */
        suspend fun <T> each(items: List<T>, id: (T) -> RawSmsId, read: suspend (T) -> Unit): Boolean {
            for (item in items) {
                if (shouldStop()) return false
                if (!inFlight.acquire(id(item), shouldStop)) return false
                try {
                    read(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "message not read again: ${e.javaClass.simpleName}")
                    failed++
                } finally {
                    inFlight.release(id(item))
                }
            }
            return true
        }
        try {
            if (!each(parsed, { it.id }) { readAgain(it, now) }) return false
            removeUnused()
            val waiting = inReview()
            if (!each(waiting, { it.rawSmsId }) { pipeline.reparse(listOf(it.rawSmsId)) }) return false
            return failed == 0 || failed < parsed.size + waiting.size
        } finally {
            derived.refresh()
        }
    }

    private suspend fun readAgain(raw: RawSms, now: ParserVersion) {
        val sender = senderFilter.classify(raw.senderHeader) as? SenderVerdict.Known ?: return
        // Under another id it would be stored a second time.
        if (RawSmsIds.of(sender.key, raw.receivedAt, raw.body) != raw.id) return
        val outcome = store.reading(raw) { asNew.process(IncomingSms(raw.senderHeader, raw.body, raw.receivedAt), ParseMode.REPARSE) }
        if (outcome is ParseOutcome.Ignored && outcome.reason != IgnoreReason.ALREADY_STORED) {
            val at = clock.instant()
            if (outcome.reason == IgnoreReason.SENDER_NOT_CONFIRMED) {
                // It waits for its account, which step 3 looks for when all are found.
                val item = ReviewItem(raw.id, ReviewReason.INSTRUMENT_UNKNOWN, null, at, 0, null, null)
                val queued = raw.copy(status = ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null)
                store.saved.saveQueued(queued, item, readAs = raw, readItem = store.saved.reviewItem(raw.id))
                return
            }
            store.saved.saveParsed(raw.copy(parsedBy = ParsedBy.STRUCTURAL, templateId = null, parserVersion = now, lastParsedAt = at), emptyList(), at, readAs = raw)
        }
    }

    private companion object {
        const val TAG = "Rebuild"
    }
}

/**
 * [saved], except that the message being read again ([reading]) does not seem to be there: the pipeline then asks everything
 * it asks about a new one. Its row and events stay until the result replaces them. One message at a time.
 */
class AsNewStore(val saved: RawSmsStore) : RawSmsStore by saved {
    private var now: RawSms? = null

    suspend fun <T> reading(raw: RawSms, block: suspend () -> T): T {
        now = raw
        try {
            return block()
        } finally {
            now = null
        }
    }

    override suspend fun find(id: RawSmsId): RawSms? = if (id == now?.id) null else saved.find(id)

    override suspend fun insertPending(sms: RawSms) {
        if (sms.id != now?.id) saved.insertPending(sms)
    }

    override suspend fun discard(id: RawSmsId) {
        if (id != now?.id) saved.discard(id)
    }

    override suspend fun saveParsed(sms: RawSms, events: List<Event>, at: Instant, readAs: RawSms): Boolean =
        saved.saveParsed(sms, events, at, readAs = now?.takeIf { it.id == sms.id } ?: readAs)

    /** What the phone's model read stays when the rules cannot read it: the model is not asked here. They can when only the card is missing. */
    override suspend fun saveQueued(sms: RawSms, item: ReviewItem, readAs: RawSms, readItem: ReviewItem?): Boolean {
        val again = now?.takeIf { it.id == sms.id }
        if (again?.parsedBy == ParsedBy.ON_DEVICE_LLM && item.reason != ReviewReason.INSTRUMENT_UNKNOWN) return false
        return saved.saveQueued(sms, item, readAs = again ?: readAs, readItem)
    }
}

/**
 * [all], but a message that names no card, or proves nothing about the one it names, waits in review, where [Rebuild] offers it
 * again after the cards older rules made up are gone: "the bank's only card" must not be one of those, nor be hidden by one, and
 * an account that only such messages speak of must not be kept by them (P103).
 */
class NamedInstrumentsOnly(private val all: InstrumentResolver) : InstrumentResolver by all {
    override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId, proof: EndingProof): Instrument? =
        if (proof == EndingProof.UNPROVEN || instrumentKindOf(extraction.fundingSource, extraction.fields) == null) null else all.resolve(issuerId, extraction, seenAt, from, proof)
}
