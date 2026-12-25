package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.data.repository.SyncStateRepository
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackException
import dev.thecodepapaya.cardmaxxing.pack.PackManifest
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import java.io.IOException
import java.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PackSyncResult {
    data class UpToDate(val version: Long) : PackSyncResult

    data class Installed(val version: Long) : PackSyncResult

    /** Downloaded and refused whole; the active pack stays. Trying again soon does not help. */
    data class Refused(val reason: String) : PackSyncResult

    /** Network failure; nothing changed, worth trying again soon. */
    data class Failed(val cause: IOException) : PackSyncResult
}

/**
 * The daily sync (data-pack.md section 8): the signed manifest, the parts whose hash the phone does not have, every check,
 * then all of it at once or nothing. A database failure is thrown; it leaves everything as it was.
 */
class PackSync(
    private val client: ApiClient,
    private val keys: CatalogKeys,
    private val current: CurrentPack,
    private val store: PackStore,
    private val state: SyncStateRepository,
    /** Sets off what the new pack's changed parts ask for. */
    private val onInstalled: suspend () -> Unit,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** One run at a time in the process: the first-launch, the daily and an asked-for run may meet. The one that waited finds nothing new. */
    suspend fun run(): PackSyncResult = RUN_LOCK.withLock {
        store.load()
        val result = try {
            sync()
        } catch (e: PackException) {
            PackSyncResult.Refused(e.message.orEmpty())
        } catch (e: ApiProtocolException) {
            // Longer than the manifest allows: not the bytes that were signed.
            PackSyncResult.Refused(e.message.orEmpty())
        } catch (e: IOException) {
            PackSyncResult.Failed(e)
        }
        if (result is PackSyncResult.Installed) onInstalled()
        if (result !is PackSyncResult.Failed) state.setLastDailySyncAt(clock.instant())
        result
    }

    private suspend fun sync(): PackSyncResult {
        val active = current.pack.version
        val signed = client.packManifest(active) ?: return PackSyncResult.UpToDate(active)
        val manifest = PackManifest.verify(signed, keys)
        if (manifest.version <= active) return PackSyncResult.UpToDate(active)
        val pack = Pack.of(manifest) { _, entry -> store.part(entry.sha256) ?: client.packPart(entry.sha256, entry.size) }.check()
        store.activate(signed, pack)
        return PackSyncResult.Installed(pack.version)
    }

    private companion object {
        val RUN_LOCK = Mutex()
    }
}
