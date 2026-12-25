package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Wire shapes of api/openapi.yaml. The envelope around a template is decoded leniently, so an additive server
 * change does not break old phones; the template inside is decoded strictly (template rule T01). The data pack has its
 * own reader (package pack).
 */
@OptIn(ExperimentalSerializationApi::class)
internal val ApiJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** POST /v1/templates/generate request body. Nothing else about the message is ever sent. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class GenerateTemplateRequest(
    @SerialName("sender_id") val senderId: String,
    @SerialName("scrubbed_text") val scrubbedText: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("event_type_hint") val eventTypeHint: EventType? = null,
    /** SHA-256 of the pack's `scrub_rules` part the text was checked with (D107). The same for everyone on that pack. */
    @SerialName("scrub_rules") val scrubRules: String,
)

@Serializable
internal data class GenerateTemplateResponse(
    val template: JsonElement,
    val cached: Boolean,
)

@Serializable
internal data class ApiErrorBody(val error: ApiErrorDetail)

@Serializable
internal data class ApiErrorDetail(val code: String, val message: String = "")
