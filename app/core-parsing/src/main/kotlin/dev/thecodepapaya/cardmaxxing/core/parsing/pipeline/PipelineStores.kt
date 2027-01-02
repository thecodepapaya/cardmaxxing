package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import java.time.Instant

/**
 * Persistence the parse pipeline needs for raw messages, their derived events and the review queue.
 * The Android data layer implements it over the SQLCipher Room database; tests use an in-memory fake.
 * Every write for one message must be atomic (one transaction).
 *
 * Not yet listed in phone-data-model.md section 8; it is this module's own persistence port.
 */
interface RawSmsStore {
    suspend fun find(id: RawSmsId): RawSms?

    /**
     * Step 4 of the parse order: store a likely-event message with status PENDING before any LLM or backend step.
     * Insert-or-ignore on the primary key: the receiver and the inbox backfill can process the same SMS at once, and
     * the second insert must neither fail nor overwrite the row (or its later status) written by the first.
     */
    suspend fun insertPending(sms: RawSms)

    /** Every stored message of one sender key, oldest first: what confirms a new sender (8.5). */
    suspend fun fromSender(senderKey: String): List<RawSms>

    /** The messages in review because the card or account they print is not known (INSTRUMENT_UNKNOWN), oldest first. */
    suspend fun waitingForInstrument(): List<RawSms>

    /**
     * Removes a message nothing was read from, with its review item. One that is parsed or dismissed by now stays.
     */
    suspend fun discard(id: RawSmsId)

    /** The review item for a message, resolved or not; null if it was never queued. */
    suspend fun reviewItem(id: RawSmsId): ReviewItem?

    /**
     * Upsert [sms] (status PARSED), replace every event derived from it with [events], and resolve the message's open
     * review item, if it has one now (another run may have queued it since this one read it), as parsed at [at].
     * [readAs] is the message as this run read it. When the user has settled the stored one since ([settledByUser]),
     * nothing is written and the result is false. The check and the writes are one transaction.
     */
    suspend fun saveParsed(sms: RawSms, events: List<Event>, at: Instant, readAs: RawSms): Boolean

    /**
     * Upsert [sms] (status IN_REVIEW), delete every event derived from it, and upsert [item]. [readAs] is the message
     * as this run read it and [readItem] its review item then. When the stored message has been parsed or dismissed
     * since ([supersedes]), or the user has said "Not now" to sending it since ([declinedSince]), nothing is written
     * and the result is false. The check and the writes are one transaction.
     */
    suspend fun saveQueued(sms: RawSms, item: ReviewItem, readAs: RawSms, readItem: ReviewItem?): Boolean

    companion object {
        /** True when [now], the stored message, is parsed or dismissed and is not what the run started from ([readAs]). */
        fun supersedes(now: RawSms?, readAs: RawSms): Boolean =
            now != null && (now.status == ParseStatus.PARSED || now.status == ParseStatus.DISMISSED) && changed(now, readAs)

        /**
         * True when the user dismissed [now], the stored message, or entered it by hand, after the run read it as
         * [readAs]: a parse must not undo that. A newer parse may still replace an older one.
         */
        fun settledByUser(now: RawSms?, readAs: RawSms): Boolean =
            now != null && (now.status == ParseStatus.DISMISSED || now.parsedBy == ParsedBy.MANUAL) && changed(now, readAs)

        /** True when [now], the stored review item, is open and declined, and was not when the run read it as [readItem]. */
        fun declinedSince(now: ReviewItem?, readItem: ReviewItem?): Boolean = isDeclined(now) && !isDeclined(readItem)

        private fun isDeclined(item: ReviewItem?): Boolean =
            item != null && item.resolvedAt == null && item.reason == ReviewReason.UPLOAD_DECLINED

        private fun changed(now: RawSms, readAs: RawSms): Boolean =
            now.status != readAs.status || now.parsedBy != readAs.parsedBy || now.templateId != readAs.templateId ||
                now.lastParsedAt != readAs.lastParsedAt
    }
}

/**
 * The phone's template set and its local state (template-format.md sections 10 and 11).
 * Not yet listed in phone-data-model.md section 8; it is this module's own persistence port.
 */
interface TemplateRepository {
    /** Every stored template with its local state, retired and withdrawn ones included. */
    suspend fun templates(): List<StoredTemplate>

    /** The template dataset version fully applied (D52). A directly returned candidate does not advance it. */
    suspend fun templateSetVersion(): Long

    suspend fun saveState(state: TemplateLocalState)

    /**
     * D55: store a template the backend wrote for this phone, as returned, with its local state: fresh for a new id,
     * the existing state (same firstSeenAt) when a newer version of a known id replaces the stored one.
     * [askedBy] is the sender key it was asked for. The server may name that sender in the answer only, so it stays
     * with the template through later syncs until a synced version names it (8.1).
     */
    suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState, askedBy: String)
}
