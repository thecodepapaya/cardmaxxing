package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Test-side helpers for the shared contract fixtures in docs/specs/fixtures/templates (template-format.md 13). */
object TemplateFixtures {

    val fixturesRoot: File by lazy {
        val prop = System.getProperty("fixtures.dir")
        val candidates = buildList {
            if (prop != null) add(File(prop))
            var dir: File? = File("").absoluteFile
            while (dir != null) {
                add(File(dir, "docs/specs/fixtures"))
                dir = dir.parentFile
            }
        }
        candidates.firstOrNull { File(it, "templates").isDirectory }
            ?: error("docs/specs/fixtures/templates not found (fixtures.dir=$prop)")
    }

    val templatesDir: File get() = File(fixturesRoot, "templates")

    /** Repository root: fixtures are at <root>/docs/specs/fixtures. */
    val repoRoot: File get() = fixturesRoot.canonicalFile.parentFile.parentFile.parentFile

    fun caseFiles(): List<File> =
        templatesDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }!!.sortedBy { it.name }

    fun invalidFiles(): List<File> =
        File(templatesDir, "invalid").listFiles { f -> f.isFile && f.name.endsWith(".json") }!!.sortedBy { it.name }

    fun read(file: File): JsonObject = CoreJson.parseToJsonElement(file.readText()).jsonObject

    fun instant(s: String): Instant = OffsetDateTime.parse(s).toInstant()

    fun decodeTemplate(e: JsonElement): SmsTemplate = CoreJson.decodeFromJsonElement(SmsTemplate.serializer(), e)

    /** One top-level fixture, decoded. */
    class Case(val file: File, val json: JsonObject) {
        val name: String = json["name"]!!.jsonPrimitive.content
        val receivedAt: Instant = instant(json["received_at"]!!.jsonPrimitive.content)
        val sender: String = json["sender"]!!.jsonPrimitive.content
        val sms: String = json["sms"]!!.jsonPrimitive.content
        val mode: TemplateMode = when (json["mode"]?.jsonPrimitive?.content ?: "new") {
            "new" -> TemplateMode.NEW
            "reparse" -> TemplateMode.REPARSE
            else -> error("unknown mode")
        }
        val templates: List<SmsTemplate> = json["templates"]!!.jsonArray.map { decodeTemplate(it) }
        val stored: List<StoredTemplate> = templates.map { t ->
            val st = (json["template_state"] as? JsonObject)?.get(t.id) as? JsonObject
            StoredTemplate(t, st?.let { state(t.id, it) } ?: TemplateLocalState(t.id, receivedAt, null))
        }
        val expected: JsonObject = json["expected"]!!.jsonObject
    }

    fun state(id: String, o: JsonObject): TemplateLocalState = TemplateLocalState(
        templateId = id,
        firstSeenAt = instant(o["first_seen_at"]!!.jsonPrimitive.content),
        lastMatchedAt = o["last_matched_at"].let { if (it == null || it is JsonNull) null else instant(it.jsonPrimitive.content) },
    )

    /** Converted values as JSON, for comparison with an expected "fields" object. */
    fun toJson(values: Map<String, FieldValue>): JsonObject = JsonObject(
        values.mapValues { (_, v) ->
            when (val j = v.jsonValue()) {
                is Long -> JsonPrimitive(j)
                else -> JsonPrimitive(j.toString())
            }
        },
    )

    /** JSON objects compared as maps, so key order and integer spelling do not matter. */
    fun normalise(o: JsonObject): Map<String, String> =
        o.mapValues { (_, v) -> (v as JsonPrimitive).let { if (it.isString) "s:${it.content}" else "n:${it.content.toBigDecimal().toPlainString()}" } }
}
