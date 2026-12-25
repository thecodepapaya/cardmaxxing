package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.serialization.JsonTypeCheck
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/**
 * [TemplateBackend] over POST /v1/templates/generate (D32). Sends exactly the sender id, the scrubbed text, the detected
 * type and the hash of the scrub rules the text was checked with. Text those rules refuse is never sent:
 * [ApiClient.generateTemplate] throws [UnscrubbedPayloadError], which is not turned into a result.
 */
class HttpTemplateBackend(
    private val client: ApiClient,
    private val current: CurrentPack,
    /** Runs the daily sync now, for a server whose scrub rules are not this phone's. */
    private val syncNow: suspend () -> Unit,
) : TemplateBackend {

    override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult = try {
        result(send(request))
    } catch (e: IOException) {
        TemplateBackendResult.Unavailable(e)
    }

    /**
     * On 409 `scrub_rules_outdated` the pack is synced once. If that brought other rules and the same text passes them, it
     * is sent once more; otherwise the 409 stands and the message stays in review (data-pack.md section 8, D107).
     */
    private suspend fun send(request: TemplateRequest): HttpResult {
        val pack = current.pack
        val first = client.generateTemplate(request, pack)
        if (first.status != 409 || ApiClient.errorCode(first) != "scrub_rules_outdated") return first
        syncNow()
        val newer = current.pack
        val again = newer.sha256(PackPart.SCRUB_RULES) != pack.sha256(PackPart.SCRUB_RULES) &&
            ScrubbedPayloadGuard.problem(request.senderKey, request.scrubbedText, newer.scrubRules) == null
        return if (again) client.generateTemplate(request, newer) else first
    }

    private fun result(r: HttpResult): TemplateBackendResult = when (r.status) {
        200 -> try {
            val response = ApiClient.decode(r) { JsonTypeCheck.decodeStrict(ApiJson, GenerateTemplateResponse.serializer(), it) }
            // Strict: an unknown property, a number in quotes or a bad value fails (template rule T01).
            TemplateBackendResult.Success(ApiClient.shaped { StrictJson.decode(SmsTemplate.serializer(), response.template) })
        } catch (e: ApiProtocolException) {
            TemplateBackendResult.Refused("malformed_response")
        }
        429 -> TemplateBackendResult.RateLimited(r.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.seconds)
        502 -> TemplateBackendResult.Refused(ApiClient.errorCode(r) ?: "invalid_model_output")
        in 500..599 -> TemplateBackendResult.Unavailable(ApiHttpException(r.status, ApiClient.errorCode(r), null))
        else -> TemplateBackendResult.Refused(ApiClient.errorCode(r) ?: "http_${r.status}")
    }
}
