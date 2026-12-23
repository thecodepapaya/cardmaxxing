package app.cccompare.android.net

import java.time.Clock

data class DailySyncOutcome(
    val templates: TemplateSyncResult,
    val catalog: CatalogSyncResult,
) {
    /** True when a network or protocol failure means the job should run again soon. A rejected snapshot is not retried. */
    val shouldRetry: Boolean
        get() = templates is TemplateSyncResult.Failed || catalog is CatalogSyncResult.Failed
}

/**
 * The one daily job's body (D49, D53): check templates and the catalog, independently, so a failure in one does
 * not block the other. After templates were added or changed, [onTemplatesChanged] runs the D54 re-parse of stored
 * messages that are unparsed, in review, or parsed by a now withdrawn template.
 */
class SyncCoordinator(
    private val templates: TemplateSyncer,
    private val catalog: CatalogSync,
    private val state: SyncStateStore,
    private val onTemplatesChanged: suspend (TemplateSyncResult.Applied) -> Unit,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun runOnce(): DailySyncOutcome {
        val t = templates.sync()
        if (t is TemplateSyncResult.Applied && t.changed.isNotEmpty()) onTemplatesChanged(t)
        val c = catalog.sync()
        val outcome = DailySyncOutcome(t, c)
        if (!outcome.shouldRetry) state.setLastDailySyncAt(clock.instant())
        return outcome
    }
}
