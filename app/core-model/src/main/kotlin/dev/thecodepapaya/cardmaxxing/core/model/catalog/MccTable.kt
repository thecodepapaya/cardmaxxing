package dev.thecodepapaya.cardmaxxing.core.model.catalog

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson.requireAscending
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** One merchant category code, or a range of them, with our name for it and our spend category (null where none fits). */
data class MccEntry(val from: String, val to: String, val name: String, val category: String?, val main: Boolean)

/**
 * The pack's `mcc` part (data-pack.md section 9): what a merchant category code is called and which spend category it
 * belongs to. For display only. A category here may be one the catalog lacks: the writer checks that, the phone does not.
 */
class MccTable private constructor(codes: List<MccEntry>, private val ranges: List<MccEntry>) {
    private val byCode = codes.associateBy { it.from }

    /** The code's own entry, else the range it is in, else null: a code we have no name for. */
    fun lookup(code: String): MccEntry? = byCode[code] ?: ranges.firstOrNull { code in it.from..it.to }

    /** Every entry that shares a code with [from]..[to]. */
    fun overlapping(from: String, to: String): List<MccEntry> =
        (byCode.values + ranges).filter { it.from <= to && it.to >= from }

    @Serializable
    private data class File(
        val format: Int,
        val codes: List<Code>,
        val ranges: List<Range>,
        /** What the scraper reads to tell a whole category from single codes (D109). Checked, not used. */
        val core: Map<String, List<String>>? = null,
    )

    @Serializable
    private data class Code(val code: String, val name: String, val category: String?, val main: Boolean)

    @Serializable
    private data class Range(val from: String, val to: String, val name: String, val category: String?, val main: Boolean)

    companion object {
        private val CODE = Regex("[0-9]{4}")
        private val CATEGORY = Regex("[a-z][a-z0-9_]{0,63}")

        /** Throws [IllegalArgumentException] for a part that breaks any rule of data-pack.md section 9. */
        fun parse(bytes: ByteArray): MccTable {
            val tree = StrictJson.parse(bytes)
            require((tree as? JsonObject)?.get("core") !is JsonNull) { "mcc: core is null" }
            val file = StrictJson.decode(File.serializer(), tree)
            require(file.format == 1) { "mcc: unknown format" }
            val codes = file.codes.map { MccEntry(it.code, it.code, it.name, it.category, it.main) }
            val ranges = file.ranges.map { MccEntry(it.from, it.to, it.name, it.category, it.main) }
            require(codes.isNotEmpty()) { "mcc: no codes" }
            for (e in codes + ranges) {
                require(CODE.matches(e.from) && CODE.matches(e.to) && e.from <= e.to) { "mcc: a bad code or range" }
                require(e.name.codePointCount(0, e.name.length) in 1..40) { "mcc: ${e.from} has a bad name" }
                require(e.category?.let(CATEGORY::matches) ?: !e.main) { "mcc: ${e.from} has a bad category" }
            }
            requireAscending(codes.map { it.from }, "mcc: codes")
            require(ranges.zipWithNext().all { (a, b) -> a.to < b.from }) { "mcc: ranges overlap or are not ascending" }
            val categoryOf = codes.associate { it.from to it.category }
            require(file.core?.isEmpty() != true) { "mcc: core is empty" }
            file.core?.forEach { (category, core) ->
                require(CATEGORY.matches(category) && core.size >= 2 && core.all { categoryOf[it] == category }) { "mcc: bad core codes" }
                requireAscending(core, "mcc: core codes")
            }
            return MccTable(codes, ranges)
        }
    }
}
