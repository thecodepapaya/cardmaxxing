package app.cccompare.android.sms

import app.cccompare.core.model.catalog.Sender
import app.cccompare.core.parsing.detect.RegistrySenderFilter
import app.cccompare.core.parsing.detect.SenderLookup
import app.cccompare.core.ports.SenderFilter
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
    @Volatile
    private var current: RegistrySenderFilter = RegistrySenderFilter(emptyList())

    @Volatile
    private var loadedVersion: Long? = null
    private val mutex = Mutex()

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
            if (version == loadedVersion) return
            val senders = guarded { loadSenders() } ?: return
            current = RegistrySenderFilter(senders)
            loadedVersion = version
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
