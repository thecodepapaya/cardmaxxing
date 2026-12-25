package dev.thecodepapaya.cardmaxxing.pack

import android.util.Log
import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import java.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Chooses and stores the active pack (data-pack.md section 8). The encrypted database holds the active pack and the one
 * before it; the pack in the app is active while it is the newest that holds. [current] switches only after the database has.
 */
class PackStore(
    private val data: DataModule,
    private val current: CurrentPack,
    private val keys: CatalogKeys,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val bundled: Pack = current.bundled
    private val loading = Mutex()
    private var loaded = false

    /**
     * Once per process, before anything is parsed, sent or synced: the newest stored pack that holds becomes active, unless
     * the app brought a newer one. Stored packs that do not hold are deleted; the next sync downloads the newest again.
     */
    suspend fun load() = loading.withLock {
        if (loaded) return@withLock
        val stored = data.packs.versions().takeWhile { it >= bundled.version }.firstNotNullOfOrNull { read(it) }
        val active = stored ?: bundled
        data.database.withWriteTransaction {
            if (stored == null) data.packs.keepOnly(emptyList(), emptySet())
            // The hash as well: a debug build's bundled pack changes its templates and keeps its version.
            val applied = data.syncState.packApplied()[PackPart.TEMPLATES.id]
            if (data.syncState.packVersion() != active.version || applied != active.sha256(PackPart.TEMPLATES)) use(active)
        }
        current.switchTo(active)
        loaded = true
    }

    /** Stores a downloaded pack whose signature and parts have been checked, with all its parts, and makes it the active one. */
    suspend fun activate(signed: ByteArray, pack: Pack) {
        val previous = current.pack
        data.database.withWriteTransaction {
            data.packs.put(pack.version, signed, pack.entries.entries.associate { (part, entry) -> entry.sha256 to pack.bytes(part) }, clock.instant())
            use(pack)
            data.packs.keepOnly(listOf(pack.version, previous.version), (pack.entries.values + previous.entries.values).mapTo(HashSet()) { it.sha256 })
        }
        current.switchTo(pack)
    }

    /** The bytes with this hash when the phone has them, so they are not downloaded. Damaged ones are not had. */
    suspend fun part(sha256: String): ByteArray? =
        bundled.entries.entries.firstOrNull { it.value.sha256 == sha256 }?.let { bundled.bytes(it.key) }
            ?: data.packs.part(sha256)?.takeIf { Pack.sha256(it) == sha256 }

    /** Every part is decoded too: an app update may read a part more strictly than the version that stored it. */
    private suspend fun read(version: Long): Pack? = try {
        val manifest = PackManifest.verify(data.packs.signed(version) ?: throw PackException("signed_file", "not stored"), keys)
        if (manifest.version != version) throw PackException("manifest", "another version than stored")
        Pack.of(manifest) { _, entry -> data.packs.part(entry.sha256) }.check()
    } catch (e: PackException) {
        Log.w(TAG, "stored pack $version dropped: ${e.message}")
        data.packs.delete(version)
        null
    }

    /** Applies the templates of [pack] and records it as active. In the caller's transaction. */
    private suspend fun use(pack: Pack) {
        val held = data.templates.all().associate { it.template.id to it.template }
        val changes = pack.templates.changesTo(held, fallback = pack.version < data.syncState.packVersion())
        if (changes.conflicts.isNotEmpty()) Log.w(TAG, "templates kept as stored, a fixed property differs: ${changes.conflicts}")
        data.templates.upsert(changes.upserts, clock.instant())
        data.syncState.setPackVersion(pack.version)
    }

    private companion object {
        const val TAG = "PackStore"
    }
}
