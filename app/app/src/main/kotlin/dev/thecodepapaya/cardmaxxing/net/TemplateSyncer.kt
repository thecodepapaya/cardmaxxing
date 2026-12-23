package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import java.io.IOException
import java.time.Clock

sealed interface TemplateSyncResult {
    data class Applied(
        /** Dataset version stored after this sync. */
        val datasetVersion: Long,
        /** Records inserted or updated, ascending by version. Empty when nothing was newer. */
        val changed: List<SmsTemplate>,
        /** Ids among [changed] whose status is now withdrawn (their events must be re-parsed, D54). */
        val withdrawnIds: Set<String>,
        /** Ids whose immutable properties differed from the stored record; the stored record was kept. */
        val conflicts: Set<String>,
    ) : TemplateSyncResult

    data class Failed(val cause: IOException) : TemplateSyncResult
}

/**
 * D49, D52, template-format.md section 11. Sends the dataset version the phone has fully applied (0 on first
 * launch, which downloads the full set) and stores only records newer than what it holds:
 * - a record whose version is not above the stored record's version is ignored;
 * - a record whose immutable properties differ from the stored record under the same id is ignored and reported;
 * - candidates never come through the feed and are ignored if they do (D55);
 * - nothing is deleted, and local state (first_seen_at, last_matched_at) is kept by the store.
 * Records and the new dataset version are written in one transaction, so a failed sync leaves the old version.
 */
class TemplateSyncer(
    private val backend: TemplateBackend,
    private val store: TemplateStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun sync(): TemplateSyncResult {
        val since = store.datasetVersion()
        val feed = try {
            backend.fetchTemplates(since)
        } catch (e: IOException) {
            return TemplateSyncResult.Failed(e)
        }
        // Latest record per id, ignoring anything not newer than what we asked for and any candidate.
        val latest = LinkedHashMap<String, SmsTemplate>()
        for (t in feed.templates) {
            if (t.version <= since || t.status == TemplateStatus.CANDIDATE) continue
            val prev = latest[t.id]
            if (prev == null || t.version > prev.version) latest[t.id] = t
        }
        val stored = if (latest.isEmpty()) emptyMap() else store.stored(latest.keys)
        val upserts = ArrayList<SmsTemplate>()
        val conflicts = LinkedHashSet<String>()
        for (t in latest.values) {
            val old = stored[t.id]
            when {
                old == null -> upserts += t
                t.version <= old.version -> Unit
                !sameImmutable(old, t) -> conflicts += t.id
                else -> upserts += t
            }
        }
        upserts.sortBy { it.version }
        val newVersion = maxOf(since, feed.templateSetVersion)
        if (upserts.isNotEmpty() || newVersion != since) store.apply(upserts, newVersion, clock.instant())
        return TemplateSyncResult.Applied(
            datasetVersion = newVersion,
            changed = upserts,
            withdrawnIds = upserts.filter { it.status == TemplateStatus.WITHDRAWN }.map { it.id }.toSet(),
            conflicts = conflicts,
        )
    }

    companion object {
        /** True when everything except the mutable properties (version, senders, priority, status, description) is equal. */
        fun sameImmutable(a: SmsTemplate, b: SmsTemplate): Boolean = normalise(a) == normalise(b)

        private fun normalise(t: SmsTemplate): SmsTemplate =
            t.copy(version = 0, senders = emptyList(), priority = 0, status = TemplateStatus.ACTIVE, description = null)
    }
}
