package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson.requireAscending
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The pack's `templates` part (data-pack.md section 2): the active templates in full and the ids of the withdrawn ones. */
class TemplatesPart(val active: List<SmsTemplate>, val withdrawn: Set<String>) {

    /** Every header an active template is for. */
    val senders: Set<String> get() = active.flatMapTo(HashSet()) { it.senders }

    /** What to store, and the ids whose stored record stays because a property that may never change differs. */
    class Changes(val upserts: List<SmsTemplate>, val conflicts: Set<String>)

    /**
     * What this part changes in a phone that holds [held] (data-pack.md section 8, "Applying templates"). A held template
     * in neither list is left alone. With [fallback], an older pack than the one applied before, a template held as
     * withdrawn stays withdrawn.
     */
    fun changesTo(held: Map<String, SmsTemplate>, fallback: Boolean = false): Changes {
        val upserts = ArrayList<SmsTemplate>()
        val conflicts = LinkedHashSet<String>()
        for (t in active) {
            val old = held[t.id]
            when {
                old == null -> upserts += t
                old == t || (fallback && old.status == TemplateStatus.WITHDRAWN) -> Unit
                TemplateStore.immutableDiff(old, t).isNotEmpty() -> conflicts += t.id
                else -> upserts += t
            }
        }
        withdrawn.mapNotNullTo(upserts) { id -> held[id]?.takeIf { it.status != TemplateStatus.WITHDRAWN }?.copy(status = TemplateStatus.WITHDRAWN) }
        return Changes(upserts, conflicts)
    }

    @Serializable
    private data class File(val active: List<JsonElement>, val format: Int, val withdrawn: List<String>)

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9-]{2,63}")

        /**
         * Throws [IllegalArgumentException] for a part that breaks a rule of data-pack.md section 2. A template's own rules
         * beyond the schema (T02 to T11) are the server's: one the engine cannot use matches nothing.
         */
        fun parse(bytes: ByteArray): TemplatesPart {
            val file = StrictJson.decode(File.serializer(), bytes)
            require(file.format == 1) { "templates: unknown format" }
            val active = file.active.map { json ->
                require(SchemaCheck.check(json).isEmpty()) { "templates: one does not match template.schema.json" }
                StrictJson.decode(SmsTemplate.serializer(), json).also {
                    require(it.status == TemplateStatus.ACTIVE && it.scrubbedSample == null && it.description == null) { "templates: ${it.id} is not as a pack holds it" }
                }
            }
            requireAscending(active.map { it.id }, "templates: active ids")
            requireAscending(file.withdrawn, "templates: withdrawn ids")
            require(file.withdrawn.all(ID::matches)) { "templates: a bad withdrawn id" }
            require(active.none { it.id in file.withdrawn }) { "templates: an id is both active and withdrawn" }
            return TemplatesPart(active, file.withdrawn.toSet())
        }
    }
}
