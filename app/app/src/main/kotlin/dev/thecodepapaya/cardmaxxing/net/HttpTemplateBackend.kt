package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement

/** [TemplateBackend] over the Go API's template endpoints (api/openapi.yaml, tag templates). */
class HttpTemplateBackend(
    private val client: ApiClient,
    private val pageSize: Int = 500,
) : TemplateBackend {

    /**
     * D32. Sends exactly sender id, scrubbed text and the detected type. The scrubbed-text check runs first and
     * throws [UnscrubbedPayloadError] (never turned into a result) if the text could carry personal data.
     */
    override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult {
        ScrubbedPayloadGuard.preload()
        ScrubbedPayloadGuard.assertSendable(request.senderKey, request.scrubbedText)
        val body = GenerateTemplateRequest(request.senderKey, request.scrubbedText, request.detectedType)
        val r = try {
            client.generateTemplate(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnscrubbedPayloadError) {
            throw e
        } catch (e: IOException) {
            return TemplateBackendResult.Unavailable(e)
        }
        return when (r.status) {
            200 -> try {
                val response = ApiClient.decode(r) { JsonTypeCheck.decodeStrict(ApiJson, GenerateTemplateResponse.serializer(), it) }
                TemplateBackendResult.Success(decodeTemplate(response.template))
            } catch (e: ApiProtocolException) {
                TemplateBackendResult.Refused("malformed_response")
            }
            429 -> TemplateBackendResult.RateLimited(r.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.seconds)
            in 500..599 -> if (r.status == 502) {
                TemplateBackendResult.Refused(ApiClient.errorCode(r) ?: "invalid_model_output")
            } else {
                TemplateBackendResult.Unavailable(ApiHttpException(r.status, ApiClient.errorCode(r), null))
            }
            else -> TemplateBackendResult.Refused(ApiClient.errorCode(r) ?: "http_${r.status}")
        }
    }

    /**
     * D49, D52: every active or withdrawn record newer than [sinceVersion], all pages, ascending by version.
     * Throws [IOException] on any network or protocol failure, so a partial result is never applied.
     */
    override suspend fun fetchTemplates(sinceVersion: Long): TemplateSync {
        val templates = ArrayList<SmsTemplate>()
        var since = sinceVersion
        var maxVersion = sinceVersion
        while (true) {
            val page = client.templatePage(since, pageSize)
            page.templates.mapTo(templates) { decodeTemplate(it) }
            maxVersion = maxOf(maxVersion, page.maxVersion)
            if (!page.hasMore) break
            if (page.nextSinceVersion <= since) throw ApiProtocolException("template paging did not advance")
            since = page.nextSinceVersion
        }
        return TemplateSync(templateSetVersion = maxVersion, templates = templates)
    }

    /** Strict decode: an unknown property or bad value fails (template rule T01). */
    private fun decodeTemplate(element: JsonElement): SmsTemplate = try {
        // template.schema.json integers must be JSON numbers; the decoder alone would accept "version": "3".
        JsonTypeCheck.firstProblem(SmsTemplate.serializer().descriptor, element)?.let { throw IllegalArgumentException(it) }
        CoreJson.decodeFromJsonElement(SmsTemplate.serializer(), element)
    } catch (e: SerializationException) {
        throw ApiProtocolException("template does not match template.schema.json", e)
    } catch (e: IllegalArgumentException) {
        throw ApiProtocolException("template does not match template.schema.json", e)
    }
}
