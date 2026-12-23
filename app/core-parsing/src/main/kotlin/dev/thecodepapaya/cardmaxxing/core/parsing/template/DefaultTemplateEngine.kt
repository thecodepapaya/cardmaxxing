package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import dev.thecodepapaya.cardmaxxing.core.ports.TrialOutcome
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Matcher
import java.util.regex.Pattern

/** One candidate tried, with its section 8.2 outcome. [detail] explains a failure, for diagnostics only. */
data class TemplateAttempt(val templateId: String, val outcome: TrialOutcome, val detail: String? = null)

/** A matched template and its converted values (section 8.3). */
data class TemplateMatch(
    val template: SmsTemplate,
    /** Present fields only, in the template's field order. */
    val values: Map<String, FieldValue>,
    val extraction: FieldExtraction,
) {
    /** The section 8.3 "fields" object as plain Kotlin values (Long or String). */
    fun fieldsJson(): Map<String, Any> = values.mapValues { it.value.jsonValue() }
}

/** Everything the engine decided for one message: the data behind the fixtures' "expected" block. */
data class TrialReport(
    /** Null when the sender is invalid (5.1). */
    val normalizedSender: String?,
    val canonicalText: String,
    /** Candidates in trial order, up to and including the first match. */
    val attempts: List<TemplateAttempt>,
    val match: TemplateMatch?,
    /** Local state of the matched template after the section 10 update; null when nothing matched. */
    val updatedState: TemplateLocalState?,
) {
    val extraction: FieldExtraction? get() = match?.extraction

    /** The input templates with [updatedState] applied: what the caller should persist. */
    fun stateAfter(templates: List<StoredTemplate>): List<StoredTemplate> =
        if (updatedState == null) {
            templates
        } else {
            templates.map { if (it.template.id == updatedState.templateId) it.copy(state = updatedState) else it }
        }
}

/**
 * The TemplateEngine of phone-data-model.md section 8, following template-format.md sections 5 to 8 and 10.
 * Pure: no I/O, no clock. Compiled patterns are cached by pattern string; the cache is thread-safe.
 */
class DefaultTemplateEngine : TemplateEngine {

    private sealed interface Compiled {
        data class Ok(val pattern: Pattern, val groups: List<String>) : Compiled
        data class Bad(val reason: String) : Compiled
    }

    private val cache = ConcurrentHashMap<String, Compiled>()

    override fun canonicalText(body: String): String = Normalization.canonicalText(body)

    override fun match(
        senderHeader: String,
        body: String,
        receivedAt: Instant,
        mode: TemplateMode,
        templates: List<StoredTemplate>,
    ): FieldExtraction? = evaluate(senderHeader, body, receivedAt, mode, templates).extraction

    override fun test(template: SmsTemplate, senderHeader: String, body: String, receivedAt: Instant): FieldExtraction? =
        testDetailed(template, senderHeader, body, receivedAt).extraction

    /** [test] with the full report: one template, mode NEW, retirement ignored (D43). */
    fun testDetailed(template: SmsTemplate, senderHeader: String, body: String, receivedAt: Instant): TrialReport {
        val fresh = TemplateLocalState(template.id, firstSeenAt = receivedAt, lastMatchedAt = null)
        return evaluate(senderHeader, body, receivedAt, TemplateMode.NEW, listOf(StoredTemplate(template, fresh)))
    }

    /** Sections 8.1 and 8.2 in full, with the per-template outcomes. */
    fun evaluate(
        senderHeader: String,
        body: String,
        receivedAt: Instant,
        mode: TemplateMode,
        templates: List<StoredTemplate>,
    ): TrialReport {
        val sender = Normalization.senderId(senderHeader)
        val text = Normalization.canonicalText(body)
        if (sender == null || text.isEmpty()) return TrialReport(sender, text, emptyList(), null, null)

        val candidates = orderOfTrial(sender, templates)
        val attempts = mutableListOf<TemplateAttempt>()
        for (stored in candidates) {
            val t = stored.template
            val (outcome, detailOrMatch) = trial(stored, text, receivedAt, mode)
            if (outcome == TrialOutcome.MATCHED) {
                val m = detailOrMatch as TemplateMatch
                attempts += TemplateAttempt(t.id, outcome)
                return TrialReport(sender, text, attempts, m, stored.state.matched(receivedAt))
            }
            attempts += TemplateAttempt(t.id, outcome, detailOrMatch as String?)
        }
        return TrialReport(sender, text, attempts, null, null)
    }

    private fun trial(stored: StoredTemplate, text: String, receivedAt: Instant, mode: TemplateMode): Pair<TrialOutcome, Any?> {
        val t = stored.template
        if (t.status == TemplateStatus.WITHDRAWN) return TrialOutcome.SKIPPED_WITHDRAWN to null
        if (mode == TemplateMode.NEW && isRetired(stored.state, receivedAt)) return TrialOutcome.SKIPPED_RETIRED to null

        val compiled = compile(t.pattern)
        if (compiled is Compiled.Bad) return TrialOutcome.NO_PATTERN_MATCH to "unusable pattern: ${compiled.reason}"
        val ok = compiled as Compiled.Ok
        val m: Matcher = ok.pattern.matcher(text)
        if (!m.find()) return TrialOutcome.NO_PATTERN_MATCH to null

        val values = LinkedHashMap<String, FieldValue>()
        for ((field, spec) in t.fields) {
            if (spec.group !in ok.groups) return TrialOutcome.CONVERSION_FAILED to "group '${spec.group}' not in pattern"
            val start = m.start(spec.group)
            val end = m.end(spec.group)
            when (val c = FieldConversion.convertSpan(field, text, start, end, spec.format, receivedAt)) {
                is Conversion.Value -> values[field] = c.value
                Conversion.Absent -> Unit
                is Conversion.Failed -> return TrialOutcome.CONVERSION_FAILED to "$field: ${c.reason}"
            }
        }
        if (!FieldTypes.requirementsMet(t.eventType, values.keys)) return TrialOutcome.REQUIRED_MISSING to null

        val extraction = FieldExtraction(
            templateId = t.id,
            templateVersion = t.version,
            eventType = t.eventType,
            rail = t.rail,
            fundingSource = t.fundingSource,
            fields = toParsedFields(values),
        )
        return TrialOutcome.MATCHED to TemplateMatch(t, values, extraction)
    }

    private fun compile(pattern: String): Compiled = cache.getOrPut(pattern) {
        val analysis = RegexDialect.analyse(pattern)
        if (!analysis.conforms) return@getOrPut Compiled.Bad(analysis.error!!)
        try {
            Compiled.Ok(Pattern.compile(pattern, 0), analysis.groupNames)
        } catch (e: Exception) {
            Compiled.Bad(e.message ?: "does not compile")
        }
    }

    companion object {
        /** The only template format_version this engine understands (section 2). */
        const val SUPPORTED_FORMAT_VERSION: Int = 1

        /** 183 x 86 400 seconds exactly (section 10). */
        val RETIREMENT: Duration = Duration.ofSeconds(183L * 86_400L)

        /** Retired as of [t] when t - reference > 183 days, reference = last_matched_at, else first_seen_at. */
        fun isRetired(state: TemplateLocalState, t: Instant): Boolean =
            Duration.between(state.lastMatchedAt ?: state.firstSeenAt, t) > RETIREMENT

        /**
         * Section 8.2 steps 3 and 4: templates whose senders contain [sender], by priority descending then id
         * ascending in byte order (ids are ASCII, so UTF-16 order equals byte order).
         * Templates with a format_version other than [SUPPORTED_FORMAT_VERSION] are ignored (section 2), so they are
         * never candidates even when a caller passes them in directly.
         */
        fun orderOfTrial(sender: String, templates: List<StoredTemplate>): List<StoredTemplate> =
            templates
                .filter { it.template.formatVersion == SUPPORTED_FORMAT_VERSION && sender in it.template.senders }
                .sortedWith(compareByDescending<StoredTemplate> { it.template.priority }.thenBy { it.template.id })

        /** Typed view of the converted values. currency is "INR" when the SMS names none (section 7). */
        fun toParsedFields(values: Map<String, FieldValue>): ParsedFields {
            fun paise(k: String) = (values[k] as? FieldValue.Amount)?.let { Paise(it.minor) }
            fun text(k: String) = (values[k] as? FieldValue.Text)?.value
            fun long(k: String) = (values[k] as? FieldValue.Integer)?.value
            fun date(k: String) = (values[k] as? FieldValue.Date)?.value
            return ParsedFields(
                amount = paise("amount"),
                currency = text("currency") ?: "INR",
                cardLast4 = text("card_last4"),
                accountSuffix = text("account_suffix"),
                upiRef = text("upi_ref"),
                txnRef = text("txn_ref"),
                vpa = text("vpa"),
                merchant = text("merchant"),
                txnDate = date("txn_date"),
                txnTime = (values["txn_time"] as? FieldValue.Time)?.value,
                availableBalance = paise("available_balance"),
                availableLimit = paise("available_limit"),
                totalOutstanding = paise("total_outstanding"),
                totalDue = paise("total_due"),
                minimumDue = paise("minimum_due"),
                dueDate = date("due_date"),
                statementDate = date("statement_date"),
                feeDescription = text("fee_description"),
                emiTenureMonths = long("emi_tenure_months"),
                emiAmount = paise("emi_amount"),
                points = long("points"),
                pointsBalance = long("points_balance"),
                voucherCode = text("voucher_code"),
                voucherCount = long("voucher_count"),
                validUntil = date("valid_until"),
                effectiveDate = date("effective_date"),
                productName = text("product_name"),
            )
        }
    }
}
