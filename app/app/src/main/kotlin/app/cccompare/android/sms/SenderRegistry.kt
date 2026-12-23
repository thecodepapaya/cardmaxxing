package app.cccompare.android.sms

import app.cccompare.core.model.catalog.Sender
import app.cccompare.core.ports.SenderFilter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the current [SenderFilter] built from the active catalog's sender registry, rebuilt when the installed
 * catalog version changes. Until a catalog is installed the filter accepts nothing, so nothing is stored.
 *
 * [installedVersion] must be cheap (a sync_state read); [loadSenders] may verify and decode the snapshot and is
 * called only when the version moved.
 */
class SenderRegistry(
    private val installedVersion: suspend () -> Long?,
    private val loadSenders: suspend () -> List<Sender>?,
) {
    @Volatile
    private var filter: SenderFilter = RegistrySenderFilter.EMPTY

    @Volatile
    private var loadedVersion: Long? = null
    private val mutex = Mutex()

    /** The filter as of the last [refresh]. */
    fun current(): SenderFilter = filter

    /** Rebuilds the filter if the installed catalog changed since the last load. A failed load keeps the old filter. */
    suspend fun refresh() = mutex.withLock {
        val version = try {
            installedVersion()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withLock
        }
        if (version == null || version == loadedVersion) return@withLock
        val senders = try {
            loadSenders()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return@withLock
        filter = RegistrySenderFilter(senders)
        loadedVersion = version
    }
}
