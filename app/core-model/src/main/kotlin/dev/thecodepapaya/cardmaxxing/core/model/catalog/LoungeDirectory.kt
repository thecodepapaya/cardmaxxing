@file:OptIn(ExperimentalSerializationApi::class)

package dev.thecodepapaya.cardmaxxing.core.model.catalog

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson.requireAscending
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

@Serializable
enum class LoungeKind { @SerialName("airport") AIRPORT, @SerialName("railway") RAILWAY }

/** The passengers a lounge serves. */
@Serializable
enum class LoungeZone { @SerialName("domestic") DOMESTIC, @SerialName("international") INTERNATIONAL, @SerialName("both") BOTH }

@Serializable
enum class ProgrammeOperator {
    @SerialName("visa") VISA,
    @SerialName("mastercard") MASTERCARD,
    @SerialName("rupay") RUPAY,
    @SerialName("amex") AMEX,
    @SerialName("diners") DINERS,
    @SerialName("aggregator") AGGREGATOR,
    @SerialName("issuer") ISSUER,
}

/** A document that [LoungeAccessEntry.document] cites, by [id]. */
@Serializable
data class LoungeDocument(
    val id: String,
    @SerialName("read_on") val readOn: String,
    val sha256: String,
    val tier: Int,
    val url: String,
)

/** An airport or a railway station. */
@Serializable
data class LoungePlace(val city: String, val code: String, val country: String, val kind: LoungeKind, val name: String)

/** A list of lounges, which a card's link names ([CardProgramme.programmeId]). */
@Serializable
data class LoungeProgramme(
    @SerialName("finder_url") val finderUrl: String?,
    val id: String,
    val name: String,
    val operator: ProgrammeOperator,
)

/** The [programme] names the lounge, with the line of the document that says so. */
@Serializable
data class LoungeAccessEntry(
    val document: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val page: Int? = null,
    val programme: String,
    val quote: String,
)

@Serializable
data class Lounge(
    val access: List<LoungeAccessEntry>,
    val id: String,
    val kind: LoungeKind,
    val name: String,
    /** The code of a [LoungePlace] of the same kind. */
    val place: String,
    val terminal: String?,
    /** Null exactly for a railway lounge. */
    val zone: LoungeZone?,
)

/**
 * The data-pack part `lounges` (lounges-and-benefits.md section 3): every reviewed lounge, where it is, and the lists
 * that name it. Which card uses which list is in the catalog ([CatalogSnapshot.cardProgrammes]).
 */
@Serializable
data class LoungeDirectory(
    val documents: List<LoungeDocument>,
    val format: Int,
    val lounges: List<Lounge>,
    val places: List<LoungePlace>,
    val programmes: List<LoungeProgramme>,
) {
    fun place(lounge: Lounge): LoungePlace = placeByKey.getValue(lounge.kind to lounge.place)

    private val placeByKey by lazy { places.associateBy { it.kind to it.code } }

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,79}")
        private val DAY = Regex("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val PLACE_CODE = Regex("[A-Z]{2,5}")
        private val COUNTRY = Regex("[A-Z]{2}")
        private val TERMINAL = Regex("[A-Z0-9]{1,8}")

        /** Throws [IllegalArgumentException] for a part that breaks any rule of lounges-and-benefits.md section 3. */
        fun parse(bytes: ByteArray): LoungeDirectory {
            val tree = StrictJson.parse(bytes)
            val part = StrictJson.decode(serializer(), tree)
            require(part.format == 1) { "lounges: unknown format" }
            // An entry without a page leaves the key out; the decoder alone would read null as that.
            require(tree.jsonObject.getValue("lounges").jsonArray.none { l -> l.jsonObject.getValue("access").jsonArray.any { JsonNull in it.jsonObject.values } }) {
                "lounges: a null in an access entry"
            }
            part.documents.forEach { d ->
                require(ID.matches(d.id) && isDay(d.readOn) && SHA256.matches(d.sha256) && d.tier in 1..3) { "lounges: a document" }
                require(isUrl(d.url, "https://", "http://")) { "lounges: a document's address" }
            }
            part.places.forEach { p ->
                require(PLACE_CODE.matches(p.code) && COUNTRY.matches(p.country) && isText(p.city, 60) && isText(p.name, 120)) { "lounges: a place" }
            }
            part.programmes.forEach { p ->
                require(ID.matches(p.id) && isText(p.name, 120)) { "lounges: a programme" }
                require(p.finderUrl == null || isUrl(p.finderUrl, "https://")) { "lounges: a programme's address" }
            }
            part.lounges.forEach { l ->
                require(ID.matches(l.id) && isText(l.name, 120) && l.access.isNotEmpty()) { "lounges: a lounge" }
                require(l.terminal == null || TERMINAL.matches(l.terminal)) { "lounges: a terminal" }
                require((l.zone == null) == (l.kind == LoungeKind.RAILWAY)) { "lounges: a zone does not fit its kind" }
                require(l.access.all { a -> (a.page == null || a.page >= 1) && isText(a.quote, 300) }) { "lounges: an access entry" }
                requireAscending(l.access.map { it.programme }, "lounges: the programmes of a lounge")
            }
            requireAscending(part.documents.map { it.id }, "lounges: documents")
            requireAscending(part.places.map { "${it.kind} ${it.code}" }, "lounges: places")
            requireAscending(part.programmes.map { it.id }, "lounges: programmes")
            requireAscending(part.lounges.map { it.id }, "lounges: lounges")

            val access = part.lounges.flatMap { it.access }
            require(access.mapTo(HashSet()) { it.document } == part.documents.mapTo(HashSet()) { it.id }) { "lounges: documents and access entries differ" }
            require(part.lounges.mapTo(HashSet()) { it.kind to it.place } == part.placeByKey.keys) { "lounges: places and lounges differ" }
            // One that no lounge names is fine here: a card's link names it (a rule across parts, the writer's).
            require(part.programmes.mapTo(HashSet()) { it.id }.containsAll(access.map { it.programme })) { "lounges: an unknown programme" }
            return part
        }

        /** Not blank and at most [max] code points, which is how JSON Schema counts. */
        private fun isText(s: String, max: Int) = s.isNotBlank() && s.codePointCount(0, s.length) <= max

        private fun isUrl(s: String, vararg schemes: String) = schemes.any(s::startsWith) && s.codePointCount(0, s.length) <= 2000

        private fun isDay(s: String) = DAY.matches(s) && try {
            LocalDate.parse(s)
            true
        } catch (_: DateTimeParseException) {
            false
        }
    }
}
