package dev.thecodepapaya.cardmaxxing.net

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant

/** [CatalogStore] over the data package. Installs only a newer version, and records it in sync_state. */
class RepositoryCatalogStore(private val data: DataModule) : CatalogStore {
    override suspend fun installedVersion(): Long? = data.catalog.active()?.version

    override suspend fun install(bytes: ByteArray, envelope: SignatureEnvelope, snapshot: CatalogSnapshot, installedAt: Instant) {
        data.database.withWriteTransaction {
            val active = data.catalog.active()?.version
            if (active != null && snapshot.snapshotVersion <= active) return@withWriteTransaction
            data.catalog.install(bytes, envelope, installedAt)
            data.syncState.setCatalogVersion(snapshot.snapshotVersion)
        }
    }
}

/** [TemplateStore] over the data package (template-format.md section 11 semantics; local state is kept). */
class RepositoryTemplateStore(private val data: DataModule) : TemplateStore {
    override suspend fun datasetVersion(): Long = data.syncState.templateSetVersion()

    override suspend fun stored(ids: Collection<String>): Map<String, SmsTemplate> =
        ids.mapNotNull { id -> data.templates.get(id)?.template }.associateBy { it.id }

    override suspend fun apply(upserts: List<SmsTemplate>, datasetVersion: Long, now: Instant) {
        data.database.withWriteTransaction {
            data.templates.upsert(upserts, now)
            data.syncState.setTemplateSetVersion(datasetVersion)
        }
    }

    override suspend fun storeDirect(template: SmsTemplate, now: Instant) = data.templates.upsert(listOf(template), now)
}

/** sync_state "last_daily_sync_at". */
class RepositorySyncStateStore(private val data: DataModule) : SyncStateStore {
    override suspend fun lastDailySyncAt(): Instant? = data.syncState.lastDailySyncAt()

    override suspend fun setLastDailySyncAt(at: Instant) = data.syncState.setLastDailySyncAt(at)
}
