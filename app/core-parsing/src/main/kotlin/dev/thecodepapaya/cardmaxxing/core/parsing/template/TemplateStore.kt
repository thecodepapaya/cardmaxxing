package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Why a template record was not stored. */
sealed interface TemplateRejection {
    val id: String?

    /** format_version this phone does not know (section 2): ignored. */
    data class UnknownFormatVersion(override val id: String?, val formatVersion: Int?) : TemplateRejection

    /** Fails a validator rule (section 12). */
    data class Invalid(override val id: String?, val violations: List<Violation>) : TemplateRejection

    /** A known id arrived with a different immutable property (section 11): stored record kept. */
    data class ImmutableConflict(override val id: String, val properties: List<String>) : TemplateRejection
}

/** What one sync or load changed. */
data class TemplateApplyResult(
    /** Ids inserted or whose record changed. */
    val changedIds: Set<String>,
    /** Ids that became withdrawn in this apply (their events are re-parsed, section 11). */
    val newlyWithdrawnIds: Set<String>,
    val rejected: List<TemplateRejection>,
) {
    val anyChange: Boolean get() = changedIds.isNotEmpty()
}

/**
 * The phone's in-memory template set with its local state (template-format.md sections 10 and 11).
 * Pure: every operation takes the current instant from the caller. Not thread-safe; the caller serialises writes.
 * The Room tables (templates, template_state, sync_state) persist [all] and [datasetVersion]; [restore] reloads them.
 * Nothing is ever deleted: retired and withdrawn templates stay, newer templates never replace older ones.
 */
class TemplateStore(
    private val validator: TemplateValidator = TemplateValidator(),
) {
    private val records = LinkedHashMap<String, StoredTemplate>()

    /** The template dataset version fully applied (section 11), starting at 0. */
    var datasetVersion: Long = 0
        private set

    val all: List<StoredTemplate> get() = records.values.toList()

    operator fun get(id: String): StoredTemplate? = records[id]

    /** Reloads persisted records and state without validation or side effects. */
    fun restore(stored: List<StoredTemplate>, datasetVersion: Long) {
        records.clear()
        for (s in stored) records[s.template.id] = s
        this.datasetVersion = datasetVersion
    }

    /**
     * Applies a delta-sync response: records in ascending version order, upserted by id, local state kept;
     * then the dataset version becomes the server's. Candidates never come through the feed (section 11).
     */
    fun applySync(sync: TemplateSync, now: Instant): TemplateApplyResult {
        val result = upsertAll(sync.templates.sortedBy { it.version }, now)
        if (sync.templateSetVersion > datasetVersion) datasetVersion = sync.templateSetVersion
        return result
    }

    /**
     * Stores a template the backend returned directly to this phone (D55), with the status it arrived with
     * (normally candidate, active when the same pattern was already reviewed; template-format.md 11). Storing it does
     * not advance [datasetVersion]. The caller has already run TemplateEngine.test against the original SMS (D43).
     */
    fun storeCandidate(template: SmsTemplate, now: Instant): TemplateApplyResult = upsertAll(listOf(template), now)

    /** Loads bundled or seed templates from JSON: a template object, an array of them, or {"templates": [...]}. */
    fun loadJson(json: String, now: Instant): TemplateApplyResult = loadJson(CoreJson.parseToJsonElement(json), now)

    fun loadJson(element: JsonElement, now: Instant): TemplateApplyResult {
        val items: List<JsonElement> = when {
            element is JsonArray -> element
            element is JsonObject && element["templates"] is JsonArray && "pattern" !in element -> element["templates"] as JsonArray
            else -> listOf(element)
        }
        val accepted = mutableListOf<SmsTemplate>()
        val rejected = mutableListOf<TemplateRejection>()
        for (item in items) {
            val obj = item as? JsonObject
            val id = (obj?.get("id") as? JsonPrimitive)?.content
            val fv = (obj?.get("format_version") as? JsonPrimitive)?.intOrNull
            if (fv != 1) {
                rejected += TemplateRejection.UnknownFormatVersion(id, fv)
                continue
            }
            val r = validator.validate(item)
            if (!r.valid || r.template == null) {
                rejected += TemplateRejection.Invalid(id, r.violations)
                continue
            }
            accepted += r.template
        }
        val res = upsertAll(accepted.sortedBy { it.version }, now)
        return res.copy(rejected = rejected + res.rejected)
    }

    /** Section 10 update after a matched outcome in either mode. */
    fun recordMatch(templateId: String, receivedAt: Instant) {
        val s = records[templateId] ?: return
        records[templateId] = s.copy(state = s.state.matched(receivedAt))
    }

    /** Applies the state of a [TrialReport] (no-op when nothing matched). */
    fun apply(report: TrialReport) {
        val st = report.updatedState ?: return
        val s = records[st.templateId] ?: return
        val merged = s.state.matched(st.lastMatchedAt ?: return)
        records[st.templateId] = s.copy(state = merged)
    }

    /** Templates for a normalised sender id, in the order of trial (8.2). */
    fun candidatesFor(senderId: String): List<StoredTemplate> = DefaultTemplateEngine.orderOfTrial(senderId, all)

    private fun upsertAll(templates: List<SmsTemplate>, now: Instant): TemplateApplyResult {
        val changed = LinkedHashSet<String>()
        val withdrawn = LinkedHashSet<String>()
        val rejected = mutableListOf<TemplateRejection>()
        for (t in templates) {
            if (t.formatVersion != 1) {
                rejected += TemplateRejection.UnknownFormatVersion(t.id, t.formatVersion)
                continue
            }
            val existing = records[t.id]
            if (existing == null) {
                val r = validator.validate(t)
                if (!r.valid) {
                    rejected += TemplateRejection.Invalid(t.id, r.violations)
                    continue
                }
                records[t.id] = StoredTemplate(t, TemplateLocalState(t.id, firstSeenAt = now, lastMatchedAt = null))
                changed += t.id
                if (t.status == TemplateStatus.WITHDRAWN) withdrawn += t.id
                continue
            }
            val old = existing.template
            val diff = immutableDiff(old, t)
            if (diff.isNotEmpty()) {
                rejected += TemplateRejection.ImmutableConflict(t.id, diff)
                continue
            }
            // An older record never overwrites a newer one.
            if (t.version < old.version) continue
            if (t != old) {
                // The mutable properties (senders, priority, status, description) are validated too; on failure the
                // stored record is kept.
                val r = validator.validate(t)
                if (!r.valid) {
                    rejected += TemplateRejection.Invalid(t.id, r.violations)
                    continue
                }
                records[t.id] = existing.copy(template = t)
                changed += t.id
                if (t.status == TemplateStatus.WITHDRAWN && old.status != TemplateStatus.WITHDRAWN) withdrawn += t.id
            }
        }
        return TemplateApplyResult(changed, withdrawn, rejected)
    }

    companion object {
        /** Properties that must never change under one id (section 2): the names that differ. */
        fun immutableDiff(a: SmsTemplate, b: SmsTemplate): List<String> = buildList {
            if (a.formatVersion != b.formatVersion) add("format_version")
            if (a.eventType != b.eventType) add("event_type")
            if (a.rail != b.rail) add("rail")
            if (a.fundingSource != b.fundingSource) add("funding_source")
            if (a.pattern != b.pattern) add("pattern")
            if (a.fields != b.fields) add("fields")
            if (a.origin != b.origin) add("origin")
            if (a.scrubbedSample != b.scrubbedSample) add("scrubbed_sample")
        }
    }
}
