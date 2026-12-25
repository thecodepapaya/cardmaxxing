package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CurrentBankSenders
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
 * registry, the senders named by stored templates that are not withdrawn, the senders this phone learned and, under
 * them, the banks' headers the app ships ([bankSenders], D104). It is rebuilt when a catalog is installed, when the stored templates change and when a sender is learned.
 *
 * It works with none of the first three: a phone with no catalog, no templates and nothing learned knows the bundled
 * banks' headers, and every other business header is `Unknown` and the admission gate decides. So reading messages never waits for the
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
     * A catalog was loaded that the directory did not have, or what the bank-sender list adds to it changed (always at
     * the first [refresh] of a process): cards found under `sender:<KEY>` take the issuer now named for KEY (8.7,
     * "Merge"). Given the catalog's senders and the list's header to issuer id. When it throws, neither counts as
     * loaded and the next [refresh] tries again.
     */
    private val onListed: suspend (List<Sender>, Map<String, String>) -> Unit = { _, _ -> },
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
    /** The banks' headers the app ships (8.5, D104), asked for at every [refresh]: the packaged file is read at the first one. */
    private val bankSenders: () -> BankSenderList = { CurrentBankSenders.shared.list },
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
        /** What the bank-sender list adds: header to issuer id. */
        val bankIssuers: Map<String, String> = emptyMap(),
        /** The list [bankIssuers] came from, and the refused learned senders it was made without. */
        val bankList: BankSenderList = BankSenderList.EMPTY,
        val bankWithout: Set<String> = emptySet(),
    ) {
        val filter = DirectorySenderFilter.of(senders, templateKeys, learnedKeys, headerClasses, bankIssuers)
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

    /** True when the installed catalog lists [key] as a transactional or service sender, or the bank-sender list names its bank (EventOrigin.listed). */
    fun isListed(key: String): Boolean = loaded.let { key in it.listedKeys || key in it.bankIssuers }

    /** True when [key] is known only because this phone learned it. */
    fun isLearned(key: String): Boolean = loaded.let { key in it.learnedKeys && key !in it.listedKeys && key !in it.templateKeys }

    /** True when no catalog or template names [key], only this phone or the bank-sender list: its messages are tested (8.5). */
    fun isTested(key: String): Boolean = isLearned(key) || loaded.let { key in it.bankIssuers && key !in it.templateKeys }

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
                val next = Loaded(now.catalogVersion, now.senders, now.templateVersion, now.templateKeys, now.learnedKeys + key, now.refusedKeys, now.bankIssuers, now.bankList, now.bankWithout)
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
            var bankIssuers = before.bankIssuers
            var bankList = before.bankList
            var bankWithout = before.bankWithout
            val version = guarded { installedVersion() }
            val newVersion = version != null && version != before.catalogVersion
            val fresh = if (newVersion) guarded { loadSenders() } else null
            // Read every time: hiding a card refuses its sender, and showing it again takes the sender back (8.5).
            var refused = guarded { loadRefused() }
            val everLearned = learnedStore?.let { store -> guarded { store.keys() } }

            // A learned sender the user refused stays refused: the file does not take it back (8.5). While a catalog waits
            // to be read nobody knows what it says about a bank, so the list says nothing new either.
            val without = if (learnedStore == null) emptySet() else everLearned?.let { keys -> refused?.let(keys::intersect) }
            val unread = without == null || (newVersion && fresh == null)
            val list = if (unread) before.bankList else bankSenders()
            val leftOut = if (unread) before.bankWithout else without.orEmpty()
            if (fresh != null || list !== before.bankList || leftOut != before.bankWithout) {
                val catalog = fresh ?: senders
                val banks = list.under(catalog, leftOut)
                if (guarded { onListed(catalog, banks).let { true } } == true) {
                    if (fresh != null) catalogVersion = version
                    senders = catalog
                    bankIssuers = banks
                    bankList = list
                    bankWithout = leftOut
                    // Which senders count may have changed with it.
                    refused = guarded { loadRefused() } ?: refused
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

            val refusedKeys = refused ?: before.refusedKeys
            val learnedKeys = everLearned?.minus(refusedKeys) ?: before.learnedKeys

            val unchanged = catalogVersion == before.catalogVersion && senders === before.senders &&
                templateVersion == before.templateVersion && templateKeys == before.templateKeys &&
                learnedKeys == before.learnedKeys && refusedKeys == before.refusedKeys &&
                bankIssuers === before.bankIssuers && bankList === before.bankList && bankWithout == before.bankWithout
            if (unchanged) return@withLock false
            val next = Loaded(catalogVersion, senders, templateVersion, templateKeys, learnedKeys, refusedKeys, bankIssuers, bankList, bankWithout)
            loaded = next
            learnedOnly = senders === before.senders && templateKeys == before.templateKeys && before.bankIssuers.keys.containsAll(bankIssuers.keys)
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
