package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import kotlin.coroutines.cancellation.CancellationException

/**
 * After an update brings new parsing rules (a higher [DefaultParsePipeline.PIPELINE_VERSION]), offers them every message
 * still in review, once: also those no batch would try again, because the user declined to send them, the model's
 * answer or a template failed its test, their card was not known, or they ran out of attempts (phone-data-model.md 8.1).
 *
 * It runs them in mode REPARSE, which never sends anything and leaves a message that is still not understood where it
 * is, with the user's "Not now" on it. A run that is stopped, or in which every message failed (storage is down), offers
 * them again next time.
 */
class ReviewAgain(
    private val pipeline: SmsPipeline,
    private val queries: BacklogQueries,
    private val derived: DerivedViewsRefresher,
    private val inFlight: InFlightIds,
    /** The parser version the review queue was last offered to; 0 before the first time. */
    private val offeredTo: suspend () -> Int,
    private val setOfferedTo: suspend (Int) -> Unit,
    private val version: Int = DefaultParsePipeline.PIPELINE_VERSION,
) {
    /** Returns how many messages were parsed. */
    suspend fun run(shouldStop: () -> Boolean = { false }): Int {
        if (offeredTo() >= version) return 0
        var parsed = 0
        var failed = 0
        val items = queries.openReviewItems()
        try {
            for (item in items) {
                if (shouldStop()) return parsed
                // Taken: another run is reading it with these same rules now.
                if (!inFlight.tryAcquire(item.rawSmsId)) continue
                try {
                    parsed += pipeline.reparse(listOf(item.rawSmsId)).count { it is ParseOutcome.Parsed }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "message not offered again: ${e.javaClass.simpleName}")
                    failed++
                } finally {
                    inFlight.release(item.rawSmsId)
                }
            }
        } finally {
            if (parsed > 0) derived.refresh()
        }
        if (failed == 0 || failed < items.size) setOfferedTo(version)
        return parsed
    }

    private companion object {
        const val TAG = "ReviewAgain"
    }
}
