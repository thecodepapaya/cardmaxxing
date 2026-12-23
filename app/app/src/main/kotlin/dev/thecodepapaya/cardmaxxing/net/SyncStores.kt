package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant

/**
 * Persistence the sync code needs. The Room implementation lives with the data package (tables catalog_snapshots,
 * templates, template_senders, template_state, sync_state of phone-data-model section 10); the net package only
 * codes against these interfaces, so it runs in plain unit tests.
 */
interface CatalogStore {
    /** snapshot_version of the active snapshot, or null when none is installed yet. */
    suspend fun installedVersion(): Long?

    /**
     * catalog-schema.md section 6 step 8: in one transaction store the verified bytes and envelope, make them the
     * active snapshot, keep the previously active one as the fallback, and drop anything older.
     * Must be a no-op when [snapshot]'s version is not above the active one (a repeated install must not
     * replace the fallback with the same version).
     */
    suspend fun install(bytes: ByteArray, envelope: SignatureEnvelope, snapshot: CatalogSnapshot, installedAt: Instant)
}

interface TemplateStore {
    /** The template dataset version fully applied (template-format.md section 11), 0 before the first sync. */
    suspend fun datasetVersion(): Long

    /** Stored records for these ids; ids not stored are absent from the map. */
    suspend fun stored(ids: Collection<String>): Map<String, SmsTemplate>

    /**
     * In one transaction: upsert each record by id (replacing the record and its sender rows, keeping its
     * template_state; a new id gets first_seen_at = [now]), then set the dataset version to [datasetVersion].
     */
    suspend fun apply(upserts: List<SmsTemplate>, datasetVersion: Long, now: Instant)

    /**
     * D55: store a template returned directly to this phone (status candidate) without touching the dataset
     * version, so no feed record is skipped. Same upsert rules as [apply].
     */
    suspend fun storeDirect(template: SmsTemplate, now: Instant)
}

/** sync_state key "last_daily_sync_at". */
interface SyncStateStore {
    suspend fun lastDailySyncAt(): Instant?

    suspend fun setLastDailySyncAt(at: Instant)
}
