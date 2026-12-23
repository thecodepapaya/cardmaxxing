package dev.thecodepapaya.cardmaxxing.core.model.serialization

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/** India time. Every "date" in the model is a date in this zone. */
val INDIA: ZoneId = ZoneId.of("Asia/Kolkata")

/** Encodes as UTC with a Z suffix; decodes any RFC 3339 offset. */
object InstantIso : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.thecodepapaya.cardmaxxing.Instant", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = OffsetDateTime.parse(decoder.decodeString()).toInstant()
}

/** ISO YYYY-MM-DD. */
object LocalDateIso : KSerializer<LocalDate> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.thecodepapaya.cardmaxxing.LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

/**
 * The one Json configuration for the catalog snapshot, fixtures and the events table's payload column.
 * Unknown keys are an error: the catalog schema allows none (catalog-schema.md section 5).
 */
@OptIn(ExperimentalSerializationApi::class)
val CoreJson: Json = Json {
    ignoreUnknownKeys = false
    explicitNulls = true
    encodeDefaults = true
    classDiscriminator = "type"
}

/** India date of an instant. */
fun Instant.indiaDate(): LocalDate = atZone(INDIA).toLocalDate()
