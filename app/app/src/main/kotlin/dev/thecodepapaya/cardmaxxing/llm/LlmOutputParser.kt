package dev.thecodepapaya.cardmaxxing.llm

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Parses the model's structured answer (the JSON shape fixed in [LlmPrompt]) into an [LlmExtraction].
 * Model output is untrusted: anything malformed gives null or is dropped here, and every surviving value still has
 * to pass ExtractionGuard (literal presence, D20) before the pipeline uses it. This parser never invents values.
 */
internal object LlmOutputParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    private val eventTypes: Map<String, EventType> = mapOf(
        "spend" to EventType.SPEND, "refund" to EventType.REFUND, "payment_received" to EventType.PAYMENT_RECEIVED,
        "statement_generated" to EventType.STATEMENT_GENERATED, "due_reminder" to EventType.DUE_REMINDER,
        "balance_update" to EventType.BALANCE_UPDATE, "fee_charged" to EventType.FEE_CHARGED,
        "emi_conversion" to EventType.EMI_CONVERSION, "reward_points_credited" to EventType.REWARD_POINTS_CREDITED,
        "lounge_voucher_issued" to EventType.LOUNGE_VOUCHER_ISSUED, "terms_change" to EventType.TERMS_CHANGE,
    )
    private val rails: Map<String, Rail> = mapOf(
        "card" to Rail.CARD, "upi" to Rail.UPI, "bank_transfer" to Rail.BANK_TRANSFER, "atm" to Rail.ATM, "other" to Rail.OTHER,
    )
    private val funding: Map<String, FundingSource> = mapOf(
        "credit_card" to FundingSource.CREDIT_CARD, "bank_account" to FundingSource.BANK_ACCOUNT,
    )

    private val shapes: Map<LlmFieldCatalog.Kind, Regex> = mapOf(
        LlmFieldCatalog.Kind.AMOUNT to Regex("^[0-9]{1,15}$"),
        LlmFieldCatalog.Kind.INTEGER to Regex("^[0-9]{1,15}$"),
        LlmFieldCatalog.Kind.LAST4 to Regex("^[0-9]{4}$"),
        LlmFieldCatalog.Kind.ACCOUNT_SUFFIX to Regex("^[0-9]{3,6}$"),
        LlmFieldCatalog.Kind.REF to Regex("^[A-Za-z0-9]{4,40}$"),
        LlmFieldCatalog.Kind.VPA to Regex("^[a-z0-9][a-z0-9._-]{0,255}@[a-z][a-z0-9.]{1,63}$"),
        LlmFieldCatalog.Kind.CURRENCY to Regex("^[A-Z]{3}$"),
        LlmFieldCatalog.Kind.DATE to Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$"),
        LlmFieldCatalog.Kind.TIME to Regex("^[0-9]{2}:[0-9]{2}:[0-9]{2}$"),
    )

    /** Null when the output is not a usable extraction, or the model said the message is not an event. */
    fun parse(output: String?): LlmExtraction? {
        val text = output?.let(::jsonObjectText) ?: return null
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return null

        val eventType = eventTypes[root.string("event_type")] ?: return null
        val fundingSource = funding[root.string("funding_source")] ?: return null
        val rail: Rail? = if (eventType in LlmFieldCatalog.railRequired) {
            rails[root.string("rail")] ?: return null
        } else {
            null
        }
        val allowed = LlmFieldCatalog.allowed.getValue(eventType)
        val rawFields = root["fields"] as? JsonArray ?: return null

        val parsed = ArrayList<LlmField>()
        val seen = HashMap<String, Int>()
        for (item in rawFields) {
            val obj = item as? JsonObject ?: continue
            val name = obj.string("name") ?: continue
            if (name !in allowed) continue
            val raw = obj.string("raw") ?: continue
            val value = obj.string("value")?.trim() ?: continue
            if (raw.isEmpty() || value.isEmpty()) continue
            val kind = LlmFieldCatalog.kinds[name] ?: continue
            val shape = shapes[kind]
            if (shape != null && !shape.matches(value)) continue
            if (kind == LlmFieldCatalog.Kind.TEXT && value.codePointCount(0, value.length) > 120) continue
            seen[name] = (seen[name] ?: 0) + 1
            parsed += LlmField(name = name, raw = raw, value = value)
        }
        // A field claimed twice is ambiguous: drop every copy rather than pick one.
        val fields = parsed.filter { seen[it.name] == 1 }
        return LlmExtraction(eventType = eventType, rail = rail, fundingSource = fundingSource, fields = fields)
    }

    /** The JSON object in the output, tolerating code fences or a sentence around it. */
    private fun jsonObjectText(output: String): String? {
        val start = output.indexOf('{')
        val end = output.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return output.substring(start, end + 1)
    }

    private fun JsonObject.string(key: String): String? = when (val e = this[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> e.contentOrNull
        else -> null
    }
}
