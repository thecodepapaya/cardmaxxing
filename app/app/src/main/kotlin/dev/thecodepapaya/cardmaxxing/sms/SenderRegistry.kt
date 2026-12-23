package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.RegistrySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.SenderLookup
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the sender filter (D18) built from the active catalog's sender registry, rebuilt when the installed catalog
 * version changes. Until a catalog is installed the filter accepts nothing, so nothing is stored.
 *
 * [filter] is a stable [SenderFilter] that always delegates to the latest registry, so the parse pipeline can be
 * built once. [installedVersion] must be cheap (a sync_state read); [loadSenders] may verify and decode the snapshot
 * and is called only when the version moved.
 */
class SenderRegistry(
    private val installedVersion: suspend () -> Long?,
    private val loadSenders: suspend () -> List<Sender>?,
) {
    /** The filter and the keys it accepts, swapped together so readers never see a mix of two catalogs. */
    private class Loaded(val version: Long?, val filter: RegistrySenderFilter, val acceptedKeys: Set<String>?)

    @Volatile
    private var loaded = Loaded(null, RegistrySenderFilter(emptyList()), null)
    private val current: RegistrySenderFilter get() = loaded.filter
    private val mutex = Mutex()

    /** True once a registry has been loaded. Until then the filter rejects everything. */
    val isLoaded: Boolean get() = loaded.version != null

    /**
     * Keys of the non-promotional senders the filter accepts, or null while no registry is loaded. The backfill
     * must not advance its cursor while this is null, or it would skip the inbox for good.
     */
    fun acceptedSenderKeys(): Set<String>? = loaded.acceptedKeys

    /** Delegates to the registry as of the last [refresh]. Implements [SenderLookup] so promotional keys are told apart. */
    val filter: SenderFilter = object : SenderFilter, SenderLookup {
        override fun normalise(header: String): String? = current.normalise(header)

        override fun accept(header: String): Sender? = current.accept(header)

        override fun lookup(key: String): Sender? = current.lookup(key)
    }

    /** Rebuilds the filter if the installed catalog changed since the last load. A failed load keeps the old filter. */
    suspend fun refresh() {
        mutex.withLock {
            val version = guarded { installedVersion() } ?: return
            if (version == loaded.version) return
            val senders = guarded { loadSenders() } ?: return
            val keys = senders.filter { it.kind != SenderKind.PROMOTIONAL }.mapTo(HashSet()) { it.key }
            loaded = Loaded(version, RegistrySenderFilter(senders), keys)
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
