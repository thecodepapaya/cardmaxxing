package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Test-side fixture type, exactly as phone-data-model.md section 9 declares it. */
@Serializable
data class BenefitsFixture(
    val name: String,
    val description: String,
    @SerialName("as_of") @Serializable(with = LocalDateIso::class) val asOf: LocalDate,
    val catalog: CatalogSnapshot,
    val instruments: List<Instrument>,
    @SerialName("statement_days") val statementDays: Map<InstrumentId, Int>,
    val events: List<Event>,
    val expected: EntitlementState,
)

object Fixtures {
    val dir: File by lazy {
        val base = System.getProperty("fixtures.dir")
            ?: error("fixtures.dir system property not set; run through Gradle")
        File(base, "benefits").also { require(it.isDirectory) { "missing fixture dir $it" } }
    }

    /** The vectors whose figures the engine states. */
    fun files(): List<File> = all().filter { it.name.take(2).toInt() <= 18 }

    /** 19 onwards: rules the engine leaves out until it computes them (lounges-and-benefits.md section 11, package 5). */
    fun later(): List<File> = all() - files().toSet()

    private fun all() = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }

    fun load(file: File): BenefitsFixture = CoreJson.decodeFromString(BenefitsFixture.serializer(), file.readText())

    fun load(prefix: String): BenefitsFixture = load(files().single { it.name.startsWith(prefix) })
}
