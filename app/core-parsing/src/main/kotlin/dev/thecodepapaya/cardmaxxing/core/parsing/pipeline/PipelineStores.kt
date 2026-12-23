package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate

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

    /** The review item for a message, resolved or not; null if it was never queued. */
    suspend fun reviewItem(id: RawSmsId): ReviewItem?

    /**
     * Upsert [sms] (status PARSED), replace every event derived from it with [events], and, when [resolvedReview] is
     * not null, store that resolved review item.
     */
    suspend fun saveParsed(sms: RawSms, events: List<Event>, resolvedReview: ReviewItem?)

    /** Upsert [sms] (status IN_REVIEW), delete every event derived from it, and upsert [item]. */
    suspend fun saveQueued(sms: RawSms, item: ReviewItem)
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
     */
    suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState)
}
