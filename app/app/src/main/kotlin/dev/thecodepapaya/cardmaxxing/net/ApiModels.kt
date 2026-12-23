package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Wire shapes of api/openapi.yaml. Envelopes around catalog and template objects are decoded leniently, so an
 * additive server change does not break old phones; the template objects inside them are decoded strictly with
 * CoreJson (template rule T01), and snapshot bytes are only parsed by the verifier.
 */
@OptIn(ExperimentalSerializationApi::class)
internal val ApiJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** GET /v1/catalog/latest. */
@Serializable
data class CatalogMeta(
    val format: Int,
    val algorithm: String,
    @SerialName("key_id") val keyId: String,
    @SerialName("snapshot_version") val snapshotVersion: Long,
    @SerialName("size_bytes") val sizeBytes: Long,
    val sha256: String,
    val signature: String,
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("published_at") val publishedAt: String,
    @SerialName("rollback_of") val rollbackOf: Long? = null,
    /** Path of the snapshot body, relative to the API base, e.g. "/v1/catalog/42". */
    val url: String,
) {
    fun envelope(): SignatureEnvelope = SignatureEnvelope(
        format = format,
        algorithm = algorithm,
        keyId = keyId,
        snapshotVersion = snapshotVersion,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        signature = signature,
    )
}

/** GET /v1/templates. Templates stay raw here and are decoded one by one with CoreJson. */
@Serializable
internal data class TemplateSyncPage(
    @SerialName("max_version") val maxVersion: Long,
    @SerialName("next_since_version") val nextSinceVersion: Long,
    @SerialName("has_more") val hasMore: Boolean,
    val templates: List<JsonElement>,
)

/** POST /v1/templates/generate request body. Nothing else about the message is ever sent. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class GenerateTemplateRequest(
    @SerialName("sender_id") val senderId: String,
    @SerialName("scrubbed_text") val scrubbedText: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("event_type_hint") val eventTypeHint: EventType? = null,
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
