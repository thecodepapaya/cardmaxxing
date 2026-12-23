package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * Coroutine-context marker: while it is present, the pipeline's slow stages are skipped. The inbox backfill runs
 * under it so thousands of old messages go through templates quickly; whatever no template matched lands in the
 * review queue and [SmsBatchWorker] runs the on-device LLM and backend steps for it later, while charging.
 */
object DeferSlowStages : CoroutineContext.Element, CoroutineContext.Key<DeferSlowStages> {
    override val key: CoroutineContext.Key<*> get() = this
}

suspend fun slowStagesDeferred(): Boolean = currentCoroutineContext()[DeferSlowStages] != null

/** The phone's model (or none, D17), reported unavailable while slow stages are deferred. */
class GatedLlm(private val inner: OnDeviceLlm?) : OnDeviceLlm {
    override suspend fun availability(): LlmAvailability =
        if (inner == null || slowStagesDeferred()) LlmAvailability.UNAVAILABLE else inner.availability()

    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? =
        if (inner == null || slowStagesDeferred()) null else inner.extract(canonicalText, hint)
}

/**
 * Upload consent (D42) with two additions:
 * - a scrubbed text the user approved on the review screen is allowed once ([approve]); the approval is for that
 *   exact text, so a different scrub of the message is not covered;
 * - while slow stages are deferred nothing is uploaded (ASK_LATER), whatever [inner] would say.
 * Otherwise [inner] decides.
 */
class GatedConsent(private val inner: UploadConsent) : UploadConsent {
    private val approved: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun approve(scrubbedText: String) {
        approved += scrubbedText
    }

    fun revoke(scrubbedText: String) {
        approved -= scrubbedText
    }

    override suspend fun decide(preview: ScrubResult, senderKey: String, mode: ParseMode): ConsentDecision = when {
        mode != ParseMode.REPARSE && approved.remove(preview.scrubbedText) -> ConsentDecision.ALLOW
        slowStagesDeferred() -> ConsentDecision.ASK_LATER
        else -> inner.decide(preview, senderKey, mode)
    }
}
