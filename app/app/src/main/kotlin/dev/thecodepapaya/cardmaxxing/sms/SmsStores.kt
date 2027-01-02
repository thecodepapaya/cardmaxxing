package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import kotlinx.coroutines.delay
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/*
 * Small interfaces the sms package codes against. RepositoryStores.kt implements the storage ones over the data
 * package repositories (SQLCipher database, D33); unit tests use in-memory fakes.
 */

/** The parse pipeline as the sms package uses it. [CoreSmsPipeline] adapts core-parsing's [DefaultParsePipeline]. */
interface SmsPipeline {
    suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome

    /** D54 re-parse of stored messages (mode REPARSE, backend never called). */
    suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome>

    /** Runs a stored, unparsed message through the whole order again. Null when unknown, PARSED or DISMISSED. */
    suspend fun retry(id: RawSmsId, mode: ParseMode): ParseOutcome?
}

class CoreSmsPipeline(private val pipeline: DefaultParsePipeline) : SmsPipeline {
    override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome = pipeline.process(sms, mode)

    override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> = pipeline.reparse(ids)

    override suspend fun retry(id: RawSmsId, mode: ParseMode): ParseOutcome? = pipeline.retry(id, mode)
}

/** Read-only queries the batch worker needs to pick its backlog. */
interface BacklogQueries {
    suspend fun rawWithStatus(vararg statuses: ParseStatus): List<RawSms>

    suspend fun rawParsedByTemplates(templateIds: Collection<String>): List<RawSms>

    /** Open (unresolved) review items with one of [reasons]. */
    suspend fun openReviewItems(vararg reasons: ReviewReason): List<ReviewItem>

    suspend fun withdrawnTemplateIds(): List<String>

    /**
     * Messages parsed by the structural extractor from one of [senderKeys]; from any sender when [senderKeys] is null.
     * A template added or changed for their sender may now match them (8.1).
     */
    suspend fun rawParsedStructurally(senderKeys: Set<String>?): List<RawSms>

    suspend fun raw(id: RawSmsId): RawSms?
}

interface InstrumentStore {
    /** Runs [block] as one write: no other writer, such as a card being added by hand, comes in between. */
    suspend fun <T> transaction(block: suspend () -> T): T = block()

    suspend fun all(): List<Instrument>

    suspend fun get(id: InstrumentId): Instrument?

    /** The instrument with exactly this identity, hidden or not. */
    suspend fun find(issuerId: String, kind: InstrumentKind, last4: String): Instrument?

    /** How many different messages have given [id] an event (8.7, step 5). */
    suspend fun smsMessageCount(id: InstrumentId): Int

    /**
     * Gives [id] the issuer key [issuerId], merging it with the instrument there that is the same one (8.7), if any.
     * Returns the instrument that has the identity now, or null when [id] is unknown.
     */
    suspend fun rekey(id: InstrumentId, issuerId: String): Instrument?

    /** A message printed more of account [id]'s ending: [ending] replaces the shorter one. Returns the account, or null when unknown. */
    suspend fun lengthen(id: InstrumentId, ending: String): Instrument?

    /** After a new account of [issuerId]: messages that print only an ending it made ambiguous move to an account of that ending (8.7). */
    suspend fun separateEndings(issuerId: String)

    /** Throws when an instrument with the same identity (issuer, kind, last4), or the same id, exists. */
    suspend fun insert(instrument: Instrument)

    /** Applies [change] to the stored instrument in one transaction; null when [id] is unknown. The identity must not change. */
    suspend fun update(id: InstrumentId, change: (Instrument) -> Instrument): Instrument?

    /** Deletes the instrument unless it has events or the user has changed it (product, nickname, dates, hidden). */
    suspend fun deleteIfUnused(id: InstrumentId)
}

/** Shown when SMS reveal a card or account the phone did not know: the user maps it to a catalog product. */
fun interface NewInstrumentNotifier {
    fun onDiscovered(instrument: Instrument)
}

/**
 * Keeps what was found until the stored views are made from its messages, and only then tells [notifier]: before that nobody knows
 * whether a card is of a bank in another country (8.7, P104), which has no benefits to show and is not announced.
 */
class AnnounceWhenKnown(private val notifier: NewInstrumentNotifier) : NewInstrumentNotifier {
    private val found: MutableSet<InstrumentId> = ConcurrentHashMap.newKeySet()

    override fun onDiscovered(instrument: Instrument) {
        found += instrument.id
    }

    /** [instruments] as [DerivedViewsRefresher] just stored them. */
    fun announce(instruments: List<Instrument>) {
        for (i in instruments) if (found.remove(i.id) && !i.isAbroad && !i.archived) notifier.onDiscovered(i)
    }
}

/** Where the inbox backfill has got to: the largest inbox `_id` handed to the pipeline. */
interface BackfillCursorStore {
    fun lastRowId(): Long

    fun setLastRowId(rowId: Long)

    /** Running totals of the backfill, for the setup screen. Counts only, nothing from any message. */
    fun stats(): BackfillStats

    fun setStats(stats: BackfillStats)

    /** How far the last run got, for showing before the next one reports; null while the inbox was never counted. */
    fun progress(): ImportProgress?

    fun setProgress(progress: ImportProgress?)

    /**
     * The keys the sender directory knew when the read the cursor belongs to began, or null before the first read (and
     * for a cursor written before the phone admitted senders by itself, P34). Keys only: catalog and template senders
     * are public, learned ones stay on the phone like this file. When the directory knows a key this set lacks, rows
     * already passed over may now be kept, so [InboxBackfill] reads the inbox once more from the start (RawSmsId
     * dedup makes that safe).
     */
    fun senderKeys(): Set<String>?

    fun setSenderKeys(keys: Set<String>)

    /** True while the inbox is being read again for senders the directory has since come to know. */
    fun rereading(): Boolean

    fun setRereading(rereading: Boolean)

    /** When the inbox was last read again for new senders; null before the first time. */
    fun lastRereadAt(): Instant? = null

    fun setLastRereadAt(at: Instant) {}

    /** The rules ([SmsModule.rules]) messages were read by when the read the cursor belongs to began; null before the first. */
    fun rules(): String?

    fun setRules(rules: String)

    /** Inbox rows the pipeline failed on and has not given up, least recently tried first; later runs try them again. */
    fun failedRows(): List<FailedRow>

    fun setFailedRows(rows: List<FailedRow>)
}

/** An inbox row the pipeline threw on, its counted attempts and when the last was counted ([InboxBackfill]). */
data class FailedRow(val rowId: Long, val attempts: Int, val lastAttemptAt: Instant?)

/** Counts of what the backfill did so far. */
data class BackfillStats(
    /** Inbox rows read. A row read again after a failure counts again; one read again for a new sender does not. */
    val read: Int = 0,
    /** Rows from senders in the phone's directory, and rows that got a sender admitted to it. */
    val accepted: Int = 0,
    val parsed: Int = 0,
    /** Stored and queued: no template matched; the slow stages run later in the charging batch. */
    val queued: Int = 0,
    /** The whole inbox was read and no failed message is waiting for another run. */
    val finished: Boolean = false,
    /** Messages the pipeline threw on that are waiting for another run. */
    val failed: Int = 0,
    /** Messages given up after [InboxBackfill.MAX_ATTEMPTS] counted attempts. */
    val missed: Int = 0,
) {
    val stored: Int get() = parsed + queued

    /** Adds the counts; [finished] comes from [o]. */
    operator fun plus(o: BackfillStats) =
        BackfillStats(
            read + o.read, accepted + o.accepted, parsed + o.parsed, queued + o.queued, o.finished,
            failed + o.failed, missed + o.missed,
        )
}

/**
 * RawSmsIds being worked on right now by the receiver, a consent retry, the inbox backfill or the charging batch (its
 * re-parse included). Whoever finds an id taken leaves the message alone (the backfill waits for it), so it is never run (and uploaded) twice at once, and a slow run
 * cannot replace what a faster one stored.
 */
class InFlightIds {
    private val ids: MutableSet<RawSmsId> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** True when [id] was not in flight and now is; the caller must [release] it. */
    fun tryAcquire(id: RawSmsId): Boolean = ids.add(id)

    /** Waits until [id] is free and takes it; false when [giveUp] said so first. The caller must [release] it. */
    suspend fun acquire(id: RawSmsId, giveUp: () -> Boolean): Boolean {
        while (!tryAcquire(id)) {
            if (giveUp()) return false
            delay(POLL_MS)
        }
        return true
    }

    fun release(id: RawSmsId) {
        ids.remove(id)
    }

    operator fun contains(id: RawSmsId): Boolean = id in ids

    private companion object {
        const val POLL_MS = 100L
    }
}
