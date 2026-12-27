package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.pack.WalletDirectory
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.HeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.wallet.Wallets
import dev.thecodepapaya.cardmaxxing.core.ports.LearnedSenders
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.pack.Pack
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The phone's sender directory (phone-data-model.md 8.5, P34), held in memory: the sender registry of the active pack's
 * catalog, the senders named by stored templates that are not withdrawn, the senders this phone learned and, under them,
 * the pack's list of banks' headers (D104) and its wallets' (P95). It is rebuilt when the pack changes, when the stored templates change and
 * when a sender is learned. A header in none of them is `Unknown` and the admission gate decides.
 *
 * [filter] is a stable [SenderFilter] that always answers from the latest directory, so the parse pipeline can be built
 * once. [learned] is the [LearnedSenders] to give the pipeline: it stores through [learnedStore] and puts a new key in
 * the directory at once, so the next message from that sender is known.
 *
 * [templateSetVersion] must be cheap (a `sync_state` read); [loadTemplateKeys] is called only when it moved, or after
 * [templatesChanged]. A load that fails keeps what was loaded before and is tried again at the next [refresh].
 */
class SenderRegistry(
    private val pack: () -> Pack,
    private val templateSetVersion: suspend () -> Long = { 0L },
    /** Keys named in `senders` of the stored templates that are not withdrawn. */
    private val loadTemplateKeys: suspend () -> Set<String> = { emptySet() },
    private val learnedStore: LearnedSenders? = null,
    /** The senders the user refused by hiding their cards (8.5): read at every [refresh], so it follows what is hidden. */
    private val loadRefused: suspend () -> Set<String> = { emptySet() },
    /** The provider ids of the wallets the user hid (P95): read at every [refresh], like [loadRefused]. */
    private val loadHiddenWallets: suspend () -> Set<String> = { emptySet() },
    /**
     * Another pack is active, or what its bank-sender list adds to its catalog changed (always at the first [refresh] of a
     * process): cards found under `sender:<KEY>` take the issuer now named for KEY (8.7, "Merge"). Given the pack and the
     * list's header to issuer id. When it throws, the change does not count as loaded and the next [refresh] tries again.
     */
    private val onListed: suspend (Pack, Map<String, String>) -> Unit = { _, _ -> },
    /**
     * The directory knows a key it did not know: the inbox has to be read once more for it (8.1). `learned`: it was only
     * learned by this phone, so that read can wait for others like it.
     */
    private val onGrew: (learned: Boolean) -> Unit = {},
) {
    /** What one pack gives the directory; [without] are the refused learned senders its bank list was taken without. */
    private class Listed(val pack: Pack?, val banks: Map<String, String>, val without: Set<String>) {
        val senders: List<Sender> = pack?.catalog?.senders.orEmpty()

        /** Without the promotional ones: those are in [banks]. */
        val keys: Set<String> = senders.filter { it.kind != SenderKind.PROMOTIONAL }.mapTo(HashSet()) { it.key }
        val classes: HeaderClasses = pack?.senderHeaders ?: HeaderClasses { null }
        val wallets: WalletDirectory = pack?.wallets ?: WalletDirectory.NONE
    }

    /** Everything the directory was built from, swapped as one so readers never see a mix of two states. */
    private data class Loaded(
        val listed: Listed,
        /** Null until the template senders were read once. */
        val templateVersion: Long?,
        val templateKeys: Set<String>,
        val learnedKeys: Set<String>,
        val refusedKeys: Set<String>,
        val hiddenWallets: Set<String>,
    ) {
        val filter = DirectorySenderFilter.of(listed.senders, templateKeys, learnedKeys, listed.classes, listed.banks, listed.wallets.headers)
        val wallets = Wallets(listed.wallets, hiddenWallets)

        /** Without the headers of a hidden wallet: they come back when it is shown again, and the inbox is read for what they wrote meanwhile. */
        val knownKeys: Set<String> = filter.knownKeys.filterTo(HashSet()) { key -> listed.wallets.providersFor(key).none { it.id in hiddenWallets } }
        val walletKeys: Set<String> = listed.wallets.headers intersect knownKeys
    }

    @Volatile
    private var loaded = Loaded(Listed(null, emptyMap(), emptySet()), null, emptySet(), emptySet(), emptySet(), emptySet())

    @Volatile
    private var templatesDirty = false
    private val mutex = Mutex()

    /** Every key the directory answers `Known` for, but those of a hidden wallet. When it grows, the inbox is read once more (8.1). */
    fun knownKeys(): Set<String> = loaded.knownKeys

    /** The wallets a message can be about, of the same state [filter] answers from. */
    fun wallets(): Wallets = loaded.wallets

    /** True when the catalog lists [key] as a sender of any kind, or the bank-sender list names its bank (EventOrigin.listed). */
    fun isListed(key: String): Boolean = loaded.listed.let { key in it.keys || key in it.banks }

    /** True when [key] is known only because this phone learned it. */
    fun isLearned(key: String): Boolean = loaded.let { key in it.learnedKeys && key !in it.listed.keys && key !in it.templateKeys && key !in it.listed.wallets.headers }

    /** True when every message of [key] is tested (8.5): it is learned, on the bank-sender or wallet list, or promotional in the catalog. */
    fun isTested(key: String): Boolean =
        (loaded.filter.classify(key) as? SenderVerdict.Known)?.standing in TESTED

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
                val next = now.copy(learnedKeys = now.learnedKeys + key)
                loaded = next
                !now.knownKeys.containsAll(next.knownKeys)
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
     * Brings the directory up to date with the active pack, the stored templates and the learned senders. Cheap
     * when nothing changed. Call it before any message is handled.
     */
    suspend fun refresh() {
        var learnedOnly = false
        val grew = mutex.withLock {
            val before = loaded
            var listed = before.listed
            // Read every time: hiding a card refuses its sender, and showing it again takes the sender back (8.5).
            var refused = guarded { loadRefused() }
            val everLearned = learnedStore?.let { store -> guarded { store.keys() } }

            // A learned sender the user refused stays refused: the bank list does not take it back (8.5). While that cannot
            // be read, nothing new is taken from the pack.
            val without = if (learnedStore == null) emptySet() else everLearned?.let { keys -> refused?.let(keys::intersect) }
            val now = pack()
            if (without != null && (now !== listed.pack || without != listed.without)) {
                val banks = now.bankSenders.under(now.catalog.senders, without)
                if (guarded { onListed(now, banks).let { true } } == true) {
                    listed = Listed(now, banks, without)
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
            val hiddenWallets = guarded { loadHiddenWallets() } ?: before.hiddenWallets
            val learnedKeys = everLearned?.minus(refusedKeys) ?: before.learnedKeys

            val next = Loaded(listed, templateVersion, templateKeys, learnedKeys, refusedKeys, hiddenWallets)
            if (next == before) return@withLock false
            loaded = next
            learnedOnly = listed.senders === before.listed.senders && templateKeys == before.templateKeys &&
                before.listed.banks.keys.containsAll(listed.banks.keys) && before.walletKeys.containsAll(next.walletKeys)
            !before.knownKeys.containsAll(next.knownKeys)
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
        val TESTED = setOf(SenderStanding.LEARNED, SenderStanding.BANK_LIST, SenderStanding.WALLET)
    }
}
