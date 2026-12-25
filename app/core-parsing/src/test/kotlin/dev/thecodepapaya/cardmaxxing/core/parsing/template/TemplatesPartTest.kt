package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The pack's `templates` part (data-pack.md section 2) and how it is applied (section 8). */
class TemplatesPartTest {
    private val golden = File(System.getProperty("fixtures.dir"), "pack/parts/templates.json").readText()
    private val part = TemplatesPart.parse(golden.toByteArray())
    private val spend = part.active.single()
    private val old = spend.copy(id = "nwb-cc-spend-old")

    private fun ids(changes: TemplatesPart.Changes) = changes.upserts.map { it.id to it.status }

    @Test
    fun `the golden part reads and one that breaks a rule is refused`() {
        assertEquals("nwb-cc-spend-v1", spend.id)
        assertEquals(setOf("nwb-cc-spend-old"), part.withdrawn)
        assertEquals(setOf("NWBCRD"), part.senders)
        fun refused(from: String, to: String) {
            assertTrue(from in golden, from)
            assertThrows(IllegalArgumentException::class.java, { TemplatesPart.parse(golden.replace(from, to).toByteArray()) }, to)
        }
        refused("\"format\":1,\"withdrawn\"", "\"format\":2,\"withdrawn\"")
        refused("\"status\":\"active\"", "\"status\":\"candidate\"")
        refused("\"status\":\"active\"", "\"scrubbed_sample\":\"Rs.{AMT} spent\",\"status\":\"active\"")
        refused("\"format_version\":1", "\"format_version\":2")
        refused("\"priority\":100", "\"priority\":\"100\"")
        refused("[\"nwb-cc-spend-old\"]", "[\"nwb-cc-spend-v1\"]")
        refused("[\"nwb-cc-spend-old\"]", "[\"b-old\",\"a-old\"]")
        refused("[\"nwb-cc-spend-old\"]", "[\"Not an id\"]")
        refused("\"format\":1,\"withdrawn\"", "\"format\":1,\"more\":1,\"withdrawn\"")
    }

    @Test
    fun `new and changed templates are stored, withdrawn ones marked, the others left alone`() {
        assertEquals(listOf(spend.id to TemplateStatus.ACTIVE), ids(part.changesTo(emptyMap())))
        val direct = spend.copy(id = "gen-direct", status = TemplateStatus.CANDIDATE)
        val held = listOf(spend.copy(priority = 5), old, direct).associateBy { it.id }
        assertEquals(listOf(spend.id to TemplateStatus.ACTIVE, old.id to TemplateStatus.WITHDRAWN), ids(part.changesTo(held)))
        val settled = listOf(spend, old.copy(status = TemplateStatus.WITHDRAWN), direct).associateBy { it.id }
        assertTrue(part.changesTo(settled).upserts.isEmpty(), "applying a part twice changes nothing")
    }

    @Test
    fun `a property that may never change keeps the stored record`() {
        val changes = part.changesTo(mapOf(spend.id to spend.copy(pattern = "other")))
        assertTrue(changes.upserts.isEmpty())
        assertEquals(setOf(spend.id), changes.conflicts)
        // A directly fetched template has its scrubbed sample and description, a pack's has not: the same template.
        val withText = spend.copy(scrubbedSample = "Rs.{AMT} spent", description = "x")
        assertEquals(listOf(spend.id), part.changesTo(mapOf(spend.id to withText)).upserts.map { it.id })
    }

    @Test
    fun `an older pack does not bring a withdrawn template back`() {
        val held = mapOf(spend.id to spend.copy(status = TemplateStatus.WITHDRAWN))
        assertTrue(part.changesTo(held, fallback = true).upserts.isEmpty())
        assertEquals(listOf(spend.id to TemplateStatus.ACTIVE), ids(part.changesTo(held)))
    }

    @Test
    fun `the bundled part reads`() {
        assertTrue(TemplatesPart.parse(BundledPack.read("templates.json")).active.isNotEmpty())
    }
}
