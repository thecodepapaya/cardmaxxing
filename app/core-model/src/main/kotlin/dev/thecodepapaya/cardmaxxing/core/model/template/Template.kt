@file:OptIn(ExperimentalSerializationApi::class)

package dev.thecodepapaya.cardmaxxing.core.model.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Kotlin mirror of template.schema.json, format version 1. template-format.md is authoritative for every property's
 * meaning; this class adds nothing. Decode with CoreJson; an unknown property fails decoding (rule T01).
 */
@Serializable
data class SmsTemplate(
    @SerialName("format_version") val formatVersion: Int,
    val id: String,
    val version: Long,
    val senders: List<String>,
    @SerialName("event_type") val eventType: EventType,
    val rail: Rail?,
    @SerialName("funding_source") val fundingSource: FundingSource,
    val pattern: String,
    /** Canonical field name (template-format.md section 7) to capture group. */
    val fields: Map<String, FieldSpec>,
    val priority: Int,
    val status: TemplateStatus,
    val origin: TemplateOriginKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val description: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("scrubbed_sample") val scrubbedSample: String? = null,
)

@Serializable
data class FieldSpec(
    val group: String,
    /** Required for date and time fields, absent otherwise. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val format: String? = null,
)

@Serializable
enum class TemplateStatus {
    @SerialName("candidate") CANDIDATE,
    @SerialName("active") ACTIVE,
    @SerialName("withdrawn") WITHDRAWN,
}

@Serializable
enum class TemplateOriginKind {
    @SerialName("curated") CURATED,
    @SerialName("generated") GENERATED,
}
