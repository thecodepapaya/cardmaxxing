package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ModelRun
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * Coroutine-context marker: while it is present, the pipeline's slow stages are skipped. The inbox backfill runs
 * under it so thousands of old messages go through templates quickly; whatever no template matched lands in the
 * review queue and [SmsBatchWorker] runs the on-device LLM and backend steps for it later, while charging.
 */
object DeferSlowStages : CoroutineContext.Element, CoroutineContext.Key<DeferSlowStages> {
    override val key: CoroutineContext.Key<*> get() = this
}

suspend fun slowStagesDeferred(): Boolean = currentCoroutineContext()[DeferSlowStages] != null

/**
 * Coroutine-context element: what the phone's model said when a run over many messages started, so the run asks it once.
 * [missed] as in [ModelRun]: not usable now, but maybe later.
 */
class ModelAtStart(val availability: LlmAvailability, val missed: Boolean) : AbstractCoroutineContextElement(ModelAtStart) {
    companion object Key : CoroutineContext.Key<ModelAtStart>
}

/**
 * The phone's model (or none, D17), reported unavailable while slow stages are deferred. A deferred message counts as not
 * tried yet ([ModelRun.missed]), unless [ModelAtStart] says this phone has no model.
 */
class GatedLlm(private val inner: OnDeviceLlm?) : OnDeviceLlm {
    override suspend fun availability(): LlmAvailability {
        if (inner == null) return LlmAvailability.UNAVAILABLE
        val start = currentCoroutineContext()[ModelAtStart]
        if (slowStagesDeferred()) {
            if (start == null || start.missed || start.availability != LlmAvailability.UNAVAILABLE) missed()
            return LlmAvailability.UNAVAILABLE
        }
        if (start == null) return inner.availability()
        if (start.missed) missed()
        return start.availability
    }

    /** Asks the model now, for [ModelAtStart]. */
    suspend fun atStart(): ModelAtStart {
        val run = ModelRun()
        return ModelAtStart(withContext(run) { availability() }, run.missed)
    }

    private suspend fun missed() {
        currentCoroutineContext()[ModelRun]?.missed = true
    }

    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? =
        if (inner == null || slowStagesDeferred()) null else inner.extract(canonicalText, hint)
}

/**
 * Upload consent (D42) with two additions:
 * - one message whose scrubbed text the user approved on the review screen may be sent once ([approve]). The approval
 *   is for that message and that exact text: another message with the same scrub is not covered, and when the approved
 *   message would now send anything else the answer is ASK_LATER, whatever [inner] would say;
 * - while slow stages are deferred nothing is uploaded (ASK_LATER), whatever [inner] would say.
 * Otherwise [inner] decides.
 */
class GatedConsent(private val inner: UploadConsent) : UploadConsent {
    /** The approved text by message. Shared by the receiver, the batch worker and the review screen. */
    private val approved = ConcurrentHashMap<RawSmsId, String>()

    fun approve(id: RawSmsId, scrubbedText: String) {
        approved[id] = scrubbedText
    }

    fun revoke(id: RawSmsId) {
        approved.remove(id)
    }

    override suspend fun decide(id: RawSmsId, preview: ScrubResult, senderKey: String, mode: ParseMode): ConsentDecision = when {
        // remove(key, value) is atomic, so one approval allows one send however many runs ask at once.
        mode != ParseMode.REPARSE && approved.remove(id, preview.scrubbedText) -> ConsentDecision.ALLOW
        mode != ParseMode.REPARSE && approved.containsKey(id) -> ConsentDecision.ASK_LATER
        slowStagesDeferred() -> ConsentDecision.ASK_LATER
        else -> inner.decide(id, preview, senderKey, mode)
    }
}
