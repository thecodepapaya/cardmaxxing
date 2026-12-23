package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant

class FakeCatalogStore(var active: Long? = null) : CatalogStore {
    val installs = mutableListOf<Pair<Long, ByteArray>>()
    var previous: Long? = null

    override suspend fun installedVersion(): Long? = active

    override suspend fun install(bytes: ByteArray, envelope: SignatureEnvelope, snapshot: CatalogSnapshot, installedAt: Instant) {
        installs += snapshot.snapshotVersion to bytes
        previous = active
        active = snapshot.snapshotVersion
    }
}

class FakeTemplateStore(var version: Long = 0) : TemplateStore {
    val records = LinkedHashMap<String, SmsTemplate>()
    val firstSeen = HashMap<String, Instant>()
    var applyCalls = 0

    override suspend fun datasetVersion(): Long = version

    override suspend fun stored(ids: Collection<String>): Map<String, SmsTemplate> = ids.mapNotNull { id -> records[id]?.let { id to it } }.toMap()

    override suspend fun apply(upserts: List<SmsTemplate>, datasetVersion: Long, now: Instant) {
        applyCalls++
        upserts.forEach { storeDirect(it, now) }
        version = datasetVersion
    }

    override suspend fun storeDirect(template: SmsTemplate, now: Instant) {
        records[template.id] = template
        firstSeen.putIfAbsent(template.id, now)
    }
}

class FakeSyncState : SyncStateStore {
    var last: Instant? = null

    override suspend fun lastDailySyncAt(): Instant? = last

    override suspend fun setLastDailySyncAt(at: Instant) {
        last = at
    }
}

/** Synthetic template records; no real bank text. */
object Templates {
    fun json(id: String, version: Long, status: String = "active", pattern: String = "^Paid Rs\\\\.(?<amt>[0-9,]+) card (?<card>[0-9]{4})$", senders: String = "\"TSTBNK\"") = """
        {"format_version":1,"id":"$id","version":$version,"senders":[$senders],"event_type":"spend","rail":"card",
         "funding_source":"credit_card","pattern":"$pattern",
         "fields":{"amount":{"group":"amt"},"card_last4":{"group":"card"}},
         "priority":100,"status":"$status","origin":"curated"}
    """.trimIndent()

    fun page(maxVersion: Long, next: Long, hasMore: Boolean, vararg templates: String) =
        """{"max_version":$maxVersion,"next_since_version":$next,"has_more":$hasMore,"templates":[${templates.joinToString(",")}]}"""
}
