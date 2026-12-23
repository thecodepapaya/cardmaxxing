package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TrialOutcome
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Validator rule codes of template-format.md section 12. */
enum class RuleCode { T01, T02, T03, T04, T05, T06, T07, T08, T09, T10, T11 }

data class Violation(val rule: RuleCode, val message: String)

/** Validation result. [violations] is sorted by rule; the first is the lowest-numbered failure. */
data class ValidationResult(val template: SmsTemplate?, val violations: List<Violation>) {
    val valid: Boolean get() = violations.isEmpty()
    val lowestRule: RuleCode? get() = violations.firstOrNull()?.rule
}

/**
 * Rules T01 to T11 of template-format.md section 12, as the phone applies them before trusting a template.
 * The Go validator is the server-side twin; both must agree on every fixture in fixtures/templates/invalid.
 * When a rule fails, later rules that depend on it are not evaluated, so the lowest-numbered failure is always reported.
 */
class TemplateValidator(private val engine: DefaultTemplateEngine = DefaultTemplateEngine()) {

    /** Validates a template given as JSON, schema included (T01). */
    fun validate(json: JsonElement): ValidationResult {
        val schemaErrors = SchemaCheck.check(json)
        if (schemaErrors.isNotEmpty()) return ValidationResult(null, schemaErrors.map { Violation(RuleCode.T01, it) })
        val template = try {
            CoreJson.decodeFromJsonElement(SmsTemplate.serializer(), json)
        } catch (e: Exception) {
            return ValidationResult(null, listOf(Violation(RuleCode.T01, "does not decode: ${e.message}")))
        }
        return validate(template)
    }

    /** Validates an already decoded template. T01 here covers what decoding alone cannot catch. */
    fun validate(t: SmsTemplate): ValidationResult {
        val v = mutableListOf<Violation>()
        fun done() = ValidationResult(t, v.sortedBy { it.rule.ordinal })

        SchemaCheck.checkDecoded(t).forEach { v += Violation(RuleCode.T01, it) }
        if (v.isNotEmpty()) return done()

        val analysis = RegexDialect.analyse(t.pattern)
        if (!analysis.conforms) {
            v += Violation(RuleCode.T02, analysis.error!!)
            return done()
        }
        RegexDialect.compileError(t.pattern)?.let {
            v += Violation(RuleCode.T03, it)
            return done()
        }
        val groups = analysis.groupNames.toSet()
        for ((field, spec) in t.fields) {
            if (spec.group !in groups) v += Violation(RuleCode.T04, "field '$field' uses group '${spec.group}', not in the pattern")
        }
        val uses = t.fields.values.groupingBy { it.group }.eachCount()
        for (g in analysis.groupNames) {
            when (uses[g] ?: 0) {
                0 -> v += Violation(RuleCode.T05, "group '$g' is not used by any field")
                1 -> Unit
                else -> v += Violation(RuleCode.T05, "group '$g' is used by several fields")
            }
        }
        val rules = FieldTypes.rulesFor(t.eventType)
        for (field in t.fields.keys) {
            if (field !in rules.allowed) v += Violation(RuleCode.T06, "field '$field' not allowed for ${t.eventType}")
        }
        for (field in rules.required) {
            if (field !in t.fields) v += Violation(RuleCode.T06, "required field '$field' not mapped")
        }
        for (set in rules.requiredSets) {
            if (set.none { it in t.fields }) v += Violation(RuleCode.T06, "none of $set mapped")
        }
        railRules(t).forEach { v += Violation(RuleCode.T07, it) }
        for ((field, spec) in t.fields) {
            val type = FieldTypes.typeOf(field) ?: continue
            val err = when (type) {
                FieldType.DATE -> spec.format?.let { DateTimeFormats.dateFormatError(it) } ?: if (spec.format == null) "missing format" else null
                FieldType.TIME -> spec.format?.let { DateTimeFormats.timeFormatError(it) } ?: if (spec.format == null) "missing format" else null
                else -> null
            }
            if (err != null) v += Violation(RuleCode.T08, "field '$field': $err")
        }
        if (Placeholders.containsPlaceholder(t.pattern)) v += Violation(RuleCode.T09, "pattern contains a placeholder")
        // T10 needs T01 to T09 to pass. It runs before the T11 check so that a template failing both reports T10,
        // the lowest code, as the Go validator does.
        if (v.isEmpty() && t.scrubbedSample != null) {
            rehydrationErrors(t).forEach { v += Violation(RuleCode.T10, it) }
        }
        if (analysis.matchesEmpty) v += Violation(RuleCode.T11, "pattern matches the empty string")
        return done()
    }

    private fun railRules(t: SmsTemplate): List<String> {
        val out = mutableListOf<String>()
        val moneyMove = t.eventType == EventType.SPEND || t.eventType == EventType.REFUND || t.eventType == EventType.PAYMENT_RECEIVED
        if (moneyMove && t.rail == null) out += "rail must be set for ${t.eventType}"
        if (!moneyMove && t.rail != null) out += "rail must be null for ${t.eventType}"
        if (t.rail == Rail.ATM && (t.eventType != EventType.SPEND || t.fundingSource != FundingSource.BANK_ACCOUNT)) {
            out += "rail atm only for spend from a bank account"
        }
        if (t.fundingSource == FundingSource.CREDIT_CARD) {
            for (f in listOf("account_suffix", "available_balance")) if (f in t.fields) out += "credit_card must not map $f"
        } else {
            for (f in listOf("available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date")) {
                if (f in t.fields) out += "bank_account must not map $f"
            }
        }
        return out
    }

    /** Section 9.3. Empty when both sample sets produce matched with the sample values. */
    fun rehydrationErrors(t: SmsTemplate): List<String> {
        val sample = t.scrubbedSample ?: return emptyList()
        val errors = mutableListOf<String>()
        for (set in Placeholders.SampleSet.entries) {
            val r = Placeholders.rehydrate(sample, set)
            if (r == null) {
                errors += "scrubbed_sample has a malformed placeholder"
                return errors
            }
            val report = engine.testDetailed(t, t.senders.first(), r.text, REHYDRATION_RECEIVED_AT)
            val m = report.match
            if (m == null) {
                val outcome = report.attempts.lastOrNull()?.outcome ?: TrialOutcome.NO_PATTERN_MATCH
                errors += "sample set $set: ${outcome.name.lowercase()}"
                continue
            }
            // Value check: every captured non-text field must cover exactly one placeholder value (spans mapped into
            // the canonical text), that placeholder must fit the field, and the field must convert to the value the
            // sample itself converts to (123456 for {AMT} in set A, and so on). Mirrors api/internal/templates.
            val offsets = Normalization.canonicalOffsets(r.text)
            val matcher = java.util.regex.Pattern.compile(t.pattern, 0).matcher(report.canonicalText)
            if (!matcher.find()) {
                errors += "sample set $set: pattern does not match the canonical text"
                continue
            }
            for ((field, spec) in t.fields) {
                val type = FieldTypes.typeOf(field) ?: continue
                if (type == FieldType.TEXT || type == FieldType.CURRENCY) continue
                val s = matcher.start(spec.group)
                val e = matcher.end(spec.group)
                if (s < 0 || e <= s) continue
                val hit = r.spans.firstOrNull { sp ->
                    sp.end > sp.start && offsets[sp.start] == s && offsets[sp.end - 1] + 1 == e
                }
                if (hit == null) {
                    errors += "sample set $set: field '$field' does not capture exactly one placeholder value"
                    continue
                }
                if (!placeholderFits(field, type, hit.name)) {
                    errors += "sample set $set: field '$field' captured {${hit.name}}, which does not fit it"
                    continue
                }
                val want = (FieldConversion.convert(type, hit.value, spec.format, REHYDRATION_RECEIVED_AT) as? Conversion.Value)?.value
                val got = m.values[field]
                if (want == null || got != want) {
                    errors += "sample set $set: field '$field' gave $got, want $want"
                }
            }
        }
        return errors
    }

    /** Whether [field] may be captured where placeholder [ph] stood (same table as the Go validator). */
    private fun placeholderFits(field: String, type: FieldType, ph: String): Boolean = when (field) {
        "amount" -> ph == "AMT"
        "available_balance", "available_limit", "total_outstanding" -> ph == "BAL"
        else -> when (type) {
            FieldType.AMOUNT, FieldType.INTEGER -> ph == "AMT" || ph == "BAL" || ph == "NUM"
            FieldType.LAST4 -> ph == "CARD4"
            FieldType.ACCOUNT_SUFFIX -> ph == "ACCT"
            FieldType.REF -> ph == "REF"
            FieldType.VPA -> ph == "VPA"
            FieldType.DATE -> ph == "DATE"
            FieldType.TIME -> ph == "TIME"
            else -> true
        }
    }

    companion object {
        /** received_at of the rehydration check (9.3). */
        val REHYDRATION_RECEIVED_AT: Instant = OffsetDateTime.parse("2026-12-15T12:00:00+05:30").toInstant()
    }
}

/** Structural checks mirroring template.schema.json (rule T01). */
internal object SchemaCheck {
    private val ID = Regex("^[a-z0-9][a-z0-9-]{2,63}$")
    private val SENDER = Regex("^[A-Z0-9]{2,20}$")
    private val GROUP = Regex("^[a-z][a-zA-Z0-9]{0,31}$")
    private val DATE_FORMAT = Regex("^[dMyONTHmon \\-/.,']{1,24}$")
    private val TIME_FORMAT = Regex("^[Hhmsa:. ]{1,16}$")
    private val REQUIRED = listOf(
        "format_version", "id", "version", "senders", "event_type", "rail", "funding_source", "pattern", "fields",
        "priority", "status", "origin",
    )
    private val OPTIONAL = listOf("description", "scrubbed_sample")
    private val EVENT_TYPES = setOf(
        "spend", "refund", "payment_received", "statement_generated", "due_reminder", "balance_update", "fee_charged",
        "emi_conversion", "reward_points_credited", "lounge_voucher_issued", "terms_change",
    )
    private const val MAX_SAFE = 9007199254740991L

    private fun cps(s: String) = s.codePointCount(0, s.length)

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun int(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    fun check(json: JsonElement): List<String> {
        val o = json as? JsonObject ?: return listOf("template is not an object")
        val errs = mutableListOf<String>()
        for (k in o.keys) if (k !in REQUIRED && k !in OPTIONAL) errs += "unknown property '$k'"
        for (k in REQUIRED) if (k !in o) errs += "missing property '$k'"
        if (errs.isNotEmpty()) return errs

        if (int(o["format_version"]) != 1L) errs += "format_version must be 1"
        str(o["id"]).let { if (it == null || !ID.matches(it)) errs += "bad id" }
        int(o["version"]).let { if (it == null || it < 1 || it > MAX_SAFE) errs += "bad version" }
        val senders = o["senders"] as? JsonArray
        if (senders == null || senders.size !in 1..50) {
            errs += "senders must have 1 to 50 items"
        } else {
            val list = senders.map { str(it) }
            if (list.any { it == null || !SENDER.matches(it) }) errs += "bad sender"
            if (list.toSet().size != list.size) errs += "senders not unique"
        }
        str(o["event_type"]).let { if (it == null || it !in EVENT_TYPES) errs += "bad event_type" }
        o["rail"].let { r ->
            val ok = r is JsonNull || str(r) in setOf("card", "upi", "bank_transfer", "atm", "other")
            if (!ok) errs += "bad rail"
        }
        str(o["funding_source"]).let { if (it !in setOf("credit_card", "bank_account")) errs += "bad funding_source" }
        str(o["pattern"]).let { if (it == null || cps(it) !in 1..1000) errs += "pattern must be 1 to 1000 code points" }
        val fields = o["fields"] as? JsonObject
        if (fields == null || fields.isEmpty()) {
            errs += "fields must be a non-empty object"
        } else {
            for ((name, spec) in fields) {
                val type = FieldTypes.typeOf(name)
                if (type == null) {
                    errs += "unknown field '$name'"
                    continue
                }
                val so = spec as? JsonObject
                if (so == null) {
                    errs += "field '$name' is not an object"
                    continue
                }
                val datey = type == FieldType.DATE || type == FieldType.TIME
                val allowedKeys = if (datey) setOf("group", "format") else setOf("group")
                for (k in so.keys) if (k !in allowedKeys) errs += "field '$name' has property '$k'"
                str(so["group"]).let { if (it == null || !GROUP.matches(it)) errs += "field '$name' has a bad group" }
                if (datey) {
                    val f = str(so["format"])
                    val re = if (type == FieldType.DATE) DATE_FORMAT else TIME_FORMAT
                    if (f == null || !re.matches(f)) errs += "field '$name' has a bad format"
                }
            }
        }
        int(o["priority"]).let { if (it == null || it !in 0L..1000L) errs += "priority must be 0 to 1000" }
        str(o["status"]).let { if (it !in setOf("candidate", "active", "withdrawn")) errs += "bad status" }
        str(o["origin"]).let { if (it !in setOf("curated", "generated")) errs += "bad origin" }
        if ("description" in o) str(o["description"]).let { if (it == null || cps(it) > 500) errs += "bad description" }
        if ("scrubbed_sample" in o) {
            str(o["scrubbed_sample"]).let { if (it == null || cps(it) !in 1..2000) errs += "bad scrubbed_sample" }
        }
        return errs
    }

    /** The schema rules a decoded SmsTemplate can still break. */
    fun checkDecoded(t: SmsTemplate): List<String> {
        val errs = mutableListOf<String>()
        if (t.formatVersion != 1) errs += "format_version must be 1"
        if (!ID.matches(t.id)) errs += "bad id"
        if (t.version < 1 || t.version > MAX_SAFE) errs += "bad version"
        if (t.senders.size !in 1..50 || t.senders.any { !SENDER.matches(it) } || t.senders.toSet().size != t.senders.size) {
            errs += "bad senders"
        }
        if (cps(t.pattern) !in 1..1000) errs += "pattern must be 1 to 1000 code points"
        if (t.fields.isEmpty()) errs += "fields must not be empty"
        for ((name, spec) in t.fields) {
            val type = FieldTypes.typeOf(name)
            if (type == null) {
                errs += "unknown field '$name'"
                continue
            }
            if (!GROUP.matches(spec.group)) errs += "field '$name' has a bad group"
            when (type) {
                FieldType.DATE -> if (spec.format == null || !DATE_FORMAT.matches(spec.format!!)) errs += "field '$name' has a bad format"
                FieldType.TIME -> if (spec.format == null || !TIME_FORMAT.matches(spec.format!!)) errs += "field '$name' has a bad format"
                else -> if (spec.format != null) errs += "field '$name' must not have a format"
            }
        }
        if (t.priority !in 0..1000) errs += "priority must be 0 to 1000"
        t.description?.let { if (cps(it) > 500) errs += "description too long" }
        t.scrubbedSample?.let { if (cps(it) !in 1..2000) errs += "bad scrubbed_sample" }
        return errs
    }
}

/** Placeholder vocabulary (9.1), the T09 check (9.2) and rehydration (9.3). */
object Placeholders {

    val NAMES: List<String> = listOf(
        "AMT", "BAL", "CARD4", "ACCT", "REF", "DATE", "TIME", "NAME", "VPA", "MERCHANT", "NUM", "PHONE", "EMAIL", "URL",
    )

    private val IN_PATTERN = Regex("\\{(?:${NAMES.joinToString("|")})[}:]")
    private val IN_TEXT = Regex("\\{(${NAMES.joinToString("|")})(?::([^{}]*))?\\}")

    /** Rule T09: remove every backslash; reject when "{" + name + "}" or ":" remains. */
    fun containsPlaceholder(pattern: String): Boolean = IN_PATTERN.containsMatchIn(pattern.replace("\\", ""))

    enum class SampleSet { A, B }

    private val VALUES: Map<String, Pair<String, String>> = mapOf(
        "AMT" to ("1,234.56" to "50"),
        "BAL" to ("98,765.43" to "7,00,000.00"),
        "CARD4" to ("4321" to "9087"),
        "ACCT" to ("5566" to "778"),
        "REF" to ("600112345678" to "700298765431"),
        "NAME" to ("TEST USER" to "Sample Person"),
        "VPA" to ("merchant01@ybl" to "sample.payee-2@oksbi"),
        "MERCHANT" to ("ACME STORE" to "Blue Kettle Cafe Pvt Ltd"),
        "NUM" to ("125" to "2,400"),
        "PHONE" to ("9000000001" to "18000000002"),
        "EMAIL" to ("user@example.com" to "x.y@example.org"),
        "URL" to ("https://example.com/a1" to "https://example.org/b/2"),
    )
    private val DATES = LocalDate.of(2026, 11, 5) to LocalDate.of(2027, 1, 28)
    private val TIMES = LocalTime.of(9, 5, 7) to LocalTime.of(21, 47, 30)

    /** Where one placeholder's [value] landed in the rehydrated text (UTF-16 indexes into [Rehydrated.text]). */
    data class Span(val name: String, val start: Int, val end: Int, val value: String)

    /**
     * The rehydrated text exactly as built (not canonicalised) and the placeholder spans in it.
     * Map spans into the canonical text with [Normalization.canonicalOffsets].
     */
    data class Rehydrated(val text: String, val spans: List<Span>)

    /** Replaces every placeholder with the sample value of [set]. Null when a DATE or TIME format is invalid. */
    fun rehydrate(scrubbed: String, set: SampleSet): Rehydrated? {
        val sb = StringBuilder()
        val spans = mutableListOf<Span>()
        var last = 0
        for (m in IN_TEXT.findAll(scrubbed)) {
            sb.append(scrubbed, last, m.range.first)
            val name = m.groupValues[1]
            val fmt = m.groups[2]?.value
            val value = when (name) {
                "DATE" -> {
                    if (fmt == null || DateTimeFormats.dateFormatError(fmt) != null) return null
                    DateTimeFormats.renderDate(if (set == SampleSet.A) DATES.first else DATES.second, fmt)
                }
                "TIME" -> {
                    if (fmt == null || DateTimeFormats.timeFormatError(fmt) != null) return null
                    DateTimeFormats.renderTime(if (set == SampleSet.A) TIMES.first else TIMES.second, fmt)
                }
                else -> {
                    if (fmt != null) return null
                    VALUES.getValue(name).let { if (set == SampleSet.A) it.first else it.second }
                }
            }
            val start = sb.length
            sb.append(value)
            spans += Span(name, start, sb.length, value)
            last = m.range.last + 1
        }
        sb.append(scrubbed, last, scrubbed.length)
        return Rehydrated(sb.toString(), spans)
    }
}
