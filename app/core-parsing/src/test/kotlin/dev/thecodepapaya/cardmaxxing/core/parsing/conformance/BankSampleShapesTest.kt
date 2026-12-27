package dev.thecodepapaya.cardmaxxing.core.parsing.conformance

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StructuralAdmissionGate
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.TemplateFixtures
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The anonymised sample messages of the seeded templates (db/seeds/templates*) as if their banks were in no directory
 * (phone-data-model.md 8.5, 8.6): the widest set of real alert shapes the repository has, none of it written with the
 * gate in mind. No word
 * refuses a payment that has a figure, a verb and a masked ending, and what the rules read of it is never something else than the template reads.
 */
class BankSampleShapesTest {
    private class Sample(val template: String, val type: String, val sms: String, val at: String, val fields: JsonObject)

    private fun samples(): List<Sample> {
        val seeds = File(TemplateFixtures.fixturesRoot, "../../../db/seeds")
        val files = seeds.walkTopDown().filter { it.extension == "json" && it.path.contains("templates") }.sortedBy { it.path }.toList()
        val types = HashMap<String, String>()
        val found = ArrayList<JsonObject>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> {
                    val id = (e["id"] as? JsonPrimitive)?.contentOrNull
                    val type = (e["event_type"] as? JsonPrimitive)?.contentOrNull
                    if (id != null && type != null) types[id] = type
                    if ("sms" in e && "template_id" in e && e["expected_fields"] is JsonObject) found += e else e.values.forEach(::walk)
                }
                is JsonArray -> e.forEach(::walk)
                else -> Unit
            }
        }
        files.forEach { walk(CoreJson.parseToJsonElement(it.readText())) }
        fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
        return found.mapNotNull { s ->
            val type = types[s.text("template_id")] ?: return@mapNotNull null
            Sample(s.text("template_id"), type, s.text("sms"), s.text("received_at"), s.getValue("expected_fields").jsonObject)
        }.distinctBy { it.sms }
    }

    private val engine = DefaultTemplateEngine()

    @Test
    fun `payments in the shapes real banks use are admitted, and read right or not at all`() {
        val payments = samples().filter { it.type in setOf("spend", "refund", "payment_received") }
        assertTrue(payments.size > 80, "${payments.size} samples")
        val gate = StructuralAdmissionGate(bundledWording)
        val extractor = RuleStructuralExtractor(bundledWording)
        val vetoed = ArrayList<String>()
        var refused = 0
        var read = 0
        val wrong = ArrayList<String>()
        for (s in payments) {
            val text = engine.canonicalText(s.sms)
            if (!gate.admits(text)) {
                val t = Lexicon.fold(text)
                refused++
                // Without a masked ending or a verb the message has not the structure; with both, some word refused it.
                val whole = bundledWording.lexicon.money(t).isNotEmpty() && bundledWording.lexicon.hasCompletedVerb(t) && bundledWording.lexicon.maskedTails(t).isNotEmpty()
                if (whole) vetoed += "${s.template}: $text"
            }
            val got = extractor.extract(text, OffsetDateTime.parse(s.at).toInstant(), EventType.SPEND)
            if (got == null) continue
            read++
            val fields = got.fields.associate { it.name to it.value }
            for (name in listOf("amount", "card_last4", "account_suffix", "available_limit", "available_balance", "txn_date")) {
                val want = s.fields[name]?.jsonPrimitive?.content ?: continue
                if (fields[name] != null && fields[name] != want) wrong += "${s.template} $name: want $want got ${fields[name]}: $text"
            }
            if (got.eventType.name.lowercase() != s.type) wrong += "${s.template}: want ${s.type} got ${got.eventType}: $text"
        }
        println("bank samples: ${payments.size} payments, $refused refused, $read read by rule")
        assertEquals(emptyList<String>(), vetoed)
        assertTrue(read >= 40, "$read")
        assertEquals(emptyList<String>(), wrong)
    }
}
