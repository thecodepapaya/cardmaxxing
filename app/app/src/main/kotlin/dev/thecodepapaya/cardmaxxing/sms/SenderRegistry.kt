package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CurrentHeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.HeaderClasses
import dev.thecodepapaya.cardmaxxing.core.ports.LearnedSenders
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The phone's sender directory (phone-data-model.md 8.5, P34), held in memory: the installed catalog's sender
 * registry, the senders named by stored templates that are not withdrawn, and the senders this phone learned. It is
 * rebuilt when a catalog is installed, when the stored templates change and when a sender is learned.
 *
 * It works with none of the three: a phone with no catalog, no templates and nothing learned has an empty directory,
 * in which every business header is `Unknown` and the admission gate decides. So reading messages never waits for the
 * card list.
 *
 * [filter] is a stable [SenderFilter] that always answers from the latest directory, so the parse pipeline can be built
 * once. [learned] is the [LearnedSenders] to give the pipeline: it stores through [learnedStore] and puts a new key in
 * the directory at once, so the next message from that sender is known.
 *
 * [installedVersion] and [templateSetVersion] must be cheap (a `sync_state` read each); [loadSenders] and
 * [loadTemplateKeys] are called only when their version moved, or after [templatesChanged]. A load that fails keeps
 * what was loaded before and is tried again at the next [refresh].
 */
class SenderRegistry(
    private val installedVersion: suspend () -> Long?,
    private val loadSenders: suspend () -> List<Sender>?,
    private val templateSetVersion: suspend () -> Long = { 0L },
    /** Keys named in `senders` of the stored templates that are not withdrawn. */
    private val loadTemplateKeys: suspend () -> Set<String> = { emptySet() },
    private val learnedStore: LearnedSenders? = null,
    /** The senders the user refused by hiding their cards (8.5): read at every [refresh], so it follows what is hidden. */
    private val loadRefused: suspend () -> Set<String> = { emptySet() },
    /**
     * A catalog was loaded that the directory did not have: cards found under `sender:<KEY>` take the issuer the
     * catalog now names for KEY (8.7, "Merge"). When it throws, the catalog counts as not loaded and the next
     * [refresh] tries again.
     */
    private val onCatalog: suspend (List<Sender>) -> Unit = {},
    /**
     * The directory knows a key it did not know: the inbox has to be read once more for it (8.1). `learned`: it was only
     * learned by this phone, so that read can wait for others like it.
     */
    private val onGrew: (learned: Boolean) -> Unit = {},
    /**
     * The operators' header list by class (8.5): a header it gives to a business that is no bank is never read as an
     * unknown sender. The packaged list is read on first use, not here.
     */
    private val headerClasses: HeaderClasses = CurrentHeaderClasses.shared,
) {
    /** Everything the directory was built from, swapped as one so readers never see a mix of two states. */
    private inner class Loaded(
        val catalogVersion: Long?,
        val senders: List<Sender>,
        /** Null until the template senders were read once. */
        val templateVersion: Long?,
        val templateKeys: Set<String>,
        val learnedKeys: Set<String>,
        val refusedKeys: Set<String> = emptySet(),
    ) {
        val filter = DirectorySenderFilter.of(senders, templateKeys, learnedKeys, headerClasses)
        val listedKeys: Set<String> = senders.filter { it.kind != SenderKind.PROMOTIONAL }.mapTo(HashSet()) { it.key }
    }

    @Volatile
    private var loaded = Loaded(null, emptyList(), null, emptySet(), emptySet())

    @Volatile
    private var templatesDirty = false
    private val mutex = Mutex()

    /** True once a catalog's sender registry is in the directory. Reading messages does not need it. */
    val hasCatalog: Boolean get() = loaded.catalogVersion != null

    /** Every key the directory answers `Known` for. When it grows, the inbox is read once more (8.1). */
    fun knownKeys(): Set<String> = loaded.filter.knownKeys

    /** True when the installed catalog lists [key] as a transactional or service sender (EventOrigin.listed). */
    fun isListed(key: String): Boolean = key in loaded.listedKeys

    /** True when [key] is known only because this phone learned it. */
    fun isLearned(key: String): Boolean = loaded.let { key in it.learnedKeys && key !in it.listedKeys && key !in it.templateKeys }

    /** Answers from the directory as of the last [refresh] or learned sender. */
    val filter: SenderFilter = object : SenderFilter {
        override fun parse(header: String): SenderHeader? = loaded.filter.parse(header)

        override fun normalise(header: String): String? = loaded.filter.normalise(header)

        override fun classify(header: String): SenderVerdict = loaded.filter.classify(header)
    }

    /**
     * What the pipeline remembers admitted senders through. A key that could not be stored is not in the directory, and
     * neither is one the user refused by hiding its cards (8.5).
     */
    val learned: LearnedSenders = object : LearnedSenders {
        override suspend fun keys(): Set<String> = checkNotNull(learnedStore) { "no learned-sender store" }.keys()

        override suspend fun isRefused(key: String): Boolean = key in loaded.refusedKeys

        override suspend fun learn(key: String, seenAt: Instant): Boolean {
            val store = checkNotNull(learnedStore) { "no learned-sender store" }
            val new = store.learn(key, seenAt)
            val grew = mutex.withLock {
                val now = loaded
                if (key in now.learnedKeys || key in now.refusedKeys || key !in store.keys()) return@withLock false
                val next = Loaded(now.catalogVersion, now.senders, now.templateVersion, now.templateKeys, now.learnedKeys + key, now.refusedKeys)
                loaded = next
                !now.filter.knownKeys.containsAll(next.filter.knownKeys)
            }
            if (grew) notifyGrew(learned = true)
            return new
        }
    }

    /** Stored templates were added, changed or withdrawn outside a sync (a template the backend wrote for one message). */
    fun templatesChanged() {
        templatesDirty = true
    }

    /**
     * Brings the directory up to date with the installed catalog, the stored templates and the learned senders. Cheap
     * when nothing changed. Call it before any message is handled.
     */
    suspend fun refresh() {
        var learnedOnly = false
        val grew = mutex.withLock {
            val before = loaded
            var catalogVersion = before.catalogVersion
            var senders = before.senders
            val version = guarded { installedVersion() }
            if (version != null && version != before.catalogVersion) {
                val fresh = guarded { loadSenders() }
                if (fresh != null && guarded { onCatalog(fresh).let { true } } == true) {
                    catalogVersion = version
                    senders = fresh
                }
            }

            var templateVersion = before.templateVersion
            var templateKeys = before.templateKeys
            val dirty = templatesDirty
            val setVersion = guarded { templateSetVersion() }
            if (setVersion != null && (dirty || setVersion != before.templateVersion)) {
                templatesDirty = false
                val fresh = guarded { loadTemplateKeys() }
                if (fresh != null) {
                    templateVersion = setVersion
                    templateKeys = fresh
                } else if (dirty) {
                    templatesDirty = true
                }
            }

            // Read every time: hiding a card refuses its sender, and showing it again takes the sender back (8.5).
            val refusedKeys = guarded { loadRefused() } ?: before.refusedKeys
            val learnedKeys = learnedStore?.let { store -> guarded { store.keys() - refusedKeys } } ?: before.learnedKeys

            val unchanged = catalogVersion == before.catalogVersion && senders === before.senders &&
                templateVersion == before.templateVersion && templateKeys == before.templateKeys &&
                learnedKeys == before.learnedKeys && refusedKeys == before.refusedKeys
            if (unchanged) return@withLock false
            val next = Loaded(catalogVersion, senders, templateVersion, templateKeys, learnedKeys, refusedKeys)
            loaded = next
            learnedOnly = senders === before.senders && templateKeys == before.templateKeys
            !before.filter.knownKeys.containsAll(next.filter.knownKeys)
        }
        if (grew) notifyGrew(learnedOnly)
    }

    private fun notifyGrew(learned: Boolean) {
        try {
            onGrew(learned)
        } catch (e: Exception) {
            Log.w(TAG, "directory change not announced: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "sender directory not refreshed: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "SenderRegistry"
    }
}
