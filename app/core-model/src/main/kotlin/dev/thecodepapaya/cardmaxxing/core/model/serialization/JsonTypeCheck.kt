package dev.thecodepapaya.cardmaxxing.core.model.serialization

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * JSON types as the specs declare them. kotlinx.serialization decodes a number from a quoted string ("7" for 7) even
 * when not lenient, and a JSON tree decode also reads a string from a bare number, so catalog-schema.md and
 * template-format.md "integer" and "string" types would not be enforced by the typed decode alone. This walks the
 * parsed tree beside the target type's descriptor and reports the first value whose JSON type is wrong:
 * a number property must be a JSON number, a string or enum property a JSON string, a boolean property true or false.
 *
 * Only type mismatches are reported. Missing or unknown properties, nulls where none is allowed, and values out of
 * range stay for the decoder and the schema checks. Free-form [JsonElement] properties are not walked.
 */
@OptIn(ExperimentalSerializationApi::class)
object JsonTypeCheck {

    /** The first wrongly typed value in [element] for [descriptor], as "path: problem"; null when every type is right. */
    fun firstProblem(descriptor: SerialDescriptor, element: JsonElement, classDiscriminator: String = "type"): String? =
        walk(descriptor, element, "$", classDiscriminator)

    /**
     * Parses [text], checks its JSON types against [deserializer], then decodes the same tree with [json]. Throws
     * [kotlinx.serialization.SerializationException] (bad JSON or shape) or [IllegalArgumentException] (wrong type).
     */
    fun <T> decodeStrict(json: Json, deserializer: DeserializationStrategy<T>, text: String): T {
        val element = json.parseToJsonElement(text)
        firstProblem(deserializer.descriptor, element, json.configuration.classDiscriminator)?.let { throw IllegalArgumentException(it) }
        return json.decodeFromJsonElement(deserializer, element)
    }

    private fun walk(d: SerialDescriptor, e: JsonElement, path: String, discriminator: String): String? {
        if (e is JsonNull) return null
        if (d.serialName.startsWith("kotlinx.serialization.json.")) return null
        if (d.isInline) return walk(d.getElementDescriptor(0), e, path, discriminator)
        return when (d.kind) {
            PrimitiveKind.BOOLEAN ->
                if (e is JsonPrimitive && !e.isString && e.booleanOrNull != null) null else "$path must be a JSON boolean"
            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG,
            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE ->
                if (e is JsonPrimitive && !e.isString) null else "$path must be a JSON number"
            PrimitiveKind.STRING, PrimitiveKind.CHAR, SerialKind.ENUM ->
                if (e is JsonPrimitive && e.isString) null else "$path must be a JSON string"
            StructureKind.LIST -> {
                if (e !is JsonArray) return "$path must be a JSON array"
                val item = d.getElementDescriptor(0)
                e.withIndex().firstNotNullOfOrNull { (i, v) -> walk(item, v, "$path[$i]", discriminator) }
            }
            StructureKind.MAP -> {
                if (e !is JsonObject) return "$path must be a JSON object"
                val value = d.getElementDescriptor(1)
                e.entries.firstNotNullOfOrNull { (k, v) -> walk(value, v, "$path.$k", discriminator) }
            }
            StructureKind.CLASS, StructureKind.OBJECT -> {
                if (e !is JsonObject) return "$path must be a JSON object"
                (0 until d.elementsCount).firstNotNullOfOrNull { i ->
                    val name = d.getElementName(i)
                    e[name]?.let { walk(d.getElementDescriptor(i), it, "$path.$name", discriminator) }
                }
            }
            PolymorphicKind.SEALED -> {
                if (e !is JsonObject) return "$path must be a JSON object"
                // A hierarchy may name its own discriminator, as Earn does with "unit".
                val name = d.annotations.firstNotNullOfOrNull { (it as? JsonClassDiscriminator)?.discriminator } ?: discriminator
                val type = (e[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                val subclasses = d.getElementDescriptor(1)
                val sub = (0 until subclasses.elementsCount).map { subclasses.getElementDescriptor(it) }
                    .firstOrNull { it.serialName == type } ?: return null
                walk(sub, e, path, discriminator)
            }
            else -> null
        }
    }
}
