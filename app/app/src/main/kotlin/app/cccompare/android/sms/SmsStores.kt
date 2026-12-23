package app.cccompare.android.sms

import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.model.template.SmsTemplate
import app.cccompare.core.ports.StoredTemplate
import java.time.Instant

/*
 * The storage the sms package needs, as small interfaces. RepositoryStores.kt implements them over the data package
 * repositories (SQLCipher database, D33); unit tests use in-memory fakes.
 */

/** Raw SMS (source of truth), their derived events and the review queue. */
interface SmsStore {
    suspend fun raw(id: RawSmsId): RawSms?

    suspend fun rawMany(ids: List<RawSmsId>): List<RawSms>

    /** False when a message with the same id is already stored. */
    suspend fun insertRawIfAbsent(sms: RawSms): Boolean

    suspend fun updateRaw(sms: RawSms)

    suspend fun rawWithStatus(vararg statuses: ParseStatus): List<RawSms>

    suspend fun rawParsedByTemplates(templateIds: Collection<String>): List<RawSms>

    /** Replaces every event derived from [id] (parse or re-parse). */
    suspend fun replaceEvents(id: RawSmsId, events: List<Event>)

    suspend fun reviewItem(id: RawSmsId): ReviewItem?

    suspend fun openReviewItems(vararg reasons: ReviewReason): List<ReviewItem>

    /** Queues or re-queues; an existing item keeps createdAt and counts one more attempt. */
    suspend fun enqueueReview(item: ReviewItem): ReviewItem

    suspend fun resolveReview(id: RawSmsId, resolution: ReviewResolution, at: Instant)
}

/** The phone's templates and their local state (template-format.md section 10). */
interface SmsTemplateStore {
    suspend fun forSender(senderKey: String): List<StoredTemplate>

    /** Stores a template the backend wrote for this phone (status candidate, D55), keeping any local state. */
    suspend fun storeCandidate(template: SmsTemplate, now: Instant)

    suspend fun recordMatch(templateId: String, receivedAt: Instant)

    /** Template dataset version fully applied (D52); goes into ParserVersion.templateSet. */
    suspend fun templateSetVersion(): Long

    suspend fun withdrawnIds(): List<String>
}

interface InstrumentStore {
    suspend fun all(): List<Instrument>

    suspend fun find(issuerId: String, kind: InstrumentKind, last4: String): Instrument?

    /** Throws when an instrument with the same identity (issuer, kind, last4) exists. */
    suspend fun insert(instrument: Instrument)

    suspend fun save(instrument: Instrument)
}

/** Shown when SMS reveal a card or account the phone did not know: the user maps it to a catalog product. */
fun interface NewInstrumentNotifier {
    fun onDiscovered(instrument: Instrument)
}

/** Where the inbox backfill has got to: the largest inbox `_id` handed to the pipeline. */
interface BackfillCursorStore {
    fun lastRowId(): Long

    fun setLastRowId(rowId: Long)

    /** Running totals of the backfill, for the setup screen. Ids and counts only, nothing personal. */
    fun stats(): BackfillStats

    fun setStats(stats: BackfillStats)
}

/** Counts of what the backfill did so far. */
data class BackfillStats(
    val read: Int = 0,
    val accepted: Int = 0,
    val parsed: Int = 0,
    val deferred: Int = 0,
    val queued: Int = 0,
    val finished: Boolean = false,
) {
    operator fun plus(o: BackfillStats) = BackfillStats(
        read + o.read, accepted + o.accepted, parsed + o.parsed, deferred + o.deferred, queued + o.queued, o.finished,
    )
}
